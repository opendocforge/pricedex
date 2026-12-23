//! Cartes que TCGdex ne cote pas : cartes japonaises, anciennes extensions, promos.
//!
//! Les fichiers publics de Cardmarket couvrent aussi ces cartes, mais ne donnent ni le numéro de la
//! carte ni le nom de l'extension : seulement un identifiant d'extension, le nom anglais et un
//! identifiant de fiche. Or les fiches d'une extension sont numérotées dans l'ordre des cartes. On
//! retrouve donc chaque carte par son nom **et** sa place dans la suite ; une carte dont la place
//! n'est pas certaine reste sans fiche plutôt que de recevoir le prix d'une autre.
//!
//! Le rattachement extension → extension Cardmarket est figé dans
//! `data/cardmarket_expansions.tsv`, relu à la main (le nom des scellés de l'extension sert de
//! preuve) ; une extension absente de ce fichier n'est rattachée que si la correspondance est nette.

use std::collections::{HashMap, HashSet};

use crate::market_sources::CmProduct;

/// Une carte du catalogue à rattacher à une fiche Cardmarket.
#[derive(Debug, Clone)]
pub struct OpenCard {
    pub id: String,
    pub set_id: String,
    /// Numéro imprimé (`076/236`, `001/SV-P`).
    pub number: String,
    /// Nom anglais ; un nom en japonais ne sert pas à comparer, seule la place compte alors.
    pub name: String,
}

/// Extensions du catalogue rattachées à la main : `extension \t idExpansion \t preuve`. Plusieurs
/// extensions Cardmarket pour une des nôtres : `5681+5682`.
const EXPANSIONS: &str = include_str!("../data/cardmarket_expansions.tsv");
const CARDS: &str = include_str!("../data/cardmarket_cards.tsv");
const LINKS: &str = include_str!("../data/cardmarket_links.tsv");

/// Cartes dont la fiche est fixée à la main (`data/cardmarket_cards.tsv`) : Cardmarket range parfois
/// deux versions du même nom dans l'autre ordre.
pub fn known_products() -> HashMap<&'static str, i64> {
    two_columns(CARDS)
}

/// Fin de l'adresse Cardmarket de chaque carte (`data/cardmarket_links.tsv`, écrit par
/// `scripts/cardmarket-links.py`).
pub fn known_links() -> HashMap<&'static str, &'static str> {
    LINKS.lines().filter(|l| !l.starts_with('#')).filter_map(|l| l.split_once('\t')).collect()
}

pub fn known_expansions() -> HashMap<&'static str, Vec<i64>> {
    let line = |l: &'static str| {
        let mut cols = l.split('\t');
        let set = cols.next()?;
        let expansions: Result<Vec<i64>, _> = cols.next()?.split('+').map(|x| x.trim().parse()).collect();
        Some((set, expansions.ok()?))
    };
    EXPANSIONS.lines().filter(|l| !l.starts_with('#')).filter_map(line).collect()
}

