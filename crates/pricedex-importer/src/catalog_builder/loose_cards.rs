//! Cartes que les extensions numérotées laissent de côté : anciennes cartes japonaises sans numéro,
//! énergies de base et cartes géantes (« Jumbo »). Une partie figurait parmi les scellés : elles
//! rejoignent ici leur vraie place.

use std::collections::{BTreeSet, HashMap, HashSet};

use chrono::Datelike;
use pricedex_domain::{Card, CardFinish, CardSet, TcgGame};

use super::{clean_card_name, is_parallel, tcgplayer_image, Builder, Group, TCGPLAYER_JP};
use crate::card_match::comparable_name;
use crate::tcgplayer_cards::{catalog_product_id, group_for_set, short_number, TcgProduct};

const JUMBO: &str = "pkmn-jumbo";
/// Groupe TCGplayer « Jumbo Cards ».
const JUMBO_GROUP: u64 = 1528;
/// Énergies sans numéro des extensions numérotées : elles fausseraient leur total de cartes.
const ENERGIES: &str = "pkmn-nrg";
const ENERGIES_JP: &str = "pkmn-jp-nrg";
/// « Promos & Spéciales » et « Promos & Spéciaux ».
const SPECIAL_SERIES: &str = "Promos & Sp";
/// Au-delà, un groupe japonais est une extension et non un deck avec ses énergies.
const EXPANSION_SIZE: usize = 40;

/// Extensions qui reprennent l'illustration de cartes déjà au catalogue (géantes, énergies de base,
/// première impression japonaise sans symbole de rareté). Le scanner ne pourrait pas les
/// distinguer : elles n'ont pas d'empreinte et s'ajoutent par la recherche.
pub(super) fn copies_other_artwork(set_id: &str) -> bool {
    [JUMBO, ENERGIES, ENERGIES_JP, "pkmn-jp-tcg23740"].contains(&set_id)
}

fn is_energy(p: &TcgProduct) -> bool {
    let name = p.name.split(" (").next().unwrap_or(&p.name);
    name.ends_with(" Energy") && name.split(' ').count() <= 3
}

/// Nom d'une carte géante : « Charizard EX - XY17 (XY Black Star Promos) » → (« Charizard EX », « »),
/// « Entei - 5/12 (Box Topper) » → (« Entei », « (Box Topper) »).
fn jumbo_name(name: &str) -> (String, &str) {
    let (head, note) = name.find(" (").map_or((name, ""), |at| name.split_at(at));
    let numbered = |tail: &str| tail.chars().any(|c| c.is_ascii_digit());
    let head = match head.split_once(" -") {
        Some((before, tail)) if numbered(tail) => before,
        _ => head,
    };
    let head = clean_card_name(head).trim_end_matches(" Oversized").to_string();
    // La série promo se lit déjà dans le numéro.
    let note = note.split(" - ").next().unwrap_or(note);
    let known = ["Black Star Promo", "Promo Cards", "Unnumbered", "Oversized", "(SWSH"];
    (head, if known.iter().any(|k| note.contains(k)) { "" } else { note })
}

impl Builder {
    /// Range chaque carte sans numéro ou géante que le catalogue n'a pas, puis retire des scellés
    /// celles qui s'y trouvaient. `products` : fiche TCGplayer déjà connue de certaines cartes.
    pub(super) fn add_loose_cards(&mut self, japan: &[Group], world: &[Group], products: &HashMap<String, i64>) {
        let known: HashSet<i64> = self.cards.values().filter_map(|c| product_of(c, products)).collect();
        self.add_jumbo_cards(world, &known);
        let mut grown = BTreeSet::from([JUMBO.to_string()]);
        let japanese_homes = self.sets_of_groups(japan);
        for group in japan {
            let home = japanese_homes.get(&group.info.group_id).cloned();
            let loose = self.loose_products(group, home.as_deref(), &known, products);
            if loose.is_empty() {
                continue;
            }
            let numbered = group.products.iter().filter(|p| p.number().is_some()).count();
            let home = home.unwrap_or_else(|| self.add_old_japanese_set(group));
            for p in loose {
                let set = if is_energy(p) && numbered >= EXPANSION_SIZE { ENERGIES_JP } else { &home };
                self.add_loose_card(p, set, format!("{TCGPLAYER_JP}-{}", p.product_id), &group.info.name);
                grown.insert(set.to_string());
            }
        }
        let homes = self.sets_of_world_groups(world, products);
        for group in world.iter().filter(|g| g.info.group_id != JUMBO_GROUP) {
            let Some(home) = homes.get(&group.info.group_id) else { continue };
            let special = self.sets.get(home).is_some_and(|s| s.series.starts_with(SPECIAL_SERIES));
            let numbered = group.products.iter().filter(|p| p.number().is_some()).count();
            for p in self.loose_products(group, Some(home), &known, products) {
                let set = if is_energy(p) && !special && numbered >= EXPANSION_SIZE { ENERGIES } else { home };
                self.add_loose_card(p, set, format!("{set}-{}", p.product_id), &group.info.name);
                grown.insert(set.to_string());
            }
        }
        self.recount(&grown);
        self.move_cards_out_of_sealed(japan, "pkmn-jp-sealed-", &japanese_homes, products);
        self.move_cards_out_of_sealed(world, "pkmn-sealed-", &homes, products);
    }

