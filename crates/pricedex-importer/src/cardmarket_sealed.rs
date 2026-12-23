//! Scellés de Cardmarket : ceux que le catalogue connaît sous un autre nom, et ceux qui lui manquent.
//!
//! Les deux marchés ne nomment pas les produits pareil : « Destined Rivals: Togekiss Premium
//! Checklane Blister » chez Cardmarket, « Destined Rivals Single Pack Blister [Togekiss] » chez
//! TCGplayer. On compare donc le contenant, le nombre de boosters et le sujet, chacun à part. Un
//! produit douteux n'est ni relié ni ajouté : mieux vaut « sans cote » que le prix d'un autre.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use chrono::NaiveDate;
use pricedex_db::feed::{usd_to_eur_cents, PriceFeedEntry};
use pricedex_domain::SealedCategory;

use crate::card_match::is_other_asian;
use crate::market_sources::{
    cents, fold_char, has_word, match_sealed_to_cardmarket, CmPriceEntry, CmPriceGuide, CmProduct, SealedRef,
};

/// Scellés repris de Cardmarket : leur identifiant porte celui de la fiche.
const FROM_CARDMARKET: &str = "-cm";

/// Depuis l'automne 2024, Cardmarket ouvre aussi des extensions chinoises, indonésiennes et thaïes,
/// pas toujours nommées comme telles : leurs numéros commencent ici.
const FIRST_ASIAN_EXPANSION: i64 = 5_900;

/// Carte reliée aux deux marchés : elle dit quelle extension se cache derrière un numéro.
#[derive(Debug, Clone, Copy)]
pub struct LinkedCard<'a> {
    pub set_id: &'a str,
    pub cardmarket: i64,
    pub tcgplayer: Option<i64>,
}

/// Tout ce qu'il faut pour comparer les scellés des deux marchés.
pub struct Markets<'a> {
    pub sealed: &'a [SealedRef],
    /// Fiches Cardmarket des scellés, et des cartes (pour leur extension).
    pub products: &'a [CmProduct],
    pub singles: &'a [CmProduct],
    pub cards: Vec<LinkedCard<'a>>,
    /// Extension du catalogue → son nom anglais.
    pub set_names: HashMap<&'a str, &'a str>,
    /// Produit TCGplayer → son groupe, et groupe → son nom.
    pub group_of: HashMap<i64, u64>,
    pub group_names: HashMap<u64, &'a str>,
    /// Fiches Cardmarket dont le prix tient debout (voir [`sealed_quote`]).
    pub quoted: HashSet<i64>,
}

/// Fiche Cardmarket cotée que TCGplayer n'a pas : absente du catalogue, ou ajoutée un autre jour.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MissingSealed {
    pub product: i64,
    pub name: String,
    pub category: SealedCategory,
    pub set_id: Option<String>,
    pub japanese: bool,
    pub added: Option<NaiveDate>,
}

impl MissingSealed {
    pub fn catalog_id(&self) -> String {
        let prefix = if self.japanese { "pkmn-jp-sealed" } else { "pkmn-sealed" };
        format!("{prefix}{FROM_CARDMARKET}{}", self.product)
    }
}

#[derive(Debug, Default)]
pub struct SealedMatches {
    /// Scellé du catalogue → fiche Cardmarket.
    pub links: BTreeMap<String, i64>,
    pub missing: Vec<MissingSealed>,
    /// Fiches qui ressemblent à un scellé du catalogue sans certitude.
    pub unsure: usize,
}

/// Fiche Cardmarket d'un scellé qui en vient (`pkmn-sealed-cm271439`).
pub fn cardmarket_id(catalog_id: &str) -> Option<i64> {
    catalog_id.rsplit_once(FROM_CARDMARKET)?.1.parse().ok()
}

// ---------------------------------------------------------------------------------------------
// Noms
// ---------------------------------------------------------------------------------------------

/// Tournures ramenées à un seul mot, dans l'ordre. `#` : un nombre, de deux chiffres au plus hors des
/// parenthèses (« 151 Booster Pack » : un booster de l'extension 151).
const PHRASES: [(&str, &str); 58] = [
    ("world championship deck", "wcd"),
    ("pokemon center", "pokecenter"),
    ("elite trainer box", "etb"),
    ("premium trainer box", "ptb"),
    ("half booster box", "halfdisplay"),
    ("booster box", "display"),
    ("booster bundle", "bundle"),
    ("build and battle box", "buildbattle"),
    ("build and battle kit", "buildbattle"),
    ("build and battle stadium", "stadium"),
    ("premium checklane", "n1"),
    ("stage 1 blister", "n1 blister"),
    ("spooky blister", "n1 blister"),
    ("single blister", "n1 blister"),
    ("( # booster )", "x#"),
    ("( # mini pack )", "x#"),
    ("( # pack )", "x#"),
    ("( # ct )", "x#"),
    ("( # card )", "c#"),
    ("# card pack", "c#"),
    ("battle deck bundle", "battle deck"),
    ("promo set", "set"),
    ("autumn", "fall"),
    ("bundle version 1", "bundle"),
    ("set of #", "several"),
    ("mini tin", "minitin"),
    ("tech sticker collection", "techsticker"),
    ("tech sticker", "techsticker"),
    ("dollar tree", "dollartree"),
    ("ultra premium", "upc"),
    ("# mini pack", "n# mini"),
    ("single pack", "n1"),
    ("one pack", "n1"),
    ("two pack", "n2"),
    ("three pack", "n3"),
    ("# booster pack", "n#"),
    ("# pack", "n#"),
    ("# tin", "n# tin"),
    ("sleeved booster pack", "sleeved"),
    ("sleeved booster", "sleeved"),
    ("booster pack", "booster"),
    ("collector chest", "chest"),
    ("collector pin", "pin"),
    ("prerelease kit", "prerelease"),
    ("prerelease pack", "prerelease"),
    ("release kit", "prerelease"),
    ("release pack", "prerelease"),
    ("lv x", "lvx"),
    ("v union", "vunion"),
    ("eu version", "eu"),
    ("eu exclusive", "eu"),
    ("international version", "eu"),
    ("international exclusive", "eu"),
    ("us version", "us"),
    ("target exclusive", ""),
    ("sam club", ""),
    ("walmart", ""),
    ("gamestop", ""),
];