fn two_columns(table: &'static str) -> HashMap<&'static str, i64> {
    table
        .lines()
        .filter(|l| !l.starts_with('#'))
        .filter_map(|l| {
            let mut cols = l.split('\t');
            Some((cols.next()?, cols.next()?.trim().parse().ok()?))
        })
        .collect()
}

/// Nom comparable d'une carte : sans numéro, niveau, attaques ni ponctuation. `None` si le nom n'est
/// pas en alphabet latin.
///
/// « Leafeon V - 002/069 » et « Leafeon V [Greening Cells] » → « leafeon v ».
pub fn comparable_name(name: &str) -> Option<String> {
    // Numéro ajouté au nom par TCGplayer : « Pikachu - 025/SV-P », « Dragonite V- 049/071 ».
    let kept: Vec<&str> = name
        .split_whitespace()
        .take_while(|w| !(w.contains('/') && w.chars().any(|c| c.is_ascii_digit())))
        .collect();
    let joined = kept.join(" ");
    let mut n = joined.trim_end_matches([' ', '-']);
    // « MSceptile EX » chez Cardmarket, « M Sceptile EX » ailleurs.
    let mega = n.strip_prefix('M').filter(|r| r.starts_with(|c: char| c.is_ascii_uppercase()));
    let spaced = mega.map(|r| format!("M {r}"));
    n = spaced.as_deref().unwrap_or(n);
    let female = n.contains("[F]") || n.contains('♀');
    let male = n.contains("[M]") || n.contains('♂');
    for cut in [" [", " (", " Lv.", " LV."] {
        n = n.split(cut).next().unwrap_or(n);
    }
    let folded: String = n
        .to_lowercase()
        .chars()
        .filter(|c| !matches!(c, '\'' | '’' | '♀' | '♂' | '.' | 'δ'))
        .map(|c| match c {
            'é' | 'è' | 'ê' => 'e',
            '★' | '☆' => '*',
            c => c,
        })
        .collect::<String>()
        .replace('*', " star ");
    if folded.chars().any(|c| c.is_alphabetic() && !c.is_ascii()) {
        return None;
    }
    let mut words: Vec<&str> = folded
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect();
    // « Basic Grass Energy » et « Grass Energy », « Treecko Gold Star » et « Treecko Star ».
    if words.first() == Some(&"basic") && words.last() == Some(&"energy") {
        words.remove(0);
    }
    if let Some(at) = words.windows(2).position(|w| w == ["gold", "star"]) {
        words.remove(at);
    }
    // Cartes « SP » et niveau X : Cardmarket met ces mentions entre crochets.
    if words.ends_with(&["lv", "x"]) {
        words.truncate(words.len() - 2);
    }
    if words.len() > 1 && words.last().is_some_and(|w| ["fb", "g", "gl", "c", "e4"].contains(w)) {
        words.pop();
    }
    if words.ends_with(&["delta", "species"]) {
        words.truncate(words.len() - 2);
    }
    if female {
        words.push("f");
    }
    if male {
        words.push("m");
    }
    (!words.is_empty()).then(|| words.join(" "))
}

/// Cartes d'une extension sans leurs versions parallèles.
///
/// Le catalogue range à part « Weedle (Mirror Holofoil) » ou « Pikachu (Master Ball Pattern) », au
/// même numéro que la carte simple ; Cardmarket n'a qu'une fiche pour toutes.
pub fn base_cards<'a>(cards: &[&'a OpenCard]) -> Vec<&'a OpenCard> {
    let key = |c: &OpenCard| (c.number.clone(), comparable_name(&c.name));
    let plain: HashSet<_> = cards.iter().filter(|c| !c.name.contains('(')).map(|c| key(c)).collect();
    cards.iter().copied().filter(|c| !c.name.contains('(') || !plain.contains(&key(c))).collect()
}

/// Carte simple de chaque version miroir (reverse) : Cardmarket cote les deux sur la même fiche.
pub fn mirror_cards(cards: &[&OpenCard]) -> HashMap<String, String> {
    let key = |c: &OpenCard| (c.number.clone(), comparable_name(&c.name));
    let plain: HashMap<_, &str> =
        cards.iter().filter(|c| !c.name.contains('(')).map(|c| (key(c), c.id.as_str())).collect();
    cards
        .iter()
        .filter(|c| c.name.contains("(Mirror "))
        .filter_map(|c| Some((c.id.clone(), plain.get(&key(c))?.to_string())))
        .collect()
}

/// Ce qui ordonne deux cartes du même nom : leur numéro, ou leur place dans le deck (« Fire Energy (#2
/// Charizard Stamped) »).
fn rank(card: &OpenCard) -> &str {
    let number = card.number.trim();
    if number.is_empty() { card.name.split_once("(#").map_or("", |(_, place)| place) } else { number }
}

/// Associe, dans l'ordre, les cartes `xs` et les fiches `ys` d'un même nom. Quand les comptes
/// diffèrent, deux cartes du même numéro (deux finitions du catalogue) partagent une fiche.
fn match_places<'n>(xs: &[usize], ys: &[usize], number: impl Fn(usize) -> &'n str) -> Vec<(usize, usize)> {
    if xs.len() == ys.len() {
        // Sans numéro, rien ne donne l'ordre de deux cartes du même nom.
        let ordered = xs.len() == 1 || xs.iter().all(|i| !number(*i).trim().is_empty());
        return if ordered { xs.iter().copied().zip(ys.iter().copied()).collect() } else { Vec::new() };
    }
    let mut numbers: Vec<&str> = xs.iter().map(|i| number(*i)).collect();
    numbers.dedup();
    if numbers.len() != ys.len() {
        return Vec::new();
    }
    xs.iter()
        .filter_map(|i| Some((*i, ys[numbers.iter().position(|n| *n == number(*i))?])))
        .collect()
}

