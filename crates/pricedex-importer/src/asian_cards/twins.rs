//! Relie chaque carte coréenne ou chinoise à notre carte japonaise de même dessin.
//!
//! Les Pokémon gardent leur numéro d'un pays à l'autre. Les Dresseurs et les Énergies, non : la Corée les
//! range par ordre alphabétique. On les reconnaît à leur nom, dans une table relue à la main.

use std::cmp::Reverse;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::LazyLock;

use chrono::NaiveDate;
use pricedex_db::features::species_name;
use pricedex_domain::{language_prefix, Card, CardLanguage, CardSet};

use super::{leading_number, printed_rarity, trainer_key, Kind, OpenCard};
use crate::catalog_builder::{is_unknown_rarity, Translator};

/// Ce qu'une carte étrangère a de commun avec une de nos cartes japonaises.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Likeness {
    /// La même carte du même produit.
    Printing,
    /// Même dessin, dans un autre produit du même genre.
    Face,
    /// Même dessin, mais l'une est promotionnelle ou plus rare que l'autre : seul le nom est commun.
    Name,
}

#[derive(Debug, Clone, Copy)]
pub(super) struct Twin<'a> {
    pub card: &'a Card,
    pub likeness: Likeness,
}

/// Noms japonais et anglais d'un Dresseur ou d'une Énergie spéciale.
#[derive(Debug, Clone, Copy)]
pub(super) struct Trainer {
    japanese: &'static str,
    pub english: &'static str,
}

/// (langue, nom d'origine sans espace) → noms.
static TRAINERS: LazyLock<HashMap<(&str, &str), Trainer>> = LazyLock::new(|| {
    let lines = include_str!("../../data/asian_trainers.tsv").lines();
    lines
        .filter_map(|line| {
            let mut cells = line.split('\t');
            let key = (cells.next()?, cells.next()?);
            Some((key, Trainer { japanese: cells.next()?, english: cells.next()? }))
        })
        .collect()
});

pub(super) fn trainer(language: CardLanguage, name: &str) -> Option<Trainer> {
    TRAINERS.get(&(language.as_str(), trainer_key(name).as_str())).copied()
}

/// Énergie de base d'après son nom : « 기본 물 에너지 », « 基本【水】能量 » → « Basic Water Energy ».
pub(super) fn basic_energy(name: &str) -> Option<String> {
    const TYPES: [(&str, &str); 19] = [
        ("풀", "Grass"),
        ("불꽃", "Fire"),
        ("물", "Water"),
        ("번개", "Lightning"),
        ("초", "Psychic"),
        ("격투", "Fighting"),
        ("악", "Darkness"),
        ("강철", "Metal"),
        ("페어리", "Fairy"),
        ("草", "Grass"),
        ("火", "Fire"),
        ("炎", "Fire"),
        ("水", "Water"),
        ("雷", "Lightning"),
        ("超", "Psychic"),
        ("鬥", "Fighting"),
        ("惡", "Darkness"),
        ("鋼", "Metal"),
        ("妖", "Fairy"),
    ];
    TYPES.iter().find(|(word, _)| name.contains(word)).map(|(_, kind)| format!("Basic {kind} Energy"))
}

/// Notre carte, son espèce, et la même carte dans le catalogue libre japonais quand il l'a.
struct Known<'a> {
    card: &'a Card,
    species: Option<u32>,
    open: Option<&'a OpenCard>,
}

pub(super) struct OurSet<'a> {
    pub set: &'a CardSet,
    cards: BTreeMap<u32, Known<'a>>,
    /// Codes que le catalogue libre lui donne, en majuscules.
    codes: HashSet<String>,
}

/// Deux cartes japonaises à un même numéro : l'une est une reverse miroir, on garde la normale.
fn plainest<'a>(a: &'a Card, b: &'a Card) -> &'a Card {
    let rank = |c: &'a Card| (c.name_en.contains(" ("), c.name_en.len(), &c.id);
    if rank(a) <= rank(b) {
        a
    } else {
        b
    }
}