const NUMBERS: [&str; 10] = ["one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"];

/// Mots qui ne distinguent rien (« us » : la version ordinaire).
const IGNORED: [&str; 24] = [
    "pokemon", "tcg", "the", "of", "and", "a", "pack", "version", "edition", "unlimited", "exclusive", "jp", "trading",
    "card", "game", "in", "with", "generic", "product", "line", "enhanced", "expansion", "us", "vs",
];
/// Contenant : présent d'un seul côté, ce n'est pas le même produit.
const CONTAINERS: [&str; 40] = [
    "case", "display", "halfdisplay", "minitin", "sleeved", "empty", "pokecenter", "costco", "bundle", "jumbo",
    "techsticker", "sampling", "fun", "buildbattle", "stadium", "etb", "ptb", "chest", "binder", "calendar", "promo",
    "limited", "upc", "code", "poster", "portfolio", "album", "advent", "dollartree", "half", "mini", "several",
    "playmat", "file", "sheet", "booklet", "prerelease", "eu", "campaign", "bonus",
];
/// Contenant que chaque marché nomme à sa façon.
const LOOSE: [&str; 20] = [
    "box", "collection", "tin", "booster", "blister", "deck", "theme", "starter", "start", "battle", "constructed",
    "standard", "set", "premium", "special", "figure", "pin", "checklane", "gift", "ex",
];
/// Parmi eux, ceux qui annoncent un autre produit quand Cardmarket est seul à les écrire.
const TELLING: [&str; 5] = ["special", "figure", "pin", "premium", "gift"];
const MENTIONS: [&str; 6] = ["gx", "v", "vmax", "vstar", "vunion", "lvx"];
/// Pochettes offertes : Cardmarket ajoute leur nombre de cartes, « Fun Pack (3 Cards) ».
const SAMPLES: [&str; 2] = ["fun", "sampling"];
/// Produits que Cardmarket range hors de leur extension japonaise.
const JAPANESE_ONLY: [&str; 12] = [
    "special box", "trainer card collection", "japan post", "kanazawa", "tokyo", "yokohama", "nagaba", "playmat set",
    "deck kit", "expansion pack", "expansion sheet", "master limited",
];
/// Mots en plus chez Cardmarket qui ne changent pas le sujet : formes régionales, séries.
const FORMS: [&str; 14] = [
    "hisuian", "alolan", "galarian", "paldean", "galar", "shiny", "alola", "kalo", "mega", "xy", "bw", "me", "hs", "dp",
];

/// Mot qui parle du contenant, pas du sujet.
fn is_packaging(w: &str) -> bool {
    CONTAINERS.contains(&w) || LOOSE.contains(&w)
}

fn number(w: &str) -> bool {
    !w.is_empty() && w.bytes().all(|b| b.is_ascii_digit())
}

/// Mots d'un nom, au singulier et sans accent ; les parenthèses restent, pour « (18 Boosters) ».
fn split(name: &str) -> Vec<String> {
    fn end(raw: &mut String, out: &mut Vec<String>) {
        if raw.is_empty() {
            return;
        }
        let letters: Vec<char> = raw.chars().take(3).collect();
        // « MCharizard » : Méga-Dracaufeu.
        let mega = letters.len() == 3 && letters[0] == 'M' && letters[1].is_uppercase() && letters[2].is_lowercase();
        let word: String = raw.chars().skip(usize::from(mega)).flat_map(char::to_lowercase).map(fold_char).collect();
        if mega {
            out.push("mega".into());
        }
        out.push(match word.as_str() {
            "boxes" => "box".into(),
            w if w.len() > 3 && w.ends_with('s') && !w.ends_with("ss") => w[..w.len() - 1].to_string(),
            _ => word,
        });
        raw.clear();
    }
    let mut out = Vec::new();
    let mut raw = String::new();
    for c in name.chars() {
        match c {
            '\'' | '’' => {}
            '&' | '(' | ')' => {
                end(&mut raw, &mut out);
                out.push(if c == '&' { "and".into() } else { c.to_string() });
            }
            c if c.is_alphanumeric() => raw.push(c),
            _ => end(&mut raw, &mut out),
        }
    }
    end(&mut raw, &mut out);
    out
}

fn rewrite(words: &[String], pattern: &str, by: &str) -> Vec<String> {
    let pattern: Vec<&str> = pattern.split(' ').collect();
    let digits = if pattern[0] == "(" { 4 } else { 2 };
    let mut out = Vec::with_capacity(words.len());
    let mut i = 0;
    while i < words.len() {
        let here = words.get(i..i + pattern.len());
        let same = |(w, p): (&String, &&str)| if *p == "#" { number(w) && w.len() <= digits } else { w == p };
        match here.filter(|h| h.iter().zip(&pattern).all(same)) {
            Some(found) => {
                let n = found.iter().find(|w| number(w)).map_or("", String::as_str);
                out.extend(by.split(' ').filter(|w| !w.is_empty()).map(|w| w.replace('#', n)));
                i += pattern.len();
            }
            None => {
                out.push(words[i].clone());
                i += 1;
            }
        }
    }
    out
}