/// Clé de tri d'un numéro de carte : préfixe, valeur, reste.
fn number_key(number: &str) -> (String, u32, String) {
    let head = number.split('/').next().unwrap_or(number).trim();
    let prefix: String = head.chars().take_while(|c| !c.is_ascii_digit()).collect();
    let digits: String = head[prefix.len()..].chars().take_while(char::is_ascii_digit).collect();
    let rest = head[prefix.len() + digits.len()..].to_string();
    // Une carte sans numéro (énergies de base, cartes non numérotées) passe après les autres.
    (prefix, digits.parse().unwrap_or(u32::MAX), rest)
}

/// Plus longue sous-suite croissante (indices de `values`).
fn increasing(values: &[usize]) -> Vec<usize> {
    let mut tails: Vec<usize> = Vec::new();
    let mut back: Vec<Option<usize>> = vec![None; values.len()];
    for i in 0..values.len() {
        let at = tails.partition_point(|t| values[*t] < values[i]);
        back[i] = (at > 0).then(|| tails[at - 1]);
        if at == tails.len() {
            tails.push(i);
        } else {
            tails[at] = i;
        }
    }
    let mut out = Vec::new();
    let mut cur = tails.last().copied();
    while let Some(i) = cur {
        out.push(i);
        cur = back[i];
    }
    out.reverse();
    out
}

