//! Pages web du compte, utilisables sans l'application : supprimer son compte (exigé par Google
//! Play), choisir un nouveau mot de passe, confirmer son adresse.
//!
//! Un lien reçu par e-mail n'ouvre qu'un formulaire : l'action part au clic sur le bouton. Les
//! antivirus et les messageries ouvrent d'eux-mêmes les liens reçus et consommeraient le jeton.

use axum::{
    extract::{Form, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{Html, IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use serde::Deserialize;

use crate::accounts::MailPurpose;
use crate::auth::{bearer_token, MIN_PASSWORD_LEN};
use crate::mailer::Mail;
use crate::{
    check_ip_limit, html_escape, require_accounts, too_many_attempts, ApiError, AppState,
    PEPITE_MARK_SVG, PEPITE_PAGE_CSS,
};

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/account/delete", get(delete_page).post(delete_submit))
        .route("/account/delete/link", post(delete_send_link))
        .route("/account/delete/confirm", get(delete_confirm_page).post(delete_confirm))
        .route("/account/password", get(password_page).post(password_submit))
        .route("/account/verify", get(verify_page).post(verify_submit))
        .route("/api/v1/auth/features", get(features))
        .route("/api/v1/auth/password/forgot", post(forgot_password))
        .route("/api/v1/auth/email/verify", post(resend_verification))
}

#[derive(Deserialize)]
struct PageQuery {
    #[serde(default)]
    token: String,
    #[serde(default)]
    lang: String,
}

#[derive(Deserialize)]
struct CredentialsForm {
    email: String,
    #[serde(default)]
    password: String,
    #[serde(default)]
    lang: String,
}

#[derive(Deserialize)]
struct TokenForm {
    token: String,
    #[serde(default)]
    password: String,
    #[serde(default)]
    lang: String,
}

#[derive(Deserialize)]
struct EmailRequest {
    email: String,
    #[serde(default)]
    lang: String,
}

fn is_english(lang: &str) -> bool {
    lang.trim().to_ascii_lowercase().starts_with("en")
}

fn tr<'a>(lang: &str, fr: &'a str, en: &'a str) -> &'a str {
    if is_english(lang) {
        en
    } else {
        fr
    }
}

pub(crate) fn page(status: StatusCode, lang: &str, title: &str, body: &str) -> Response {
    let html = format!(
        r#"<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark"><meta name="robots" content="noindex"><title>Pépite — {title}</title><link rel="icon" type="image/png" href="/favicon.ico"><style>{css}
body{{line-height:1.6;padding:40px 20px}}
main{{max-width:460px;margin:0 auto}}
.mark{{width:40px;height:40px;margin-bottom:20px}}
h1{{font-size:28px;letter-spacing:-.5px;line-height:1.2;margin:0 0 12px}}
h2{{font-size:18px;margin:36px 0 8px}}
p,li{{color:var(--muted);font-size:15px}}
ul{{padding-left:20px}}
label{{display:block;font-size:14px;font-weight:600;margin:16px 0 6px}}
input{{width:100%;font:inherit;color:var(--fg);background:var(--soft);border:1px solid var(--line);border-radius:12px;padding:12px 14px}}
input:focus-visible,button:focus-visible{{outline:2px solid var(--fg);outline-offset:2px}}
button{{width:100%;margin-top:20px;font:inherit;font-weight:600;border:0;border-radius:999px;padding:14px;background:var(--fg);color:var(--bg);cursor:pointer}}
button.quiet{{background:var(--soft);color:var(--fg);border:1px solid var(--line)}}
.err{{color:var(--fg);background:var(--soft);border:1px solid var(--line);border-radius:12px;padding:12px 14px}}
</style></head><body><main><div class="mark">{mark}</div><h1>{title}</h1>{body}</main></body></html>"#,
        lang = tr(lang, "fr", "en"),
        css = PEPITE_PAGE_CSS,
        mark = PEPITE_MARK_SVG,
    );
    (
        status,
        [
            (header::CACHE_CONTROL, "no-store"),
            // Le jeton est dans l'adresse : ne le donner à aucun autre site.
            (header::REFERRER_POLICY, "no-referrer"),
            (header::X_FRAME_OPTIONS, "DENY"),
            (
                header::CONTENT_SECURITY_POLICY,
                "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
            ),
        ],
        Html(html),
    )
        .into_response()
}

pub(crate) fn error_box(message: Option<&str>) -> String {
    message
        .map(|m| format!(r#"<p class="err" role="alert">{}</p>"#, html_escape(m)))
        .unwrap_or_default()
}

/// Message d'une erreur du stockage, sans détail technique.
fn explain(lang: &str, error: &str) -> (StatusCode, &'static str) {
    match error {
        "invalid credentials" => (
            StatusCode::UNAUTHORIZED,
            if is_english(lang) {
                "Wrong email address or password."
            } else {
                "Adresse e-mail ou mot de passe incorrect."
            },
        ),
        "invalid or expired link" => (
            StatusCode::BAD_REQUEST,
            if is_english(lang) {
                "This link has expired or was already used. Ask for a new one."
            } else {
                "Ce lien a expiré ou a déjà servi. Demandes-en un nouveau."
            },
        ),
        e if e.starts_with("invalid email or password") => (
            StatusCode::BAD_REQUEST,
            if is_english(lang) {
                "Your password must be at least 8 characters long."
            } else {
                "Le mot de passe doit compter au moins 8 caractères."
            },
        ),
        _ => (
            StatusCode::INTERNAL_SERVER_ERROR,
            if is_english(lang) {
                "Something went wrong on our side. Try again in a few minutes."
            } else {
                "Un problème est survenu de notre côté. Réessaie dans quelques minutes."
            },
        ),
    }
}

pub(crate) fn throttled(lang: &str) -> &'static str {
    if is_english(lang) {
        "Too many attempts. Try again in 15 minutes."
    } else {
        "Trop d'essais. Réessaie dans 15 minutes."
    }
}

// ---------------------------------------------------------------------------------------------
// Suppression du compte
// ---------------------------------------------------------------------------------------------

fn delete_form(state: &AppState, lang: &str, status: StatusCode, error: Option<&str>) -> Response {
    let l = tr(lang, "fr", "en");
    let intro = tr(
        lang,
        "<p>Cette page supprime ton compte de synchronisation Pépite, même si l'application n'est plus installée. Sont effacés, tout de suite et définitivement :</p><ul><li>ton adresse e-mail et l'empreinte de ton mot de passe ;</li><li>la copie en ligne de ta collection ;</li><li>toutes les sessions ouvertes.</li></ul><p>La collection présente sur ton téléphone n'est pas touchée. Les pages de partage publiques ne sont pas liées au compte : la politique de confidentialité explique comment les faire retirer.</p>",
        "<p>This page deletes your Pépite sync account, even if the app is no longer installed. The following is erased immediately and for good:</p><ul><li>your email address and password hash;</li><li>the online copy of your collection;</li><li>every open session.</li></ul><p>The collection stored on your phone is not affected. Public share pages are not tied to your account: the privacy policy explains how to have them removed.</p>",
    );
    let email = tr(lang, "Adresse e-mail", "Email address");
    let password = tr(lang, "Mot de passe", "Password");
    let submit = tr(lang, "Supprimer mon compte", "Delete my account");
    let by_mail = if state.mailer.is_enabled() {
        format!(
            r#"<h2>{}</h2><p>{}</p><form method="post" action="/account/delete/link"><input type="hidden" name="lang" value="{l}"><label for="email2">{email}</label><input id="email2" name="email" type="email" autocomplete="email" required><button class="quiet" type="submit">{}</button></form>"#,
            tr(lang, "Connexion Google ou mot de passe oublié", "Google sign-in or forgotten password"),
            tr(
                lang,
                "Reçois un lien de suppression à l'adresse du compte.",
                "Get a deletion link sent to the account's address."
            ),
            tr(lang, "Recevoir le lien", "Send me the link"),
        )
    } else {
        format!(
            "<p>{}</p>",
            tr(
                lang,
                "Sans mot de passe (connexion Google), supprime le compte depuis l'application : Outils, Synchronisation cloud, « Supprimer mon compte ».",
                "Without a password (Google sign-in), delete the account from the app: Tools, Cloud sync, “Delete my account”."
            )
        )
    };
    let body = format!(
        r#"{intro}{err}<form method="post" action="/account/delete"><input type="hidden" name="lang" value="{l}"><label for="email">{email}</label><input id="email" name="email" type="email" autocomplete="email" required><label for="password">{password}</label><input id="password" name="password" type="password" autocomplete="current-password" required><button type="submit">{submit}</button></form>{by_mail}"#,
        err = error_box(error),
    );
    page(status, lang, tr(lang, "Supprimer mon compte", "Delete my account"), &body)
}

fn deleted_page(lang: &str) -> Response {
    let text = tr(
        lang,
        "<p>Ton compte, ta collection en ligne et tes sessions ont été effacés. La collection de ton téléphone est toujours là.</p>",
        "<p>Your account, your online collection and your sessions have been erased. The collection on your phone is still there.</p>",
    );
    page(StatusCode::OK, lang, tr(lang, "Compte supprimé", "Account deleted"), text)
}

async fn delete_page(State(state): State<AppState>, Query(q): Query<PageQuery>) -> Response {
    delete_form(&state, &q.lang, StatusCode::OK, None)
}

async fn delete_submit(
    State(state): State<AppState>,
    headers: HeaderMap,
    Form(form): Form<CredentialsForm>,
) -> Response {
    let lang = &form.lang;
    // Mêmes limites que la connexion : cette page ne doit pas servir à deviner un mot de passe.
    let account = form.email.trim().to_ascii_lowercase();
    let failures = &state.auth_limits.failures_per_account;
    if check_ip_limit(&state, &headers).is_err() || !failures.allows(&account) {
        let too_many = StatusCode::TOO_MANY_REQUESTS;
        return delete_form(&state, lang, too_many, Some(throttled(lang)));
    }
    match state.sync_store.delete_account_with_password(&form.email, &form.password).await {
        Ok(()) => deleted_page(lang),
        Err(e) => {
            if e == "invalid credentials" {
                failures.record(&account);
            } else {
                tracing::error!("suppression de compte depuis le web : {e}");
            }
            let (status, message) = explain(lang, &e);
            delete_form(&state, lang, status, Some(message))
        }
    }
}

async fn delete_send_link(
    State(state): State<AppState>,
    headers: HeaderMap,
    Form(form): Form<CredentialsForm>,
) -> Response {
    let lang = form.lang.as_str();
    if check_ip_limit(&state, &headers).is_err() {
        let too_many = StatusCode::TOO_MANY_REQUESTS;
        return delete_form(&state, lang, too_many, Some(throttled(lang)));
    }
    send_in_background(&state, &form.email, MailPurpose::DeleteAccount, lang);
    let text = tr(
        lang,
        "<p>Si un compte existe à cette adresse, un lien de suppression vient d'y être envoyé. Il est valable une heure.</p>",
        "<p>If an account exists for this address, a deletion link has just been sent to it. It is valid for one hour.</p>",
    );
    page(StatusCode::OK, lang, tr(lang, "Regarde tes e-mails", "Check your inbox"), text)
}

/// Formulaire à un bouton, avec le jeton du lien.
fn token_form(action: &str, q_token: &str, lang: &str, fields: &str, submit: &str) -> String {
    format!(
        r#"<form method="post" action="{action}"><input type="hidden" name="token" value="{token}"><input type="hidden" name="lang" value="{l}">{fields}<button type="submit">{submit}</button></form>"#,
        token = html_escape(q_token),
        l = tr(lang, "fr", "en"),
    )
}

async fn delete_confirm_page(Query(q): Query<PageQuery>) -> Response {
    let lang = q.lang.as_str();
    let body = format!(
        "<p>{}</p>{}",
        tr(
            lang,
            "Ton compte et la copie en ligne de ta collection seront effacés définitivement.",
            "Your account and the online copy of your collection will be erased for good."
        ),
        token_form(
            "/account/delete/confirm",
            &q.token,
            lang,
            "",
            tr(lang, "Supprimer définitivement", "Delete for good")
        )
    );
    page(StatusCode::OK, lang, tr(lang, "Supprimer mon compte", "Delete my account"), &body)
}

async fn delete_confirm(State(state): State<AppState>, Form(form): Form<TokenForm>) -> Response {
    let lang = form.lang.as_str();
    match state.sync_store.delete_account_with_link(&form.token).await {
        Ok(()) => deleted_page(lang),
        Err(e) => {
            let (status, message) = explain(lang, &e);
            delete_form(&state, lang, status, Some(message))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Mot de passe et adresse
// ---------------------------------------------------------------------------------------------

fn password_form(lang: &str, token: &str, status: StatusCode, error: Option<&str>) -> Response {
    let fields = format!(
        r#"<label for="password">{}</label><input id="password" name="password" type="password" autocomplete="new-password" minlength="{MIN_PASSWORD_LEN}" required>"#,
        tr(lang, "Nouveau mot de passe (8 caractères ou plus)", "New password (8 characters or more)"),
    );
    let body = format!(
        "<p>{}</p>{}{}",
        tr(
            lang,
            "Tous les appareils connectés devront se reconnecter avec ce mot de passe.",
            "Every signed-in device will have to sign in again with this password."
        ),
        error_box(error),
        token_form(
            "/account/password",
            token,
            lang,
            &fields,
            tr(lang, "Enregistrer le mot de passe", "Save password")
        )
    );
    page(status, lang, tr(lang, "Nouveau mot de passe", "New password"), &body)
}

async fn password_page(Query(q): Query<PageQuery>) -> Response {
    password_form(&q.lang, &q.token, StatusCode::OK, None)
}

async fn password_submit(State(state): State<AppState>, Form(form): Form<TokenForm>) -> Response {
    let lang = form.lang.as_str();
    match state.sync_store.reset_password(&form.token, &form.password).await {
        Ok(()) => page(
            StatusCode::OK,
            lang,
            tr(lang, "Mot de passe changé", "Password changed"),
            tr(
                lang,
                "<p>Retourne dans Pépite et connecte-toi avec ton nouveau mot de passe.</p>",
                "<p>Go back to Pépite and sign in with your new password.</p>",
            ),
        ),
        Err(e) => {
            let (status, message) = explain(lang, &e);
            password_form(lang, &form.token, status, Some(message))
        }
    }
}

async fn verify_page(Query(q): Query<PageQuery>) -> Response {
    let lang = q.lang.as_str();
    let body = token_form(
        "/account/verify",
        &q.token,
        lang,
        "",
        tr(lang, "Confirmer mon adresse", "Confirm my address"),
    );
    page(StatusCode::OK, lang, tr(lang, "Confirmer mon adresse", "Confirm my address"), &body)
}

async fn verify_submit(State(state): State<AppState>, Form(form): Form<TokenForm>) -> Response {
    let lang = form.lang.as_str();
    match state.sync_store.verify_email(&form.token).await {
        Ok(()) => page(
            StatusCode::OK,
            lang,
            tr(lang, "Adresse confirmée", "Address confirmed"),
            tr(
                lang,
                "<p>Tu pourras récupérer ton compte si tu oublies ton mot de passe.</p>",
                "<p>You will be able to recover your account if you forget your password.</p>",
            ),
        ),
        Err(e) => {
            let (status, message) = explain(lang, &e);
            let title = tr(lang, "Adresse non confirmée", "Address not confirmed");
            page(status, lang, title, &error_box(Some(message)))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// API de l'application
// ---------------------------------------------------------------------------------------------

/// Ce que ce serveur propose : l'app masque ce qui n'est pas configuré.
async fn features(State(state): State<AppState>) -> Json<serde_json::Value> {
    Json(serde_json::json!({
        "accounts": state.accounts_enabled,
        "password_reset": state.accounts_enabled && state.mailer.is_enabled(),
        "google": state.accounts_enabled && !state.google_client_ids.is_empty(),
    }))
}

fn require_mailer(state: &AppState) -> Result<(), ApiError> {
    require_accounts(state)?;
    if state.mailer.is_enabled() {
        Ok(())
    } else {
        Err((StatusCode::SERVICE_UNAVAILABLE, "email not configured on this server".into()))
    }
}

/// Mot de passe oublié. La réponse est la même que le compte existe ou non.
async fn forgot_password(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<EmailRequest>,
) -> Result<StatusCode, ApiError> {
    require_mailer(&state)?;
    check_ip_limit(&state, &headers)?;
    send_in_background(&state, &req.email, MailPurpose::ResetPassword, &req.lang);
    Ok(StatusCode::ACCEPTED)
}

/// Renvoie l'e-mail de confirmation au compte connecté.
async fn resend_verification(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PageQuery>,
) -> Result<StatusCode, ApiError> {
    require_mailer(&state)?;
    check_ip_limit(&state, &headers)?;
    let token = bearer_token(&headers)
        .ok_or_else(|| (StatusCode::UNAUTHORIZED, "missing Bearer token".into()))?;
    let account = state
        .sync_store
        .export_account(token)
        .await
        .map_err(|e| (StatusCode::UNAUTHORIZED, e))?;
    if account.email_verified {
        return Ok(StatusCode::NO_CONTENT);
    }
    if !state.auth_limits.mails_per_account.allows(&account.email) {
        return Err(too_many_attempts());
    }
    send_in_background(&state, &account.email, MailPurpose::VerifyEmail, &q.lang);
    Ok(StatusCode::ACCEPTED)
}

fn compose(purpose: MailPurpose, to: String, link: &str, lang: &str) -> Mail {
    let (subject, text) = match purpose {
        MailPurpose::ResetPassword => (
            tr(lang, "Choisis un nouveau mot de passe", "Choose a new password"),
            tr(
                lang,
                "Bonjour,\n\nPour choisir un nouveau mot de passe Pépite, ouvre ce lien (valable une heure) :\n\n{link}\n\nSi tu n'as rien demandé, ignore ce message : ton mot de passe ne change pas.\n",
                "Hello,\n\nTo choose a new Pépite password, open this link (valid for one hour):\n\n{link}\n\nIf you did not ask for this, ignore this message: your password stays the same.\n",
            ),
        ),
        MailPurpose::VerifyEmail => (
            tr(lang, "Confirme ton adresse e-mail", "Confirm your email address"),
            tr(
                lang,
                "Bonjour,\n\nPour confirmer l'adresse de ton compte Pépite, ouvre ce lien (valable 7 jours) :\n\n{link}\n\nSi tu n'as pas créé de compte, ignore ce message.\n",
                "Hello,\n\nTo confirm the address of your Pépite account, open this link (valid for 7 days):\n\n{link}\n\nIf you did not create an account, ignore this message.\n",
            ),
        ),
        MailPurpose::DeleteAccount => (
            tr(lang, "Supprimer ton compte Pépite", "Delete your Pépite account"),
            tr(
                lang,
                "Bonjour,\n\nPour supprimer ton compte Pépite et la copie en ligne de ta collection, ouvre ce lien (valable une heure) :\n\n{link}\n\nSi tu n'as rien demandé, ignore ce message : ton compte est conservé.\n",
                "Hello,\n\nTo delete your Pépite account and the online copy of your collection, open this link (valid for one hour):\n\n{link}\n\nIf you did not ask for this, ignore this message: your account is kept.\n",
            ),
        ),
    };
    Mail {
        to,
        subject: subject.to_string(),
        text: text.replace("{link}", link),
    }
}

/// Envoie un lien au compte de cette adresse, s'il existe. En tâche de fond : le temps de réponse
/// ne révèle pas si l'adresse a un compte. Au plus 3 e-mails par heure et par adresse.
pub fn send_in_background(state: &AppState, email: &str, purpose: MailPurpose, lang: &str) {
    let email = email.trim().to_ascii_lowercase();
    let limiter = &state.auth_limits.mails_per_account;
    if !state.mailer.is_enabled() || !limiter.allows(&email) {
        return;
    }
    limiter.record(&email);
    let (state, lang) = (state.clone(), tr(lang, "fr", "en").to_string());
    tokio::spawn(async move {
        let token = match state.sync_store.issue_mail_token(&email, purpose).await {
            Ok(Some(token)) => token,
            Ok(None) => return,
            Err(e) => return tracing::error!("jeton d'e-mail : {e}"),
        };
        let path = match purpose {
            MailPurpose::ResetPassword => "/account/password",
            MailPurpose::VerifyEmail => "/account/verify",
            MailPurpose::DeleteAccount => "/account/delete/confirm",
        };
        let link = state.mailer.link(path, &token, &lang);
        if let Err(e) = state.mailer.send(compose(purpose, email, &link, &lang)).await {
            // Ni l'adresse ni le lien dans les journaux.
            tracing::error!("e-mail non envoyé : {e}");
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::mailer::Mailer;
    use crate::sync::SyncStore;
    use std::sync::{Arc, Mutex};
    use std::time::Duration;

    async fn text(resp: Response) -> (StatusCode, String) {
        let status = resp.status();
        let bytes = axum::body::to_bytes(resp.into_body(), 100_000).await.unwrap();
        (status, String::from_utf8(bytes.to_vec()).unwrap())
    }

    async fn next_token(sent: &Arc<Mutex<Vec<Mail>>>, expected: usize) -> String {
        for _ in 0..200 {
            if sent.lock().unwrap().len() >= expected {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        let mails = sent.lock().unwrap();
        assert_eq!(mails.len(), expected);
        let body = &mails[expected - 1].text;
        body.split("token=").nth(1).unwrap().split('&').next().unwrap().to_string()
    }

    fn credentials(email: &str, password: &str) -> Form<CredentialsForm> {
        Form(CredentialsForm {
            email: email.into(),
            password: password.into(),
            lang: String::new(),
        })
    }

    fn token_form_of(token: &str, password: &str) -> Form<TokenForm> {
        Form(TokenForm {
            token: token.into(),
            password: password.into(),
            lang: String::new(),
        })
    }

    /// Le parcours complet, sur le stockage en mémoire et, si `TEST_DATABASE_URL` est défini, sur
    /// un vrai Postgres.
    async fn full_story(store: SyncStore) {
        let (mailer, sent) = Mailer::outbox();
        let mut state = crate::tests::test_state(None);
        state.sync_store = store;
        state.mailer = mailer;
        let who = format!("sacha-{}@example.org", uuid::Uuid::new_v4().simple());
        let session = state.sync_store.register(&who, "ancien-mot-2026").await.unwrap();
        let export = state.sync_store.export_account(&session.bearer_token).await.unwrap();
        assert!(!export.email_verified);

        // Adresse inconnue : même réponse, aucun e-mail.
        let ask = |email: &str| {
            let req = EmailRequest { email: email.into(), lang: "fr".into() };
            forgot_password(State(state.clone()), HeaderMap::new(), Json(req))
        };
        assert_eq!(ask("inconnu@example.org").await.unwrap(), StatusCode::ACCEPTED);
        assert_eq!(ask(&who).await.unwrap(), StatusCode::ACCEPTED);
        let token = next_token(&sent, 1).await;

        // Trop court : refusé sans consommer le lien.
        let short = password_submit(State(state.clone()), token_form_of(&token, "court")).await;
        assert_eq!(text(short).await.0, StatusCode::BAD_REQUEST);
        // Un lien ne sert qu'à ce pour quoi il a été envoyé, et une seule fois.
        assert!(state.sync_store.verify_email(&token).await.is_err());
        let ok = password_submit(State(state.clone()), token_form_of(&token, "nouveau-mot-2026"));
        assert_eq!(text(ok.await).await.0, StatusCode::OK);
        assert!(state.sync_store.reset_password(&token, "encore-un-autre").await.is_err());
        // L'ancien mot de passe et les sessions ouvertes ne valent plus rien.
        assert!(state.sync_store.login(&who, "ancien-mot-2026").await.is_err());
        assert!(state.sync_store.export_account(&session.bearer_token).await.is_err());
        let again = state.sync_store.login(&who, "nouveau-mot-2026").await.unwrap();
        let export = state.sync_store.export_account(&again.bearer_token).await.unwrap();
        assert!(export.email_verified);

        // Suppression depuis le web : mauvais mot de passe, puis lien reçu par e-mail.
        let wrong = delete_submit(
            State(state.clone()),
            HeaderMap::new(),
            credentials(&who, "pas-le-bon-mot"),
        );
        let (status, html) = text(wrong.await).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert!(html.contains("incorrect"));
        delete_send_link(State(state.clone()), HeaderMap::new(), credentials(&who, "")).await;
        let token = next_token(&sent, 2).await;
        assert!(state.sync_store.login(&who, "nouveau-mot-2026").await.is_ok(), "rien avant le clic");
        let done = delete_confirm(State(state.clone()), token_form_of(&token, "")).await;
        assert_eq!(text(done).await.0, StatusCode::OK);
        assert!(state.sync_store.login(&who, "nouveau-mot-2026").await.is_err());

        // Suppression avec le mot de passe.
        state.sync_store.register(&who, "troisieme-mot").await.unwrap();
        let done = delete_submit(
            State(state.clone()),
            HeaderMap::new(),
            credentials(&who, "troisieme-mot"),
        );
        assert_eq!(text(done.await).await.0, StatusCode::OK);
        assert!(state.sync_store.login(&who, "troisieme-mot").await.is_err());

        // Compte créé avec l'adresse d'un autre : la connexion Google en reprend possession.
        let squatter = state.sync_store.register(&who, "mot-du-squatteur").await.unwrap();
        state.sync_store.login_with_google_email(&who).await.unwrap();
        assert!(state.sync_store.login(&who, "mot-du-squatteur").await.is_err());
        assert!(state.sync_store.export_account(&squatter.bearer_token).await.is_err());
        let mine = state.sync_store.login_with_google_email(&who).await.unwrap();
        state.sync_store.delete_account(&mine.bearer_token).await.unwrap();
    }

    #[tokio::test]
    async fn accounts_can_be_recovered_and_deleted_from_the_web() {
        full_story(SyncStore::default()).await;
    }

    #[tokio::test]
    async fn accounts_can_be_recovered_and_deleted_on_postgres() {
        let Ok(url) = std::env::var("TEST_DATABASE_URL") else { return };
        full_story(SyncStore::connect_postgres(&url).await.unwrap()).await;
        // Le schéma se relance sans erreur sur une base existante.
        SyncStore::connect_postgres(&url).await.unwrap();
    }

    #[tokio::test]
    async fn mails_are_limited_and_pages_escape_their_input() {
        let (mailer, sent) = Mailer::outbox();
        let mut state = crate::tests::test_state(None);
        state.mailer = mailer;
        state.sync_store.register("a@example.org", "mot-de-passe").await.unwrap();
        for _ in 0..6 {
            send_in_background(&state, "A@example.org ", MailPurpose::ResetPassword, "en");
        }
        next_token(&sent, 3).await;
        assert!(sent.lock().unwrap()[0].subject.contains("new password"));

        let q = PageQuery { token: "\"><script>alert(1)</script>".into(), lang: "en".into() };
        let (_, html) = text(password_page(Query(q)).await).await;
        assert!(!html.contains("<script>"));
        assert!(html.contains("lang=\"en\""));
    }

    #[tokio::test]
    async fn without_a_mailer_the_server_says_so() {
        let state = crate::tests::test_state(None);
        let Json(f) = features(State(state.clone())).await;
        assert_eq!(f["password_reset"], false);
        let req = EmailRequest { email: "a@example.org".into(), lang: String::new() };
        let err = forgot_password(State(state.clone()), HeaderMap::new(), Json(req)).await;
        assert_eq!(err.unwrap_err().0, StatusCode::SERVICE_UNAVAILABLE);
        // La page de suppression marche quand même, avec le mot de passe.
        let q = PageQuery { token: String::new(), lang: String::new() };
        let (status, html) = text(delete_page(State(state), Query(q)).await).await;
        assert_eq!(status, StatusCode::OK);
        assert!(html.contains("Supprimer mon compte") && !html.contains("/account/delete/link"));
    }
}