fn words(name: &str) -> Vec<String> {
    let mut words = split(name);
    for i in 1..words.len() {
        // « Series One » = « Series 1 ».
        if matches!(words[i - 1].as_str(), "serie" | "vol" | "volume") {
            if let Some(n) = NUMBERS.iter().position(|w| *w == words[i]) {
                words[i] = (n + 1).to_string();
            }
        }
    }
    if words.first().is_some_and(|w| w == "sm") {
        words.splice(..1, ["sun".to_string(), "moon".to_string()]);
    }
    for (pattern, by) in PHRASES {
        words = rewrite(&words, pattern, by);
    }
    // « Battle Arena Decks: Rayquaza GX vs. Ultra Necrozma GX: Rayquaza GX Deck » : un deck sur les deux.
    if name.split_once(" vs").is_some_and(|(_, rest)| rest.contains(": ")) {
        words.push("half".into());
    }
    words.retain(|w| w != "(" && w != ")");
    words
}

/// Mêmes mots à une lettre près (« Feraligatr », « Feraligator »).
fn close(a: &str, b: &str) -> bool {
    if a == b {
        return true;
    }
    let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
    if a.len().min(b.len()) < 6 || a.len().abs_diff(b.len()) > 1 {
        return false;
    }
    let i = a.iter().zip(&b).take_while(|(x, y)| x == y).count();
    let rest = |w: &[char], from: usize| w.get(from..).unwrap_or(&[]).to_vec();
    rest(&a, i + 1) == rest(&b, i + 1) || rest(&a, i) == rest(&b, i + 1) || rest(&a, i + 1) == rest(&b, i)
}

type Words = BTreeSet<String>;

/// Un nom, chaque mot rangé selon ce qu'il dit du produit.
#[derive(Debug, Default)]
struct Shape {
    all: Words,
    /// « 3-Pack », « Vol. 2 », « 151 ».
    numbers: Words,
    /// « (18 Boosters) », « (3 Cards) ».
    contents: Words,
    container: Words,
    loose: Words,
    mentions: Words,
    subject: Words,
}

impl Shape {
    fn new(name: &str) -> Self {
        let all = words(name).into_iter().filter(|w| !IGNORED.contains(&w.as_str())).collect();
        Self { all, ..Self::default() }.without(&Words::new())
    }

    /// Le même sans les mots du nom de l'extension, inutiles entre produits de la même.
    fn without(&self, known: &Words) -> Self {
        let mut s = Self { all: self.all.clone(), ..Self::default() };
        for w in self.all.difference(known) {
            let slot = match w.as_str() {
                x if number(x.strip_prefix('n').unwrap_or(x)) => &mut s.numbers,
                x if x.strip_prefix(['x', 'c']).is_some_and(number) => &mut s.contents,
                x if CONTAINERS.contains(&x) => &mut s.container,
                x if LOOSE.contains(&x) => &mut s.loose,
                x if MENTIONS.contains(&x) => &mut s.mentions,
                _ => &mut s.subject,
            };
            slot.insert(w.clone());
        }
        s
    }

    /// Un display ou un booster ordinaire de l'extension, sans rien de particulier.
    fn is_plain(&self) -> bool {
        self.container.iter().all(|w| w == "display") && self.numbers.is_empty() && self.contents.is_empty()
    }
}