/// Rattache les cartes d'une extension aux fiches d'une extension Cardmarket.
///
/// 1. Les noms qui n'apparaissent qu'une fois des deux côtés, dans le même ordre, servent de repères.
/// 2. Entre deux repères, un nom présent le même nombre de fois des deux côtés est attribué dans
///    l'ordre ; les cartes au nom japonais prennent les places restantes si le compte y est.
/// 3. Hors de l'ordre (Cardmarket range parfois l'illustration pleine juste après la carte), un nom
///    encore présent le même nombre de fois de chaque côté est attribué dans l'ordre.
///
/// Les versions parallèles sont ignorées ([`base_cards`]).
pub fn align(cards: &[&OpenCard], products: &[&CmProduct]) -> HashMap<String, i64> {
    let mut a: Vec<(&OpenCard, Option<String>)> =
        base_cards(cards).into_iter().map(|c| (c, comparable_name(&c.name))).collect();
    a.sort_by_cached_key(|(c, _)| (number_key(&c.number), c.id.clone()));
    let mut b: Vec<(&CmProduct, Option<String>)> =
        products.iter().map(|p| (*p, comparable_name(&p.name))).collect();
    b.sort_by_key(|(p, _)| p.id_product);

    // « Torterra » et « Torterra LV.X » : quand les deux côtés le disent, chacun va avec le sien.
    let level_x = |name: &str| name.to_uppercase().contains("LV.X");
    let places = |xs: &[usize], ys: &[usize]| -> Vec<(usize, usize)> {
        let (xs_x, xs_not): (Vec<usize>, Vec<usize>) = xs.iter().partition(|i| level_x(&a[**i].0.name));
        let (ys_x, ys_not): (Vec<usize>, Vec<usize>) = ys.iter().partition(|j| level_x(&b[**j].0.name));
        let rank_of = |i: usize| rank(a[i].0);
        if xs_x.is_empty() || xs_x.len() != ys_x.len() || xs_not.len() != ys_not.len() {
            return match_places(xs, ys, rank_of);
        }
        let mut pairs = match_places(&xs_x, &ys_x, rank_of);
        pairs.extend(match_places(&xs_not, &ys_not, rank_of));
        pairs
    };

    let mut places_a: HashMap<&str, Vec<usize>> = HashMap::new();
    let mut places_b: HashMap<&str, Vec<usize>> = HashMap::new();
    for (i, (_, n)) in a.iter().enumerate() {
        if let Some(n) = n {
            places_a.entry(n).or_default().push(i);
        }
    }
    for (j, (_, n)) in b.iter().enumerate() {
        if let Some(n) = n {
            places_b.entry(n).or_default().push(j);
        }
    }

    let mut pair: Vec<Option<usize>> = vec![None; a.len()];
    let mut taken = vec![false; b.len()];
    let unique: Vec<(usize, usize)> = {
        let mut u: Vec<(usize, usize)> = places_a
            .iter()
            .filter(|(_, at)| at.len() == 1)
            .filter_map(|(n, at)| match places_b.get(n)?.as_slice() {
                [j] => Some((at[0], *j)),
                _ => None,
            })
            .collect();
        u.sort_unstable();
        u
    };
    let order: Vec<usize> = unique.iter().map(|(_, j)| *j).collect();
    let mut anchors: Vec<(usize, usize)> = increasing(&order).into_iter().map(|k| unique[k]).collect();
    for (i, j) in &unique {
        pair[*i] = Some(*j);
        taken[*j] = true;
    }

    // Deux passes : les cartes trouvées entre deux repères en deviennent à leur tour.
    for _ in 0..2 {
        let mut bounds = vec![(None, None)];
        for (i, j) in &anchors {
            bounds.last_mut().expect("au moins un intervalle").1 = Some((*i, *j));
            bounds.push((Some((*i, *j)), None));
        }
        for (lo, hi) in bounds {
            let (ia, ib) = lo.map_or((0, 0), |(i, j): (usize, usize)| (i + 1, j + 1));
            let (ea, eb) = hi.unwrap_or((a.len(), b.len()));
            let free_a: Vec<usize> = (ia..ea).filter(|i| pair[*i].is_none()).collect();
            let free_b: Vec<usize> = (ib..eb).filter(|j| !taken[*j]).collect();
            let mut names: Vec<&str> = free_a.iter().filter_map(|i| a[*i].1.as_deref()).collect();
            names.sort_unstable();
            names.dedup();
            for name in names {
                let of = |v: &Option<String>| v.as_deref() == Some(name);
                let xs: Vec<usize> = free_a.iter().copied().filter(|i| of(&a[*i].1)).collect();
                let ys: Vec<usize> = free_b.iter().copied().filter(|j| of(&b[*j].1)).collect();
                for (i, j) in places(&xs, &ys) {
                    pair[i] = Some(j);
                    taken[j] = true;
                }
            }
            // Noms japonais : seulement entre deux repères sûrs, et si le compte tombe juste.
            let left_a: Vec<usize> = free_a.into_iter().filter(|i| pair[*i].is_none()).collect();
            let left_b: Vec<usize> = free_b.into_iter().filter(|j| !taken[*j]).collect();
            let closed = lo.is_some() && hi.is_some() || lo.is_some() != hi.is_some() && left_a.len() <= 3;
            if closed && left_a.len() == left_b.len() && left_a.iter().all(|i| a[*i].1.is_none()) {
                for (i, j) in left_a.into_iter().zip(left_b) {
                    pair[i] = Some(j);
                    taken[j] = true;
                }
            }
        }
        let found: Vec<(usize, usize)> =
            pair.iter().enumerate().filter_map(|(i, j)| Some((i, (*j)?))).collect();
        let order: Vec<usize> = found.iter().map(|(_, j)| *j).collect();
        anchors = increasing(&order).into_iter().map(|k| found[k]).collect();
    }

    // Cartes rangées ailleurs (raretés ajoutées à la fin d'un côté seulement).
    for (name, at) in &places_a {
        let xs: Vec<usize> = at.iter().copied().filter(|i| pair[*i].is_none()).collect();
        let ys: Vec<usize> = places_b
            .get(name)
            .into_iter()
            .flatten()
            .copied()
            .filter(|j| !taken[*j])
            .collect();
        for (i, j) in places(&xs, &ys) {
            pair[i] = Some(j);
            taken[j] = true;
        }
    }

    a.iter()
        .zip(pair)
        .filter_map(|((c, _), j)| Some((c.id.clone(), b[j?].0.id_product)))
        .collect()
}

/// Scellés vendus hors du Japon et de l'Occident : leurs extensions portent les mêmes cartes, donc
/// les mêmes noms, que les japonaises, à un tout autre prix.
pub(crate) fn is_other_asian(sealed_name: &str) -> bool {
    let code = sealed_name.split(':').next().unwrap_or("");
    let mainland = sealed_name.contains(": ")
        && (code.starts_with("CS") || code.starts_with("CBB") || code.starts_with("151C"));
    mainland
        || ["Chinese", "S-Ch", "T-Ch", "Indonesian", "Thai", "Korean", "ID/TH", "Malaysia", "Philippine"]
            .iter()
            .any(|w| sealed_name.contains(w))
}

