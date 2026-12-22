//! Jetons envoyés par e-mail (à usage unique) et opérations de compte qu'ils autorisent :
//! nouveau mot de passe, vérification de l'adresse, suppression.

use chrono::{DateTime, Duration, Utc};
use sqlx::{PgPool, Row};

use crate::auth::{new_token, token_digest};
use crate::sync::{hash_password, valid_password, verify_password, SyncStore};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MailPurpose {
    ResetPassword,
    VerifyEmail,
    DeleteAccount,
}

impl MailPurpose {
    fn as_str(self) -> &'static str {
        match self {
            Self::ResetPassword => "reset",
            Self::VerifyEmail => "verify",
            Self::DeleteAccount => "delete",
        }
    }

    /// Durée de validité du lien envoyé.
    fn ttl(self) -> Duration {
        match self {
            Self::VerifyEmail => Duration::days(7),
            Self::ResetPassword | Self::DeleteAccount => Duration::hours(1),
        }
    }
}

/// Jeton envoyé par e-mail, gardé en mémoire : (usage, e-mail du compte, date d'émission).
pub type MailToken = (MailPurpose, String, DateTime<Utc>);

fn db_err(e: sqlx::Error) -> String {
    format!("database error: {e}")
}

const EXPIRED: &str = "invalid or expired link";

pub async fn init_schema(pool: &PgPool) -> Result<(), sqlx::Error> {
    sqlx::query("ALTER TABLE users ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT FALSE")
        .execute(pool)
        .await?;
    sqlx::query(
        r#"
        CREATE TABLE IF NOT EXISTS mail_tokens (
            token TEXT PRIMARY KEY,
            user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            purpose TEXT NOT NULL,
            expires_at TIMESTAMPTZ NOT NULL
        )
        "#,
    )
    .execute(pool)
    .await?;
    Ok(())
}

impl SyncStore {
    /// Crée un jeton à envoyer par e-mail ; `None` si aucun compte n'a cette adresse.
    /// Le jeton précédent du même usage est remplacé. Seule l'empreinte est gardée.
    pub async fn issue_mail_token(
        &self,
        email: &str,
        purpose: MailPurpose,
    ) -> Result<Option<String>, String> {
        let email = email.trim().to_ascii_lowercase();
        let token = new_token();
        let digest = token_digest(&token);
        match self {
            Self::Postgres(pool) => {
                let Some(row) = sqlx::query("SELECT id FROM users WHERE email = $1")
                    .bind(&email)
                    .fetch_optional(pool)
                    .await
                    .map_err(db_err)?
                else {
                    return Ok(None);
                };
                let user_id: String = row.get("id");
                sqlx::query(
                    "DELETE FROM mail_tokens \
                     WHERE (user_id = $1 AND purpose = $2) OR expires_at < NOW()",
                )
                .bind(&user_id)
                .bind(purpose.as_str())
                .execute(pool)
                .await
                .map_err(db_err)?;
                sqlx::query(
                    "INSERT INTO mail_tokens (token, user_id, purpose, expires_at) \
                     VALUES ($1, $2, $3, $4)",
                )
                .bind(&digest)
                .bind(&user_id)
                .bind(purpose.as_str())
                .bind(Utc::now() + purpose.ttl())
                .execute(pool)
                .await
                .map_err(db_err)?;
            }
            Self::Memory(mem) => {
                if !mem.users_by_email.lock().map_err(|_| "lock poisoned")?.contains_key(&email) {
                    return Ok(None);
                }
                let mut tokens = mem.mail_tokens.lock().map_err(|_| "lock poisoned")?;
                tokens.retain(|_, (p, owner, _)| !(*p == purpose && *owner == email));
                tokens.insert(digest, (purpose, email, Utc::now()));
            }
        }
        Ok(Some(token))
    }

    /// Consomme un jeton reçu par e-mail et rend l'identifiant du compte (l'e-mail en mémoire).
    /// Un jeton ne sert qu'une fois.
    async fn take_mail_token(&self, token: &str, purpose: MailPurpose) -> Result<String, String> {
        let digest = token_digest(token.trim());
        match self {
            Self::Postgres(pool) => sqlx::query(
                "DELETE FROM mail_tokens \
                 WHERE token = $1 AND purpose = $2 AND expires_at > NOW() RETURNING user_id",
            )
            .bind(digest)
            .bind(purpose.as_str())
            .fetch_optional(pool)
            .await
            .map_err(db_err)?
            .map(|row| row.get("user_id"))
            .ok_or_else(|| EXPIRED.to_string()),
            Self::Memory(mem) => {
                let mut tokens = mem.mail_tokens.lock().map_err(|_| "lock poisoned")?;
                match tokens.get(&digest) {
                    Some((p, _, at)) if *p == purpose && Utc::now() - *at < purpose.ttl() => {
                        Ok(tokens.remove(&digest).map(|(_, email, _)| email).unwrap_or_default())
                    }
                    _ => Err(EXPIRED.into()),
                }
            }
        }
    }