fn likeness(a: &Shape, b: &Shape) -> f64 {
    a.all.intersection(&b.all).count() as f64 / a.all.union(&b.all).count().max(1) as f64
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Verdict {
    Same,
    Maybe,
    Other,
}

/// `a` : notre scellé ; `b` : la fiche Cardmarket.
fn compare(a: &Shape, b: &Shape, same_set: bool) -> Verdict {
    use Verdict::*;
    let has = |s: &Words, w: &str| s.contains(w);
    // TCGplayer précise « EU Exclusive » ; Cardmarket, qui est européen, pas toujours.
    if a.container != b.container && !a.container.iter().filter(|w| *w != "eu").eq(&b.container) {
        return Other;
    }
    if a.numbers != b.numbers && (!a.numbers.is_empty() && !b.numbers.is_empty() || has(&b.container, "case")) {
        return Other;
    }
    // « Charizard-EX » et « Charizard-GX » : deux coffrets.
    let gx_only = |x: &Shape, y: &Shape| has(&x.mentions, "gx") && has(&y.loose, "ex") && !has(&y.mentions, "gx");
    let sample = SAMPLES.iter().any(|w| has(&b.container, w));
    if gx_only(a, b) || gx_only(b, a) || !sample && !b.contents.is_subset(&a.contents) {
        return Other;
    }
    let shared = |x: &Words, y: &Words| -> usize { x.iter().filter(|w| y.iter().any(|v| close(w, v))).count() };
    if !a.subject.is_empty() && !b.subject.is_empty() && shared(&a.subject, &b.subject) == 0 {
        return Other;
    }
    if a.subject.is_empty() != b.subject.is_empty() {
        return if a.numbers == b.numbers { Maybe } else { Other };
    }
    let extra_subject =
        b.subject.iter().any(|w| !FORMS.contains(&w.as_str()) && !a.subject.iter().any(|v| close(w, v)));
    let telling = b.loose.difference(&a.loose).any(|w| TELLING.contains(&w.as_str()));
    let no_common_kind = !a.loose.is_empty() && !b.loose.is_empty() && a.loose.is_disjoint(&b.loose);
    let new_mention = !b.mentions.is_subset(&a.mentions) && (!a.mentions.is_empty() || !same_set);
    let mega = !same_set && has(&a.all, "mega") != has(&b.all, "mega");
    let differs = extra_subject || a.numbers != b.numbers || !sample && a.contents != b.contents;
    if differs || telling || no_common_kind || new_mention || mega {
        Maybe
    } else {
        Same
    }
}

// ---------------------------------------------------------------------------------------------
// Familles
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
enum Kind {
    Display,
    Etb,
    Tin,
    Booster,
    Blister,
    /// Pochette de TCGplayer qui n'est ni un booster ni un blister.
    Pack,
    Deck,
    Box,
    Case,
    Bundle,
}

/// « Case » : un carton de displays, sauf dans « Card File Case ».
fn is_case(name: &str) -> bool {
    let lower = name.to_lowercase();
    has_word(&lower, "case") && !lower.contains("case file")
}

fn kind_of_ours(s: &SealedRef) -> Kind {
    let lower = s.name_en.to_lowercase();
    if is_case(&lower) {
        return Kind::Case;
    }
    if lower.contains("booster bundle") {
        return Kind::Bundle;
    }
    match s.category.as_str() {
        "booster_box" => Kind::Display,
        "elite_trainer_box" => Kind::Etb,
        "tin" => Kind::Tin,
        _ if lower.contains("deck") => Kind::Deck,
        "blister" if lower.contains("blister") => Kind::Blister,
        "blister" if lower.contains("booster") => Kind::Booster,
        "blister" => Kind::Pack,
        // « First Partner Pack (Galar) », « Obsidian Flames Fun Pack ».
        _ if ["pack", "packs", "booster"].iter().any(|w| has_word(&lower, w))
            && !["box", "collection", "set of"].iter().any(|w| lower.contains(w)) =>
        {
            Kind::Pack
        }
        _ => Kind::Box,
    }
}

fn kind_of_theirs(p: &CmProduct) -> Option<Kind> {
    let by_category = match p.category_name.as_str() {
        "Pokémon Display" => Kind::Display,
        "Pokémon Elite Trainer Boxes" => Kind::Etb,
        "Pokémon Tins" => Kind::Tin,
        "Pokémon Booster" => Kind::Booster,
        "Pokémon Blisters" => Kind::Blister,
        "Pokémon Theme Decks" | "Pokémon Trainer Kits" => Kind::Deck,
        "Pokémon Box Set" => Kind::Box,
        _ => return None,
    };
    Some(if is_case(&p.name) {
        Kind::Case
    } else if p.name.to_lowercase().contains("booster bundle") {
        Kind::Bundle
    } else {
        by_category
    })
}

fn compatible(ours: Kind, theirs: Kind) -> bool {
    use Kind::*;
    match ours {
        Display | Case | Booster | Bundle => theirs == ours,
        Etb => matches!(theirs, Etb | Box),
        Tin => matches!(theirs, Tin | Box),
        Blister => matches!(theirs, Blister | Box),
        Pack => matches!(theirs, Booster | Blister | Box | Deck),
        Deck => matches!(theirs, Deck | Box),
        Box => matches!(theirs, Box | Deck | Tin | Etb | Blister),
    }
}

/// `None` : ni un scellé, ni un lot (accessoires, codes en ligne…).
pub fn category_of_product(product: &CmProduct) -> Option<SealedCategory> {
    kind_of_theirs(product).map(category_of)
}

fn category_of(kind: Kind) -> SealedCategory {
    match kind {
        Kind::Display => SealedCategory::BoosterBox,
        Kind::Etb => SealedCategory::EliteTrainerBox,
        Kind::Tin => SealedCategory::Tin,
        Kind::Booster | Kind::Blister | Kind::Pack => SealedCategory::Blister,
        Kind::Bundle => SealedCategory::BoosterBundle,
        Kind::Case => SealedCategory::Case,
        Kind::Deck | Kind::Box => SealedCategory::CollectionBox,
    }
}

// ---------------------------------------------------------------------------------------------
// Rapprochement
// ---------------------------------------------------------------------------------------------

/// TCGplayer vend à part la 1re édition, Cardmarket n'a qu'une fiche par produit.
fn is_first_print(name: &str) -> bool {
    let lower = name.to_lowercase();
    lower.contains("1st edition") || lower.contains("shadowless")
}

fn is_japanese(id: &str) -> bool {
    id.starts_with("pkmn-jp-")
}

/// Nom sans l'extension que TCGplayer met parfois devant (« SM - Team Up — … »).
fn own_name(name: &str) -> String {
    let name = name.replace("(JP)", "");
    name.rsplit(" — ").next().unwrap_or(&name).to_string()
}

fn most_common<V: Ord + Copy>(votes: HashMap<i64, BTreeMap<V, usize>>) -> HashMap<i64, V> {
    let best = |v: BTreeMap<V, usize>| v.into_iter().max_by_key(|(k, n)| (*n, std::cmp::Reverse(*k)));
    votes.into_iter().filter_map(|(k, v)| Some((k, best(v)?.0))).collect()
}

/// Nom d'une fiche Cardmarket tel qu'il s'affiche : « WCD 2010: Boltevoir Deck » est un « 2010 World
/// Championship Deck », « MRayquaza » est « M Rayquaza ».
fn display_name(name: &str) -> String {
    let spaced = |w: &str| {
        let mut letters = w.chars();
        let mega = letters.next() == Some('M')
            && letters.next().is_some_and(char::is_uppercase)
            && letters.next().is_some_and(char::is_lowercase);
        if mega { format!("M {}", &w[1..]) } else { w.to_string() }
    };
    let name = name.replace("\"\"", "\"").split_whitespace().map(spaced).collect::<Vec<_>>().join(" ");
    match name.strip_prefix("WCD ").and_then(|rest| rest.split_at_checked(4)) {
        Some((year, rest)) if number(year) => {
            format!("{year} World Championship Deck{}", rest.strip_suffix(" Deck").unwrap_or(rest))
        }
        _ => name,
    }
}

struct Ours<'a> {
    item: &'a SealedRef,
    kind: Kind,
    group: Option<u64>,
    full: Shape,
    own: Shape,
}

/// Écart de ressemblance à partir duquel un candidat l'emporte nettement sur le suivant.
const CLEAR_LEAD: f64 = 0.08;
const CLEAR_RIVAL: f64 = 0.05;