/// Une extension Cardmarket candidate pour une extension du catalogue.
#[derive(Debug, Clone)]
pub struct Candidate {
    pub expansion: i64,
    /// Cartes rattachées, taille de l'extension Cardmarket.
    pub matched: usize,
    pub size: usize,
    /// Part commune des deux extensions (1 : mêmes cartes des deux côtés).
    pub score: f64,
    /// Noms des scellés de l'extension, qui disent de quoi il s'agit.
    pub sealed: Vec<String>,
    pub other_asian: bool,
}

/// Cartes Cardmarket rangées par extension, avec le compte de chaque nom.
pub struct Expansions<'a> {
    products: HashMap<i64, Vec<&'a CmProduct>>,
    names: HashMap<i64, HashMap<String, usize>>,
    sealed: HashMap<i64, Vec<&'a str>>,
}

impl<'a> Expansions<'a> {
    pub fn new(singles: &'a [CmProduct], sealed: &'a [CmProduct]) -> Self {
        let mut products: HashMap<i64, Vec<&CmProduct>> = HashMap::new();
        for p in singles {
            products.entry(p.id_expansion).or_default().push(p);
        }
        let names = products
            .iter()
            .map(|(id, list)| (*id, count_names(list.iter().map(|p| p.name.as_str()))))
            .collect();
        let mut sealed_names: HashMap<i64, Vec<&str>> = HashMap::new();
        for p in sealed {
            sealed_names.entry(p.id_expansion).or_default().push(&p.name);
        }
        Self { products, names, sealed: sealed_names }
    }

    pub fn products(&self, expansion: i64) -> &[&'a CmProduct] {
        self.products.get(&expansion).map_or(&[], Vec::as_slice)
    }

    /// Extensions qui ressemblent le plus à une extension du catalogue, meilleures d'abord.
    pub fn candidates(&self, cards: &[&OpenCard], excluded: &HashSet<i64>) -> Vec<Candidate> {
        let cards = base_cards(cards);
        let ours = count_names(cards.iter().map(|c| c.name.as_str()));
        let score = |matched: usize, size: usize| 2.0 * matched as f64 / (cards.len() + size) as f64;
        let mut rough: Vec<(f64, i64)> = self
            .names
            .iter()
            .filter(|(id, _)| !excluded.contains(id))
            .filter_map(|(id, theirs)| {
                let common: usize =
                    ours.iter().map(|(n, k)| (*k).min(theirs.get(n).copied().unwrap_or(0))).sum();
                (common > 0).then(|| (score(common, self.products[id].len()), *id))
            })
            .collect();
        rough.sort_by(|x, y| y.0.total_cmp(&x.0).then(x.1.cmp(&y.1)));
        let mut out: Vec<Candidate> = rough
            .into_iter()
            .take(6)
            .map(|(_, id)| {
                let products = self.products(id);
                let matched = align(&cards, products).len();
                let sealed: Vec<String> =
                    self.sealed.get(&id).into_iter().flatten().map(|n| n.to_string()).collect();
                Candidate {
                    expansion: id,
                    matched,
                    size: products.len(),
                    score: score(matched, products.len()),
                    // Une extension japonaise est parfois aussi vendue ailleurs en Asie.
                    other_asian: !sealed.is_empty() && sealed.iter().all(|n| is_other_asian(n)),
                    sealed,
                }
            })
            .collect();
        out.sort_by(|x, y| y.score.total_cmp(&x.score).then(x.expansion.cmp(&y.expansion)));
        out
    }
}

fn count_names<'a>(names: impl Iterator<Item = &'a str>) -> HashMap<String, usize> {
    let mut m = HashMap::new();
    for n in names.filter_map(comparable_name) {
        *m.entry(n).or_default() += 1;
    }
    m
}

