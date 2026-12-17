//! « Même illustration, autre langue » : relie une carte française à sa version japonaise et
//! inversement, grâce au nom anglais et à l'empreinte visuelle (dHash 64 bits).

use pricedex_domain::Card;

/// Écart maximal (sur 64 bits) quand le nom anglais est identique.
const MAX_DIST_SAME_NAME: u32 = 14;
/// Écart maximal quand seul le numéro de Pokédex concorde (nom traduit autrement).
const MAX_DIST_SAME_DEX: u32 = 8;

/// Vrai pour une carte d'une extension japonaise.
pub fn is_japanese(card: &Card) -> bool {
    card.set_id.starts_with("pkmn-jp-")
}

fn normalized_name(name: &str) -> String {
    name.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

/// Parmi `candidates`, les cartes de l'autre famille de langue (japonaise si `reference` est
/// internationale, et inversement) qui portent la même illustration, de la plus proche à la moins proche.
pub fn other_language_versions(reference: &Card, candidates: Vec<Card>, limit: usize) -> Vec<(Card, u32)> {
    let Some(ref_hash) = reference.visual_hash else {
        return Vec::new();
    };
    let ref_name = normalized_name(&reference.name_en);
    let ref_jp = is_japanese(reference);
    let mut out: Vec<(Card, u32)> = candidates
        .into_iter()
        .filter(|c| c.id != reference.id && is_japanese(c) != ref_jp)
        .filter_map(|c| {
            let dist = (c.visual_hash? ^ ref_hash).count_ones();
            let same_name = !ref_name.is_empty() && normalized_name(&c.name_en) == ref_name;
            let same_dex = reference.pokedex_number.is_some() && c.pokedex_number == reference.pokedex_number;
            let max = if same_name {
                MAX_DIST_SAME_NAME
            } else if same_dex {
                MAX_DIST_SAME_DEX
            } else {
                return None;
            };
            (dist <= max).then_some((c, dist))
        })
        .collect();
    out.sort_by(|(a, da), (b, db)| da.cmp(db).then_with(|| a.id.cmp(&b.id)));
    out.truncate(limit);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use pricedex_domain::{CardFinish, TcgGame};

    fn card(id: &str, set_id: &str, name_en: &str, dex: Option<u32>, hash: u64) -> Card {
        Card {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: set_id.into(),
            number: "1".into(),
            name_fr: name_en.into(),
            name_en: name_en.into(),
            name_jp: None,
            rarity: String::new(),
            illustrator: None,
            pokedex_number: dex,
            default_finish: CardFinish::Normal,
            image_url: None,
            visual_hash: Some(hash),
        }
    }

    #[test]
    fn links_french_card_to_japanese_print_with_same_artwork() {
        // Empreintes réelles du catalogue : Dracaufeu-ex 151 #199 (FR) et SV2a #201 (JP).
        let fr = card("pkmn-sv03.5-199", "pkmn-sv03.5", "Charizard ex", Some(6), 0xc26e_66e1_b0b8_b0e2);
        let jp = card("pkmn-jp-SV2a-201", "pkmn-jp-SV2a", "Charizard ex", Some(6), 0xcb6e_27e1_b0b8_b062);
        let other_art = card("pkmn-jp-SV3-115", "pkmn-jp-SV3", "Charizard ex", Some(6), !0xc26e_66e1_b0b8_b0e2);
        let same_family = card("pkmn-sv03.5-6", "pkmn-sv03.5", "Charizard ex", Some(6), 0xc26e_66e1_b0b8_b0e2);
        let res = other_language_versions(&fr, vec![other_art, same_family, jp.clone()], 3);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].0.id, "pkmn-jp-SV2a-201");
        // Et dans l'autre sens.
        let back = other_language_versions(&jp, vec![fr], 3);
        assert_eq!(back[0].0.id, "pkmn-sv03.5-199");
    }

    #[test]
    fn pokedex_only_match_needs_a_closer_artwork() {
        let fr = card("pkmn-a-1", "pkmn-a", "Pikachu", Some(25), 0);
        let near = card("pkmn-jp-b-1", "pkmn-jp-b", "Pikachu V", Some(25), 0b1111_1111); // 8 bits
        let far = card("pkmn-jp-c-1", "pkmn-jp-c", "Pikachu VMAX", Some(25), 0b11_1111_1111); // 10 bits
        let res = other_language_versions(&fr, vec![near, far], 3);
        assert_eq!(res.iter().map(|(c, _)| c.id.as_str()).collect::<Vec<_>>(), vec!["pkmn-jp-b-1"]);
    }
}