    /// Cartes sans numéro d'un groupe que le catalogue n'a pas. Une carte de même nom sans fiche
    /// connue est sans doute la même : on ne crée pas de double.
    fn loose_products<'a>(
        &self,
        group: &'a Group,
        home: Option<&str>,
        known: &HashSet<i64>,
        products: &HashMap<String, i64>,
    ) -> Vec<&'a TcgProduct> {
        let unlinked: HashSet<String> = self
            .cards
            .values()
            .filter(|c| Some(c.set_id.as_str()) == home)
            .filter(|c| product_of(c, products).is_none())
            .filter_map(|c| comparable_name(&c.name_en))
            .collect();
        let loose = || group.products.iter().filter(|p| p.number().is_none() && p.is_card());
        let plain: HashSet<Option<String>> =
            loose().filter(|p| !is_parallel(&p.name)).map(|p| comparable_name(&p.name)).collect();
        loose()
            .filter(|p| !known.contains(&p.product_id))
            .filter(|p| {
                let name = comparable_name(&p.name);
                !(is_parallel(&p.name) && plain.contains(&name)) && !name.is_some_and(|n| unlinked.contains(&n))
            })
            .collect()
    }

    fn add_loose_card(&mut self, p: &TcgProduct, set_id: &str, id: String, group: &str) {
        if !self.sets.contains_key(set_id) {
            let (name_fr, name_en, series) = match set_id {
                ENERGIES_JP => ("Énergies sans numéro (Japon)", "Unnumbered Energies (Japan)", "Japon · Classique & Promos"),
                _ => ("Énergies sans numéro", "Unnumbered Energies", "Promos & Spéciales"),
            };
            self.put_set(special_set(set_id, "NRG", name_fr, name_en, series));
        }
        let mut name_en = clean_card_name(&p.name);
        // Quinze « Fire Energy » réunies : leur extension d'origine les distingue.
        if [ENERGIES, ENERGIES_JP].contains(&set_id) && !name_en.contains('(') {
            name_en = format!("{name_en} ({})", group.split(':').next().unwrap_or(group).trim());
        }
        self.put_card(Card {
            id,
            game: TcgGame::Pokemon,
            set_id: set_id.to_string(),
            number: String::new(),
            name_fr: self.translator.french(&name_en),
            pokedex_number: self.translator.species(&name_en),
            name_en,
            name_jp: None,
            rarity: p.field("Rarity").unwrap_or_default().to_string(),
            illustrator: None,
            default_finish: CardFinish::Normal,
            image_url: Some(tcgplayer_image(p.product_id)),
            visual_hash: None,
        });
    }

    /// Extension japonaise dont aucune carte ne porte de numéro (avant 2008, promos anciennes).
    fn add_old_japanese_set(&mut self, group: &Group) -> String {
        let id = format!("{TCGPLAYER_JP}{}", group.info.group_id);
        let name = &group.info.name;
        let code = name
            .split_once(':')
            .map(|(head, _)| head.trim().to_uppercase())
            .unwrap_or_else(|| format!("JP{}", group.info.group_id));
        let set = CardSet {
            // TCGplayer date du jour les groupes dont il ignore la sortie.
            release_date: group
                .info
                .published_on
                .as_deref()
                .and_then(|d| d.get(..10)?.parse::<chrono::NaiveDate>().ok())
                .filter(|d| d.year() < 2016),
            ..special_set(&id, &code, name, name, "Japon · Classique & Promos")
        };
        self.put_set(set);
        id
    }

    /// Cartes géantes : le nom français, l'espèce et l'illustrateur viennent de la carte d'origine.
    fn add_jumbo_cards(&mut self, world: &[Group], known: &HashSet<i64>) {
        let Some(group) = world.iter().find(|g| g.info.group_id == JUMBO_GROUP) else { return };
        // Un tampon ou un deck de championnat n'est pas l'original ; une série promo (« xyp ») l'est
        // plus sûrement qu'une extension où le même Pokémon porte ce numéro.
        let promos = |c: &Card| c.set_id.ends_with('p');
        let special = |c: &Card| self.sets.get(&c.set_id).is_some_and(|s| s.series.starts_with(SPECIAL_SERIES));
        let mut originals: HashMap<(String, String), Vec<Card>> = HashMap::new();
        for c in self.cards.values().filter(|c| !c.set_id.starts_with("pkmn-jp-") && !special(c)) {
            if let Some(name) = comparable_name(&c.name_en) {
                originals.entry((short_number(&c.number), name)).or_default().push(c.clone());
            }
        }
        for p in group.products.iter().filter(|p| p.is_card() && !known.contains(&p.product_id)) {
            let (name, note) = jumbo_name(&p.name);
            let number = p.number().unwrap_or_default();
            let same = comparable_name(&name).and_then(|n| originals.get(&(short_number(number), n)));
            let original = same.into_iter().flatten().filter(|c| same_total(number, &c.number)).max_by_key(|c| promos(c));
            let french = original.map_or_else(|| self.translator.french(&name), |c| c.name_fr.clone());
            let card = Card {
                id: format!("{JUMBO}-{}", p.product_id),
                game: TcgGame::Pokemon,
                set_id: JUMBO.to_string(),
                number: number.to_string(),
                // Même nom et même numéro que l'originale : « (Jumbo) » les distingue partout.
                name_fr: format!("{} (Jumbo){note}", jumbo_name(&french).0),
                name_en: format!("{} (Jumbo){note}", original.map_or_else(|| name.clone(), |c| jumbo_name(&c.name_en).0)),
                name_jp: None,
                rarity: "Promo".to_string(),
                illustrator: original.and_then(|c| c.illustrator.clone()),
                pokedex_number: original.and_then(|c| c.pokedex_number).or_else(|| self.translator.species(&name)),
                default_finish: original.map_or(CardFinish::Normal, |c| c.default_finish),
                image_url: Some(tcgplayer_image(p.product_id)),
                visual_hash: None,
            };
            if !self.sets.contains_key(JUMBO) {
                self.put_set(special_set(JUMBO, "JUMBO", "Cartes Jumbo", "Jumbo Cards", "Promos & Spéciales"));
            }
            self.put_card(card);
        }
    }

    /// Extension internationale de chaque groupe : celle où sont ses cartes, sinon celle du même nom.
    fn sets_of_world_groups(&self, world: &[Group], products: &HashMap<String, i64>) -> HashMap<u64, String> {
        let group_of: HashMap<i64, u64> =
            world.iter().flat_map(|g| g.products.iter().map(|p| (p.product_id, g.info.group_id))).collect();
        let ours = |set: &str| !set.starts_with("pkmn-jp-") && set != JUMBO && set != ENERGIES;
        let mut votes: HashMap<u64, HashMap<&str, usize>> = HashMap::new();
        for c in self.cards.values().filter(|c| ours(&c.set_id)) {
            if let Some(group) = product_of(c, products).and_then(|p| group_of.get(&p)) {
                *votes.entry(*group).or_default().entry(c.set_id.as_str()).or_default() += 1;
            }
        }
        let mut out = HashMap::new();
        for set in self.sets.values().filter(|s| ours(&s.id)) {
            let names = world.iter().map(|g| (g.info.group_id, g.info.name.as_str()));
            if let Some(group) = group_for_set(&set.id, &set.name_en, names) {
                out.insert(group, set.id.clone());
            }
        }
        for (group, sets) in votes {
            if let Some((set, _)) = sets.into_iter().max_by_key(|(id, n)| (*n, std::cmp::Reverse(*id))) {
                out.insert(group, set.to_string());
            }
        }
        out
    }

    fn recount(&mut self, grown: &BTreeSet<String>) {
        for id in grown {
            let Some(mut set) = self.sets.get(id).cloned() else { continue };
            let count = self.cards.values().filter(|c| c.set_id == *id).count() as u32;
            set.total_cards = set.total_cards.max(count);
            self.put_set(set);
        }
    }

    /// Une carte vendue à l'unité n'est pas un scellé : la collection qui la contenait suit vers la
    /// carte, ou vers celle du même nom dans l'extension quand la version exacte n'y est pas. Sans
    /// carte au catalogue, elle reste où elle est : jamais perdue.
    fn move_cards_out_of_sealed(
        &mut self,
        groups: &[Group],
        prefix: &str,
        homes: &HashMap<u64, String>,
        products: &HashMap<String, i64>,
    ) {
        let japanese = prefix.starts_with("pkmn-jp-");
        let mut card_of: HashMap<i64, &str> = HashMap::new();
        let mut named: HashMap<(&str, String), &str> = HashMap::new();
        for c in self.cards.values().filter(|c| c.set_id.starts_with("pkmn-jp-") == japanese) {
            if let Some(p) = product_of(c, products) {
                card_of.entry(p).or_insert(&c.id);
            }
            if let Some(name) = comparable_name(&c.name_en) {
                named.entry((&c.set_id, name)).or_insert(&c.id);
            }
        }
        let mut moved: Vec<(String, String)> = Vec::new();
        for group in groups {
            let home = homes.get(&group.info.group_id).map(String::as_str);
            for p in group.products.iter().filter(|p| p.is_card()) {
                let sealed = format!("{prefix}{}", p.product_id);
                if !self.sealed.contains(&sealed) && !self.new_sealed.contains_key(&sealed) {
                    continue;
                }
                let card = card_of.get(&p.product_id).or_else(|| named.get(&(home?, comparable_name(&p.name)?)));
                if let Some(card) = card {
                    moved.push((sealed, card.to_string()));
                }
            }
        }
        for (sealed, card) in moved {
            self.sealed.remove(&sealed);
            self.new_sealed.remove(&sealed);
            self.moved_sealed.insert(sealed, card);
        }
    }
}