/// Extension Cardmarket d'une extension absente du fichier relu à la main : seulement si les cartes
/// se répondent presque toutes et qu'aucune autre extension ne s'en approche.
pub fn clear_match(found: &[Candidate], cards: usize) -> Option<i64> {
    let kept: Vec<&Candidate> = found.iter().filter(|c| !c.other_asian).collect();
    let best = kept.first()?;
    let second = kept.get(1).map_or(0.0, |c| c.score);
    // Sans scellé, rien ne dit de quelle langue il s'agit.
    let named = !best.sealed.is_empty();
    (named && cards >= 10 && best.matched * 10 >= cards * 9 && best.score >= 0.85 && best.score - second >= 0.2)
        .then_some(best.expansion)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn card(id: &str, number: &str, name: &str) -> OpenCard {
        OpenCard { id: id.into(), set_id: "s".into(), number: number.into(), name: name.into() }
    }

    fn product(id: i64, name: &str) -> CmProduct {
        CmProduct { id_product: id, name: name.into(), id_expansion: 1, ..Default::default() }
    }

    #[test]
    fn every_card_link_is_the_end_of_a_product_address() {
        let lines: Vec<&str> = LINKS.lines().filter(|l| !l.starts_with('#')).collect();
        assert_eq!(known_links().len(), lines.len(), "ligne sans tabulation ou carte en double");
        for (card, path) in known_links() {
            let clean = |s: &str| !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric() || "-_.".contains(c));
            let (set, name) = path.split_once('/').unwrap_or_else(|| panic!("{card} : {path}"));
            assert!(card.starts_with("pkmn-") && clean(set) && clean(name), "{card} : {path}");
        }
    }

    #[test]
    fn names_from_both_sites_become_comparable() {
        for (ours, theirs) in [
            ("Leafeon V - 002/069", "Leafeon V [Greening Cells | Leaf Blade]"),
            ("Snorlax (Delta Species)", "Snorlax δ Delta Species [Nap]"),
            ("Dragonite V- 049/071", "Dragonite V [Dragon Gale]"),
            ("Blaziken FB LV.X", "Blaziken [Fire Spin | Lv.X]"),
            ("Nidoran♀", "Nidoran [F] [Poison Horn]"),
            ("Treecko Star", "Treecko Gold Star [Tackle | Spring Back]"),
            ("Grass Energy", "Basic Grass Energy"),
            ("Blaine’s Arcanine", "Blaine's Arcanine [Flame Tail]"),
            ("Charizard ex (Special Art Rare)", "Charizard ex [Brave Wing]"),
        ] {
            assert_eq!(comparable_name(ours), comparable_name(theirs), "{ours}");
        }
        assert_ne!(comparable_name("Nidoran♀"), comparable_name("Nidoran♂"));
        assert_ne!(comparable_name("Charizard"), comparable_name("Charizard ex"));
        assert_eq!(comparable_name("エカン"), None);
    }

    #[test]
    fn cards_are_found_by_name_and_place() {
        let cards = [
            card("1", "001/084", "エカンズ"),
            card("2", "002/084", "Zubat"),
            card("3", "003/084", "ベトベター"),
            card("4", "004/084", "Koffing"),
            card("5", "005/084", "Pikachu"),
            card("6", "006/084", "Pikachu"),
            card("7", "007/084", "Muk"),
            card("8", "085/084", "Mew ex"),
        ];
        let products = [
            product(100, "Mew ex [Psychic]"),
            product(101, "Ekans [Wrap]"),
            product(102, "Zubat [Bite]"),
            product(103, "Grimer [Pound]"),
            product(104, "Koffing [Smog]"),
            product(105, "Pikachu [Gnaw]"),
            product(106, "Pikachu [Spark]"),
            product(107, "Muk [Sludge]"),
        ];
        let found = align(&cards.iter().collect::<Vec<_>>(), &products.iter().collect::<Vec<_>>());
        let want = [("1", 101), ("2", 102), ("3", 103), ("4", 104), ("5", 105), ("6", 106), ("7", 107), ("8", 100)];
        for (id, p) in want {
            assert_eq!(found.get(id), Some(&p), "carte {id}");
        }
    }

    #[test]
    fn parallel_versions_share_the_plain_card() {
        let cards = [
            card("1", "001/070", "Weedle"),
            card("1m", "001/070", "Weedle (Mirror Holofoil)"),
            card("2", "002/070", "Pikachu"),
            card("2b", "002/070", "Pikachu (Master Ball Pattern)"),
            card("3", "003/070", "Snorlax (Delta Species)"),
        ];
        let refs: Vec<&OpenCard> = cards.iter().collect();
        let kept: Vec<&str> = base_cards(&refs).iter().map(|c| c.id.as_str()).collect();
        assert_eq!(kept, ["1", "2", "3"]);
        assert_eq!(mirror_cards(&refs), HashMap::from([("1m".to_string(), "1".to_string())]));
    }

    #[test]
    fn an_uncertain_card_stays_without_a_price() {
        // Trois Pikachu chez Cardmarket pour deux au catalogue : impossible de savoir lesquels.
        let cards = [
            card("1", "001", "Zubat"),
            card("2", "002", "Pikachu"),
            card("3", "003", "Pikachu"),
            card("4", "004", "Muk"),
        ];
        let products = [
            product(1, "Zubat"),
            product(2, "Pikachu"),
            product(3, "Pikachu"),
            product(4, "Pikachu"),
            product(5, "Muk"),
        ];
        let found = align(&cards.iter().collect::<Vec<_>>(), &products.iter().collect::<Vec<_>>());
        assert_eq!(found.len(), 2);
        assert!(!found.contains_key("2") && !found.contains_key("3"));
    }

    #[test]
    fn cards_without_a_number_need_something_to_tell_them_apart() {
        let names = |cards: &[OpenCard], products: &[CmProduct]| {
            align(&cards.iter().collect::<Vec<_>>(), &products.iter().collect::<Vec<_>>())
        };
        // Deux médailles identiques : rien ne dit laquelle est laquelle.
        let medals = [card("1", "", "Victory Proof (1st)"), card("2", "", "Victory Proof (2nd)")];
        assert!(names(&medals, &[product(1, "Victory Proof"), product(2, "Victory Proof")]).is_empty());
        // Un deck d'initiation numérote ses cartes dans leur nom.
        let deck = [card("1", "", "Fire Energy (#2 Charizard Stamped)"), card("2", "", "Fire Energy (#3 Charizard Stamped)")];
        let found = names(&deck, &[product(7, "Fire Energy"), product(8, "Fire Energy")]);
        assert_eq!((found["1"], found["2"]), (7, 8));
        // « LV.X » d'un côté, « Lv.42 » de l'autre : l'ordre des fiches n'y change rien.
        let mewtwo = [card("1", "", "Mewtwo LV.X"), card("2", "", "Mewtwo")];
        let found = names(&mewtwo, &[product(1, "Mewtwo Lv.42 [Psychic]"), product(2, "Mewtwo LV.X [Giga Burn]")]);
        assert_eq!((found["1"], found["2"]), (2, 1));
    }

    #[test]
    fn a_chinese_printing_is_never_taken_for_the_japanese_one() {
        let c = |expansion, score, sealed: &str| Candidate {
            expansion,
            matched: 100,
            size: 100,
            score,
            sealed: vec![sealed.into()],
            other_asian: is_other_asian(sealed),
        };
        let found = [
            c(6929, 0.99, "CSV10.6C: White Flare S-Ch Booster"),
            c(6131, 0.97, "White Flare JP Booster Box"),
        ];
        assert_eq!(clear_match(&found, 100), Some(6131));
        assert!(is_other_asian("151C: Collect 151 Journey Booster"));
        assert!(is_other_asian("30th Celebration Indonesian & Thai Booster"));
        assert!(!is_other_asian("Cry from the Mysterious Booster Box"));
        // Deux extensions aussi ressemblantes l'une que l'autre : pas de choix au hasard.
        assert_eq!(clear_match(&[c(1, 0.95, "A Booster"), c(2, 0.9, "B Booster")], 100), None);
    }

    #[test]
    fn the_reviewed_file_is_well_formed() {
        let known = known_expansions();
        let lines = EXPANSIONS.lines().filter(|l| !l.starts_with('#') && !l.is_empty()).count();
        assert_eq!(known.len(), lines, "ligne mal formée ou extension en double");
        assert!(known.keys().all(|k| k.starts_with("pkmn-")));
        assert_eq!(known["pkmn-jp-tcg24175"].len(), 6, "un deck d'arène par extension Cardmarket");
    }
}
