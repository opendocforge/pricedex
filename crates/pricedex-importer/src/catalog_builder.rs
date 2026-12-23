//! Calcule ce qui a changé depuis le catalogue livré avec l'app : cartes japonaises en double, noms
//! encore en japonais, raretés manquantes, extensions, cartes et scellés nouveaux.
//!
//! Tout est pur ici (aucun accès au réseau) ; `pricedex-catalogupdate` télécharge et publie.

use std::collections::{BTreeMap, HashMap, HashSet};

use chrono::NaiveDate;
use pricedex_db::catalog_update::{CardUpdate, CatalogUpdate, SealedUpdate, SetUpdate};
use pricedex_domain::{Card, CardFinish, CardSet, SealedCategory, SealedProduct};

use crate::card_match::comparable_name;
use crate::cardmarket_sealed::{cardmarket_id, SealedMatches};
use crate::market_sources::{is_digital_only_set, SealedRef, TcgcsvGroup};
use crate::tcgplayer_cards::{catalog_product_id, group_for_set, product_for_card, short_number, TcgProduct};

mod loose_cards;

/// Extensions japonaises reprises de TCGplayer (les autres viennent de TCGdex).
const TCGPLAYER_JP: &str = "pkmn-jp-tcg";

/// Groupe TCGplayer des extensions japonaises que ni une carte ni un code ne relie.
const KNOWN_GROUPS: [(&str, u64); 3] =
    [("pkmn-jp-SVK", 23794), ("pkmn-jp-SVLN", 23798), ("pkmn-jp-SVLS", 23793)];

/// Énergies de base : le catalogue leur donne des noms à moitié traduits.
const ENERGIES: [(&str, &str); 9] = [
    ("grass", "Plante"),
    ("fire", "Feu"),
    ("water", "Eau"),
    ("lightning", "Électrique"),
    ("psychic", "Psy"),
    ("fighting", "Combat"),
    ("darkness", "Obscurité"),
    ("metal", "Métal"),
    ("fairy", "Fée"),
];

/// Dresseurs dont les cartes n'existent qu'au Japon (« Pokémon VS ») : leur nom dans les jeux.
const OWNERS: [(&str, &str); 11] = [
    ("falkner's", " d'Albert"),
    ("bugsy's", " d'Hector"),
    ("whitney's", " de Blanche"),
    ("morty's", " de Mortimer"),
    ("chuck's", " de Chuck"),
    ("jasmine's", " de Jasmine"),
    ("pryce's", " de Frédo"),
    ("clair's", " de Sandra"),
    ("will's", " de Clément"),
    ("karen's", " de Marion"),
    ("janine's", " de Jeannine"),
];

/// Niveau écrit dans le nom français de quelques vieilles cartes.
const LEVEL: &str = " Niv. ";

/// Vrai pour un nom qu'un collectionneur français ou anglais peut lire.
pub fn is_readable(name: &str) -> bool {
    !name.chars().any(|c| ('\u{3040}'..='\u{30ff}').contains(&c) || ('\u{4e00}'..='\u{9fff}').contains(&c))
}

pub(crate) fn is_unknown_rarity(rarity: &str) -> bool {
    matches!(rarity.trim().to_lowercase().as_str(), "" | "inconnue" | "japonaise" | "none" | "unconfirmed" | "code card")
}

/// Nom d'une carte sans le numéro que TCGplayer y ajoute : « Snivy - 113/M-P (30th Celebration) »
/// → « Snivy (30th Celebration) ».
pub fn clean_card_name(name: &str) -> String {
    let words: Vec<&str> = name
        .split_whitespace()
        .filter(|w| !(w.contains('/') && w.chars().any(|c| c.is_ascii_digit())))
        .collect();
    words.join(" ").replace(" - (", " (").replace("- (", " (").trim_end_matches([' ', '-']).to_string()
}

/// Version à motif ou miroir d'une carte qui existe aussi sans : ce n'est pas une autre carte.
fn is_parallel(name: &str) -> bool {
    name.contains("Pattern)") || name.contains("(Mirror ") || name.contains("Reverse Holofoil)")
}

/// Révision d'un fichier publié : change dès que son contenu change.
pub(crate) fn content_revision(content: &impl serde::Serialize) -> String {
    let content = serde_json::to_string(content).expect("un fichier publié s'écrit toujours");
    let digest =
        content.bytes().fold(0xcbf2_9ce4_8422_2325_u64, |h, b| (h ^ u64::from(b)).wrapping_mul(0x100_0000_01b3));
    format!("{digest:016x}")
}

/// Nom et espèce déduits des cartes déjà au catalogue sous les deux langues.
pub struct Translator {
    french: HashMap<String, String>,
    dex: HashMap<String, u32>,
    /// Ce qui précède le Pokémon en anglais et le suit en français : « Misty's » → « d'Ondine »,
    /// « Dark » → « obscur ».
    epithets: HashMap<String, String>,
    /// Nom japonais → nom anglais.
    english: HashMap<String, String>,
}

/// Le plus fréquent ; à égalité, le premier par ordre alphabétique (résultat stable).
pub(crate) fn most_voted<T: Ord>(votes: HashMap<T, usize>) -> Option<T> {
    votes.into_iter().max_by(|a, b| a.1.cmp(&b.1).then(b.0.cmp(&a.0))).map(|(n, _)| n)
}

impl Translator {
    fn key(name: &str) -> String {
        name.to_lowercase()
            .replace('’', "'")
            .replace('é', "e")
            .replace('-', " ")
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ")
    }

    pub fn new<'a>(cards: impl IntoIterator<Item = &'a Card>) -> Self {
        type Votes<T> = HashMap<String, HashMap<T, usize>>;
        let (mut french, mut species, mut english): (Votes<String>, Votes<u32>, Votes<String>) = Default::default();
        let mut possible: Vec<(String, String)> = Vec::new();
        for c in cards {
            if !is_readable(&c.name_en) || !is_readable(&c.name_fr) {
                continue;
            }
            let key = Self::key(&c.name_en);
            if let Some(jp) = c.name_jp.as_ref().filter(|n| !is_readable(n)) {
                *english.entry(jp.clone()).or_default().entry(clean_card_name(&c.name_en)).or_default() += 1;
            }
            if let Some(dex) = c.pokedex_number {
                *species.entry(key.clone()).or_default().entry(dex).or_default() += 1;
            }
            // Une carte sans nom français porte son nom anglais : ce n'est pas une traduction. « Pikachu
            // Niv. 12 » n'est pas non plus le nom de tous les Pikachu.
            if c.name_fr != c.name_en && !c.name_fr.contains(LEVEL) && !c.set_id.starts_with("pkmn-jp-") {
                if c.pokedex_number.is_some() {
                    possible.push((key.clone(), c.name_fr.clone()));
                }
                *french.entry(key).or_default().entry(c.name_fr.clone()).or_default() += 1;
            }
        }
        let named = |votes: Votes<String>| -> HashMap<String, String> {
            votes.into_iter().filter_map(|(k, v)| Some((k, most_voted(v)?))).collect()
        };
        let french = named(french);
        let mut epithets: Votes<String> = HashMap::new();
        for (key, name) in possible {
            let Some((before, pokemon)) = key.rsplit_once(' ') else { continue };
            // « Raichu » ne change pas en français : son nom anglais convient alors.
            let theirs = french.get(pokemon).cloned().unwrap_or_else(|| pokemon.to_string());
            let after = name.get(..theirs.len()).filter(|h| h.to_lowercase() == theirs.to_lowercase());
            if let Some(after) = after.and_then(|_| name.get(theirs.len()..)).filter(|a| a.starts_with(' ')) {
                *epithets.entry(before.to_string()).or_default().entry(after.to_string()).or_default() += 1;
            }
        }
        let mut epithets = named(epithets);
        for (en, fr) in OWNERS {
            epithets.entry(en.to_string()).or_insert_with(|| fr.to_string());
        }
        Self {
            french,
            dex: species
                .into_iter()
                .filter_map(|(k, v)| Some((k, v.into_iter().max_by_key(|(d, n)| (*n, u32::MAX - d))?.0)))
                .collect(),
            epithets,
            english: named(english),
        }
    }

    /// Nom anglais d'une carte connue seulement par son nom japonais.
    pub fn from_japanese(&self, name: &str) -> Option<&str> {
        self.english.get(name.trim()).map(String::as_str)
    }

    fn energy(name: &str) -> Option<String> {
        let words: Vec<String> = name.split_whitespace().map(str::to_lowercase).collect();
        let words: Vec<&str> = words.iter().map(String::as_str).collect();
        let (kind, basic) = match words[..] {
            ["basic", kind, "energy"] => (kind, " de base"),
            [kind, "energy"] => (kind, ""),
            _ => return None,
        };
        let (_, fr) = ENERGIES.iter().find(|(en, _)| *en == kind)?;
        Some(format!("Énergie {fr}{basic}"))
    }

    /// Nom français, ou le nom anglais tel quel quand aucune carte ne l'a déjà en français.
    pub fn french(&self, english: &str) -> String {
        let (plain, note) = match english.find(" (") {
            Some(at) => english.split_at(at),
            None => (english, ""),
        };
        let translated = Self::energy(plain).or_else(|| self.french.get(&Self::key(plain)).cloned()).or_else(|| {
            let (head, suffix) = Self::split_suffix(plain).unwrap_or((plain, ""));
            let key = Self::key(head);
            if let Some(known) = self.french.get(&key) {
                return Some(format!("{known}{suffix}"));
            }
            let (before, pokemon) = key.rsplit_once(' ')?;
            let after = self.epithets.get(before)?;
            self.dex.get(pokemon)?;
            let own = head.rsplit_once(' ')?.1;
            let name = self.french.get(pokemon).map_or(own, String::as_str);
            Some(format!("{name}{after}{suffix}"))
        });
        translated.map_or_else(|| english.to_string(), |fr| format!("{fr}{note}"))
    }

    /// « Pikachu ex » → (« Pikachu », « ex ») : la mention ne se traduit pas.
    fn split_suffix(name: &str) -> Option<(&str, &str)> {
        [" ex", " EX", " GX", "-GX", " VMAX", " VSTAR", " V-UNION", " V", " BREAK"]
            .iter()
            .find_map(|s| Some((name.strip_suffix(s)?, *s)))
    }

    pub fn species(&self, english: &str) -> Option<u32> {
        let plain = english.split(" (").next().unwrap_or(english);
        let find = |n: &str| self.dex.get(&Self::key(n)).copied();
        find(plain).or_else(|| find(Self::split_suffix(plain)?.0)).or_else(|| {
            // « Misty's Seel », « Dark Hypno » : le Pokémon est le dernier mot.
            let last = plain.split_whitespace().last()?;
            (plain.contains(' ')).then(|| find(last)).flatten()
        })
    }
}