/// Relie les scellés du catalogue aux fiches Cardmarket, et liste les fiches qu'il n'a pas.
pub fn match_sealed(m: &Markets) -> SealedMatches {
    // Extension Cardmarket → groupe TCGplayer, et extension du catalogue : là où sont ses cartes.
    let expansion_of: HashMap<i64, i64> = m.singles.iter().map(|p| (p.id_product, p.id_expansion)).collect();
    let mut groups: HashMap<i64, BTreeMap<u64, usize>> = HashMap::new();
    let mut homes: HashMap<i64, BTreeMap<&str, usize>> = HashMap::new();
    for c in &m.cards {
        let Some(x) = expansion_of.get(&c.cardmarket) else { continue };
        *homes.entry(*x).or_default().entry(c.set_id).or_default() += 1;
        if let Some(group) = c.tcgplayer.and_then(|p| m.group_of.get(&p)) {
            *groups.entry(*x).or_default().entry(*group).or_default() += 1;
        }
    }
    let group_of = most_common(groups);
    let home_of = most_common(homes.clone());
    // Trois séries de distributeurs dans une même extension Cardmarket : le nom du produit départage.
    let best_home = |p: &CmProduct| -> Option<String> {
        let votes = homes.get(&p.id_expansion)?;
        let total: usize = votes.values().sum();
        let named = words(&p.name);
        let shared = |set: &str| m.set_names.get(set).map_or(0, |n| words(n).iter().filter(|w| named.contains(w)).count());
        votes
            .iter()
            .filter(|(_, n)| **n * 5 >= total)
            .max_by_key(|(set, n)| (shared(set), **n, std::cmp::Reverse(**set)))
            .map(|(set, _)| set.to_string())
    };
    let known_groups: HashSet<u64> = group_of.values().copied().collect();

    // Premier passage : tous les mots du nom de TCGplayer se retrouvent chez Cardmarket.
    let named = |japanese: bool| -> Vec<SealedRef> {
        m.sealed
            .iter()
            .filter(|s| cardmarket_id(&s.id).is_none() && is_japanese(&s.id) == japanese)
            .filter(|s| s.id.starts_with("pkmn-"))
            .cloned()
            .collect()
    };
    let mut links: BTreeMap<String, i64> =
        match_sealed_to_cardmarket(&named(false), m.products).into_iter().collect();
    let done: HashSet<i64> = links.values().copied().collect();

    // Une extension d'Occident a ses cartes « code en ligne », les autres non.
    let mut has_codes: HashMap<i64, bool> = HashMap::new();
    for p in m.singles {
        *has_codes.entry(p.id_expansion).or_default() |= p.name.contains("Code Card");
    }
    let foreign_expansions: HashSet<i64> = m
        .products
        .iter()
        .filter(|p| kind_of_theirs(p).is_some() && !home_of.contains_key(&p.id_expansion))
        .filter(|p| {
            let recent = p.id_expansion >= FIRST_ASIAN_EXPANSION && has_codes.get(&p.id_expansion) == Some(&false);
            recent || is_other_asian(&p.name)
        })
        .map(|p| p.id_expansion)
        .collect();
    let foreign = |p: &CmProduct| foreign_expansions.contains(&p.id_expansion) || is_other_asian(&p.name);

    let ours: Vec<Ours> = m
        .sealed
        .iter()
        .filter(|s| s.id.starts_with("pkmn-") && cardmarket_id(&s.id).is_none())
        .map(|s| Ours {
            item: s,
            kind: kind_of_ours(s),
            group: s.id.rsplit('-').next().and_then(|t| t.parse().ok()).and_then(|p: i64| m.group_of.get(&p)).copied(),
            full: Shape::new(&s.name_en),
            own: Shape::new(&own_name(&s.name_en)),
        })
        .collect();
    let mut in_group: HashMap<u64, Vec<usize>> = HashMap::new();
    let mut with_word: HashMap<&str, Vec<usize>> = HashMap::new();
    for (i, o) in ours.iter().enumerate() {
        if let Some(g) = o.group {
            in_group.entry(g).or_default().push(i);
        }
        for w in &o.full.all {
            with_word.entry(w).or_default().push(i);
        }
    }

    // Mots du nom de chaque extension, sous ses deux noms.
    let set_words = |expansion: i64| -> Words {
        let group = group_of.get(&expansion).and_then(|g| m.group_names.get(g)).map(|n| match n.split_once(": ") {
            // « SV10: Destined Rivals » : le code n'est pas dans les noms des produits.
            Some((code, name)) if code.len() <= 12 && !code.chars().any(char::is_lowercase) => name,
            _ => n,
        });
        let home = home_of.get(&expansion).and_then(|s| m.set_names.get(s)).copied();
        group
            .into_iter()
            .chain(home)
            .flat_map(words)
            .filter(|w| w == "battle" || !is_packaging(w))
            .collect()
    };
    let mut words_of: HashMap<i64, Words> = HashMap::new();
    for p in m.products {
        words_of.entry(p.id_expansion).or_insert_with(|| set_words(p.id_expansion));
    }

    // Fiches en double chez Cardmarket : même extension, mêmes mots.
    let twin_key = |p: &CmProduct, k: Kind| {
        let words: Words = words(&p.name).into_iter().filter(|w| w != "pokemon").collect();
        (p.id_expansion, category_of(k).as_str(), words)
    };
    let mut seen: HashSet<(i64, &str, Words)> = HashSet::new();
    let mut left: Vec<(&CmProduct, Kind)> = Vec::new();
    for p in m.products {
        let Some(kind) = kind_of_theirs(p) else { continue };
        if done.contains(&p.id_product) {
            seen.insert(twin_key(p, kind));
        } else if !foreign(p) && !words(&p.name).iter().any(|w| w == "empty") {
            left.push((p, kind));
        }
    }
    left.sort_by_key(|(p, _)| (!m.quoted.contains(&p.id_product), p.id_product));
    left.retain(|(p, kind)| seen.insert(twin_key(p, *kind)));

    let japanese = |p: &CmProduct| -> Option<bool> {
        if p.name.starts_with("WCD ") {
            return Some(false);
        }
        if has_word(&p.name, "JP") {
            return Some(true);
        }
        let lower = p.name.to_lowercase();
        let home = home_of.get(&p.id_expansion).map(|s| is_japanese(s));
        home.or_else(|| JAPANESE_ONLY.iter().any(|w| lower.contains(w)).then_some(true))
    };

    // Pour chaque fiche, les scellés du catalogue qui pourraient être elle.
    let mut found: Vec<Vec<(Verdict, f64, usize)>> = Vec::with_capacity(left.len());
    let mut claims: HashMap<usize, Vec<(f64, i64)>> = HashMap::new();
    for (p, kind) in &left {
        let known = &words_of[&p.id_expansion];
        let full = Shape::new(&p.name);
        let short = full.without(known);
        let group = group_of.get(&p.id_expansion).copied();
        let same_group: HashSet<usize> =
            group.and_then(|g| in_group.get(&g)).into_iter().flatten().copied().collect();
        let mut candidates: BTreeSet<usize> = same_group.iter().copied().collect();
        for w in full.all.iter().filter(|w| !is_packaging(w)) {
            candidates.extend(with_word.get(w.as_str()).into_iter().flatten());
        }
        let mut rows = Vec::new();
        for i in candidates {
            let o = &ours[i];
            let wrong_language = japanese(p).is_some_and(|jp| jp != is_japanese(&o.item.id));
            if links.contains_key(&o.item.id) || !compatible(o.kind, *kind) || wrong_language {
                continue;
            }
            let score = likeness(&o.own, &full).max(likeness(&o.full, &full));
            let mut verdict = if same_group.contains(&i) {
                match compare(&o.own.without(known), &short, true) {
                    Verdict::Maybe if score < 0.34 => Verdict::Other,
                    v => v,
                }
            } else {
                let elsewhere = group.is_some() && o.group.is_some_and(|g| known_groups.contains(&g)) && score < 0.8;
                match compare(&o.own, &full, false) {
                    _ if elsewhere => Verdict::Other,
                    Verdict::Same if (0.45..0.6).contains(&score) => Verdict::Maybe,
                    _ if score < 0.6 => Verdict::Other,
                    v => v,
                }
            };
            if is_first_print(&o.item.name_en) && verdict != Verdict::Other {
                verdict = if is_japanese(&o.item.id) { Verdict::Maybe } else { Verdict::Other };
            }
            if verdict == Verdict::Other {
                continue;
            }
            if verdict == Verdict::Same {
                claims.entry(i).or_default().push((score, p.id_product));
            }
            rows.push((verdict, score, i));
        }
        rows.sort_by(|a, b| a.0.cmp(&b.0).then(b.1.total_cmp(&a.1)).then(ours[a.2].item.id.cmp(&ours[b.2].item.id)));
        found.push(rows);
    }
    for list in claims.values_mut() {
        list.sort_by(|a, b| b.0.total_cmp(&a.0).then(b.1.cmp(&a.1)));
    }

    let mut out = SealedMatches::default();
    let mut unsure: Vec<(&CmProduct, Kind)> = Vec::new();
    let mut alone: Vec<(&CmProduct, Kind)> = Vec::new();
    for ((p, kind), rows) in left.iter().zip(&found) {
        let same: Vec<_> = rows.iter().filter(|r| r.0 == Verdict::Same).collect();
        let Some((_, score, i)) = same.first() else {
            if rows.is_empty() { &mut alone } else { &mut unsure }.push((p, *kind));
            continue;
        };
        let rivals = &claims[i];
        let clear = !rows.iter().any(|r| r.0 == Verdict::Maybe && r.1 >= *score)
            && same.get(1).is_none_or(|second| score - second.1 >= CLEAR_LEAD)
            && rivals[0].1 == p.id_product
            && rivals.get(1).is_none_or(|second| rivals[0].0 - second.0 >= CLEAR_RIVAL);
        if clear {
            links.insert(ours[*i].item.id.clone(), p.id_product);
        } else {
            unsure.push((p, *kind));
        }
    }

    // Une extension n'a qu'un display (ou qu'un booster) ordinaire de chaque côté : c'est le même,
    // quelle que soit la traduction (« Mask of Change », « Transformation Mask »).
    let ordinary = |k: Kind| matches!(k, Kind::Display | Kind::Booster);
    let mut our_plain: HashMap<(u64, Kind), Vec<usize>> = HashMap::new();
    for (i, o) in ours.iter().enumerate().filter(|(_, o)| ordinary(o.kind) && o.own.is_plain()) {
        if let Some(g) = o.group.filter(|_| !is_first_print(&o.item.name_en)) {
            our_plain.entry((g, o.kind)).or_default().push(i);
        }
    }
    let mut their_plain: HashMap<(u64, Kind), Vec<i64>> = HashMap::new();
    for p in m.products.iter().filter(|p| !foreign(p) && !has_word(&p.name, "special")) {
        let (Some(kind), Some(g)) = (kind_of_theirs(p), group_of.get(&p.id_expansion)) else { continue };
        if ordinary(kind) && Shape::new(&p.name).without(&words_of[&p.id_expansion]).is_plain() {
            their_plain.entry((*g, kind)).or_default().push(p.id_product);
        }
    }
    let taken: HashSet<i64> = links.values().copied().collect();
    for (key, list) in our_plain {
        let ([i], Some([product])) = (list.as_slice(), their_plain.get(&key).map(Vec::as_slice)) else { continue };
        if !links.contains_key(&ours[*i].item.id) && !taken.contains(product) {
            links.insert(ours[*i].item.id.clone(), *product);
        }
    }

    let linked: HashSet<i64> = links.values().copied().collect();
    out.unsure = unsure.iter().filter(|(p, _)| !linked.contains(&p.id_product)).count();
    out.missing = alone
        .into_iter()
        .filter(|(p, _)| m.quoted.contains(&p.id_product))
        .filter(|(p, _)| !linked.contains(&p.id_product))
        .map(|(p, kind)| MissingSealed {
            product: p.id_product,
            name: display_name(&p.name),
            category: category_of(kind),
            set_id: best_home(p),
            japanese: japanese(p).unwrap_or(false),
            added: p.date_added.as_deref().and_then(|d| d.get(..10)).and_then(|d| d.parse().ok()),
        })
        .collect();
    for id in m.sealed.iter().map(|s| &s.id) {
        if let Some(product) = cardmarket_id(id) {
            links.insert(id.clone(), product);
        }
    }
    out.links = links;
    out
}

