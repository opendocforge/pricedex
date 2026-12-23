//! Image d'une carte dans une autre langue que celle du catalogue.
//!
//! Le catalogue n'a qu'une fiche, donc qu'une image, pour toutes les langues d'une même impression. TCGdex
//! range les autres à la même adresse, au code de langue près. Le fichier dit lesquelles existent ; il est
//! refait par `scripts/card-languages.py`.

use std::collections::HashMap;
use std::sync::LazyLock;

use crate::CardLanguage;

/// Langues d'une même fiche, dans l'ordre où l'app les montre.
pub const PRINTED_LANGUAGES: [CardLanguage; 6] = [
    CardLanguage::Fr,
    CardLanguage::En,
    CardLanguage::De,
    CardLanguage::It,
    CardLanguage::Es,
    CardLanguage::Pt,
];

const TCGDEX: &str = "https://assets.tcgdex.net/";

struct Pictures {
    language: CardLanguage,
    series: &'static str,
    /// Cartes nommées par le fichier : les seules qui ont une image, ou les seules qui n'en ont pas.
    named: Vec<&'static str>,
    named_have_one: bool,
}

static PICTURES: LazyLock<HashMap<&'static str, Vec<Pictures>>> = LazyLock::new(|| {
    let mut sets: HashMap<&'static str, Vec<Pictures>> = HashMap::new();
    for line in include_str!("../data/card-images.tsv").lines() {
        let mut cells = line.split('\t');
        let (Some(set), Some(series), Some(language), Some(rule)) =
            (cells.next(), cells.next(), cells.next().and_then(CardLanguage::from_str_code), cells.next())
        else {
            continue;
        };
        let named = rule.trim_start_matches(['*', '-', '+']).split(',').filter(|n| !n.is_empty()).collect();
        sets.entry(set).or_default().push(Pictures { language, series, named, named_have_one: rule.starts_with('+') });
    }
    sets
});

/// Adresse de l'image d'une carte dans cette langue, si elle existe. `catalog_image` est celle du catalogue :
/// venue d'ailleurs que de TCGdex, elle montre que TCGdex n'a pas forcément la carte, et seules comptent alors
/// celles que le fichier nomme une à une.
pub fn card_image_in(card_id: &str, language: CardLanguage, catalog_image: Option<&str>) -> Option<String> {
    let (set, number) = card_id.strip_prefix("pkmn-")?.rsplit_once('-')?;
    let pictures = PICTURES.get(set)?.iter().find(|p| p.language == language)?;
    let sure = pictures.named_have_one || catalog_image.is_some_and(|url| url.starts_with(TCGDEX));
    (sure && pictures.named.contains(&number) == pictures.named_have_one).then(|| {
        let code = language.as_str().to_ascii_lowercase();
        format!("{TCGDEX}{code}/{}/{set}/{number}/high.webp", pictures.series)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_card_is_shown_in_the_languages_it_is_pictured_in() {
        let french = Some("https://assets.tcgdex.net/fr/sv/sv03.5/199/high.webp");
        assert_eq!(
            card_image_in("pkmn-sv03.5-199", CardLanguage::Pt, french).as_deref(),
            Some("https://assets.tcgdex.net/pt/sv/sv03.5/199/high.webp")
        );
        assert!(PRINTED_LANGUAGES.iter().all(|l| card_image_in("pkmn-sv03.5-199", *l, french).is_some()));
        // Pas d'image portugaise pour cette extension, ni pour les cartes d'une seule langue.
        assert_eq!(card_image_in("pkmn-smp-SM01", CardLanguage::Pt, french), None);
        assert_eq!(card_image_in("pkmn-jp-SV2a-201", CardLanguage::Jp, french), None);
        assert_eq!(card_image_in("lorcana-sealed-1", CardLanguage::En, french), None);
    }

    #[test]
    fn a_card_unknown_to_tcgdex_keeps_the_picture_of_the_catalog() {
        let elsewhere = Some("https://tcgplayer-cdn.tcgplayer.com/product/717607_in_1000x1000.jpg");
        for language in PRINTED_LANGUAGES {
            // Mew R/128 : annoncée par TCGdex, qui n'en a pas l'image.
            assert_eq!(card_image_in("pkmn-30th-R", language, elsewhere), None);
            // Carte arrivée après coup, que le fichier ne connaît pas.
            assert_eq!(card_image_in("pkmn-sv03.5-999", language, elsewhere), None);
            assert_eq!(card_image_in("pkmn-sv03.5-999", language, None), None);
        }
        assert!(card_image_in("pkmn-30th-065", CardLanguage::Fr, Some("https://assets.tcgdex.net/fr/me/30th/065/high.webp")).is_some());
    }

    #[test]
    fn most_cards_exist_in_every_language() {
        for language in PRINTED_LANGUAGES {
            let sets = PICTURES.values().flatten().filter(|p| p.language == language).count();
            assert!(sets > 75, "{} : {sets} extensions", language.as_str());
        }
    }
}