/// Catégorie d'un scellé d'après son nom ; `None` : ce n'est pas un scellé (carte sans numéro,
/// code de jeu en ligne…).
pub fn sealed_category(name: &str) -> Option<SealedCategory> {
    let n = name.to_lowercase();
    if n.starts_with("code card") {
        return None;
    }
    let word = |w: &str| n.split(|c: char| !c.is_alphanumeric()).any(|x| x == w);
    if word("case") {
        return Some(SealedCategory::Case);
    }
    if n.contains("elite trainer box") {
        return Some(SealedCategory::EliteTrainerBox);
    }
    if n.contains("booster bundle") {
        return Some(SealedCategory::BoosterBundle);
    }
    // Un display de decks ou de coffrets n'est pas un display de boosters.
    let of_boosters =
        !["tin", "tins", "deck", "decks", "collection", "battle", "blister"].iter().any(|w| word(w));
    if n.contains("booster box") || word("display") && of_boosters {
        return Some(SealedCategory::BoosterBox);
    }
    if word("tin") || word("tins") {
        return Some(SealedCategory::Tin);
    }
    if ["blister", "blisters", "pack", "packs"].iter().any(|w| word(w)) {
        return Some(SealedCategory::Blister);
    }
    ["box", "deck", "decks", "collection", "set", "kit", "chest", "binder", "calendar", "bundle", "portfolio"]
        .iter()
        .any(|w| word(w))
        .then_some(SealedCategory::CollectionBox)
}

/// Vocabulaire français des scellés, celui du catalogue livré ; les tournures longues d'abord.
const SEALED_FRENCH: [(&str, &str); 50] = [
    ("Pokémon Center Elite Trainer Box", "ETB Pokémon Center"),
    ("Pokemon Center Elite Trainer Box", "ETB Pokémon Center"),
    ("Elite Trainer Box", "Coffret Dresseur d'Élite (ETB)"),
    ("24 Sleeved Booster Case", "Carton de 24 Boosters sous Blister"),
    ("Booster Box (18 Boosters)", "Demi-Display 18 Boosters"),
    ("Half Booster Box", "Demi-Display 18 Boosters"),
    ("Enhanced Booster Box", "Display 36 Boosters (Enhanced)"),
    ("Booster Box", "Display Boosters"),
    ("Booster Bundle", "Bundle 6 Boosters"),
    ("Sleeved Booster Pack", "Booster sous Blister"),
    ("Sleeved Booster", "Booster sous Blister"),
    ("Booster Packs", "Boosters"),
    ("Booster Pack", "Booster"),
    ("Premium Checklane Blister", "Blister Premium Checklane"),
    ("Single Pack Blister", "Blister 1 Booster"),
    ("1-Pack Blister", "Blister 1 Booster"),
    ("2-Pack Blister", "Duopack 2 Boosters"),
    ("2 Pack Blister", "Duopack 2 Boosters"),
    ("3-Pack Blister", "Tripack 3 Boosters"),
    ("3 Pack Blister", "Tripack 3 Boosters"),
    ("Build & Battle Stadium", "Stade Stratégies et Combats"),
    ("Build & Battle Box", "Boîtier Stratégies et Combats"),
    ("Ultra-Premium Collection", "Coffret Ultra-Premium (UPC)"),
    ("Super-Premium Collection", "Coffret Super-Premium (SPC)"),
    ("Super Premium Collection", "Coffret Super-Premium (SPC)"),
    ("Tech Sticker Collection", "Coffret Stickers"),
    ("Premium Collection", "Coffret Premium"),
    ("Special Collection", "Coffret Spécial"),
    ("Figure Collection", "Coffret Figurine"),
    ("Poster Collection", "Coffret Poster"),
    ("Binder Collection", "Coffret Classeur"),
    ("Pin Collection", "Coffret Pin's"),
    ("Collection Box", "Coffret Collection"),
    ("Battle Decks", "Decks Combat"),
    ("Battle Deck", "Deck Combat"),
    ("Starter Decks", "Decks de Démarrage"),
    ("Starter Deck", "Deck de Démarrage"),
    ("Start Decks", "Decks de Démarrage"),
    ("Start Deck", "Deck de Démarrage"),
    ("First Partner Pack", "Pack Premier Partenaire"),
    ("(EU Version)", "(version UE)"),
    ("(US Version)", "(version US)"),
    ("EU Version", "version UE"),
    ("US Version", "version US"),
    (" Cards)", " cartes)"),
    ("Mini Tin", "Mini-Tin"),
    ("Collector's Chest", "Valisette Collector"),
    ("Collector Chest", "Valisette Collector"),
    ("Holiday Calendar", "Calendrier des Fêtes"),
    ("Poke Ball", "Poké Ball"),
];

/// Extensions dont le nom est aussi celui d'un Pokémon ou d'un type.
const AMBIGUOUS_SETS: [&str; 3] = ["Deoxys", "Dragon", "Emerald"];
/// Ce qui suit le nom d'une extension dans celui d'un produit.
const AFTER_SET_NAME: [&str; 9] =
    [":", " Booster", " Display", " Demi-Display", " Bundle", " ETB", " Tripack", " Duopack", " Theme Deck"];

/// Extensions occidentales qui ont un nom français, la plus longue d'abord (« Crown Zenith » avant
/// « Zenith »).
fn translated_sets(sets: &BTreeMap<String, CardSet>) -> Vec<&CardSet> {
    let mut sets: Vec<&CardSet> = sets
        .values()
        .filter(|s| s.name_fr != s.name_en && s.name_en.len() > 4 && !s.id.starts_with("pkmn-jp-"))
        .collect();
    sets.sort_by_key(|s| (std::cmp::Reverse(s.name_en.len()), s.name_en.as_str(), s.id.as_str()));
    sets
}

/// Le nom d'une extension vient de finir : la suite est-elle celle d'un produit ?
fn introduces_product(after: &str) -> bool {
    AFTER_SET_NAME.iter().any(|w| after.starts_with(w))
}

/// Nom français d'un scellé : le vocabulaire, puis les extensions citées (`sets`, noms longs d'abord).
fn sealed_french_name(name_en: &str, own_set: Option<&str>, sets: &[&CardSet]) -> String {
    let mut name = SEALED_FRENCH.iter().fold(name_en.to_string(), |n, (en, fr)| n.replace(en, fr));
    let mut found: Vec<&str> = Vec::new();
    for set in sets {
        let en = set.name_en.as_str();
        // Un repère à la place du nom trouvé, pour ne pas traduire deux fois.
        let Some(mark) = char::from_u32(0xE000 + found.len() as u32) else { break };
        let mut out = String::new();
        let mut rest = name.as_str();
        while let Some(at) = rest.find(en) {
            let (before, after) = (&rest[..at], &rest[at + en.len()..]);
            let whole = !before.ends_with(char::is_alphanumeric) && !after.starts_with(char::is_alphanumeric);
            let first = out.is_empty() && before.is_empty() || before.ends_with("EX ");
            let sure = !AMBIGUOUS_SETS.contains(&en) || own_set == Some(set.id.as_str());
            if whole && (sure || first && introduces_product(after)) {
                // « EX Ruby & Sapphire » : le nom français dit déjà « EX ».
                let first = set.name_fr.split(' ').next().unwrap_or_default();
                out.push_str(before.strip_suffix(' ').and_then(|b| b.strip_suffix(first)).unwrap_or(before));
                out.push(mark);
            } else {
                out.push_str(&rest[..at + en.len()]);
            }
            rest = after;
        }
        out.push_str(rest);
        if out.contains(mark) {
            found.push(&set.name_fr);
        }
        name = out;
    }
    for (i, fr) in found.iter().enumerate() {
        name = name.replace(char::from_u32(0xE000 + i as u32).unwrap_or_default(), fr);
    }
    name
}

