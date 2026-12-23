//! Logo de chaque extension, d'après la table générée par `tools/set_logos.py`.
//!
//! La table ne contient que des adresses : les images restent chez leurs hébergeurs (TCGdex,
//! Scrydex, Limitless). Une extension sans logo à elle reçoit celui de son
//! extension mère, le logo « PROMO » ou celui de son époque (voir le script).

use std::collections::HashMap;
use std::sync::OnceLock;

use pricedex_domain::{single_language, CardLanguage};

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

/// Logo d'une extension coréenne ou chinoise : celui de l'extension japonaise qu'elle reprend (`twin`), sinon
/// celui de son époque, lue dans la série (« Corée · Épée & Bouclier (S) »).
pub(crate) fn asian_logo(set_id: &str, twin: Option<&String>, series: &str) -> Option<&'static str> {
    /// La dernière époque sert aussi aux séries à venir et aux anniversaires.
    const ERAS: [(&str, &str); 6] = [
        ("Écarlate & Violet", "pkmn-sv01"),
        ("Épée & Bouclier", "pkmn-swsh1"),
        ("Soleil & Lune", "pkmn-sm1"),
        ("XY", "pkmn-xy1"),
        ("Noir & Blanc", "pkmn-bw1"),
        ("Diamant & Perle", "pkmn-dp1"),
    ];
    if !matches!(single_language(set_id), Some(CardLanguage::Kr | CardLanguage::Tw | CardLanguage::Zh)) {
        return None;
    }
    let era = || ERAS.iter().find(|(name, _)| series.contains(name)).map_or("pkmn-me01", |(_, id)| id);
    twin.and_then(|id| logo_for(id)).or_else(|| logo_for(era()))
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

    #[test]
    fn korean_and_chinese_sets_borrow_a_logo() {
        let twin = "pkmn-jp-SV2a".to_string();
        assert_eq!(asian_logo("pkmn-kr-SV2a", Some(&twin), "Corée · Écarlate & Violet (SV)"), logo_for("pkmn-jp-SV2a"));
        assert_eq!(asian_logo("pkmn-tw-SC1a", None, "Taïwan · Épée & Bouclier (S)"), logo_for("pkmn-swsh1"));
        assert_eq!(asian_logo("pkmn-kr-xy1", None, "Corée · XY"), logo_for("pkmn-xy1"));
        for series in ["Diamant & Perle (DP)", "Noir & Blanc (BW)", "Soleil & Lune (CSM)", "Écarlate & Violet (CSV)", "Anniversaires & Promos"] {
            assert!(asian_logo("pkmn-cn-1", None, series).is_some(), "{series}");
        }
        assert_eq!(asian_logo("pkmn-inconnu", None, "Épée & Bouclier"), None);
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
