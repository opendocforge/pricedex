//! Versions d'une carte que Cardmarket range à part : reverses à motif (Poké Ball, Master Ball…) et
//! réimpressions « Prize Pack ».
//!
//! Les reverses à motif d'une extension ont leurs fiches dans une deuxième extension, sans nom et sans
//! dire quel motif porte chaque fiche : deux « Pikachu [Gnaw] » s'y suivent. C'est le prix qui les
//! départage : la Master Ball, bien plus rare, est toujours la plus chère des deux.

use std::collections::{BTreeMap, HashMap};

use chrono::NaiveDate;
use pricedex_domain::CardFinish;

use crate::card_match::comparable_name;
use crate::market_sources::CmProduct;
use crate::tcgplayer_cards::short_number;

/// Extension du catalogue → extension Cardmarket de ses reverses à motif.
const PATTERN_EXPANSIONS: [(&str, i64); 9] = [
    ("pkmn-sv08.5", 6009),
    ("pkmn-sv10.5b", 6197),
    ("pkmn-sv10.5w", 6198),
    ("pkmn-me02.5", 6455),
    ("pkmn-jp-SV2a", 6219),
    ("pkmn-jp-SV8a", 6220),
    ("pkmn-jp-SV11B", 6222),
    ("pkmn-jp-SV11W", 6223),
    ("pkmn-jp-M2a", 6409),
];

pub fn pattern_expansion(set_id: &str) -> Option<i64> {
    PATTERN_EXPANSIONS.iter().find(|(set, _)| *set == set_id).map(|(_, x)| *x)
}

/// Reverse à motif ; la reverse ordinaire n'en est pas une.
pub fn is_pattern(finish: CardFinish) -> bool {
    use CardFinish::*;
    matches!(finish, PokeBall | MasterBall | EnergySymbol | FriendBall | LoveBall | QuickBall | DuskBall | TeamRocket)
}

/// Carte imprimée en une ou deux reverses rangées à part.
pub struct PatternCard<'a> {
    pub id: &'a str,
    pub number: &'a str,
    /// Nom de sa fiche Cardmarket, attaques comprises : ses versions portent le même.
    pub product_name: &'a str,
    /// Prix américain de chaque version, en centimes ; 0 si aucun n'est connu.
    pub versions: Vec<(CardFinish, i64)>,
}

/// Écart à partir duquel l'une des deux fiches est nettement la plus chère.
const CLEAR_GAP: f64 = 1.5;

fn gap(a: i64, b: i64) -> f64 {
    a.max(b) as f64 / a.min(b).max(1) as f64
}

/// La moins chère puis la plus chère de deux versions, quand on le sait.
fn cheaper_first(a: (CardFinish, i64), b: (CardFinish, i64)) -> Option<[CardFinish; 2]> {
    if a.0 == CardFinish::MasterBall {
        return Some([b.0, a.0]);
    }
    if b.0 == CardFinish::MasterBall {
        return Some([a.0, b.0]);
    }
    let known = a.1 > 0 && b.1 > 0 && gap(a.1, b.1) >= CLEAR_GAP;
    known.then_some(if a.1 < b.1 { [a.0, b.0] } else { [b.0, a.0] })
}

/// Cote de deux versions à partir de celles des deux fiches. `None` : rien ne dit laquelle est laquelle.
fn split(versions: [(CardFinish, i64); 2], quotes: [i64; 2]) -> Option<[(CardFinish, i64); 2]> {
    let (low, high) = (quotes[0].min(quotes[1]), quotes[0].max(quotes[1]));
    if gap(low, high) < CLEAR_GAP {
        // Presque le même prix : le milieu vaut pour les deux.
        let middle = ((low as f64) * (high as f64)).sqrt().round() as i64;
        return Some([(versions[0].0, middle), (versions[1].0, middle)]);
    }
    let [cheap, dear] = cheaper_first(versions[0], versions[1])?;
    Some([(cheap, low), (dear, high)])
}