/// Nom français d'un scellé du catalogue livré, sans ses fautes : « Battle Decks » y est devenu « Deck
/// Combats », « Dragonite » « EX Dragonite ».
fn repaired_french_name(name_fr: &str, name_en: &str, sets: &[&CardSet]) -> String {
    let mut name = name_fr
        .replace("Deck Combats", "Decks Combat")
        .replace("Deck de Démarrages", "Decks de Démarrage");
    for set in sets.iter().filter(|s| AMBIGUOUS_SETS.contains(&s.name_en.as_str())) {
        name = name.replace(&format!("EX {}", set.name_fr), &set.name_fr);
        let named = name_en.match_indices(set.name_en.as_str()).any(|(at, en)| {
            (at == 0 || name_en[..at].ends_with("EX ")) && introduces_product(&name_en[at + en.len()..])
        });
        if !named {
            name = name.replace(&set.name_fr, &set.name_en);
        }
    }
    name
}

/// Une fiche Cardmarket attend un mois avant d'entrer au catalogue : TCGplayer ajoute le plus souvent
/// le même produit entre-temps, avec son code-barres.
const CARDMARKET_DELAY_DAYS: i64 = 30;

/// Carte, image fautive, bon produit TCGplayer.
pub fn wrong_images() -> impl Iterator<Item = [&'static str; 3]> {
    include_str!("../data/card_images.tsv").lines().filter(|l| !l.starts_with('#')).filter_map(|line| {
        let mut columns = line.split('\t');
        Some([columns.next()?, columns.next()?, columns.next()?])
    })
}

/// Même image chez Scrydex, qui remplace pokemontcg.io (fermé le 1er mars 2027) et en garde les
/// identifiants : « …/swsh9tg/TG04.png » → « …/swsh9tg-TG04/large ».
fn moved_image(url: &str) -> Option<String> {
    let (set, file) = url.strip_prefix("https://images.pokemontcg.io/")?.split_once('/')?;
    let number = file.strip_suffix(".png")?;
    let number = number.strip_suffix("_hires").unwrap_or(number);
    Some(format!("https://images.scrydex.com/pokemon/{set}-{number}/large"))
}

fn tcgplayer_image(product: i64) -> String {
    format!("https://tcgplayer-cdn.tcgplayer.com/product/{product}_in_400x400.jpg")
}

/// Groupe TCGplayer et ses produits.
pub struct Group {
    pub info: TcgcsvGroup,
    pub products: Vec<TcgProduct>,
}

/// Catalogue en cours de mise à jour : chaque correction s'applique à la fois aux cartes en mémoire
/// et au fichier à publier.
pub struct Builder {
    pub sets: BTreeMap<String, CardSet>,
    pub cards: BTreeMap<String, Card>,
    sealed: HashSet<String>,
    changes: BTreeMap<String, CardUpdate>,
    changed_sets: BTreeMap<String, SetUpdate>,
    new_sealed: BTreeMap<String, SealedUpdate>,
    rarities: BTreeMap<String, String>,
    merged_sets: BTreeMap<String, String>,
    merged_cards: BTreeMap<String, String>,
    moved_sealed: BTreeMap<String, String>,
    /// Scellés de la base livrée avec l'app : leur nom français y est déjà.
    shipped_sealed: HashSet<String>,
    translator: Translator,
}

impl Builder {
    /// `sets`, `cards` et `sealed` : le catalogue, la mise à jour précédente déjà appliquée.
    pub fn new(sets: Vec<CardSet>, cards: Vec<Card>, sealed: HashSet<String>, previous: CatalogUpdate) -> Self {
        let translator = Translator::new(&cards);
        Self {
            sets: sets.into_iter().map(|s| (s.id.clone(), s)).collect(),
            cards: cards.into_iter().map(|c| (c.id.clone(), c)).collect(),
            sealed,
            changes: previous.cards.into_iter().map(|c| (c.id.clone(), c)).collect(),
            changed_sets: previous.sets.into_iter().map(|s| (s.id.clone(), s)).collect(),
            new_sealed: previous.sealed.into_iter().map(|s| (s.id.clone(), s)).collect(),
            rarities: previous
                .rarities
                .into_iter()
                .flat_map(|(r, ids)| ids.into_iter().map(move |id| (id, r.clone())))
                .collect(),
            merged_sets: previous.merged_sets,
            merged_cards: previous.merged_cards,
            moved_sealed: previous.moved_sealed,
            shipped_sealed: HashSet::new(),
            translator,
        }
    }

    /// Fichier à publier. La révision ne dépend que du contenu.
    pub fn finish(mut self) -> CatalogUpdate {
        self.name_new_sealed();
        let mut rarities: BTreeMap<String, Vec<String>> = BTreeMap::new();
        for (id, rarity) in self.rarities {
            rarities.entry(rarity).or_default().push(id);
        }
        let mut update = CatalogUpdate {
            version: pricedex_db::catalog_update::CATALOG_UPDATE_VERSION,
            revision: String::new(),
            sets: self.changed_sets.into_values().collect(),
            cards: self.changes.into_values().collect(),
            rarities,
            sealed: self.new_sealed.into_values().collect(),
            merged_sets: self.merged_sets,
            merged_cards: self.merged_cards,
            moved_sealed: self.moved_sealed,
        };
        update.revision = content_revision(&update);
        update
    }

    fn change(&mut self, id: &str) -> &mut CardUpdate {
        self.changes
            .entry(id.to_string())
            .or_insert_with(|| CardUpdate { id: id.to_string(), ..Default::default() })
    }

    /// Ajoute une carte au catalogue, ou reporte ce qui a changé si elle y est déjà. Une valeur
    /// connue n'est jamais remplacée par une valeur absente.
    pub fn put_card(&mut self, card: Card) {
        let finish = card.default_finish;
        let Some(old) = self.cards.get(&card.id).cloned() else {
            let update = self.change(&card.id);
            update.set_id = Some(card.set_id.clone());
            update.number = Some(card.number.clone());
            update.name_fr = Some(card.name_fr.clone());
            update.name_en = Some(card.name_en.clone());
            update.name_jp = card.name_jp.clone();
            update.rarity = Some(card.rarity.clone()).filter(|r| !is_unknown_rarity(r));
            update.illustrator = card.illustrator.clone();
            update.pokedex_number = card.pokedex_number;
            update.finish = (finish != CardFinish::Normal).then(|| finish.as_str().to_string());
            update.image_url = card.image_url.clone();
            self.cards.insert(card.id.clone(), card);
            return;
        };
        let mut now = old.clone();
        let mut patch = CardUpdate::default();
        let text = |new: &str, old: &str, slot: &mut Option<String>, field: &mut String| {
            if new != old && !new.is_empty() {
                *slot = Some(new.to_string());
                *field = new.to_string();
            }
        };
        text(&card.set_id, &old.set_id, &mut patch.set_id, &mut now.set_id);
        text(&card.name_fr, &old.name_fr, &mut patch.name_fr, &mut now.name_fr);
        text(&card.name_en, &old.name_en, &mut patch.name_en, &mut now.name_en);
        if old.name_jp.is_none() && card.name_jp.is_some() {
            patch.name_jp = card.name_jp.clone();
            now.name_jp = card.name_jp;
        }
        if old.image_url.is_none() && card.image_url.is_some() {
            patch.image_url = card.image_url.clone();
            now.image_url = card.image_url;
        }
        if old.pokedex_number.is_none() && card.pokedex_number.is_some() {
            patch.pokedex_number = card.pokedex_number;
            now.pokedex_number = card.pokedex_number;
        }
        if old.illustrator.is_none() && card.illustrator.is_some() {
            patch.illustrator = card.illustrator.clone();
            now.illustrator = card.illustrator;
        }
        if patch == CardUpdate::default() {
            return;
        }
        let update = self.change(&card.id);
        for (slot, value) in [
            (&mut update.set_id, patch.set_id),
            (&mut update.name_fr, patch.name_fr),
            (&mut update.name_en, patch.name_en),
            (&mut update.name_jp, patch.name_jp),
            (&mut update.image_url, patch.image_url),
            (&mut update.illustrator, patch.illustrator),
        ] {
            if value.is_some() {
                *slot = value;
            }
        }
        update.pokedex_number = patch.pokedex_number.or(update.pokedex_number);
        self.cards.insert(card.id, now);
    }

    /// Carte absente du catalogue ou sans rareté : son détail vaut une requête de plus.
    pub fn wants_details(&self, id: &str) -> bool {
        self.cards.get(id).is_none_or(|c| is_unknown_rarity(&c.rarity))
    }