impl OurSet<'_> {
    /// Secrète : son numéro dépasse le total imprimé.
    fn is_secret(&self, number: u32) -> bool {
        let total = |known: &Known| leading_number(known.card.number.split_once('/')?.1);
        self.cards.get(&number).and_then(total).is_some_and(|total| number > total)
    }
}

/// Nos cartes japonaises, rangées pour y retrouver celles des autres pays.
pub struct Japan<'a> {
    /// La plus ancienne d'abord.
    sets: Vec<OurSet<'a>>,
    /// Dessin → nos cartes qui le portent, la plus ancienne d'abord.
    faces: HashMap<&'a str, Vec<(&'a Card, &'a OpenCard)>>,
    /// Extensions promotionnelles.
    promos: HashSet<&'a str>,
    /// Codes des extensions japonaises du catalogue libre, en majuscules.
    pub(super) codes: HashSet<String>,
    pub(super) translator: Translator,
    /// Nom anglais de chaque espèce.
    pub(super) species: HashMap<u32, String>,
}

impl<'a> Japan<'a> {
    /// `cards` et `sets` : tout notre catalogue. `open` : les cartes japonaises du catalogue libre.
    pub fn new(cards: &'a [Card], sets: &'a [CardSet], open: &'a [OpenCard]) -> Self {
        let prefix = language_prefix(CardLanguage::Jp).unwrap_or_default();
        let translator = Translator::new(cards);
        let mut by_set: HashMap<&str, BTreeMap<u32, Known<'a>>> = HashMap::new();
        for card in cards.iter().filter(|c| c.set_id.starts_with(prefix)) {
            if let Some(number) = leading_number(&card.number) {
                let new = Known { card, species: None, open: None };
                let kept = by_set.entry(&card.set_id).or_default().entry(number).or_insert(new);
                kept.card = plainest(kept.card, card);
            }
        }
        for known in by_set.values_mut().flat_map(BTreeMap::values_mut) {
            known.species = known.card.pokedex_number.or_else(|| translator.species(&known.card.name_en));
        }
        let mut ours: Vec<OurSet> = sets
            .iter()
            .filter_map(|set| Some(OurSet { set, cards: by_set.remove(set.id.as_str())?, codes: HashSet::new() }))
            .collect();
        ours.sort_by_key(|s| (s.set.release_date.unwrap_or(NaiveDate::MAX), s.set.id.as_str()));
        let mut prints: BTreeMap<u32, Vec<&str>> = BTreeMap::new();
        for card in cards {
            if let Some(species) = card.pokedex_number {
                prints.entry(species).or_default().push(&card.name_en);
            }
        }
        let is_promo = |s: &&CardSet| s.code.ends_with("-P") || s.name_en.contains("Promo");
        let mut japan = Self {
            sets: ours,
            faces: HashMap::new(),
            promos: sets.iter().filter(is_promo).map(|s| s.id.as_str()).collect(),
            codes: open.iter().map(|c| c.set_name.to_uppercase()).collect(),
            translator,
            species: prints.into_iter().filter_map(|(n, names)| Some((n, species_name(names.into_iter())?))).collect(),
        };
        japan.read_open(open);
        japan
    }