    /// Change le mot de passe depuis le lien reçu. Ferme toutes les sessions, et confirme
    /// l'adresse au passage : seul son propriétaire a pu ouvrir le lien.
    pub async fn reset_password(&self, token: &str, password: &str) -> Result<(), String> {
        valid_password(password)?;
        let owner = self.take_mail_token(token, MailPurpose::ResetPassword).await?;
        let hash = hash_password(password)?;
        self.replace_password(&owner, hash).await
    }

    /// Nouveau mot de passe, adresse confirmée, sessions fermées et liens en attente annulés.
    pub(crate) async fn replace_password(&self, owner: &str, hash: String) -> Result<(), String> {
        match self {
            Self::Postgres(pool) => {
                let mut tx = pool.begin().await.map_err(db_err)?;
                sqlx::query("UPDATE users SET password_hash = $2, email_verified = TRUE WHERE id = $1")
                    .bind(owner)
                    .bind(hash)
                    .execute(&mut *tx)
                    .await
                    .map_err(db_err)?;
                sqlx::query("DELETE FROM auth_tokens WHERE user_id = $1")
                    .bind(owner)
                    .execute(&mut *tx)
                    .await
                    .map_err(db_err)?;
                sqlx::query("DELETE FROM mail_tokens WHERE user_id = $1")
                    .bind(owner)
                    .execute(&mut *tx)
                    .await
                    .map_err(db_err)?;
                tx.commit().await.map_err(db_err)
            }
            Self::Memory(mem) => {
                if let Some(user) =
                    mem.users_by_email.lock().map_err(|_| "lock poisoned")?.get_mut(owner)
                {
                    user.password_hash = hash;
                    user.email_verified = true;
                }
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .retain(|_, (email, _)| email != owner);
                mem.mail_tokens
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .retain(|_, (_, email, _)| email != owner);
                Ok(())
            }
        }
    }

    pub async fn verify_email(&self, token: &str) -> Result<(), String> {
        let owner = self.take_mail_token(token, MailPurpose::VerifyEmail).await?;
        match self {
            Self::Postgres(pool) => {
                sqlx::query("UPDATE users SET email_verified = TRUE WHERE id = $1")
                    .bind(owner)
                    .execute(pool)
                    .await
                    .map_err(db_err)?;
            }
            Self::Memory(mem) => {
                if let Some(user) =
                    mem.users_by_email.lock().map_err(|_| "lock poisoned")?.get_mut(&owner)
                {
                    user.email_verified = true;
                }
            }
        }
        Ok(())
    }

    /// Supprime le compte depuis la page web, avec e-mail et mot de passe.
    pub async fn delete_account_with_password(
        &self,
        email: &str,
        password: &str,
    ) -> Result<(), String> {
        let email = email.trim().to_ascii_lowercase();
        let owner = match self {
            Self::Postgres(pool) => {
                let row = sqlx::query("SELECT id, password_hash FROM users WHERE email = $1")
                    .bind(&email)
                    .fetch_optional(pool)
                    .await
                    .map_err(db_err)?
                    .ok_or("invalid credentials")?;
                let hash: String = row.get("password_hash");
                verify_password(password, &hash).then(|| row.get::<String, _>("id"))
            }
            Self::Memory(mem) => mem
                .users_by_email
                .lock()
                .map_err(|_| "lock poisoned")?
                .get(&email)
                .filter(|u| verify_password(password, &u.password_hash))
                .map(|u| u.email.clone()),
        };
        self.erase(&owner.ok_or("invalid credentials")?).await
    }

    /// Supprime le compte depuis le lien reçu par e-mail (comptes Google, mot de passe perdu).
    pub async fn delete_account_with_link(&self, token: &str) -> Result<(), String> {
        let owner = self.take_mail_token(token, MailPurpose::DeleteAccount).await?;
        self.erase(&owner).await
    }

    async fn erase(&self, owner: &str) -> Result<(), String> {
        match self {
            // Sessions, collection et jetons d'e-mail suivent par ON DELETE CASCADE.
            Self::Postgres(pool) => {
                sqlx::query("DELETE FROM users WHERE id = $1")
                    .bind(owner)
                    .execute(pool)
                    .await
                    .map_err(db_err)?;
            }
            Self::Memory(mem) => {
                mem.users_by_email.lock().map_err(|_| "lock poisoned")?.remove(owner);
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .retain(|_, (email, _)| email != owner);
                mem.mail_tokens
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .retain(|_, (_, email, _)| email != owner);
            }
        }
        Ok(())
    }
}