    /// Extension TCGdex, nouvelle ou suivie parce que récente. Les noms déjà traduits au catalogue
    /// restent ; un nom encore en anglais prend son nom français dès que TCGdex l'a.
    pub fn read_tcgdex_set(&mut self, set: CardSet, cards: Vec<Card>) {
        let set = match self.sets.get(&set.id) {
            None => set,
            Some(old) => CardSet {
                name_fr: if old.name_fr == old.name_en { set.name_fr } else { old.name_fr.clone() },
                total_cards: old.total_cards.max(set.total_cards),
                release_date: old.release_date.or(set.release_date),
                ..old.clone()
            },
        };
        self.put_set(set);
        for card in cards {
            let Some(old) = self.cards.get(&card.id) else {
                self.put_card(card);
                continue;
            };
            let kept = Card {
                name_fr: if old.name_fr == old.name_en { card.name_fr.clone() } else { old.name_fr.clone() },
                name_en: old.name_en.clone(),
                set_id: old.set_id.clone(),
                ..card.clone()
            };
            self.put_card(kept);
            self.put_rarity(&card.id, &card.rarity);
        }
    }

    /// Extensions japonaises reprises de TCGplayer dont une carte au moins n'a pas son nom japonais :
    /// identifiant et code imprimé.
    pub fn sets_without_japanese_names(&self) -> Vec<(String, String)> {
        let missing: HashSet<&str> = self
            .changes
            .keys()
            .filter_map(|id| self.cards.get(id))
            .filter(|c| c.set_id.starts_with(TCGPLAYER_JP) && c.name_jp.is_none())
            .map(|c| c.set_id.as_str())
            .collect();
        self.sets
            .values()
            .filter(|s| missing.contains(s.id.as_str()) && !s.code.starts_with("JP"))
            .map(|s| (s.id.clone(), s.code.clone()))
            .collect()
    }

    /// Noms japonais d'une extension, par numéro : ils aident le scanner à lire la carte.
    pub fn put_japanese_names(&mut self, set_id: &str, names: &HashMap<String, String>) {
        let cards: Vec<Card> = self.cards.values().filter(|c| c.set_id == set_id).cloned().collect();
        for mut card in cards {
            card.name_jp = card.name_jp.or_else(|| names.get(&short_number(&card.number)).cloned());
            self.put_card(card);
        }
    }

    /// Corrige les cartes livrées avec l'image d'une autre (`data/card_images.tsv`), puis celles dont
    /// l'hébergeur ferme. Une image arrivée depuis d'une autre source est gardée.
    pub fn fix_images(&mut self) {
        for [id, wrong, product] in wrong_images() {
            let Some(card) = self.cards.get_mut(id).filter(|c| c.image_url.as_deref() == Some(wrong)) else { continue };
            card.image_url = product.parse::<i64>().ok().map(tcgplayer_image);
            // Vide, et non absent : l'app garde l'ancienne valeur d'un champ absent.
            let image_url = card.image_url.clone().unwrap_or_default();
            self.change(id).image_url = Some(image_url);
        }
        let moved: Vec<(String, String)> = self
            .cards
            .values()
            .filter_map(|c| Some((c.id.clone(), moved_image(c.image_url.as_deref()?)?)))
            .collect();
        for (id, url) in moved {
            self.change(&id).image_url = Some(url.clone());
            if let Some(card) = self.cards.get_mut(&id) {
                card.image_url = Some(url);
            }
        }
    }

    /// Cartes en papier qui ont une image mais que le scanner ne connaît pas encore.
    pub fn without_signature(&self, known: impl Fn(&str) -> bool) -> Vec<(String, String)> {
        self.cards
            .values()
            .filter(|c| !is_digital_only_set(&c.set_id) && !loose_cards::copies_other_artwork(&c.set_id))
            .filter(|c| !known(&c.id))
            .filter(|c| self.changes.get(&c.id).is_none_or(|u| u.signature.is_none()))
            .filter_map(|c| Some((c.id.clone(), c.image_url.clone()?)))
            .collect()
    }

    pub fn put_set(&mut self, set: CardSet) {
        if self.sets.get(&set.id) == Some(&set) {
            return;
        }
        self.changed_sets.insert(
            set.id.clone(),
            SetUpdate {
                id: set.id.clone(),
                code: set.code.clone(),
                name_fr: set.name_fr.clone(),
                name_en: set.name_en.clone(),
                series: set.series.clone(),
                total_cards: set.total_cards,
                release_date: set.release_date.map(|d| d.to_string()),
            },
        );
        self.sets.insert(set.id.clone(), set);
    }

    /// Garde l'empreinte d'une carte pour le scanner.
    pub fn put_signature(&mut self, id: &str, signature: String, visual_hash: Option<String>) {
        let update = self.change(id);
        update.signature = Some(signature);
        update.visual_hash = visual_hash.or(update.visual_hash.take());
    }

    fn put_rarity(&mut self, id: &str, rarity: &str) {
        let Some(card) = self.cards.get_mut(id) else { return };
        if is_unknown_rarity(rarity) || !is_unknown_rarity(&card.rarity) {
            return;
        }
        card.rarity = rarity.to_string();
        match self.changes.get_mut(id).filter(|c| c.is_complete()) {
            Some(new) => new.rarity = Some(rarity.to_string()),
            None => {
                self.rarities.insert(id.to_string(), rarity.to_string());
            }
        }
    }