/// Cote de chaque version à motif, en centimes d'euro, par carte. `quote` donne celle d'une fiche, et
/// `None` pour une fiche sans prix ou qui n'est pas une reverse (promo tamponnée du même nom).
pub fn pattern_quotes<'a>(
    cards: Vec<PatternCard<'a>>,
    products: &[&CmProduct],
    quote: impl Fn(i64) -> Option<i64>,
) -> HashMap<&'a str, BTreeMap<CardFinish, i64>> {
    let mut priced: HashMap<&str, Vec<(i64, i64)>> = HashMap::new();
    for p in products {
        if let Some(cents) = quote(p.id_product) {
            priced.entry(p.name.as_str()).or_default().push((p.id_product, cents));
        }
    }
    let mut by_name: BTreeMap<&str, Vec<PatternCard<'a>>> = BTreeMap::new();
    for c in cards.into_iter().filter(|c| !c.versions.is_empty()) {
        by_name.entry(c.product_name).or_default().push(c);
    }
    let mut out: HashMap<&str, BTreeMap<CardFinish, i64>> = HashMap::new();
    for (name, mut same) in by_name {
        let Some(found) = priced.get_mut(name) else { continue };
        found.sort_unstable();
        same.sort_by_key(|c| short_number(c.number).parse::<u32>().unwrap_or(u32::MAX));
        let each = same[0].versions.len();
        // Quatre cartes du même nom en une seule version : leurs fiches suivent l'ordre des numéros. En
        // deux versions, l'ordre des huit fiches n'est plus sûr.
        let even = same.iter().all(|c| c.versions.len() == each) && found.len() == same.len() * each;
        if !even || (each == 2 && same.len() > 1) {
            continue;
        }
        for (card, own) in same.iter().zip(found.chunks(each)) {
            let quotes = match (card.versions.as_slice(), own) {
                ([only], [(_, cents)]) => vec![(only.0, *cents)],
                ([a, b], [(_, x), (_, y)]) => split([*a, *b], [*x, *y]).map(Vec::from).unwrap_or_default(),
                _ => Vec::new(),
            };
            out.entry(card.id).or_default().extend(quotes);
        }
    }
    out
}

// ---------------------------------------------------------------------------------------------
// Prize Pack
// ---------------------------------------------------------------------------------------------

/// Carte d'une série « Prize Pack » : la réimpression, avec le logo « Play! Pokémon », d'une carte d'une
/// autre extension, au même numéro.
pub struct Reprint<'a> {
    pub id: &'a str,
    pub number: &'a str,
    pub name: &'a str,
}

/// Carte d'une extension ordinaire, avec sa fiche Cardmarket.
pub struct Original<'a> {
    pub number: &'a str,
    pub name: &'a str,
    pub product_name: &'a str,
    pub released: Option<NaiveDate>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PrizeProduct {
    pub product: i64,
    /// Fiche de la version « Cosmos Holo » de la même carte.
    pub holo: Option<i64>,
}

/// Fiches des séries « Prize Pack », dans l'ordre de sortie : ce sont les boosters qui disent quelle
/// extension est une série.
pub fn prize_series<'a>(sealed: &[CmProduct], singles: &'a [CmProduct]) -> Vec<Vec<&'a CmProduct>> {
    let mut series: BTreeMap<i64, Vec<&CmProduct>> = sealed
        .iter()
        .filter(|p| p.name.contains("Prize Pack Series") && p.name.ends_with("Booster"))
        .map(|p| (p.id_expansion, Vec::new()))
        .collect();
    for p in singles {
        if let Some(list) = series.get_mut(&p.id_expansion) {
            list.push(p);
        }
    }
    let mut out: Vec<Vec<&CmProduct>> = series.into_values().filter(|l| !l.is_empty()).collect();
    out.iter_mut().for_each(|l| l.sort_by_key(|p| p.id_product));
    out
}

/// Date de sortie approchée d'une série : la création de la fiche du milieu.
fn opened(series: &[&CmProduct]) -> Option<NaiveDate> {
    let mut days: Vec<NaiveDate> = series
        .iter()
        .filter_map(|p| NaiveDate::parse_from_str(p.date_added.as_deref()?.get(..10)?, "%Y-%m-%d").ok())
        .collect();
    days.sort_unstable();
    days.get(days.len() / 2).copied()
}

/// Fiches d'une série par nom exact, dans l'ordre de leur création.
struct Series<'a> {
    opened: Option<NaiveDate>,
    products: HashMap<&'a str, Vec<i64>>,
}