/// Fiche TCGplayer d'une carte : la sienne, sinon celle que le flux de prix lui connaît.
fn product_of(c: &Card, products: &HashMap<String, i64>) -> Option<i64> {
    catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref()).or_else(|| products.get(&c.id).copied())
}

/// Deux extensions ont un n° 66 : leur total les départage. Une promo n'en a pas toujours
/// (« XY102 » et « XY102/211 »).
fn same_total(a: &str, b: &str) -> bool {
    let total = |n: &str| Some(n.split_once('/')?.1.trim_start_matches('0').to_string());
    total(a).zip(total(b)).is_none_or(|(a, b)| a == b)
}

fn special_set(id: &str, code: &str, name_fr: &str, name_en: &str, series: &str) -> CardSet {
    CardSet {
        id: id.to_string(),
        game: TcgGame::Pokemon,
        code: code.to_string(),
        name_fr: name_fr.to_string(),
        name_en: name_en.to_string(),
        series: series.to_string(),
        total_cards: 0,
        release_date: None,
    }
}

#[cfg(test)]
mod tests {
    use super::super::tests::{card, french_cards, group, product, set};
    use super::*;
    use pricedex_db::catalog_update::CatalogUpdate;

    fn build(cards: Vec<Card>, sets: Vec<CardSet>, sealed: &[&str], japan: &[Group], world: &[Group]) -> CatalogUpdate {
        let sealed = sealed.iter().map(|s| s.to_string()).collect();
        let mut b = Builder::new(sets, cards, sealed, CatalogUpdate::default());
        b.read_tcgplayer(japan, world, &HashMap::new());
        b.finish()
    }