    /// Reporte tout ce que TCGplayer apporte. `products` : fiche TCGplayer déjà connue de certaines
    /// cartes (flux de prix de la veille). Rend, pour chaque fiche retirée, celle qui la remplace.
    pub fn read_tcgplayer(&mut self, japan: &[Group], world: &[Group], products: &HashMap<String, i64>) {
        let sets = self.sets_of_groups(japan);
        for group in japan {
            let own = format!("{TCGPLAYER_JP}{}", group.info.group_id);
            let kept = sets.get(&group.info.group_id).cloned();
            match kept {
                Some(kept) => {
                    if kept != own && self.sets.contains_key(&own) {
                        self.merge_set(&own, &kept, &group.products);
                    }
                    self.complete_japanese_set(&kept, group);
                }
                None => self.add_japanese_set(&own, group),
            }
        }
        let rarity_of: HashMap<i64, &str> = japan
            .iter()
            .chain(world)
            .flat_map(|g| &g.products)
            .filter_map(|p| Some((p.product_id, p.field("Rarity")?)))
            .collect();
        // Anciennes extensions que personne ne relie : par leur nom, puis le numéro de la carte.
        let by_name: HashMap<&str, &Group> = self
            .sets
            .values()
            .filter(|s| !s.id.starts_with("pkmn-jp-"))
            .filter_map(|s| {
                let names = world.iter().map(|g| (g.info.group_id, g.info.name.as_str()));
                let group = group_for_set(&s.id, &s.name_en, names)?;
                Some((s.id.as_str(), world.iter().find(|g| g.info.group_id == group)?))
            })
            .collect();
        let found: Vec<(String, &str)> = self
            .cards
            .values()
            .filter(|c| is_unknown_rarity(&c.rarity) && !is_digital_only_set(&c.set_id))
            .filter_map(|c| {
                let product = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref())
                    .or_else(|| products.get(&c.id).copied())
                    .or_else(|| {
                        let group = by_name.get(c.set_id.as_str())?;
                        Some(product_for_card(&c.number, &c.name_en, &group.products)?.product_id)
                    })?;
                Some((c.id.clone(), *rarity_of.get(&product)?))
            })
            .collect();
        for (id, rarity) in found {
            self.put_rarity(&id, rarity);
        }
        self.drop_borrowed_levels();
        self.add_loose_cards(japan, world, products);
        self.translate_the_rest();
        self.add_sealed(world, "pkmn-sealed-", "FR");
        self.add_sealed(japan, "pkmn-jp-sealed-", "JP");
    }

    /// Cartes japonaises traduites par le nom d'une vieille carte (« Pikachu Niv. 12 »).
    fn drop_borrowed_levels(&mut self) {
        let borrowed = |c: &&Card| {
            c.set_id.starts_with("pkmn-jp-") && c.name_fr.contains(LEVEL) && !c.name_en.to_lowercase().contains("lv")
        };
        let cards: Vec<Card> = self.cards.values().filter(borrowed).cloned().collect();
        for card in cards {
            let name_fr = self.translator.french(&card.name_en);
            self.put_card(Card { name_fr, ..card });
        }
    }

    /// Cartes japonaises que TCGplayer ne nomme pas (énergies, promos…) : une autre carte porte souvent
    /// le même nom japonais.
    fn translate_the_rest(&mut self) {
        let named = Translator::new(self.cards.values());
        let cards: Vec<Card> = self.cards.values().filter(|c| !is_readable(&c.name_en)).cloned().collect();
        for mut card in cards {
            let japanese = card.name_jp.clone().unwrap_or_else(|| card.name_en.clone());
            let Some(english) = named.from_japanese(&japanese) else { continue };
            card.name_fr = self.translator.french(english);
            card.pokedex_number = card.pokedex_number.or_else(|| self.translator.species(english));
            card.name_en = english.to_string();
            card.name_jp = Some(japanese);
            self.put_card(card);
        }
    }

    /// Extension du catalogue de chaque groupe japonais : celle de TCGdex quand elle existe, sinon
    /// celle reprise de TCGplayer.
    fn sets_of_groups(&self, japan: &[Group]) -> HashMap<u64, String> {
        let group_of: HashMap<i64, u64> =
            japan.iter().flat_map(|g| g.products.iter().map(|p| (p.product_id, g.info.group_id))).collect();
        let mut votes: HashMap<&str, HashMap<u64, usize>> = HashMap::new();
        for c in self.cards.values().filter(|c| c.set_id.starts_with("pkmn-jp-")) {
            let product = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref());
            if let Some(group) = product.and_then(|p| group_of.get(&p)) {
                *votes.entry(c.set_id.as_str()).or_default().entry(*group).or_default() += 1;
            }
        }
        let mut out = HashMap::new();
        for set in self.sets.values().filter(|s| s.id.starts_with("pkmn-jp-")) {
            let Some(own) = set.id.strip_prefix(TCGPLAYER_JP) else { continue };
            if let Ok(group) = own.parse() {
                out.insert(group, set.id.clone());
            }
        }
        for set in self.sets.values() {
            let shared = loose_cards::copies_other_artwork(&set.id);
            if shared || !set.id.starts_with("pkmn-jp-") || set.id.starts_with(TCGPLAYER_JP) {
                continue;
            }
            let voted = votes.get(set.id.as_str()).and_then(|v| v.iter().max_by_key(|(_, n)| **n)).map(|(g, _)| *g);
            let named = || {
                group_for_set(&set.id, &set.name_en, japan.iter().map(|g| (g.info.group_id, g.info.name.as_str())))
            };
            let listed = KNOWN_GROUPS.iter().find(|(id, _)| *id == set.id).map(|(_, g)| *g);
            if let Some(group) = listed.or(voted).or_else(named) {
                out.insert(group, set.id.clone());
            }
        }
        out
    }

    /// Fusionne l'extension `old` (TCGplayer) dans `kept` (TCGdex) : chaque carte rejoint celle du
    /// même numéro ; une version que `kept` n'a pas y est rangée.
    fn merge_set(&mut self, old: &str, kept: &str, products: &[TcgProduct]) {
        let in_set = |cards: &BTreeMap<String, Card>, set: &str| -> Vec<Card> {
            cards.values().filter(|c| c.set_id == set).cloned().collect()
        };
        let names: HashMap<i64, &str> = products.iter().map(|p| (p.product_id, p.name.as_str())).collect();
        let targets = in_set(&self.cards, kept);
        let mut by_product: HashMap<i64, &Card> = HashMap::new();
        let mut by_number: HashMap<String, Vec<&Card>> = HashMap::new();
        for t in &targets {
            if let Some(p) = catalog_product_id(&t.id, &t.set_id, t.image_url.as_deref()) {
                by_product.entry(p).or_insert(t);
            }
            by_number.entry(short_number(&t.number)).or_default().push(t);
        }
        let mut taken: HashSet<&str> = HashSet::new();
        let doubles = in_set(&self.cards, old);
        let mut pairs: Vec<(&Card, &Card)> = Vec::new();
        let mut rest: Vec<&Card> = Vec::new();
        for d in &doubles {
            let product = catalog_product_id(&d.id, &d.set_id, d.image_url.as_deref());
            match product.and_then(|p| by_product.get(&p)) {
                Some(t) if taken.insert(t.id.as_str()) => pairs.push((d, t)),
                _ => rest.push(d),
            }
        }
        // Les versions simples d'abord : une version miroir ne doit pas prendre leur place.
        let label = |c: &Card| -> String {
            catalog_product_id(&c.id, &c.set_id, None).and_then(|p| names.get(&p)).map_or(c.name_en.clone(), |n| n.to_string())
        };
        rest.sort_by_key(|c| (label(c).contains('('), c.id.clone()));
        for d in rest {
            let same: Vec<&&Card> = by_number
                .get(&short_number(&d.number))
                .map(|l| l.iter().filter(|t| !taken.contains(t.id.as_str())).collect())
                .unwrap_or_default();
            let named = same.iter().find(|t| {
                let theirs = comparable_name(&t.name_en);
                theirs.is_some() && theirs == comparable_name(&d.name_en)
            });
            let only = || (same.len() == 1 && comparable_name(&same[0].name_en).is_none()).then(|| &same[0]);
            match named.or_else(only) {
                Some(t) => {
                    taken.insert(t.id.as_str());
                    pairs.push((d, t));
                }
                None => {
                    let mut moved = d.clone();
                    moved.set_id = kept.to_string();
                    self.put_card(moved);
                }
            }
        }
        for (double, target) in pairs {
            let mut better = target.clone();
            better.image_url = better.image_url.or_else(|| double.image_url.clone());
            better.pokedex_number = better.pokedex_number.or(double.pokedex_number);
            if !is_readable(&target.name_en) && is_readable(&double.name_en) {
                better.name_en = clean_card_name(&double.name_en);
                better.name_fr = if is_readable(&double.name_fr) && double.name_fr != double.name_en {
                    clean_card_name(&double.name_fr)
                } else {
                    self.translator.french(&better.name_en)
                };
            }
            self.put_card(better);
            self.put_rarity(&target.id, &double.rarity);
            self.merged_cards.insert(double.id.clone(), target.id.clone());
            self.cards.remove(&double.id);
            self.changes.remove(&double.id);
            self.rarities.remove(&double.id);
        }
        self.merged_sets.insert(old.to_string(), kept.to_string());
        self.sets.remove(old);
        self.changed_sets.remove(old);
    }

    /// Noms lisibles, raretés et cartes manquantes d'une extension japonaise déjà au catalogue.
    fn complete_japanese_set(&mut self, set_id: &str, group: &Group) {
        let cards: Vec<Card> = self.cards.values().filter(|c| c.set_id == set_id).cloned().collect();
        let by_id: HashMap<i64, &TcgProduct> = group.products.iter().map(|p| (p.product_id, p)).collect();
        let mut by_number: HashMap<String, Vec<&TcgProduct>> = HashMap::new();
        for p in group.products.iter().filter(|p| !is_parallel(&p.name)) {
            if let Some(n) = p.number() {
                by_number.entry(short_number(n)).or_default().push(p);
            }
        }
        // Fiche d'une carte : la sienne si elle la porte, sinon la seule de son numéro.
        let product_of = |c: &Card| -> Option<&TcgProduct> {
            if let Some(p) = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref()) {
                return by_id.get(&p).copied();
            }
            let same = by_number.get(&short_number(&c.number))?;
            let first = clean_card_name(&same[0].name);
            let base = |n: &str| n.split(" (").next().unwrap_or(n).to_string();
            same.iter().all(|p| base(&clean_card_name(&p.name)) == base(&first)).then_some(same[0])
        };
        for c in &cards {
            // « Unown - 048/106 » : le numéro est déjà affiché à côté du nom.
            let (fr, en) = (clean_card_name(&c.name_fr), clean_card_name(&c.name_en));
            if is_readable(&c.name_en) && (fr != c.name_fr || en != c.name_en) {
                self.put_card(Card { name_fr: self.translator.french(&en), name_en: en, ..c.clone() });
            }
            let Some(product) = product_of(c) else { continue };
            if !is_readable(&c.name_en) || !is_readable(&c.name_fr) {
                let english = clean_card_name(&product.name);
                let mut named = c.clone();
                named.name_jp = named.name_jp.or_else(|| Some(c.name_en.clone()));
                named.name_fr = self.translator.french(&english);
                named.pokedex_number = named.pokedex_number.or_else(|| self.translator.species(&english));
                named.name_en = english;
                self.put_card(named);
            }
            if let Some(rarity) = product.field("Rarity") {
                self.put_rarity(&c.id, rarity);
            }
        }
        let known: HashSet<String> = cards.iter().map(|c| short_number(&c.number)).collect();
        for p in group.products.iter().filter(|p| !is_parallel(&p.name)) {
            let Some(number) = p.number().filter(|n| n.chars().any(|c| c.is_ascii_digit())) else { continue };
            let id = format!("{TCGPLAYER_JP}-{}", p.product_id);
            if !known.contains(&short_number(number)) && !self.cards.contains_key(&id) {
                self.add_product(p, number, set_id);
            }
        }
        let Some(mut set) = self.sets.get(set_id).cloned() else { return };
        if !is_readable(&set.name_en) && !group.info.name.is_empty() {
            set.name_en = group.info.name.clone();
            set.name_fr = group.info.name.clone();
        }
        let count = self.cards.values().filter(|c| c.set_id == set_id).count() as u32;
        set.total_cards = set.total_cards.max(count);
        self.put_set(set);
    }

    fn add_product(&mut self, p: &TcgProduct, number: &str, set_id: &str) {
        let name_en = clean_card_name(&p.name);
        self.put_card(Card {
            id: format!("{TCGPLAYER_JP}-{}", p.product_id),
            game: pricedex_domain::TcgGame::Pokemon,
            set_id: set_id.to_string(),
            number: number.to_string(),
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

    /// Nouvelle extension japonaise. Un groupe sans carte numérotée (scellés, accessoires) n'en est
    /// pas une.
    fn add_japanese_set(&mut self, id: &str, group: &Group) {
        let plain: HashSet<(String, Option<String>)> = group
            .products
            .iter()
            .filter(|p| !p.name.contains('('))
            .filter_map(|p| Some((p.number()?.to_string(), comparable_name(&p.name))))
            .collect();
        let cards: Vec<(&TcgProduct, &str)> = group
            .products
            .iter()
            .filter_map(|p| Some((p, p.number()?)))
            .filter(|(p, n)| {
                n.chars().any(|c| c.is_ascii_digit())
                    && !(p.name.contains('(') && plain.contains(&(n.to_string(), comparable_name(&p.name))))
            })
            .collect();
        if cards.is_empty() {
            return;
        }
        let name = group.info.name.clone();
        let code = name
            .split_once(':')
            .map(|(head, _)| head.trim().to_uppercase())
            .filter(|c| (1..=8).contains(&c.len()) && c.is_ascii())
            .unwrap_or_else(|| format!("JP{}", group.info.group_id));
        // L'ère en cours : celle de la dernière extension japonaise sortie.
        let series = self
            .sets
            .values()
            .filter(|s| s.id.starts_with("pkmn-jp-") && !s.series.contains("Classique"))
            .max_by_key(|s| (s.release_date, s.id.clone()))
            .map_or_else(|| "Japon".to_string(), |s| s.series.clone());
        self.put_set(CardSet {
            id: id.to_string(),
            game: pricedex_domain::TcgGame::Pokemon,
            code,
            name_fr: name.clone(),
            name_en: name,
            series,
            total_cards: cards.len() as u32,
            release_date: group.info.published_on.as_deref().and_then(|d| d.get(..10)).and_then(|d| d.parse().ok()),
        });
        for (product, number) in cards {
            self.add_product(product, number, id);
        }
    }

    /// Scellés sortis depuis : les identifiants TCGplayer croissent avec le temps, les plus anciens
    /// que le catalogue n'a pas en ont été écartés exprès.
    fn add_sealed(&mut self, groups: &[Group], prefix: &str, language: &str) {
        let latest = self
            .sealed
            .iter()
            .filter_map(|id| id.strip_prefix(prefix)?.parse::<i64>().ok())
            .max()
            .unwrap_or(i64::MAX);
        for p in groups.iter().flat_map(|g| &g.products) {
            let Some(category) = (p.product_id > latest && p.number().is_none() && !p.is_card())
                .then(|| sealed_category(&p.name))
                .flatten()
            else {
                continue;
            };
            let id = format!("{prefix}{}", p.product_id);
            let name = if language == "JP" { format!("{} (JP)", p.name) } else { p.name.clone() };
            self.new_sealed.insert(
                id.clone(),
                SealedUpdate {
                    id,
                    set_id: None,
                    name_fr: name.clone(),
                    name_en: name,
                    category: category.as_str().to_string(),
                    ean_barcode: p.field("UPC").map(|u| format!("{u:0>13}")),
                    language: language.to_string(),
                },
            );
        }
    }

    /// Nom français des nouveaux scellés, refait chaque jour : une extension reçoit parfois le sien après
    /// la sortie de ses produits.
    fn name_new_sealed(&mut self) {
        let sets = translated_sets(&self.sets);
        for s in self.new_sealed.values_mut().filter(|s| !self.shipped_sealed.contains(&s.id)) {
            s.name_fr = sealed_french_name(&s.name_en, s.set_id.as_deref(), &sets);
        }
    }

    /// Corrige les scellés de la base livrée : « Destined Rivals Booster » y est rangé parmi les « Tins ».
    pub fn correct_sealed(&mut self, shipped: &[SealedProduct]) {
        self.shipped_sealed = shipped.iter().map(|s| s.id.clone()).collect();
        let sets = translated_sets(&self.sets);
        for s in shipped.iter().filter(|s| s.id.starts_with("pkmn-") && !self.moved_sealed.contains_key(&s.id)) {
            let category = match s.category {
                SealedCategory::Tin | SealedCategory::Blister | SealedCategory::BoosterBox => {
                    sealed_category(&s.name_en).unwrap_or(SealedCategory::CollectionBox)
                }
                right => right,
            };
            let name_fr = repaired_french_name(&s.name_fr, &s.name_en, &sets);
            if category == s.category && name_fr == s.name_fr {
                self.new_sealed.remove(&s.id);
                continue;
            }
            self.new_sealed.insert(
                s.id.clone(),
                SealedUpdate {
                    id: s.id.clone(),
                    set_id: s.set_id.clone(),
                    name_fr,
                    name_en: s.name_en.clone(),
                    category: category.as_str().to_string(),
                    ean_barcode: None,
                    language: s.language.as_str().to_string(),
                },
            );
        }
    }

    /// Scellés du catalogue tel qu'il sera publié. `known` : ceux de la base.
    pub fn sealed_refs(&self, known: &[SealedProduct]) -> Vec<SealedRef> {
        let refs = known.iter().filter(|s| self.sealed.contains(&s.id) && !self.new_sealed.contains_key(&s.id)).map(|s| {
            SealedRef { id: s.id.clone(), name_en: s.name_en.clone(), category: s.category.as_str().to_string() }
        });
        let new = self.new_sealed.values().map(|s| SealedRef {
            id: s.id.clone(),
            name_en: s.name_en.clone(),
            category: s.category.clone(),
        });
        refs.chain(new).collect()
    }

    /// Ajoute les scellés que seul Cardmarket connaît. Quand TCGplayer finit par avoir le même, sa fiche
    /// (image, code-barres) prend la suite et la collection suit.
    pub fn add_cardmarket_sealed(&mut self, found: &SealedMatches, today: NaiveDate) {
        let from_cardmarket: HashMap<i64, String> = self
            .sealed
            .iter()
            .chain(self.new_sealed.keys())
            .filter_map(|id| Some((cardmarket_id(id)?, id.clone())))
            .collect();
        for (id, product) in found.links.iter().filter(|(id, _)| cardmarket_id(id).is_none()) {
            let Some(double) = from_cardmarket.get(product) else { continue };
            self.sealed.remove(double);
            self.new_sealed.remove(double);
            self.moved_sealed.insert(double.clone(), id.clone());
        }
        for m in &found.missing {
            let id = m.catalog_id();
            let recent = m.added.is_some_and(|d| (today - d).num_days() < CARDMARKET_DELAY_DAYS);
            // Une fiche déjà ajoutée est refaite : son extension est parfois reconnue plus tard.
            let known = self.new_sealed.contains_key(&id);
            if !known && (recent || self.sealed.contains(&id) || self.moved_sealed.contains_key(&id)) {
                continue;
            }
            let name = if m.japanese { format!("{} (JP)", m.name.replace(" JP ", " ")) } else { m.name.clone() };
            self.new_sealed.insert(
                id.clone(),
                SealedUpdate {
                    id,
                    set_id: m.set_id.clone().filter(|s| self.sets.contains_key(s)),
                    name_fr: name.clone(),
                    name_en: name,
                    category: m.category.as_str().to_string(),
                    ean_barcode: None,
                    language: if m.japanese { "JP" } else { "FR" }.to_string(),
                },
            );
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cardmarket_sealed::MissingSealed;
    use crate::tcgplayer_cards::TcgField;
    use pricedex_domain::TcgGame;

    pub(super) fn set(id: &str, name: &str, date: &str) -> CardSet {
        CardSet {
            id: id.into(),
            game: TcgGame::Pokemon,
            code: id.trim_start_matches("pkmn-jp-").into(),
            name_fr: name.into(),
            name_en: name.into(),
            series: "Japon · Méga-Évolution (MEGA)".into(),
            total_cards: 2,
            release_date: date.parse().ok(),
        }
    }

    pub(super) fn card(id: &str, set_id: &str, number: &str, fr: &str, en: &str, image: Option<i64>) -> Card {
        Card {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: set_id.into(),
            number: number.into(),
            name_fr: fr.into(),
            name_en: en.into(),
            name_jp: None,
            rarity: "Japonaise".into(),
            illustrator: None,
            pokedex_number: None,
            default_finish: CardFinish::Normal,
            image_url: image.map(tcgplayer_image),
            visual_hash: None,
        }
    }

    pub(super) fn product(id: i64, name: &str, number: Option<&str>, rarity: &str) -> TcgProduct {
        let field = |name: &str, value: &str| TcgField { name: name.into(), value: value.into() };
        // Un scellé n'a ni rareté ni numéro.
        let mut extended_data: Vec<TcgField> = (!rarity.is_empty()).then(|| field("Rarity", rarity)).into_iter().collect();
        extended_data.extend(number.map(|n| field("Number", n)));
        TcgProduct { product_id: id, name: name.into(), extended_data }
    }

    pub(super) fn group(id: u64, name: &str, products: Vec<TcgProduct>) -> Group {
        Group {
            info: TcgcsvGroup {
                group_id: id,
                name: name.into(),
                published_on: Some("2027-01-15T00:00:00".into()),
            },
            products,
        }
    }

    pub(super) fn french_cards() -> Vec<Card> {
        let mut seel = card("pkmn-gym1-1", "pkmn-gym1", "1/132", "Otaria d'Ondine", "Misty's Seel", None);
        seel.pokedex_number = Some(86);
        let mut koffing = card("pkmn-base1-51", "pkmn-base1", "51/102", "Smogo", "Koffing", None);
        koffing.pokedex_number = Some(109);
        let mut plain = card("pkmn-base1-41", "pkmn-base1", "41/102", "Otaria", "Seel", None);
        plain.pokedex_number = Some(86);
        vec![seel, koffing, plain]
    }

    #[test]
    fn a_card_shown_with_the_image_of_another_is_corrected_once() {
        let cards = vec![
            card("pkmn-cel25cc-CC002", "pkmn-cel25cc", "CC002/25", "Dracaufeu", "Charizard", Some(250319)),
            card("pkmn-2018sm-fr-1", "pkmn-2018sm-fr", "1/40", "Feuillajou", "Feuillajou", Some(180450)),
            // Une bonne image arrivée entre-temps reste en place.
            card("pkmn-2018sm-fr-2", "pkmn-2018sm-fr", "2/40", "Croquine", "Croquine", Some(1)),
        ];
        let mut b = Builder::new(Vec::new(), cards, HashSet::new(), CatalogUpdate::default());
        b.fix_images();
        assert_eq!(b.cards["pkmn-cel25cc-CC002"].image_url, Some(tcgplayer_image(250320)));
        assert_eq!(b.cards["pkmn-2018sm-fr-1"].image_url, None);
        let update = b.finish();
        let images: Vec<_> = update.cards.iter().map(|c| (c.id.as_str(), c.image_url.clone())).collect();
        assert_eq!(images, [("pkmn-2018sm-fr-1", Some(String::new())), ("pkmn-cel25cc-CC002", Some(tcgplayer_image(250320)))]);
    }

    #[test]
    fn images_follow_their_host_to_its_new_address() {
        let on = |id: &str, url: &str| Card { image_url: Some(url.into()), ..card(id, "s", "1", "a", "a", None) };
        let cards = vec![
            on("a", "https://images.pokemontcg.io/swsh9tg/TG04.png"),
            on("b", "https://images.pokemontcg.io/sm75/18_hires.png"),
            on("c", "https://assets.tcgdex.net/fr/sm/sm7.5/18/high.webp"),
        ];
        let mut b = Builder::new(Vec::new(), cards, HashSet::new(), CatalogUpdate::default());
        b.fix_images();
        let images: Vec<_> = b.finish().cards.iter().map(|c| (c.id.clone(), c.image_url.clone().unwrap())).collect();
        assert_eq!(images, [
            ("a".into(), "https://images.scrydex.com/pokemon/swsh9tg-TG04/large".into()),
            ("b".into(), "https://images.scrydex.com/pokemon/sm75-18/large".to_string()),
        ]);
    }

    #[test]
    fn two_copies_of_a_japanese_set_become_one() {
        let mut cards = french_cards();
        cards.extend([
            card("pkmn-jp-ADV1-001", "pkmn-jp-ADV1", "001/55", "ドガース", "ドガース", Some(600001)),
            card("pkmn-jp-ADV1-002", "pkmn-jp-ADV1", "002/55", "カスミのパウワウ", "カスミのパウワウ", None),
            card("pkmn-jp-tcg-600001", "pkmn-jp-tcg700", "001/055", "Smogo", "Koffing", Some(600001)),
            card("pkmn-jp-tcg-600002", "pkmn-jp-tcg700", "002/055", "Otaria d'Ondine", "Misty's Seel", Some(600002)),
            card("pkmn-jp-tcg-600003", "pkmn-jp-tcg700", "056/055", "Rayquaza", "Rayquaza", Some(600003)),
        ]);
        let sets = vec![
            set("pkmn-jp-ADV1", "拡張パック", "2003-01-31"),
            set("pkmn-jp-tcg700", "ADV Expansion Pack", "2003-01-31"),
        ];
        let mut b = Builder::new(sets, cards, HashSet::new(), CatalogUpdate::default());
        let japan = [group(
            700,
            "ADV Expansion Pack",
            vec![
                product(600001, "Koffing", Some("001/055"), "Common"),
                product(600002, "Misty's Seel", Some("002/055"), "Rare"),
                product(600003, "Rayquaza", Some("056/055"), "Secret Rare"),
            ],
        )];
        b.read_tcgplayer(&japan, &[], &HashMap::new());
        let update = b.finish();

        assert_eq!(update.merged_sets["pkmn-jp-tcg700"], "pkmn-jp-ADV1");
        assert_eq!(update.merged_cards["pkmn-jp-tcg-600001"], "pkmn-jp-ADV1-001");
        assert_eq!(update.merged_cards["pkmn-jp-tcg-600002"], "pkmn-jp-ADV1-002");
        let of = |id: &str| update.cards.iter().find(|c| c.id == id).unwrap();
        assert_eq!(of("pkmn-jp-ADV1-001").name_fr.as_deref(), Some("Smogo"));
        assert_eq!(of("pkmn-jp-ADV1-002").name_en.as_deref(), Some("Misty's Seel"));
        // La carte que TCGdex n'avait pas change d'extension.
        assert_eq!(of("pkmn-jp-tcg-600003").set_id.as_deref(), Some("pkmn-jp-ADV1"));
        assert_eq!((update.sets.len(), update.sets[0].name_fr.as_str()), (1, "ADV Expansion Pack"));
        assert_eq!(update.sets[0].total_cards, 3);
        assert_eq!(update.rarities["Common"], ["pkmn-jp-ADV1-001"]);

        // Le lendemain, rien de neuf : même révision, l'app ne télécharge rien.
        let sets = vec![CardSet {
            total_cards: 3,
            ..set("pkmn-jp-ADV1", "ADV Expansion Pack", "2003-01-31")
        }];
        let mut after = french_cards();
        for (id, number, fr, en, p) in [
            ("pkmn-jp-ADV1-001", "001/55", "Smogo", "Koffing", 600001),
            ("pkmn-jp-ADV1-002", "002/55", "Otaria d'Ondine", "Misty's Seel", 600002),
            ("pkmn-jp-tcg-600003", "056/055", "Rayquaza", "Rayquaza", 600003),
        ] {
            let mut c = card(id, "pkmn-jp-ADV1", number, fr, en, Some(p));
            c.rarity = "Rare".into();
            after.push(c);
        }
        let mut b = Builder::new(sets, after, HashSet::new(), update.clone());
        b.read_tcgplayer(&japan, &[], &HashMap::new());
        assert_eq!(b.finish().revision, update.revision);
    }

    #[test]
    fn a_new_japanese_set_and_new_sealed_are_added_once() {
        let sets = vec![set("pkmn-jp-M7", "M7: Aura Seeker", "2026-11-27")];
        let sealed = HashSet::from(["pkmn-jp-sealed-700000".to_string()]);
        let mut b = Builder::new(sets, french_cards(), sealed, CatalogUpdate::default());
        let japan = [group(
            800,
            "M8: Nouvelle Lune",
            vec![
                product(700001, "Koffing ex - 081/080", Some("081/080"), "Double Rare"),
                product(700002, "Koffing", Some("001/080"), "Common"),
                product(700003, "Koffing (Poke Ball Pattern)", Some("001/080"), "Common"),
                product(700004, "M8 Booster Box", None, ""),
                product(700005, "Code Card - M8", None, "Code Card"),
                product(690000, "Old Promo Pack", None, ""),
            ],
        )];
        b.read_tcgplayer(&japan, &[], &HashMap::new());
        let update = b.finish();
        let ids: Vec<&str> = update.cards.iter().map(|c| c.id.as_str()).collect();
        assert_eq!(ids, ["pkmn-jp-tcg-700001", "pkmn-jp-tcg-700002"], "la version à motif n'est pas une carte à part");
        assert_eq!(update.cards[0].name_fr.as_deref(), Some("Smogo ex"));
        assert_eq!(update.cards[0].pokedex_number, Some(109));
        assert_eq!((update.sets[0].id.as_str(), update.sets[0].code.as_str()), ("pkmn-jp-tcg800", "M8"));
        assert_eq!(update.sets[0].release_date.as_deref(), Some("2027-01-15"));
        assert_eq!(update.sealed.len(), 1);
        assert_eq!((update.sealed[0].category.as_str(), update.sealed[0].name_fr.as_str()), ("booster_box", "M8 Display Boosters (JP)"));
    }

    fn sealed(id: &str, fr: &str, en: &str, category: SealedCategory) -> SealedProduct {
        SealedProduct {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: fr.into(),
            name_en: en.into(),
            category,
            ean_barcode: None,
            language: pricedex_domain::CardLanguage::Fr,
            msrp_eur_cents: None,
        }
    }

    fn named_set(id: &str, en: &str, fr: &str) -> CardSet {
        CardSet { name_fr: fr.into(), ..set(id, en, "2025-05-30") }
    }

    #[test]
    fn sealed_products_get_a_french_name() {
        let sets = [
            named_set("pkmn-sv10", "Destined Rivals", "Rivalités Destinées"),
            named_set("pkmn-ex8", "Deoxys", "EX Deoxys"),
            named_set("pkmn-ex1", "Ruby & Sapphire", "EX Rubis & Saphir"),
            named_set("pkmn-dp2", "Mysterious Treasures", "Trésors Mystérieux"),
        ];
        let sets: Vec<&CardSet> = sets.iter().collect();
        for (en, own, fr) in [
            ("Destined Rivals Booster Box", None, "Rivalités Destinées Display Boosters"),
            ("Destined Rivals: Togekiss 3-Pack Blister", None, "Rivalités Destinées: Togekiss Tripack 3 Boosters"),
            ("EX Ruby & Sapphire Booster", None, "EX Rubis & Saphir Booster"),
            // Le Pokémon garde son nom, l'extension prend le sien.
            ("Deoxys Booster", Some("pkmn-ex8"), "EX Deoxys Booster"),
            ("V Battle Deck: Zeraora vs. Deoxys", None, "V Deck Combat: Zeraora vs. Deoxys"),
            ("Destined Rivals & Mysterious Treasures Bundle", None, "Rivalités Destinées & Trésors Mystérieux Bundle"),
        ] {
            assert_eq!(sealed_french_name(en, own, &sets), fr);
        }
        for (fr, en, right) in [
            ("League Deck Combats [Set of 2]", "League Battle Decks [Set of 2]", "League Decks Combat [Set of 2]"),
            ("Team Plasma Tin [EX Deoxys EX]", "Team Plasma Tin [Deoxys EX]", "Team Plasma Tin [Deoxys EX]"),
            ("EX EX Deoxys Booster", "EX Deoxys Booster Pack", "EX Deoxys Booster"),
            ("Rivalités Destinées Booster", "Destined Rivals Booster Pack", "Rivalités Destinées Booster"),
        ] {
            assert_eq!(repaired_french_name(fr, en, &sets), right);
        }
    }

    #[test]
    fn cardmarket_fills_in_what_tcgplayer_does_not_sell() {
        let today = |day: u32| NaiveDate::from_ymd_opt(2026, 12, day).unwrap();
        let missing = |product: i64, name: &str, added: Option<NaiveDate>| MissingSealed {
            product,
            name: name.into(),
            category: SealedCategory::Tin,
            set_id: Some("pkmn-sv10".into()),
            japanese: false,
            added,
        };
        let shipped = [
            sealed("pkmn-sealed-1", "Rivalités Destinées Booster", "Destined Rivals Booster Pack", SealedCategory::Tin),
            sealed("pkmn-sealed-2", "Oddish Tin", "Oddish Tin", SealedCategory::Tin),
        ];
        let sets = || vec![named_set("pkmn-sv10", "Destined Rivals", "Rivalités Destinées")];
        let ids = |list: &[SealedProduct]| list.iter().map(|s| s.id.clone()).collect::<HashSet<_>>();

        let mut b = Builder::new(sets(), Vec::new(), ids(&shipped), CatalogUpdate::default());
        b.correct_sealed(&shipped);
        let found = SealedMatches {
            missing: vec![
                missing(500, "Destined Rivals: Mystery Tin", Some(today(1) - chrono::Days::new(60))),
                missing(501, "Destined Rivals: Tout Neuf Tin", Some(today(1))),
            ],
            ..Default::default()
        };
        b.add_cardmarket_sealed(&found, today(20));
        let first = b.finish();
        let rows: Vec<(&str, &str, &str)> =
            first.sealed.iter().map(|s| (s.id.as_str(), s.name_fr.as_str(), s.category.as_str())).collect();
        assert_eq!(
            rows,
            [
                ("pkmn-sealed-1", "Rivalités Destinées Booster", "blister"),
                ("pkmn-sealed-cm500", "Rivalités Destinées: Mystery Tin", "tin"),
            ],
            "la fiche récente attend, le temps que TCGplayer ait la sienne",
        );

        // Le lendemain, le même contenu donne la même révision.
        let mut known = shipped.to_vec();
        known.push(sealed("pkmn-sealed-cm500", "Rivalités Destinées: Mystery Tin", "Destined Rivals: Mystery Tin", SealedCategory::Tin));
        let mut b = Builder::new(sets(), Vec::new(), ids(&known), first.clone());
        b.correct_sealed(&shipped);
        b.add_cardmarket_sealed(&found, today(21));
        assert_eq!(b.finish().revision, first.revision);

        // TCGplayer finit par vendre le même produit : une seule fiche, la collection suit.
        let mut b = Builder::new(sets(), Vec::new(), ids(&known), first);
        b.correct_sealed(&shipped);
        let same = SealedMatches { links: BTreeMap::from([("pkmn-sealed-2".into(), 500)]), ..Default::default() };
        b.add_cardmarket_sealed(&same, today(22));
        let update = b.finish();
        assert_eq!(update.sealed.len(), 1);
        assert_eq!(update.moved_sealed, BTreeMap::from([("pkmn-sealed-cm500".into(), "pkmn-sealed-2".into())]));
    }

    #[test]
    fn names_are_cleaned_and_translated() {
        assert_eq!(clean_card_name("Snivy - 113/M-P (30th Celebration)"), "Snivy (30th Celebration)");
        assert_eq!(clean_card_name("Friends in Paldea - 174/187"), "Friends in Paldea");
        assert_eq!(clean_card_name("Dragonite V- 049/071"), "Dragonite V");
        assert!(is_readable("Célébi et Florizarre GX") && !is_readable("Nのゾロアークex"));

        let cards = french_cards();
        let t = Translator::new(&cards);
        assert_eq!(t.french("Koffing (Staff)"), "Smogo (Staff)");
        assert_eq!(t.french("Koffing VMAX"), "Smogo VMAX");
        assert_eq!(t.french("Inconnu au bataillon"), "Inconnu au bataillon");
        assert_eq!(t.french("Misty's Koffing"), "Smogo d'Ondine", "la tournure vient d'une autre carte d'Ondine");
        assert_eq!(t.french("Clair's Koffing"), "Smogo de Sandra");
        assert_eq!(t.french("Misty's Wrath"), "Misty's Wrath", "pas un Pokémon");
        assert_eq!(t.french("Basic Fighting Energy (Staff)"), "Énergie Combat de base (Staff)");
        assert_eq!(t.species("Dark Koffing"), Some(109));
        assert_eq!(t.species("Energy Loto"), None);
    }

    #[test]
    fn sealed_products_are_told_from_cards() {
        use SealedCategory::*;
        let cases = [
            ("Pitch Black Booster Box Case", Some(Case)),
            ("Mega Evolution Elite Trainer Box", Some(EliteTrainerBox)),
            ("Pitch Black Booster Bundle", Some(BoosterBundle)),
            ("Vivid Voltage Premium Checklane Blister [Luxray Line]", Some(Blister)),
            ("Wonderful Waters Mini Tin Display", Some(Tin)),
            ("Destined Rivals Sleeved Booster Pack", Some(Blister)),
            ("League Battle Deck Display [Mega Greninja ex]", Some(CollectionBox)),
            ("V Battle Decks [Set of 2]", Some(CollectionBox)),
            ("30th Celebration Ultra-Premium Collection Set [Day & Night]", Some(CollectionBox)),
            ("Paradise Resort (World Championships 2026)", None),
            ("Code Card - White Flare Booster Pack", None),
        ];
        for (name, expected) in cases {
            assert_eq!(sealed_category(name), expected, "{name}");
        }
    }

    #[test]
    fn tcgdex_completes_a_recent_set_without_undoing_our_names() {
        let mut ours = card("pkmn-me07-1", "pkmn-me07", "1/90", "Smogo", "Koffing", None);
        ours.rarity = "Commune".into();
        let waiting = card("pkmn-me07-2", "pkmn-me07", "2/90", "Weezing", "Weezing", None);
        let mut b = Builder::new(
            vec![set("pkmn-me07", "New Dawn", "2027-02-01")],
            vec![ours, waiting],
            HashSet::new(),
            CatalogUpdate::default(),
        );
        assert!(b.wants_details("pkmn-me07-2") && !b.wants_details("pkmn-me07-1") && b.wants_details("pkmn-me07-3"));
        let mut theirs = set("pkmn-me07", "Aube Nouvelle", "2027-02-01");
        theirs.name_en = "New Dawn".into();
        let mut known = card("pkmn-me07-1", "pkmn-me07", "1/90", "Koffing", "Koffing", None);
        known.illustrator = Some("5ban".into());
        let mut translated = card("pkmn-me07-2", "pkmn-me07", "2/90", "Smogogo", "Weezing", None);
        translated.rarity = "Rare".into();
        let fresh = card("pkmn-me07-3", "pkmn-me07", "3/90", "Abo", "Ekans", Some(7));
        b.read_tcgdex_set(theirs, vec![known, translated, fresh]);
        assert_eq!(b.cards["pkmn-me07-1"].name_fr, "Smogo");
        assert_eq!(b.sets["pkmn-me07"].name_fr, "Aube Nouvelle");
        assert_eq!(b.without_signature(|_| false).len(), 1, "seule la carte qui a une image");
        b.put_signature("pkmn-me07-3", "7f".into(), Some("abcd".into()));
        assert!(b.without_signature(|_| false).is_empty());
        let update = b.finish();
        let fr: Vec<_> = update.cards.iter().map(|c| (c.id.as_str(), c.name_fr.as_deref())).collect();
        assert_eq!(fr, [("pkmn-me07-1", None), ("pkmn-me07-2", Some("Smogogo")), ("pkmn-me07-3", Some("Abo"))]);
        assert_eq!(update.rarities["Rare"], ["pkmn-me07-2"]);
        assert_eq!(update.cards[2].signature.as_deref(), Some("7f"));
    }
}
