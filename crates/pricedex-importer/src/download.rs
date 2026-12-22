//! Téléchargements partagés par le flux de prix et la mise à jour du catalogue.

use std::path::Path;
use std::time::Duration;

use serde::de::DeserializeOwned;

const PAUSE: Duration = Duration::from_millis(100);

pub async fn get_json<T: DeserializeOwned>(client: &reqwest::Client, url: &str) -> Result<T, String> {
    let mut last = String::new();
    // pokemontcg.io répond souvent 500 ou 502 au hasard puis 200 à la requête suivante :
    // cinq essais espacés valent mieux qu'une extension perdue jusqu'au lendemain.
    for attempt in 0..5u64 {
        match client.get(url).send().await {
            Ok(resp) if resp.status().is_success() => {
                return resp.json::<T>().await.map_err(|e| format!("{url} : {e}"));
            }
            Ok(resp) if resp.status().as_u16() == 429 => {
                last = format!("{url} : trop de requêtes");
                tokio::time::sleep(Duration::from_secs(30 * (attempt + 1))).await;
            }
            Ok(resp) => {
                last = format!("{url} : HTTP {}", resp.status());
                if resp.status().is_client_error() {
                    break;
                }
                tokio::time::sleep(Duration::from_secs(3 * (attempt + 1))).await;
            }
            Err(e) => {
                last = format!("{url} : {e}");
                tokio::time::sleep(Duration::from_secs(2 * (attempt + 1))).await;
            }
        }
    }
    Err(last)
}

/// Lit `file` dans le dossier de cache s'il y est, sinon le télécharge et l'y garde. Une courte pause
/// suit chaque téléchargement : ces sites sont gratuits, on ne les bouscule pas.
pub async fn load_or_fetch<T: DeserializeOwned>(
    client: &reqwest::Client,
    dir: Option<&Path>,
    file: &str,
    url: &str,
) -> Result<T, String> {
    let Some(dir) = dir else {
        let value = get_json(client, url).await;
        tokio::time::sleep(PAUSE).await;
        return value;
    };
    let path = dir.join(file);
    if let Ok(bytes) = std::fs::read(&path) {
        return serde_json::from_slice(&bytes).map_err(|e| format!("{file} : {e}"));
    }
    let value: serde_json::Value = get_json(client, url).await?;
    tokio::time::sleep(PAUSE).await;
    std::fs::create_dir_all(dir).map_err(|e| format!("{} : {e}", dir.display()))?;
    std::fs::write(&path, value.to_string()).map_err(|e| format!("{file} : {e}"))?;
    serde_json::from_value(value).map_err(|e| format!("{url} : {e}"))
}