    #[test]
    fn an_old_japanese_set_without_numbers_becomes_a_set() {
        let old = Group {
            info: crate::market_sources::TcgcsvGroup {
                group_id: 23973,
                name: "DP1: Space-Time Creation".into(),
                published_on: Some("2006-11-30T00:00:00".into()),
            },
            products: vec![
                product(570001, "Koffing", None, "Common"),
                product(570002, "Koffing (Reverse Holofoil)", None, "Common"),
                product(570003, "Weezing", None, "Rare"),
                product(570004, "DP1 Booster Box", None, ""),
            ],
        };
        let update = build(french_cards(), Vec::new(), &["pkmn-jp-sealed-570003"], &[old], &[]);
        let made = &update.sets[0];
        assert_eq!((made.id.as_str(), made.code.as_str()), ("pkmn-jp-tcg23973", "DP1"));
        assert_eq!((made.release_date.as_deref(), made.total_cards), (Some("2006-11-30"), 2));
        let of = |id: &str| update.cards.iter().find(|c| c.id == id).expect(id);
        assert_eq!(of("pkmn-jp-tcg-570001").name_fr.as_deref(), Some("Smogo"));
        assert_eq!(of("pkmn-jp-tcg-570001").number.as_deref(), Some(""));
        // La carte rangée parmi les scellés rejoint son extension.
        assert_eq!(update.moved_sealed["pkmn-jp-sealed-570003"], "pkmn-jp-tcg-570003");
        assert!(update.cards.iter().all(|c| c.id != "pkmn-jp-tcg-570004"), "un display n'est pas une carte");
    }