// ---------------------------------------------------------------------------------------------
// Prix
// ---------------------------------------------------------------------------------------------

/// Écart au-delà duquel deux prix d'un scellé se contredisent.
const SEALED_GAP: f64 = 3.0;

fn agree(a: i64, b: i64) -> bool {
    a.min(b) > 0 && a.max(b) as f64 / a.min(b) as f64 <= SEALED_GAP
}

/// Un scellé ancien se vend une fois par an : sa tendance Cardmarket peut dater, ou valoir 0,02 €.
/// Une cote ne compte que si un autre prix la confirme : la tendance d'abord, sinon une moyenne des
/// ventes, marquée « estimation » ; sinon rien, et une annonce seule n'est pas une cote.
/// `average` : prix de vente moyen du guide Cardmarket.
pub fn confirm_sealed_price(e: &mut PriceFeedEntry, average: Option<i64>) {
    let usd = e.tp_market_usd.map(usd_to_eur_cents);
    let known = [e.cm_trend, average, e.cm_avg7, e.cm_avg30, e.cm_avg1, usd, e.cm_low];
    let confirmed = (0..4).find_map(|i| {
        let price = known[i]?;
        (0..known.len()).any(|j| j != i && known[j].is_some_and(|other| agree(price, other))).then_some((i, price))
    });
    match confirmed {
        Some((0, _)) => {}
        Some((_, price)) => {
            e.cm_trend = Some(price);
            e.estimated = true;
        }
        None => (e.cm_trend, e.cm_low, e.cm_avg1, e.cm_avg7, e.cm_avg30) = (None, None, None, None, None),
    }
}

