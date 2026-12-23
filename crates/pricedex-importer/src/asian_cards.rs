//! Cartes coréennes et chinoises (écriture traditionnelle), reprises du catalogue libre PTCG-database
//! (licence MIT), qui a aussi les japonaises.
//!
//! Chaque carte est reliée à sa jumelle, la carte japonaise de même dessin de notre catalogue : elle en
//! tient son nom français, son extension et un prix de repère. Tout est pur ici, sauf la lecture des fichiers.

use std::collections::{BTreeMap, HashMap};
use std::hash::Hash;
use std::path::{Path, PathBuf};

use chrono::NaiveDate;
use pricedex_db::catalog_update::{CardUpdate, SetUpdate};
use pricedex_db::language_packs::{LanguagePack, LANGUAGE_PACK_VERSION};
use pricedex_domain::{language_prefix, CardFinish, CardLanguage};
use serde::{Deserialize, Deserializer};
use serde_json::Value;

use crate::catalog_builder::{content_revision, is_unknown_rarity, most_voted};

#[cfg(test)]
mod tests;
mod twins;

pub use twins::Japan;
use twins::{basic_energy, trainer, Likeness, Twin};

/// Carte du catalogue libre ; ce qu'il ne sait pas est vide.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct OpenCard {
    #[serde(deserialize_with = "text")]
    pub name: String,
    #[serde(deserialize_with = "text")]
    pub card_type: String,
    #[serde(deserialize_with = "text")]
    pub img: String,
    #[serde(deserialize_with = "text")]
    pub set_name: String,
    #[serde(deserialize_with = "text")]
    pub set_full_name: String,
    #[serde(deserialize_with = "text")]
    pub number: String,
    #[serde(deserialize_with = "text")]
    pub set_total: String,
    #[serde(deserialize_with = "text")]
    pub rarity: String,
    #[serde(rename = "author", deserialize_with = "text")]
    pub illustrator: String,
    #[serde(rename = "pokedex_number", deserialize_with = "text")]
    pub species: String,
    /// Espèce, points de vie, coûts, dégâts et illustrateur : le même pour toutes les impressions d'un dessin.
    #[serde(rename = "card_key", deserialize_with = "text")]
    pub face: String,
    /// « BS2024012001 » : 1re carte du 12e produit coréen de 2024.
    #[serde(deserialize_with = "text")]
    pub ko_id: String,
}

/// Le même champ est tantôt un texte, tantôt un nombre, une liste ou `null`.
fn text<'de, D: Deserializer<'de>>(d: D) -> Result<String, D::Error> {
    fn plain(value: &Value) -> String {
        match value {
            Value::String(s) => s.split_whitespace().collect::<Vec<_>>().join(" "),
            Value::Number(n) => n.to_string(),
            Value::Array(all) => all.iter().map(plain).filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" / "),
            _ => String::new(),
        }
    }
    Ok(plain(&Value::deserialize(d)?))
}

/// Nombre écrit au début : « 076(좌측) » → 76, « 09 8 » → 98, « No.151 » → 151. Rien pour « SV-P » ou « -1 ».
fn leading_number(text: &str) -> Option<u32> {
    let text = text.trim_start_matches("No.").chars().filter(|c| !c.is_whitespace());
    text.take_while(char::is_ascii_digit).collect::<String>().parse().ok()
}

/// Nom d'origine, sans les mentions que la source y ajoute : « <奇樹的>電海燕ex », « 正輝的輸送[支援者] »,
/// « 기라티나플라스마단 » (carte de la Team Plasma).
fn local_name(name: &str) -> String {
    let name = name.replace(['<', '>', '\u{200c}'], "");
    let name = name.split_once('[').map_or(name.as_str(), |(plain, _)| plain).trim();
    name.strip_suffix("플라스마단").filter(|plain| !plain.is_empty()).unwrap_or(name).trim().to_string()
}

/// Le même nom sans espace ni caractère pleine largeur : la source les met au hasard.
fn trainer_key(name: &str) -> String {
    let half = |c: char| match c {
        '\u{ff01}'..='\u{ff5e}' => char::from_u32(c as u32 - 0xfee0).unwrap_or(c),
        _ => c,
    };
    local_name(name).chars().filter(|c| !c.is_whitespace()).map(half).collect()
}