    #[test]
    fn unnumbered_energies_do_not_inflate_a_numbered_set() {
        let mut products: Vec<TcgProduct> = (1..=45)
            .map(|n| product(580000 + n, &format!("Koffing {n}"), Some(&format!("{n:03}/045")), "Common"))
            .collect();
        products.push(product(589999, "Fire Energy", None, "Common"));
        let update = build(french_cards(), Vec::new(), &[], &[group(900, "SM1+: Strength", products)], &[]);
        let energy = update.cards.iter().find(|c| c.id == "pkmn-jp-tcg-589999").unwrap();
        assert_eq!(energy.set_id.as_deref(), Some(ENERGIES_JP));
        assert_eq!(energy.name_en.as_deref(), Some("Fire Energy (SM1+)"));
        assert_eq!(energy.name_fr.as_deref(), Some("Énergie Feu (SM1+)"));
        assert_eq!(update.sets.iter().find(|s| s.id == "pkmn-jp-tcg900").unwrap().total_cards, 45);
        assert!(copies_other_artwork(ENERGIES_JP) && copies_other_artwork(JUMBO) && !copies_other_artwork("pkmn-jp-tcg900"));
    }

    #[test]
    fn a_jumbo_card_takes_the_french_name_of_its_original() {
        let mut original = card("pkmn-xyp-XY102", "pkmn-xyp", "XY102/211", "Dragmara EX", "Aurorus EX", None);
        original.pokedex_number = Some(699);
        original.illustrator = Some("5ban Graphics".into());
        // Même numéro et même nom, mais un autre total : une autre carte.
        let mut other = card("pkmn-xy9-66", "pkmn-xy9", "66/122", "Lunala GX", "Lunala GX", None);
        other.illustrator = Some("Un autre".into());
        let jumbo = group(
            JUMBO_GROUP,
            "Jumbo Cards",
            vec![
                product(120001, "Aurorus EX - XY102 (XY Black Star Promos)", Some("XY102"), "Promo"),
                product(120002, "Lunala GX - 66/149", Some("066/149"), "Promo"),
                product(120003, "Koffing (Box Topper)", None, "Promo"),
            ],
        );
        let sets = vec![set("pkmn-xyp", "XY Black Star Promos", "2013-10-12"), set("pkmn-xy9", "BREAKpoint", "2016-02-03")];
        let cards = french_cards().into_iter().chain([original, other]).collect();
        let update = build(cards, sets, &["pkmn-sealed-120003"], &[], &[jumbo]);
        let of = |id: &str| update.cards.iter().find(|c| c.id == id).expect(id);
        let aurorus = of("pkmn-jumbo-120001");
        assert_eq!((aurorus.name_fr.as_deref(), aurorus.name_en.as_deref()), (Some("Dragmara EX (Jumbo)"), Some("Aurorus EX (Jumbo)")));
        assert_eq!((aurorus.pokedex_number, aurorus.illustrator.as_deref()), (Some(699), Some("5ban Graphics")));
        assert_eq!(of("pkmn-jumbo-120002").illustrator, None);
        assert_eq!(of("pkmn-jumbo-120003").name_fr.as_deref(), Some("Smogo (Jumbo) (Box Topper)"));
        assert_eq!(update.moved_sealed["pkmn-sealed-120003"], "pkmn-jumbo-120003");
        assert_eq!(update.sets.iter().find(|s| s.id == JUMBO).unwrap().total_cards, 3);
    }

    #[test]
    fn jumbo_names_lose_their_number_and_series() {
        for (raw, name, note) in [
            ("Charizard EX - XY17 (XY Black Star Promos)", "Charizard EX", ""),
            ("Entei - 5/12 (Box Topper)", "Entei", " (Box Topper)"),
            ("Porygon-Z GX - SM216", "Porygon-Z GX", ""),
            ("Espeon & Deoxys GX Oversized", "Espeon & Deoxys GX", ""),
        ] {
            assert_eq!(jumbo_name(raw), (name.to_string(), note), "{raw}");
        }
    }
}