    /// Retrouve nos cartes dans le catalogue libre japonais.
    fn read_open(&mut self, open: &'a [OpenCard]) {
        let mut groups: BTreeMap<&str, Vec<&OpenCard>> = BTreeMap::new();
        for card in open {
            groups.entry(&card.set_name).or_default().push(card);
        }
        let with_code = self.sets.iter().enumerate().filter(|(_, s)| s.set.code.len() > 2);
        let by_code: HashMap<String, usize> = with_code.map(|(rank, s)| (s.set.code.to_uppercase(), rank)).collect();
        let mut found: Vec<(usize, &str)> = Vec::new();
        for (code, group) in &groups {
            let same_code = by_code.get(&code.to_uppercase()).copied();
            if let Some(rank) = self.same_numbering(group).or(same_code) {
                found.push((rank, code));
            }
        }
        for (rank, code) in found {
            let ours = &mut self.sets[rank];
            ours.codes.insert(code.to_uppercase());
            for card in &groups[code] {
                let Some(known) = leading_number(&card.number).and_then(|n| ours.cards.get_mut(&n)) else { continue };
                let same = card.species().zip(known.species).is_none_or(|(a, b)| a == b);
                if same && known.open.is_none() {
                    known.open = Some(card);
                    known.species = known.species.or(card.species());
                    if !card.face.is_empty() {
                        self.faces.entry(&card.face).or_default().push((known.card, card));
                    }
                }
            }
        }
        let rank: HashMap<&str, usize> = self.sets.iter().enumerate().map(|(i, s)| (s.set.id.as_str(), i)).collect();
        for known in self.faces.values_mut() {
            known.sort_by_key(|(c, _)| (rank[c.set_id.as_str()], c.id.as_str()));
        }
    }

    /// Notre extension qui a les mêmes espèces aux mêmes numéros. Les codes ne suffisent pas : ils changent
    /// d'un pays à l'autre, et beaucoup de nos extensions japonaises n'en ont pas.
    fn same_numbering(&self, theirs: &[&OpenCard]) -> Option<usize> {
        let mut numbering: BTreeMap<u32, Option<u32>> = BTreeMap::new();
        for card in theirs {
            if let Some(number) = leading_number(&card.number) {
                let known = numbering.entry(number).or_default();
                *known = known.or(card.species());
            }
        }
        let score = |ours: &OurSet| {
            let (mut same, mut different, mut one_sided) = (0, 0, 0);
            for (number, species) in &numbering {
                let Some(known) = ours.cards.get(number) else { continue };
                match (species, known.species) {
                    (Some(a), Some(b)) if *a == b => same += 1,
                    (Some(_), Some(_)) => different += 1,
                    (None, None) => {}
                    _ => one_sided += 1,
                }
            }
            let alike = same >= 3 && same >= 4 * different && same >= one_sided;
            alike.then(|| (same, Reverse(different + one_sided), Reverse(ours.cards.len().abs_diff(numbering.len()))))
        };
        // À égalité, la plus ancienne.
        let scores = self.sets.iter().enumerate().filter_map(|(rank, s)| Some((score(s)?, Reverse(rank))));
        scores.max().map(|(_, Reverse(rank))| rank)
    }

    /// Notre extension équivalente et la jumelle de chaque carte, pour l'extension étrangère `code`.
    pub(super) fn twins(
        &self,
        language: CardLanguage,
        code: &str,
        cards: &[&OpenCard],
    ) -> (Option<&'a CardSet>, Vec<Option<Twin<'a>>>) {
        // Chaque pays numérote ses cartes promotionnelles à sa façon.
        let promo = code.ends_with("-P");
        let aligned = self.same_numbering(cards).filter(|_| !promo).map(|rank| &self.sets[rank]);
        let by_code = || self.sets.iter().find(|s| !promo && s.codes.contains(&code.to_uppercase()));
        let ours = aligned.or_else(by_code);
        let mut twins: Vec<Option<Twin>> = cards
            .iter()
            .map(|card| {
                if card.kind() != Kind::Pokemon {
                    return None;
                }
                self.by_number(card, aligned).or_else(|| self.by_face(card, ours, promo))
            })
            .collect();
        if let Some(ours) = ours {
            for (at, card) in same_trainers(language, cards, ours) {
                twins[at] = Some(Twin { card, likeness: Likeness::Printing });
            }
        }
        (ours.map(|o| o.set), twins)
    }