/// « 056/202 » et « 56/202 » → `56/202` ; le total écarte les cartes du même numéro d'autres extensions.
fn printed(number: &str) -> (String, String) {
    let total = number.split_once('/').map_or("", |(_, t)| t).trim_start_matches('0');
    // Les promos portent un total chez TCGdex (« SWSH149/307 ») et n'en ont pas sur la carte.
    let promo = number.starts_with(|c: char| c.is_ascii_alphabetic()) && !total.contains(|c: char| c.is_ascii_alphabetic());
    (short_number(number), if promo { String::new() } else { total.to_uppercase() })
}

/// « Boss's Orders [Lysandre] - 058/072 (Cosmos Holo) » : nom comparable.
fn reprint_name(name: &str) -> Option<String> {
    // « Leafeon VSTAR - SWSH195 », « Basic Fire Energy - 002 » : numéro sans total.
    let cut = name.rsplit_once(" - ").filter(|(_, tail)| tail.chars().any(|c| c.is_ascii_digit()));
    comparable_name(cut.map_or(name, |(head, _)| head))
}

/// « Grass Energy (Prize Pack Series 1) » : la série, quand le nom la donne.
fn named_series(name: &str) -> Option<usize> {
    let tail = name.split_once("Series ").filter(|(head, _)| head.contains('('))?.1;
    tail.split(|c: char| !c.is_ascii_digit()).next()?.parse().ok()
}

/// Énergie de base : elle revient dans chaque série sous le même nom.
fn is_basic_energy(name: &str) -> bool {
    let types = ["grass", "fire", "water", "lightning", "psychic", "fighting", "darkness", "metal", "fairy"];
    name.strip_suffix(" energy").is_some_and(|t| types.contains(&t))
}