/// Ce qui suit le nom d'un Pokémon s'écrit pareil partout ; le plus long d'abord.
const SUFFIXES: [&str; 9] = ["V-UNION", "VSTAR", "BREAK", "VMAX", "LV.X", "GX", "EX", "ex", "V"];

/// « 리자몽 ex » → (« 리자몽 », « ex »).
fn split_suffix(name: &str) -> (&str, Option<&'static str>) {
    let found = SUFFIXES.iter().find_map(|s| Some((name.strip_suffix(s)?.trim_end(), *s)));
    found.map_or((name, None), |(plain, suffix)| (plain, Some(suffix)))
}

fn count<T: Eq + Hash>(items: impl Iterator<Item = T>) -> HashMap<T, usize> {
    items.fold(HashMap::new(), |mut counts, item| {
        *counts.entry(item).or_default() += 1;
        counts
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Kind {
    Pokemon,
    /// Dresseur ou Énergie spéciale.
    Trainer,
    BasicEnergy,
}

impl OpenCard {
    fn kind(&self) -> Kind {
        /// Débuts du genre imprimé. Celui des cartes de la Team Plasma est suivi du nom de la carte.
        const TRAINERS: [&str; 18] = [
            "グッズ",
            "ポケモンのどうぐ",
            "ワザマシン",
            "トレーナー",
            "サポート",
            "スタジアム",
            "特殊エネルギー",
            "아이템",
            "포켓몬의 도구",
            "서포트",
            "서포터",
            "스타디움",
            "특수 에너지",
            "物品卡",
            "寶可夢道具",
            "支援者卡",
            "競技場卡",
            "特殊能量卡",
        ];
        let begins = |words: &[&str]| words.iter().any(|w| self.card_type.starts_with(w));
        if begins(&TRAINERS) {
            Kind::Trainer
        } else if begins(&["基本エネルギー", "기본 에너지", "基本能量卡"]) {
            Kind::BasicEnergy
        } else {
            Kind::Pokemon
        }
    }

    fn species(&self) -> Option<u32> {
        leading_number(&self.species)
    }

    /// Secrète : son numéro dépasse le total imprimé.
    fn is_secret(&self) -> bool {
        leading_number(&self.number).zip(leading_number(&self.set_total)).is_some_and(|(n, total)| n > total)
    }

    /// « SV-P » pour une carte promotionnelle ; la source l'écrit à la place du total ou du numéro.
    fn promo_series(&self) -> Option<&str> {
        // « 112XY-P »
        let series = |t: &'_ str| t.trim_start_matches(|c: char| c.is_ascii_digit()).len();
        let written = [&self.set_total, &self.number, &self.set_name].into_iter().find(|t| t.ends_with("-P"));
        written.map(|t| &t[t.len() - series(t)..]).or(match (self.set_name.as_str(), self.set_total.as_str()) {
            ("dppromo", "BW") => Some("BW-P"),
            ("dppromo", _) => Some("DP-P"),
            _ => None,
        })
    }

    /// Adresse de l'image chez l'éditeur. Le serveur coréen du catalogue libre n'a plus les séries récentes :
    /// le site officiel les a toutes. Rien pour une adresse inattendue.
    fn image(&self) -> Option<String> {
        if let Some(path) = self.img.strip_prefix("https://cards.image.pokemonkorea.co.kr/data/") {
            let path = path.rsplit_once('.')?.0;
            return Some(format!("https://pokemoncard.co.kr/public-assets/home/data/cards.image_www/data/{path}.webp"));
        }
        self.img.starts_with("https://asia.pokemon-card.com/tw/card-img/").then(|| self.img.clone())
    }

    /// Ce qui distingue une carte sans numéro : son identifiant coréen, son type (« LIG ») ou son image.
    fn unnumbered_tail(&self) -> &str {
        let file = || self.img.rsplit('/').next().and_then(|f| f.split('.').next()).unwrap_or_default();
        [self.ko_id.as_str(), self.number.as_str()]
            .into_iter()
            .find(|t| !t.is_empty() && t.chars().all(|c| c.is_ascii_alphanumeric()))
            .unwrap_or_else(file)
    }
}

/// Lit toutes les cartes d'une langue, dans l'ordre des fichiers. Un fichier illisible est passé.
pub fn read_open_cards(dir: &Path) -> std::io::Result<Vec<OpenCard>> {
    let mut paths: Vec<PathBuf> = Vec::new();
    for set in std::fs::read_dir(dir)? {
        let set = set?.path();
        if set.is_dir() {
            for card in std::fs::read_dir(set)? {
                paths.push(card?.path());
            }
        }
    }
    paths.retain(|p| p.extension().is_some_and(|e| e == "json"));
    paths.sort();
    let mut cards = paths.iter().filter_map(|p| serde_json::from_slice(&std::fs::read(p).ok()?).ok()).collect::<Vec<_>>();
    settle_species(&mut cards);
    Ok(cards)
}

/// Quelques fiches portent l'espèce de la carte voisine, ou aucune : toutes les cartes d'un même nom prennent
/// la plus fréquente.
fn settle_species(cards: &mut [OpenCard]) {
    let named = |card: &OpenCard| split_suffix(&local_name(&card.name)).0.to_string();
    let mut votes: HashMap<String, HashMap<u32, usize>> = HashMap::new();
    for card in cards.iter() {
        if let Some(species) = card.species().filter(|_| card.kind() == Kind::Pokemon) {
            *votes.entry(named(card)).or_default().entry(species).or_default() += 1;
        }
    }
    let settled: HashMap<String, u32> = votes
        .into_iter()
        .filter_map(|(name, votes)| {
            let all: usize = votes.values().sum();
            let best = votes.values().max().copied()?;
            (best * 3 >= all * 2).then(|| Some((name, most_voted(votes)?)))?
        })
        .collect();
    for card in cards.iter_mut().filter(|c| c.kind() == Kind::Pokemon) {
        if let Some(species) = settled.get(&named(card)) {
            card.species = species.to_string();
        }
    }
}

/// Rareté imprimée sur les cartes coréennes, dans les mots de notre catalogue japonais.
fn printed_rarity(code: &str) -> Option<&'static str> {
    const RARITIES: [(&str, &str); 22] = [
        ("C", "Common"),
        ("U", "Uncommon"),
        ("R", "Rare"),
        ("RR", "Double Rare"),
        ("RRR", "Triple Rare"),
        ("SR", "Super Rare"),
        ("AR", "Art Rare"),
        ("SAR", "Special Art Rare"),
        ("UR", "Ultra Rare"),
        ("HR", "Hyper Rare"),
        ("S", "Shiny Rare"),
        ("SSR", "Shiny Secret Rare"),
        ("CHR", "Character Rare"),
        ("CSR", "Character Super Rare"),
        ("TR", "Trainer Rare"),
        ("PR", "Prism Rare"),
        ("ACE", "ACE Rare"),
        ("K", "Kagayaku"),
        ("A", "Amazing Rare"),
        ("MA", "Mega Attack Rare"),
        ("MUR", "Mega Ultra Rare"),
        ("BWR", "Black White Rare"),
    ];
    RARITIES.iter().find(|(printed, _)| *printed == code).map(|(_, rarity)| *rarity)
}

/// Un nom japonais sans la mention qui ne vaut que pour l'exemplaire japonais (tampon, coffret, reverse miroir).
fn without_foreign_note(name: &str) -> &str {
    /// Mentions qui décrivent la carte elle-même.
    const OWN_NOTES: [&str; 6] = ["Delta Species", "Team Plasma", "Cloak", "Sea", "Left", "Right"];
    match name.split_once(" (") {
        Some((plain, note)) if !OWN_NOTES.iter().any(|own| note.trim_end_matches(')').ends_with(own)) => plain,
        _ => name,
    }
}

/// « SV7: Stellar Miracle » → « Stellar Miracle ».
fn without_code(name: &str) -> &str {
    name.split_once(": ").filter(|(code, _)| !code.contains(' ')).map_or(name, |(_, name)| name)
}

/// Code d'une extension, tel que l'app l'affiche : « bw1b » → « BW1B », « sm1plus » → « SM1+ ».
fn shown_code(code: &str) -> String {
    code.to_uppercase().replace("PLUS", "+").replace('_', "")
}

/// « Corée · Écarlate & Violet (SV) ».
fn series(language: CardLanguage, code: &str, full_name: &str) -> String {
    /// Mot du nom coréen, début du code, époque.
    const ERAS: [(&str, &str, &str); 7] = [
        ("MEGA", "M", "Méga-Évolution (MEGA)"),
        ("스칼렛", "SV", "Écarlate & Violet (SV)"),
        ("소드", "S", "Épée & Bouclier (S)"),
        ("썬&문", "SM", "Soleil & Lune (SM)"),
        ("XY", "XY", "XY"),
        ("BW", "BW", "Noir & Blanc (BW)"),
        ("DP", "DP", "Diamant & Perle (DP)"),
    ];
    let country = if language == CardLanguage::Kr { "Corée" } else { "Taïwan" };
    // Les noms chinois ne citent pas l'époque : le code la donne, le plus long d'abord (« SV » avant « S »).
    let by_code = || {
        let code = code.to_uppercase();
        let code = if code.starts_with("AC") || code.starts_with("AS") { "SM" } else { code.as_str() };
        ERAS.iter().filter(|(_, start, _)| code.starts_with(start)).max_by_key(|(_, start, _)| start.len())
    };
    let era = ERAS.iter().find(|(word, ..)| full_name.contains(word)).or_else(by_code);
    format!("{country} · {}", era.map_or("Classique & Promos", |(.., era)| *era))
}

/// Année et rang de sortie d'une extension coréenne, d'après les identifiants de ses cartes. Le jour n'est pas
/// connu : seuls l'année et l'ordre sont justes.
fn korean_date(cards: &[&OpenCard]) -> Option<NaiveDate> {
    let release = |id: &str| {
        // « PR0000… » : carte promo dont l'année n'est pas donnée.
        let year = id.get(2..6)?.parse().ok().filter(|year| *year > 1995)?;
        Some((year, id.get(6..9)?.parse::<u32>().ok()?))
    };
    let (year, rank) = cards.iter().filter_map(|c| release(&c.ko_id)).min()?;
    NaiveDate::from_yo_opt(year, rank.clamp(1, 365))
}

/// Extension de chaque carte. Les énergies de base n'en citent parfois que le nom complet.
fn set_codes(open: &[OpenCard], known: impl Fn(&str) -> bool) -> Vec<Option<String>> {
    // « SV2a F », « SV11BF » : seconde écriture de SV2a et de SV11B.
    let tidy = |name: &str| {
        let code: String = name.chars().filter(|c| !c.is_whitespace()).map(|c| if c == '+' { '-' } else { c }).collect();
        match code.strip_suffix('F') {
            Some(short) if known(short) && !known(&code) => short.to_string(),
            _ => code,
        }
    };
    let has_code = |c: &OpenCard| !matches!(c.set_name.as_str(), "" | "none" | "promo" | "dppromo");
    let by_name: HashMap<&str, &str> =
        open.iter().filter(|c| has_code(c)).map(|c| (c.set_full_name.as_str(), c.set_name.as_str())).collect();
    open.iter()
        .map(|card| {
            if let Some(series) = card.promo_series() {
                return Some(series.to_string());
            }
            let name = if has_code(card) { &card.set_name } else { *by_name.get(card.set_full_name.as_str())? };
            Some(tidy(name))
        })
        .collect()
}

/// Cartes d'une langue, prêtes à publier, et ce qu'il reste à nommer.
pub struct AsianCards {
    pub pack: LanguagePack,
    /// Extensions nommées d'après leur nom d'origine : code, nom, cartes.
    pub unnamed_sets: Vec<(String, String, usize)>,
    /// Cartes qui gardent leur nom d'origine : identifiant, nom.
    pub unnamed_cards: Vec<(String, String)>,
}

/// Noms français et anglais : ceux de la table, sinon appris des cartes jumelles, sinon composés.
struct Names<'a> {
    known: HashMap<String, (String, String)>,
    /// Nom d'origine d'un Pokémon, sans mention → espèce.
    pokemon: HashMap<String, u32>,
    japan: &'a Japan<'a>,
    language: CardLanguage,
}

impl<'a> Names<'a> {
    fn new(language: CardLanguage, open: &[OpenCard], japan: &'a Japan<'a>) -> Self {
        // Le nom le plus court d'une espèce est le sien ; les autres y ajoutent « d'Alola » ou « de N ».
        let mut shortest: BTreeMap<u32, String> = BTreeMap::new();
        for card in open.iter().filter(|c| c.kind() == Kind::Pokemon && !c.name.contains('&')) {
            let Some(species) = card.species() else { continue };
            let name = trainer_key(split_suffix(&local_name(&card.name)).0);
            let kept = shortest.entry(species).or_insert_with(|| name.clone());
            if (name.chars().count(), &name) < (kept.chars().count(), kept) {
                *kept = name;
            }
        }
        let pokemon = shortest.into_iter().map(|(species, name)| (name, species)).collect();
        Self { known: HashMap::new(), pokemon, japan, language }
    }

    fn find(&self, card: &OpenCard) -> Option<(String, String)> {
        let name = local_name(&card.name);
        let english = match card.kind() {
            Kind::BasicEnergy => basic_energy(&name),
            _ => trainer(self.language, &name).map(|t| t.english.to_string()),
        };
        let known = || self.known.get(&trainer_key(&name)).cloned();
        let translated = |english: String| (self.japan.translator.french(&english), english);
        english.map(translated).or_else(known).or_else(|| self.composed(&name).map(translated))
    }

    /// « 木木梟&阿羅拉 椰蛋樹GX » → « Rowlet & Alolan Exeggutor GX ».
    fn composed(&self, name: &str) -> Option<String> {
        const EPITHETS: [(&str, &str); 15] = [
            ("알로라", "Alolan"),
            ("가라르", "Galarian"),
            ("히스이", "Hisuian"),
            ("팔데아", "Paldean"),
            ("메가", "Mega"),
            ("찬란한", "Radiant"),
            ("阿羅拉", "Alolan"),
            ("伽勒爾", "Galarian"),
            ("洗翠", "Hisuian"),
            ("帕底亞", "Paldean"),
            ("超級", "Mega"),
            ("光輝", "Radiant"),
            ("邪惡", "Dark"),
            ("究極", "Ultra"),
            ("M", "M"),
        ];
        let pokemon = |name: &str| Some(self.japan.species.get(self.pokemon.get(name)?)?.clone());
        let one = |name: &str| {
            let with_epithet = EPITHETS.iter().find_map(|(local, english)| {
                let own = pokemon(name.strip_prefix(local)?)?;
                Some(format!("{english} {own}"))
            });
            with_epithet.or_else(|| pokemon(name))
        };
        // « ◇ » : carte Prisme-Étoile, dont le nom ne change pas.
        let key = trainer_key(name).replace('◇', "");
        let (plain, suffix) = split_suffix(&key);
        let parts = plain.split('&').map(one).collect::<Option<Vec<_>>>()?;
        Some([Some(parts.join(" & ")), suffix.map(str::to_string)].into_iter().flatten().collect::<Vec<_>>().join(" "))
    }
}

pub fn build_pack(language: CardLanguage, open: &[OpenCard], japan: &Japan) -> AsianCards {
    /// Extensions sans équivalent japonais dans notre catalogue : langue, code, nom français, nom anglais.
    const SET_NAMES: &str = include_str!("../data/asian_sets.tsv");
    let table: HashMap<(&str, &str), (&str, &str)> = SET_NAMES
        .lines()
        .filter_map(|line| {
            let mut cells = line.split('\t');
            Some(((cells.next()?, cells.next()?), (cells.next()?, cells.next()?)))
        })
        .collect();
    let prefix = language_prefix(language).unwrap_or_default();
    let codes = set_codes(open, |code| japan.codes.contains(&code.to_uppercase()));
    let mut groups: BTreeMap<&str, Vec<&OpenCard>> = BTreeMap::new();
    for (card, code) in open.iter().zip(&codes) {
        if let Some(code) = code {
            groups.entry(code).or_default().push(card);
        }
    }
    let twins: HashMap<&str, _> =
        groups.iter().map(|(code, cards)| (*code, japan.twins(language, code, cards))).collect();
    let mut votes: HashMap<String, HashMap<(String, String), usize>> = HashMap::new();
    for (code, cards) in &groups {
        for (card, twin) in cards.iter().zip(&twins[code].1) {
            let Some(twin) = twin else { continue };
            let name = |n: &str| without_foreign_note(n).to_string();
            let names = (name(&twin.card.name_fr), name(&twin.card.name_en));
            *votes.entry(trainer_key(&card.name)).or_default().entry(names).or_default() += 1;
        }
    }
    let mut names = Names::new(language, open, japan);
    names.known = votes.into_iter().filter_map(|(name, votes)| Some((name, most_voted(votes)?))).collect();

    let mut result = AsianCards { pack: LanguagePack::default(), unnamed_sets: Vec::new(), unnamed_cards: Vec::new() };
    for (code, cards) in &groups {
        let (japanese_set, found) = &twins[code];
        let set_id = format!("{prefix}{code}");
        let records = distinct_cards(&set_id, cards, found);
        let full_name = most_voted(count(cards.iter().map(|c| c.set_full_name.as_str()))).unwrap_or_default();
        let (name_fr, name_en) = match (table.get(&(language.as_str(), *code)), japanese_set) {
            (Some((fr, en)), _) => (fr.to_string(), en.to_string()),
            (None, Some(set)) => (without_code(&set.name_fr).to_string(), without_code(&set.name_en).to_string()),
            (None, None) => {
                result.unnamed_sets.push((code.to_string(), full_name.to_string(), records.len()));
                (full_name.to_string(), full_name.to_string())
            }
        };
        result.pack.sets.push(SetUpdate {
            id: set_id.clone(),
            code: shown_code(code),
            name_fr,
            name_en,
            series: series(language, code, full_name),
            total_cards: records.len() as u32,
            release_date: korean_date(cards)
                .or_else(|| japanese_set.and_then(|s| s.release_date))
                .map(|date| date.to_string()),
        });
        for (id, (card, twin)) in records {
            let local = local_name(&card.name);
            let (name_fr, name_en) = names.find(card).unwrap_or_else(|| {
                result.unnamed_cards.push((id.clone(), local.clone()));
                (local.clone(), local.clone())
            });
            // Le nom anglais est plus sûr que l'espèce de la source.
            let species = match card.kind() {
                Kind::Pokemon => japan.translator.species(&name_en).or(card.species()),
                _ => None,
            };
            let same = twin.filter(|t| t.likeness == Likeness::Printing).map(|t| t.card);
            let printed = printed_rarity(&card.rarity).map(str::to_string);
            result.pack.cards.push(CardUpdate {
                id,
                set_id: Some(set_id.clone()),
                number: Some(match (leading_number(&card.number), leading_number(&card.set_total)) {
                    (Some(n), Some(total)) => format!("{n:03}/{total:03}"),
                    (Some(n), None) if code.ends_with("-P") => format!("{n:03}/{code}"),
                    (Some(n), None) => format!("{n:03}"),
                    (None, _) => String::new(),
                }),
                name_fr: Some(name_fr),
                name_en: Some(name_en),
                name_jp: Some(local),
                rarity: printed.or_else(|| same.map(|c| c.rarity.clone()).filter(|r| !is_unknown_rarity(r))),
                illustrator: Some(card.illustrator.clone()).filter(|i| !i.is_empty()),
                pokedex_number: species,
                finish: same.map(|c| c.default_finish).filter(|f| *f != CardFinish::Normal).map(|f| f.as_str().into()),
                image_url: card.image(),
                twin: twin.filter(|t| t.likeness != Likeness::Name).map(|t| t.card.id.clone()),
                ..Default::default()
            });
        }
    }
    result.pack.version = LANGUAGE_PACK_VERSION;
    result.pack.language = language.as_str().to_string();
    result.pack.revision = content_revision(&result.pack);
    result
}

/// Une fiche par carte. Même numéro et même nom : c'est une reverse à motif, pas une autre carte ; la normale est
/// celle dont l'image a le nom le plus court. Deux noms pour un numéro : deux cartes.
fn distinct_cards<'s, 'a>(
    set_id: &str,
    cards: &[&'s OpenCard],
    twins: &[Option<Twin<'a>>],
) -> BTreeMap<String, (&'s OpenCard, Option<Twin<'a>>)> {
    let mut all: Vec<(&OpenCard, Option<Twin>)> = cards.iter().copied().zip(twins.iter().copied()).collect();
    all.sort_by_key(|(card, _)| (card.img.len(), card.img.as_str()));
    let mut records: BTreeMap<String, (&OpenCard, Option<Twin>)> = BTreeMap::new();
    for (card, twin) in all {
        let base = match leading_number(&card.number) {
            Some(number) => format!("{set_id}-{number:03}"),
            None => format!("{set_id}-{}", card.unnumbered_tail()),
        };
        let mut id = base.clone();
        let mut copy = 1;
        let same = |(other, its): &(&OpenCard, Option<Twin>)| {
            let one_twin = its.zip(twin).is_some_and(|(a, b)| card.kind() != Kind::Pokemon && a.card.id == b.card.id);
            one_twin || trainer_key(&other.name) == trainer_key(&card.name)
        };
        while records.get(&id).is_some_and(|other| !same(other)) {
            copy += 1;
            id = format!("{base}-{copy}");
        }
        records.entry(id).or_insert((card, twin));
    }
    records
}