    /// Le Pokémon de même numéro, si c'est bien la même espèce et que son dessin n'est pas à un autre numéro.
    fn by_number(&self, card: &OpenCard, ours: Option<&OurSet<'a>>) -> Option<Twin<'a>> {
        let ours = ours?;
        let number = leading_number(&card.number)?;
        let same = ours.cards.get(&number)?;
        let elsewhere = || {
            let known = self.faces.get(card.face.as_str())?;
            Some(known.iter().find(|(c, _)| c.set_id == ours.set.id)?.0)
        };
        let compatible = card.species().zip(same.species).is_none_or(|(a, b)| a == b);
        let moved = same.open.filter(|open| open.face != card.face).and_then(|_| elsewhere());
        let twin = moved.or(compatible.then_some(same.card))?;
        Some(Twin { card: twin, likeness: Likeness::Printing })
    }

    /// Notre carte de même dessin, dans l'extension `ours` d'abord.
    fn by_face(&self, card: &OpenCard, ours: Option<&OurSet<'a>>, promo: bool) -> Option<Twin<'a>> {
        let known = self.faces.get(card.face.as_str())?;
        let here = |c: &Card| ours.is_some_and(|o| o.set.id == c.set_id);
        if let Some((card, _)) = known.iter().find(|(c, open)| here(c) && open.is_secret() == card.is_secret()) {
            return Some(Twin { card, likeness: Likeness::Printing });
        }
        let same_kind = |(ours, open): &&(&'a Card, &'a OpenCard)| {
            open.is_secret() == card.is_secret()
                && promo == self.promos.contains(ours.set_id.as_str())
                && printed_rarity(&card.rarity)
                    .is_none_or(|r| is_unknown_rarity(&ours.rarity) || ours.rarity.replace("Holo ", "") == r)
        };
        let twin = known.iter().find(same_kind);
        let likeness = if twin.is_some() { Likeness::Face } else { Likeness::Name };
        Some(Twin { card: twin.or(known.first())?.0, likeness })
    }
}

/// Nom d'un Dresseur ou d'une Énergie dans notre catalogue, et s'il est secret.
type Title = (String, bool);

/// Les Dresseurs et les Énergies de même nom, dans l'ordre des numéros.
fn same_trainers<'a>(language: CardLanguage, cards: &[&OpenCard], ours: &OurSet<'a>) -> Vec<(usize, &'a Card)> {
    let plain = |name: &str| name.trim_start_matches("Basic ").to_string();
    let mut free: HashMap<Title, Vec<&'a Card>> = HashMap::new();
    for (number, Known { card, open, .. }) in &ours.cards {
        let secret = ours.is_secret(*number);
        // Le nom japonais est constant ; l'anglais change parfois d'une extension à l'autre.
        if let Some(open) = open.filter(|o| o.kind() != Kind::Pokemon && o.kind() != Kind::BasicEnergy) {
            free.entry((trainer_key(&open.name), secret)).or_default().push(card);
        } else {
            free.entry((plain(super::without_foreign_note(&card.name_en)), secret)).or_default().push(card);
        }
    }
    let mut theirs: Vec<(usize, u32)> =
        cards.iter().enumerate().filter_map(|(at, c)| Some((at, leading_number(&c.number)?))).collect();
    theirs.sort_by_key(|(_, number)| *number);
    let mut found = Vec::new();
    let mut last: HashMap<Title, (u32, &Card)> = HashMap::new();
    for (at, number) in theirs {
        let card = cards[at];
        let titles = match card.kind() {
            Kind::Pokemon => continue,
            Kind::BasicEnergy => basic_energy(&card.name).map(|e| vec![plain(&e)]),
            _ => trainer(language, &card.name).map(|t| vec![t.japanese.to_string(), t.english.to_string()]),
        };
        for title in titles.unwrap_or_default() {
            let title = (title, card.is_secret());
            // Même numéro et même nom : une reverse de la carte précédente.
            if let Some((_, same)) = last.get(&title).filter(|(n, _)| *n == number) {
                found.push((at, *same));
                break;
            }
            let Some(rest) = free.get_mut(&title).filter(|rest| !rest.is_empty()) else { continue };
            let same = rest.remove(0);
            last.insert(title, (number, same));
            found.push((at, same));
            break;
        }
    }
    found
}