/// Fiche de chaque réimpression. Une carte présente dans plusieurs séries prend la première : rien, sur
/// la carte, ne dit de quelle série elle vient.
pub fn prize_products<'a>(
    reprints: &[Reprint<'a>],
    originals: &[Original],
    series: &[Vec<&CmProduct>],
) -> HashMap<&'a str, PrizeProduct> {
    let mut named: HashMap<((String, String), String), Vec<&Original>> = HashMap::new();
    for o in originals {
        if let Some(name) = comparable_name(o.name) {
            named.entry((printed(o.number), name)).or_default().push(o);
        }
    }
    let mut in_series: Vec<Series> = Vec::new();
    let mut by_name: HashMap<String, Vec<&str>> = HashMap::new();
    for list in series {
        let mut products: HashMap<&str, Vec<i64>> = HashMap::new();
        for p in list {
            products.entry(p.name.as_str()).or_default().push(p.id_product);
            if let Some(name) = comparable_name(&p.name) {
                let names = by_name.entry(name).or_default();
                if !names.contains(&p.name.as_str()) {
                    names.push(&p.name);
                }
            }
        }
        in_series.push(Series { opened: opened(list), products });
    }

    // Nom exact de la fiche et date de sortie de la carte d'origine.
    type Wanted<'n> = (&'n str, Option<NaiveDate>);
    let wanted: Vec<Option<Wanted>> = reprints
        .iter()
        .map(|r| {
            let name = reprint_name(r.name)?;
            // Les deux fiches d'une énergie ne sont pas dans un ordre sûr.
            if is_basic_energy(&name) && (r.name.contains("Cosmos Holo") || named_series(r.name).is_none()) {
                return None;
            }
            if let Some(series) = named_series(r.name) {
                let named = in_series.get(series.checked_sub(1)?)?;
                let mut same = named.products.keys().filter(|n| comparable_name(n).as_deref() == Some(name.as_str()));
                let only = same.next()?;
                return same.next().is_none().then_some((*only, None));
            }
            let found = named.get(&(printed(r.number), name.clone())).map_or(&[][..], Vec::as_slice);
            let mut names: Vec<Wanted> = found.iter().map(|o| (o.product_name, o.released)).collect();
            names.sort_unstable();
            names.dedup_by_key(|(n, _)| *n);
            match names.as_slice() {
                [one] => Some(*one),
                // Une seule carte de ce nom dans toutes les séries.
                [] => match by_name.get(&name)?.as_slice() {
                    [one] => Some((*one, None)),
                    _ => None,
                },
                _ => None,
            }
        })
        .collect();
    // Deux cartes différentes d'une même fiche (« Professor's Research » de deux extensions) : rien ne dit
    // dans quelle série est l'une ou l'autre.
    let mut numbers: HashMap<&str, Vec<String>> = HashMap::new();
    for (r, w) in reprints.iter().zip(&wanted).filter(|(r, _)| named_series(r.name).is_none()) {
        if let Some((name, _)) = w {
            let (n, total) = printed(r.number);
            let list = numbers.entry(name).or_default();
            let key = format!("{n}/{total}");
            if !list.contains(&key) {
                list.push(key);
            }
        }
    }
    reprints
        .iter()
        .zip(&wanted)
        .filter_map(|(r, w)| {
            let (name, released) = (*w)?;
            let series = named_series(r.name);
            if series.is_none() && numbers[name].len() > 1 {
                return None;
            }
            let own = |(n, s): &(usize, &Series)| {
                let late = released.zip(s.opened).is_some_and(|(card, series)| series < card);
                s.products.contains_key(name) && series.map_or(!late, |wanted| wanted == n + 1)
            };
            let cosmos = r.name.contains("Cosmos Holo");
            let mut lists = in_series.iter().enumerate().filter(own).map(|(_, s)| s.products[name].as_slice());
            let found = if cosmos { lists.find(|l| l.len() == 2) } else { lists.next() }?;
            match found {
                [_, holo] if cosmos => Some((r.id, PrizeProduct { product: *holo, holo: None })),
                [one] => Some((r.id, PrizeProduct { product: *one, holo: None })),
                // La fiche de la version holo a été créée après l'autre.
                [plain, holo] => Some((r.id, PrizeProduct { product: *plain, holo: Some(*holo) })),
                _ => None,
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn product(id: i64, name: &str) -> CmProduct {
        CmProduct { id_product: id, name: name.into(), ..Default::default() }
    }

    fn quotes(cards: Vec<PatternCard<'static>>, products: &[(i64, &str, i64)]) -> HashMap<&'static str, BTreeMap<CardFinish, i64>> {
        let list: Vec<CmProduct> = products.iter().map(|(id, name, _)| product(*id, name)).collect();
        let prices: HashMap<i64, i64> = products.iter().map(|(id, _, cents)| (*id, *cents)).collect();
        let refs: Vec<&CmProduct> = list.iter().collect();
        pattern_quotes(cards, &refs, |id| prices.get(&id).copied().filter(|c| *c > 0))
    }

    fn card(id: &'static str, number: &'static str, name: &'static str, versions: &[(CardFinish, i64)]) -> PatternCard<'static> {
        PatternCard { id, number, product_name: name, versions: versions.to_vec() }
    }

    #[test]
    fn the_dearer_twin_is_the_master_ball() {
        use CardFinish::{MasterBall, PokeBall};
        let both = [(PokeBall, 192), (MasterBall, 4543)];
        // L'ordre des fiches change d'une carte à l'autre : seul le prix compte.
        let found = quotes(
            vec![card("a", "001/165", "Bulbasaur", &both), card("b", "002/165", "Ivysaur", &[(PokeBall, 0), (MasterBall, 0)])],
            &[(1, "Bulbasaur", 120), (2, "Bulbasaur", 3323), (3, "Ivysaur", 1641), (4, "Ivysaur", 76)],
        );
        assert_eq!(found["a"], BTreeMap::from([(PokeBall, 120), (MasterBall, 3323)]));
        assert_eq!(found["b"], BTreeMap::from([(PokeBall, 76), (MasterBall, 1641)]));
    }

    #[test]
    fn twins_of_the_same_price_share_it_and_unclear_ones_get_none() {
        use CardFinish::{EnergySymbol, FriendBall};
        let equal = [(EnergySymbol, 21), (FriendBall, 22)];
        let found = quotes(vec![card("a", "1/217", "Tangela", &equal)], &[(1, "Tangela", 12), (2, "Tangela", 15)]);
        assert_eq!(found["a"], BTreeMap::from([(EnergySymbol, 13), (FriendBall, 13)]));
        // Le double en Europe, le même prix aux États-Unis : impossible de savoir.
        let found = quotes(vec![card("a", "1/217", "Tangela", &equal)], &[(1, "Tangela", 120), (2, "Tangela", 250)]);
        assert!(found["a"].is_empty());
        let clear = [(EnergySymbol, 100), (FriendBall, 300)];
        let found = quotes(vec![card("a", "1/217", "Tangela", &clear)], &[(1, "Tangela", 250), (2, "Tangela", 120)]);
        assert_eq!(found["a"], BTreeMap::from([(EnergySymbol, 120), (FriendBall, 250)]));
    }

    #[test]
    fn namesakes_follow_their_numbers() {
        use CardFinish::PokeBall;
        let one = [(PokeBall, 25)];
        let cards = vec![card("b", "097/131", "Black Belt", &one), card("a", "096/131", "Black Belt", &one)];
        // Les fiches sans prix (la Master Ball qui n'existe pas) ne comptent pas.
        let found = quotes(cards, &[(1, "Black Belt", 19), (2, "Black Belt", 0), (3, "Black Belt", 29), (4, "Black Belt", 0)]);
        assert_eq!((found["a"][&PokeBall], found["b"][&PokeBall]), (19, 29));
    }

    fn day(d: &str) -> Option<NaiveDate> {
        NaiveDate::parse_from_str(d, "%Y-%m-%d").ok()
    }

    #[test]
    fn prize_pack_cards_find_their_series() {
        let dated = |id: i64, name: &str, expansion: i64, day: &str| CmProduct {
            id_expansion: expansion,
            date_added: Some(format!("{day} 10:00:00")),
            ..product(id, name)
        };
        let singles = [
            dated(10, "Drizzile [Aqua Slash]", 5204, "2023-02-16"),
            dated(11, "Leafeon V [Leaf Blade]", 5204, "2023-02-16"),
            dated(30, "Drizzile [Aqua Slash]", 5204, "2025-07-16"),
            dated(12, "Leafeon V [Leaf Blade]", 5313, "2023-04-09"),
            dated(13, "Boss's Orders [Ghetsis]", 5313, "2023-04-09"),
            dated(14, "Boss's Orders [Ghetsis]", 5431, "2023-08-17"),
            dated(99, "Drizzile [Aqua Slash]", 4000, "2020-02-07"),
            dated(15, "Basic Fire Energy", 5204, "2023-02-16"),
            dated(16, "Basic Fire Energy", 5313, "2023-04-09"),
        ];
        let booster = |x: i64, n: &str| CmProduct { id_expansion: x, ..product(x, &format!("Play! Pokémon Prize Pack Series {n} Booster")) };
        let series = prize_series(&[booster(5313, "Two"), booster(5204, "One"), booster(5431, "Three")], &singles);
        assert_eq!(series.iter().map(Vec::len).collect::<Vec<_>>(), [4, 3, 1]);

        let original = |number: &'static str, name: &'static str, product_name: &'static str, released: &str| Original {
            number,
            name,
            product_name,
            released: day(released),
        };
        let originals = [
            original("56/202", "Drizzile", "Drizzile [Aqua Slash]", "2020-02-07"),
            original("56/198", "Drizzile", "Drizzile [Bounce]", "2021-06-18"),
            original("7/203", "Leafeon V", "Leafeon V [Leaf Blade]", "2021-08-27"),
            // Sortie après la deuxième série : elle est dans la troisième.
            original("172/193", "Boss's Orders", "Boss's Orders [Ghetsis]", "2023-06-09"),
        ];
        let reprint = |id: &'static str, number: &'static str, name: &'static str| Reprint { id, number, name };
        let reprints = [
            reprint("drizzile", "056/202", "Drizzile - 056/202"),
            reprint("cosmos", "056/202", "Drizzile - 056/202 (Cosmos Holo)"),
            reprint("leafeon", "007/203", "Leafeon V - 007/203"),
            reprint("boss", "172/193", "Boss's Orders [Ghetsis] - 172/193"),
            reprint("fire 2", "", "Fire Energy (Prize Pack Series 2)"),
            // Énergie sans série : elle est dans toutes.
            reprint("fire", "002", "Basic Fire Energy - 002"),
        ];
        let found = prize_products(&reprints, &originals, &series);
        assert_eq!(found["drizzile"], PrizeProduct { product: 10, holo: Some(30) });
        assert_eq!(found["cosmos"], PrizeProduct { product: 30, holo: None });
        assert_eq!(found["leafeon"], PrizeProduct { product: 11, holo: None });
        assert_eq!(found["boss"], PrizeProduct { product: 14, holo: None });
        assert_eq!(found["fire 2"], PrizeProduct { product: 16, holo: None });
        assert!(!found.contains_key("fire"));
    }
}