/// Cote d'un scellé d'après le seul guide Cardmarket.
pub fn sealed_quote(price: &CmPriceEntry) -> PriceFeedEntry {
    PriceFeedEntry {
        cm_low: cents(price.low),
        cm_trend: cents(price.trend),
        cm_avg1: cents(price.avg1),
        cm_avg7: cents(price.avg7),
        cm_avg30: cents(price.avg30),
        cm_product_id: Some(price.id_product),
        ..Default::default()
    }
}

/// Fiches Cardmarket dont le prix tient debout, sans même regarder le marché américain.
pub fn quoted_products(guide: &CmPriceGuide) -> HashSet<i64> {
    guide
        .price_guides
        .iter()
        .filter(|p| {
            let mut quote = sealed_quote(p);
            confirm_sealed_price(&mut quote, cents(p.avg));
            quote.cm_trend.is_some()
        })
        .map(|p| p.id_product)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ours(id: &str, name: &str, category: &str) -> SealedRef {
        SealedRef { id: id.into(), name_en: name.into(), category: category.into() }
    }

    fn theirs(id: i64, name: &str, kind: &str, expansion: i64) -> CmProduct {
        CmProduct {
            id_product: id,
            name: name.into(),
            category_name: format!("Pokémon {kind}"),
            id_expansion: expansion,
            ..Default::default()
        }
    }

    fn verdict(a: &str, b: &str) -> Verdict {
        compare(&Shape::new(a), &Shape::new(b), true)
    }

    #[test]
    fn both_markets_names_give_the_same_words() {
        for (a, b) in [
            ("Pokémon Center Elite Trainer Box", "Pokemon Center ETB"),
            ("Trick or Trade BOOster Bundle 2023 (120 ct)", "Trick or Trade 2023 BOOster Bundle (120 Packs)"),
            ("Autumn 2016 Collector Chest", "Fall 2016 Collector's Chest"),
            ("SM - Team Up Booster Box", "Sun & Moon - Team Up Booster Box"),
            ("Prize Pack Series One", "Prize Pack Series 1"),
            ("MBlastoise EX", "Mega Blastoise EX"),
        ] {
            assert_eq!(Shape::new(a).all, Shape::new(b).all, "{a}");
        }
        assert!(Shape::new("Pokemon Card 151 Booster Pack").numbers.contains("151"), "pas un lot de 151 boosters");
        assert!(Shape::new("3 Pack Blister").numbers.contains("n3"));
        assert!(Shape::new("Booster Box (18 Boosters)").contents.contains("x18"));
    }

    #[test]
    fn a_product_is_only_linked_to_its_equal() {
        use Verdict::*;
        for (a, b, expected) in [
            ("Premium Checklane Blister [Togekiss]", "Togekiss Premium Checklane Blister", Same),
            ("Tin [Feraligatr]", "Feraligator Tin", Same),
            ("Aegislash ex Box (EU Exclusive)", "Aegislash ex Box", Same),
            ("Obsidian Flames Fun Pack", "Obsidian Flames Fun Pack (3 Cards)", Same),
            ("V Battle Deck Bundle [Venusaur V/Blastoise V]", "V Battle Deck: Venusaur V vs. Blastoise V", Same),
            // Un carton, un demi-display, un autre Pokémon : d'autres produits.
            ("Booster Box", "Booster Box Case", Other),
            ("Booster Box", "Booster Box (18 Boosters)", Other),
            ("Sleeved Booster Case", "24 Sleeved Booster Case", Other),
            ("3 Pack Blister [Eevee]", "Togekiss 3-Pack Blister", Other),
            ("Tin [Iron Leaves ex]", "Iron Leaves ex Tin (EU Version)", Other),
            ("Charizard GX Box", "Charizard EX Box", Other),
            ("Battle Arena Decks [Rayquaza GX & Ultra Necrozma GX]",
                "Battle Arena Decks: Rayquaza GX vs. Ultra Necrozma GX: Rayquaza GX Deck", Other),
            ("Collection [Charizard ex]", "Charizard ex Special Collection", Maybe),
        ] {
            assert_eq!(verdict(a, b), expected, "{a} / {b}");
        }
    }

    #[test]
    fn cards_tell_which_expansion_a_sealed_belongs_to() {
        let sealed = [
            ours("pkmn-sealed-10", "Destined Rivals Booster Pack", "blister"),
            ours("pkmn-sealed-11", "Destined Rivals 3 Pack Blister [Zebstrika]", "blister"),
            ours("pkmn-jp-sealed-20", "Transformation Mask Booster Box (JP)", "booster_box"),
            ours("pkmn-sealed-cm500", "Oddish Tin", "tin"),
        ];
        let mut code = theirs(902, "Code Card: Destined Rivals", "Single", 1);
        code.category_name = "Pokémon Single".into();
        let singles = [
            theirs(900, "Pikachu", "Single", 1),
            theirs(901, "Ogerpon", "Single", 2),
            theirs(903, "皮卡丘", "Single", 6_400),
            code,
        ];
        let products = [
            theirs(100, "Destined Rivals Booster", "Booster", 1),
            theirs(101, "Destined Rivals: Zebstrika 3-Pack Blister", "Blisters", 1),
            theirs(102, "Destined Rivals Booster Box (18 Boosters)", "Display", 1),
            theirs(103, "Destined Rivals: Mystery Tin", "Tins", 1),
            theirs(200, "Mask of Change Booster Box", "Display", 2),
            theirs(300, "Gem Pack Gift Box", "Box Set", 6_400),
            theirs(500, "Oddish Tin", "Tins", 1),
        ];
        let found = match_sealed(&Markets {
            sealed: &sealed,
            products: &products,
            singles: &singles,
            cards: vec![
                LinkedCard { set_id: "pkmn-sv10", cardmarket: 900, tcgplayer: Some(1) },
                LinkedCard { set_id: "pkmn-jp-SV6", cardmarket: 901, tcgplayer: Some(2) },
            ],
            set_names: HashMap::from([("pkmn-sv10", "Destined Rivals"), ("pkmn-jp-SV6", "Transformation Mask")]),
            group_of: HashMap::from([(1, 50), (10, 50), (11, 50), (2, 60), (20, 60)]),
            group_names: HashMap::from([(50, "SV10: Destined Rivals"), (60, "SV6: Transformation Mask")]),
            quoted: HashSet::from([102, 300, 500]),
        });
        let links: Vec<(&str, i64)> = found.links.iter().map(|(id, p)| (id.as_str(), *p)).collect();
        assert_eq!(
            links,
            // Le seul display ordinaire de chaque côté : même produit, malgré deux traductions du nom.
            [("pkmn-jp-sealed-20", 200), ("pkmn-sealed-10", 100), ("pkmn-sealed-11", 101), ("pkmn-sealed-cm500", 500)],
        );
        let missing: Vec<(String, Option<&str>)> =
            found.missing.iter().map(|m| (m.catalog_id(), m.set_id.as_deref())).collect();
        assert_eq!(
            missing,
            // Ni la boîte sans prix, ni le coffret d'une extension chinoise.
            [("pkmn-sealed-cm102".to_string(), Some("pkmn-sv10")), ("pkmn-sealed-cm500".to_string(), Some("pkmn-sv10"))],
        );
        assert_eq!(cardmarket_id("pkmn-jp-sealed-cm606356"), Some(606356));
        assert_eq!(cardmarket_id("pkmn-sealed-606356"), None);
    }

    #[test]
    fn a_price_needs_a_second_one_to_agree() {
        let quote = |trend, avg7, avg30, low| PriceFeedEntry {
            cm_trend: trend,
            cm_avg7: avg7,
            cm_avg30: avg30,
            cm_low: low,
            ..Default::default()
        };
        // Tendance confirmée par la moyenne des ventes.
        let mut e = quote(Some(10_000), None, None, Some(39_000));
        confirm_sealed_price(&mut e, Some(12_000));
        assert_eq!((e.cm_trend, e.estimated), (Some(10_000), false));
        // Une tendance de 0,02 € : la moyenne la remplace, comme estimation.
        let mut e = quote(Some(2), None, Some(9_500), Some(8_000));
        confirm_sealed_price(&mut e, Some(9_000));
        assert_eq!((e.cm_trend, e.estimated), (Some(9_000), true));
        // Le marché américain confirme aussi.
        let mut e = PriceFeedEntry { tp_market_usd: Some(10_000), ..quote(Some(9_000), None, None, None) };
        confirm_sealed_price(&mut e, None);
        assert_eq!(e.cm_trend, Some(9_000));
        // Une annonce seule, ou deux prix qui se contredisent : pas de cote.
        for (trend, low) in [(None, Some(149_900)), (Some(100), Some(149_900))] {
            let mut e = quote(trend, None, None, low);
            confirm_sealed_price(&mut e, None);
            assert_eq!((e.cm_trend, e.cm_low), (None, None));
        }
    }

    #[test]
    fn names_are_shown_in_full() {
        for (raw, shown) in [
            ("WCD 2010: Boltevoir Deck", "2010 World Championship Deck: Boltevoir"),
            ("Double ex Start Deck \"\"Generations\"\"", "Double ex Start Deck \"Generations\""),
            ("MRayquaza EX Box", "M Rayquaza EX Box"),
            ("Mew Tin", "Mew Tin"),
        ] {
            assert_eq!(display_name(raw), shown);
        }
    }
}
