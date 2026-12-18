//! Logo de chaque extension, d'après la table générée par `tools/set_logos.py`.
//!
//! La table ne contient que des adresses : les images restent chez leurs hébergeurs (TCGdex,
//! Scrydex, pokemontcg.io, Limitless). Une extension sans logo à elle reçoit celui de son
//! extension mère, le logo « PROMO » ou celui de son époque (voir le script).

use std::collections::HashMap;
use std::sync::OnceLock;

const TABLE: &str = include_str!("../data/set_logos.tsv");

fn table() -> &'static HashMap<&'static str, &'static str> {
    static MAP: OnceLock<HashMap<&'static str, &'static str>> = OnceLock::new();
    MAP.get_or_init(|| {
        TABLE
            .lines()
            .filter(|line| !line.is_empty() && !line.starts_with('#'))
            .filter_map(|line| line.split_once('\t'))
            .collect()
    })
}

/// Adresse du logo de l'extension, si la table la connaît.
pub(crate) fn logo_for(set_id: &str) -> Option<&'static str> {
    table().get(set_id).copied()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    #[test]
    fn every_line_is_a_set_id_and_an_https_address() {
        let mut ids = HashSet::new();
        for line in TABLE.lines().filter(|l| !l.is_empty() && !l.starts_with('#')) {
            let (id, url) = line.split_once('\t').expect("identifiant<TAB>adresse");
            assert!(url.starts_with("https://") && !url.contains(char::is_whitespace), "{line}");
            assert!(ids.insert(id), "{id} en double");
        }
        assert_eq!(ids.len(), table().len());
    }

    #[test]
    fn known_sets_get_their_own_logo() {
        assert_eq!(logo_for("pkmn-sv03.5"), Some("https://assets.tcgdex.net/fr/sv/sv03.5/logo.webp"));
        assert_eq!(logo_for("pkmn-jp-SV2a"), Some("https://images.scrydex.com/pokemon/sv2a_ja-logo/logo"));
        assert_eq!(logo_for("pkmn-2019sm-fr"), Some("https://images.scrydex.com/pokemon/mcd19-logo/logo"));
        assert_eq!(logo_for("op-op01"), Some("https://images.scrydex.com/onepiece/OP01-logo/logo"));
        assert_eq!(logo_for("pkmn-inconnu"), None);
    }

    /// Le catalogue livré dans l'application : chaque extension doit avoir son logo. Si ce test
    /// échoue après une mise à jour du catalogue, relancer `tools/set_logos.py`.
    #[test]
    fn every_set_of_the_shipped_catalog_has_a_logo() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../android/app/src/main/assets/pricedex-catalog.db");
        let db = rusqlite::Connection::open_with_flags(path, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY).unwrap();
        let mut stmt = db.prepare("SELECT id FROM card_sets").unwrap();
        let ids: Vec<String> = stmt.query_map([], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        assert!(ids.len() > 600);
        let missing: Vec<&String> = ids.iter().filter(|id| logo_for(id).is_none()).collect();
        assert!(missing.is_empty(), "extensions sans logo : {missing:?}");
    }
}
