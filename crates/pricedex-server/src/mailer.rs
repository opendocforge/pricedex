//! Envoi des e-mails de compte (mot de passe oublié, vérification d'adresse, suppression).
//!
//! Les hébergeurs gratuits bloquent souvent SMTP : on passe par l'API HTTPS de Brevo. Sans
//! `BREVO_API_KEY`, `EMAIL_FROM` et adresse publique du serveur, l'envoi est désactivé et les
//! routes qui en dépendent le disent.

use std::sync::{Arc, Mutex};
use std::time::Duration;

const BREVO_URL: &str = "https://api.brevo.com/v3/smtp/email";

#[derive(Debug, Clone)]
pub struct Mail {
    pub to: String,
    pub subject: String,
    pub text: String,
}

#[derive(Clone)]
enum Transport {
    Disabled,
    Brevo { api_key: Arc<str>, from: Arc<str> },
    /// Boîte d'envoi en mémoire, pour les tests.
    #[allow(dead_code)]
    Outbox(Arc<Mutex<Vec<Mail>>>),
}

#[derive(Clone)]
pub struct Mailer {
    transport: Transport,
    /// Adresse publique du serveur, sans `/` final : base des liens envoyés. Jamais déduite de
    /// l'en-tête `Host`, que l'appelant choisit.
    base_url: Arc<str>,
}

fn env(name: &str) -> Option<String> {
    std::env::var(name).ok().map(|v| v.trim().to_string()).filter(|v| !v.is_empty())
}

impl Mailer {
    pub fn from_env() -> Self {
        // Render fournit RENDER_EXTERNAL_URL à chaque service web.
        let base = env("PUBLIC_BASE_URL").or_else(|| env("RENDER_EXTERNAL_URL"));
        match (env("BREVO_API_KEY"), env("EMAIL_FROM"), base) {
            (Some(key), Some(from), Some(base)) => Self {
                transport: Transport::Brevo {
                    api_key: key.into(),
                    from: from.into(),
                },
                base_url: base.trim_end_matches('/').into(),
            },
            _ => Self::disabled(),
        }
    }

    pub fn disabled() -> Self {
        Self {
            transport: Transport::Disabled,
            base_url: "".into(),
        }
    }

    #[cfg(test)]
    pub fn outbox() -> (Self, Arc<Mutex<Vec<Mail>>>) {
        let sent = Arc::new(Mutex::new(Vec::new()));
        let mailer = Self {
            transport: Transport::Outbox(sent.clone()),
            base_url: "https://pepite.test".into(),
        };
        (mailer, sent)
    }

    pub fn is_enabled(&self) -> bool {
        !matches!(self.transport, Transport::Disabled)
    }

    /// Lien vers une page du serveur, avec un jeton à usage unique.
    pub fn link(&self, path: &str, token: &str, lang: &str) -> String {
        format!("{}{path}?token={token}&lang={lang}", self.base_url)
    }

    pub async fn send(&self, mail: Mail) -> Result<(), String> {
        match &self.transport {
            Transport::Disabled => Err("email not configured".into()),
            Transport::Outbox(sent) => {
                sent.lock().map_err(|_| "lock poisoned")?.push(mail);
                Ok(())
            }
            Transport::Brevo { api_key, from } => {
                let client = reqwest::Client::builder()
                    .timeout(Duration::from_secs(15))
                    .build()
                    .map_err(|e| e.to_string())?;
                let resp = client
                    .post(BREVO_URL)
                    .header("api-key", api_key.as_ref())
                    .json(&serde_json::json!({
                        "sender": { "name": "Pépite", "email": from.as_ref() },
                        "to": [{ "email": mail.to }],
                        "subject": mail.subject,
                        "textContent": mail.text,
                    }))
                    .send()
                    .await
                    .map_err(|e| e.without_url().to_string())?;
                if resp.status().is_success() {
                    Ok(())
                } else {
                    Err(format!("email service answered {}", resp.status()))
                }
            }
        }
    }
}
