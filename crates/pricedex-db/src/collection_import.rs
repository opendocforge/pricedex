//! Import d'une collection tenue ailleurs : autre application, tableur, ancienne sauvegarde Pépite.
//!
//! Rien n'est ajouté sans aperçu. Le fichier est lu (CSV de n'importe quel tableur, ou Excel), ses colonnes
//! sont reconnues par leur titre, puis chaque ligne est rapprochée d'une carte du catalogue d'après son
//! extension, son numéro et son nom. Une ligne où ces trois indices ne désignent pas une seule carte est
//! rendue « à vérifier » avec les cartes possibles : jamais devinée en silence.

use std::collections::{HashMap, HashSet};
use std::io::Cursor;

use calamine::{Data, Reader};
use chrono::{NaiveDate, Utc};
use pricedex_domain::{
    foreign_names, single_language, Card, CardCondition, CardFinish, CardLanguage, CollectionEntry, Currency, GradedInfo,
    GradingCompany, ItemKind, PRINTED_LANGUAGES,
};
use uuid::Uuid;

use crate::{DbError, PriceDexDb};

/// Autres noms des extensions : sigle officiel et nom chez TCGplayer.
const SET_ALIASES: &str = include_str!("../data/set_aliases.tsv");
/// Cartes proposées pour une ligne à vérifier.
const MAX_ALTERNATIVES: usize = 8;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImportMatch {
    /// Extension, numéro et nom désignent une seule carte.
    Sure,
    /// Plusieurs cartes possibles, ou un indice qui contredit les autres.
    Check,
    NotFound,
}

/// Ligne du fichier, prête à devenir un exemplaire de la collection.
#[derive(Debug, Clone, PartialEq)]
pub struct ImportRow {
    /// Ligne dans le fichier (1 = première ligne).
    pub line: u32,
    /// Ce que dit le fichier : « Dracaufeu ex, 151, 199/165 ».
    pub written: String,
    pub item_kind: ItemKind,
    pub catalog_id: Option<String>,
    pub quality: ImportMatch,
    /// Autres cartes possibles, la plus probable d'abord.
    pub alternatives: Vec<String>,
    pub language: CardLanguage,
    /// Version de la carte retenue (voir [`ImportPreview::finish_of`]).
    pub finish: CardFinish,
    /// Version écrite dans le fichier ; `None` dans une sauvegarde Pépite, à rendre telle quelle.
    pub written_finish: Option<CardFinish>,
    pub condition: CardCondition,
    pub graded: Option<GradedInfo>,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub purchase_currency: Currency,
    pub acquired_at: Option<NaiveDate>,
    pub notes: Option<String>,
}

/// Carte ou scellé cité par un aperçu, avec de quoi le montrer.
#[derive(Debug, Clone, PartialEq)]
pub struct ImportItem {
    pub kind: ItemKind,
    pub name_fr: String,
    pub name_en: String,
    pub set_fr: String,
    pub set_en: String,
    pub number: String,
    pub image_url: Option<String>,
    default_finish: CardFinish,
}

#[derive(Debug, Clone, Default)]
pub struct ImportPreview {
    pub rows: Vec<ImportRow>,
    /// Tous les articles cités par `rows`, par identifiant.
    pub items: HashMap<String, ImportItem>,
    owned: HashSet<String>,
}

impl ImportPreview {
    /// Version à enregistrer si la ligne désigne l'article `id` : celle du fichier, sauf si la carte
    /// n'existe pas ainsi. Une illustration alternative notée « Holo » reste une illustration alternative.
    pub fn finish_of(&self, row: &ImportRow, id: &str) -> CardFinish {
        let printed = self.items.get(id).map_or(CardFinish::Normal, |i| i.default_finish);
        match row.written_finish {
            None => row.finish,
            Some(CardFinish::Normal | CardFinish::Holo) if printed != CardFinish::Normal => printed,
            Some(written) => written,
        }
    }

    /// Le même exemplaire (carte, langue, version, état ou note) est déjà dans la collection.
    pub fn already_owned(&self, row: &ImportRow, id: &str) -> bool {
        let finish = self.finish_of(row, id);
        self.owned.contains(&same_copy_key(id, row.language, finish, row.condition, row.graded.as_ref()))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
enum Column {
    CatalogId,
    CardmarketId,
    TcgplayerId,
    Name,
    Number,
    Set,
    SetCode,
    Quantity,
    Language,
    Condition,
    Finish,
    Price,
    Currency,
    Date,
    Notes,
    ItemKind,
    GradeCompany,
    Grade,
    GradeCert,
}

/// Titres reconnus, sans accents ni ponctuation. Les colonnes de cote (« Market price ») sont ignorées
/// volontairement : ce n'est pas le prix payé.
const TITLES: &[(Column, &[&str])] = &[
    (Column::CatalogId, &["catalog id"]),
    (Column::CardmarketId, &["idproduct", "id product", "cardmarket id", "id cardmarket", "cardmarketid"]),
    (Column::TcgplayerId, &["tcgplayer id", "tcgplayer product id", "tcgplayerid", "product id", "productid"]),
    (
        Column::Name,
        &[
            "nom", "name", "carte", "card", "card name", "nom de la carte", "nom fr", "nom carte", "name fr",
            "product name", "pokemon", "nom du produit", "produit", "item", "item name", "title", "titre",
        ],
    ),
    (
        Column::Number,
        &[
            "numero", "number", "num", "n", "no", "card number", "collector number", "numero de carte",
            "numero carte", "card no", "local id", "numero collection",
        ],
    ),
    (
        Column::Set,
        &[
            "extension", "set", "serie", "series", "set name", "nom de l extension", "expansion", "edition",
            "nom extension", "group", "collection",
        ],
    ),
    (Column::SetCode, &["set code", "code", "code extension", "set id", "expansion code", "sigle", "abbreviation"]),
    (
        Column::Quantity,
        &["quantite", "quantity", "qty", "nombre", "qte", "count", "amount", "total quantity", "exemplaires", "copies"],
    ),
    (Column::Language, &["langue", "language", "lang"]),
    (Column::Condition, &["etat", "condition", "state", "card condition", "etat de la carte"]),
    (
        Column::Finish,
        &["version", "variante", "finish", "variant", "variance", "printing", "finition", "printing variance", "foil", "reverse"],
    ),
    (
        Column::Price,
        &[
            "prix achat", "prix d achat", "purchase price", "prix", "price", "unit price", "achat", "average cost paid",
            "average cost", "cost", "cost paid", "price paid", "prix paye", "paid", "purchase price each",
        ],
    ),
    (Column::Currency, &["devise", "currency", "purchase currency", "purchase price currency"]),
    (
        Column::Date,
        &["date", "date d achat", "date achat", "acquired at", "date added", "added", "purchase date", "date d ajout", "date ajout"],
    ),
    (Column::Notes, &["notes", "note", "commentaire", "commentaires", "comment", "remarque"]),
    (Column::ItemKind, &["item kind"]),
    (Column::GradeCompany, &["graded company", "grading company", "grader", "societe de gradation", "gradeur"]),
    (Column::Grade, &["graded score", "grade", "gradation", "note psa", "graded"]),
    (Column::GradeCert, &["graded cert", "cert number", "certificat", "certification number"]),
];

/// Titres d'une colonne qui compte les exemplaires d'une version (« Normale », « Reverse », « Holo »).
const VERSION_TITLES: &[(&str, CardFinish)] = &[
    ("normale", CardFinish::Normal),
    ("normal", CardFinish::Normal),
    ("reverse", CardFinish::ReverseHolo),
    ("reverse holo", CardFinish::ReverseHolo),
    ("holo", CardFinish::Holo),
    ("1re edition", CardFinish::FirstEdition),
    ("1ere edition", CardFinish::FirstEdition),
    ("first edition", CardFinish::FirstEdition),
];

impl PriceDexDb {
    /// Lit un fichier (CSV, texte ou Excel) et rapproche chaque ligne d'une carte, sans rien enregistrer.
    pub fn read_collection_file(&self, bytes: &[u8]) -> Result<ImportPreview, DbError> {
        let table = read_table(bytes)?;
        let (header, columns) = find_header(&table).ok_or_else(|| {
            DbError::Csv("aucune colonne reconnue : il faut au moins le nom ou le numéro des cartes".into())
        })?;
        let versions = version_columns(&table[header], &columns);
        let matcher = Matcher::load(self)?;
        let owned: HashSet<String> = self
            .list_collection_entries(None)?
            .iter()
            .map(|e| same_copy_key(&e.catalog_id, e.language, e.finish, e.condition, e.graded.as_ref()))
            .collect();

        let mut rows = Vec::new();
        for (i, cells) in table.iter().enumerate().skip(header + 1) {
            let get = |c: Column| -> &str {
                columns.get(&c).and_then(|at| cells.get(*at)).map(|s| s.trim()).unwrap_or_default()
            };
            let line = u32::try_from(i + 1).unwrap_or(u32::MAX);
            if versions.is_empty() {
                let quantity = parse_quantity(get(Column::Quantity));
                rows.extend(matcher.row(line, &get, None, quantity));
            } else {
                for (at, finish) in &versions {
                    let quantity = cells.get(*at).map_or(0, |c| if c.trim().is_empty() { 0 } else { parse_quantity(c) });
                    rows.extend(matcher.row(line, &get, Some(*finish), quantity));
                }
            }
        }
        let cited = rows.iter().flat_map(|r| r.catalog_id.iter().chain(&r.alternatives));
        let items = cited.filter_map(|id| Some((id.clone(), matcher.item(id)?))).collect();
        let mut preview = ImportPreview { rows: Vec::new(), items, owned };
        for r in &mut rows {
            if let Some(id) = &r.catalog_id {
                r.finish = preview.finish_of(r, id);
            }
        }
        preview.rows = rows;
        Ok(preview)
    }

    /// Ajoute les lignes retenues à la collection, toutes ou aucune. Celles sans carte sont ignorées.
    pub fn import_rows(&self, rows: &[ImportRow]) -> Result<usize, DbError> {
        let now = Utc::now();
        let entries: Vec<CollectionEntry> = rows
            .iter()
            .filter_map(|r| {
                Some(CollectionEntry {
                    id: Uuid::new_v4().to_string(),
                    binder_id: None,
                    item_kind: r.item_kind,
                    catalog_id: r.catalog_id.clone()?,
                    language: r.language,
                    finish: r.finish,
                    condition: r.condition,
                    graded: r.graded.clone(),
                    quantity: r.quantity.max(1),
                    purchase_price_cents: r.purchase_price_cents,
                    purchase_currency: r.purchase_currency,
                    acquired_at: r.acquired_at,
                    notes: r.notes.clone(),
                    created_at: now,
                    updated_at: now,
                })
            })
            .collect();
        self.upsert_collection_entries(&entries)?;
        Ok(entries.len())
    }
}

fn same_copy_key(
    id: &str,
    language: CardLanguage,
    finish: CardFinish,
    condition: CardCondition,
    graded: Option<&GradedInfo>,
) -> String {
    let grade = graded.map(|g| format!("{}{:.1}", g.company.as_str(), g.grade)).unwrap_or_default();
    format!("{id}|{}|{}|{}|{grade}", language.as_str(), finish.as_str(), condition.as_str())
}

// ---------------------------------------------------------------------------------------------
// Lecture du fichier

fn read_table(bytes: &[u8]) -> Result<Vec<Vec<String>>, DbError> {
    let is_zip = bytes.starts_with(b"PK\x03\x04");
    let is_old_excel = bytes.starts_with(&[0xD0, 0xCF, 0x11, 0xE0]);
    if is_zip || is_old_excel {
        return read_workbook(bytes);
    }
    let text = decode_text(bytes);
    let text = text.trim_start_matches('\u{feff}');
    // Première ligne « sep=; » qu'Excel comprend et que les autres exportent.
    let (declared, body) = match text.split_once('\n') {
        Some((first, rest)) if first.trim().to_ascii_lowercase().starts_with("sep=") => {
            (first.trim().as_bytes().get(4).copied(), rest)
        }
        _ => (None, text),
    };
    let delimiter = declared.unwrap_or_else(|| guess_delimiter(body));
    let mut reader = csv::ReaderBuilder::new()
        .delimiter(delimiter)
        .flexible(true)
        .has_headers(false)
        .from_reader(body.as_bytes());
    let mut rows = Vec::new();
    for record in reader.records() {
        rows.push(record?.iter().map(str::to_string).collect());
    }
    Ok(rows)
}

fn read_workbook(bytes: &[u8]) -> Result<Vec<Vec<String>>, DbError> {
    let bad = |e: calamine::Error| DbError::Csv(format!("fichier Excel illisible : {e}"));
    let mut book = calamine::open_workbook_auto_from_rs(Cursor::new(bytes)).map_err(bad)?;
    // La première feuille où l'on reconnaît des colonnes ; à défaut, la première.
    let mut first = None;
    for name in book.sheet_names() {
        let sheet = book.worksheet_range(&name).map_err(bad)?;
        let table: Vec<Vec<String>> = sheet.rows().map(|r| r.iter().map(cell_text).collect()).collect();
        if find_header(&table).is_some() {
            return Ok(table);
        }
        first.get_or_insert(table);
    }
    Ok(first.unwrap_or_default())
}

fn cell_text(cell: &Data) -> String {
    match cell {
        // Excel range tous les nombres en décimaux : « 4 » et non « 4.0 ».
        Data::Float(f) if f.fract() == 0.0 && f.abs() < 1e15 => format!("{f:.0}"),
        // Deux décimales au moins, jamais trois : « 12.345 » se lirait « 12 345 » dans un prix.
        Data::Float(f) => {
            let text = f.to_string();
            let decimals = text.rsplit_once('.').map_or(0, |(_, d)| d.len());
            if decimals == 3 { format!("{text}0") } else { text }
        }
        Data::DateTime(d) if d.is_datetime() => {
            // Jours depuis le 30 décembre 1899, l'origine des dates d'Excel.
            let origin = NaiveDate::from_ymd_opt(1899, 12, 30);
            let day = origin.and_then(|o| o.checked_add_signed(chrono::Duration::days(d.as_f64() as i64)));
            day.map(|d| d.to_string()).unwrap_or_default()
        }
        other => other.to_string(),
    }
}

/// UTF-8, UTF-16 (Excel « texte Unicode ») ou, à défaut, l'encodage de Windows en français.
fn decode_text(bytes: &[u8]) -> String {
    if let Some((encoding, _)) = encoding_rs::Encoding::for_bom(bytes) {
        return encoding.decode(bytes).0.into_owned();
    }
    match std::str::from_utf8(bytes) {
        Ok(text) => text.to_string(),
        Err(_) => encoding_rs::WINDOWS_1252.decode(bytes).0.into_owned(),
    }
}

/// Séparateur le plus présent dans les premières lignes, hors guillemets.
fn guess_delimiter(text: &str) -> u8 {
    let mut counts = [(b';', 0usize), (b'\t', 0), (b',', 0), (b'|', 0)];
    for line in text.lines().filter(|l| !l.trim().is_empty()).take(5) {
        let mut quoted = false;
        for b in line.bytes() {
            if b == b'"' {
                quoted = !quoted;
            } else if !quoted {
                if let Some(c) = counts.iter_mut().find(|c| c.0 == b) {
                    c.1 += 1;
                }
            }
        }
    }
    counts.iter().rev().max_by_key(|c| c.1).filter(|c| c.1 > 0).map_or(b',', |c| c.0)
}

/// Ligne des titres (parfois précédée d'un titre de document) et colonnes reconnues.
fn find_header(table: &[Vec<String>]) -> Option<(usize, HashMap<Column, usize>)> {
    table.iter().enumerate().take(15).find_map(|(i, cells)| {
        let titles: Vec<String> = cells.iter().map(|c| fold(c)).collect();
        let mut columns = HashMap::new();
        for (column, names) in TITLES {
            // L'ordre des noms compte : « nom de la carte » avant une colonne « carte ».
            if let Some(at) = names.iter().find_map(|n| titles.iter().position(|t| t == n)) {
                columns.insert(*column, at);
            }
        }
        let named = [Column::Name, Column::Number, Column::CatalogId, Column::CardmarketId, Column::TcgplayerId]
            .iter()
            .any(|c| columns.contains_key(c));
        (named && (columns.len() > 1 || cells.len() == 1)).then_some((i, columns))
    })
}

/// Colonnes qui comptent chacune une version ; vide si le fichier a une colonne « quantité ».
fn version_columns(header: &[String], columns: &HashMap<Column, usize>) -> Vec<(usize, CardFinish)> {
    if columns.contains_key(&Column::Quantity) {
        return Vec::new();
    }
    let found: Vec<(usize, CardFinish)> = header
        .iter()
        .enumerate()
        .filter_map(|(i, t)| {
            let title = fold(t);
            VERSION_TITLES.iter().find(|(n, _)| *n == title).map(|(_, f)| (i, *f))
        })
        .collect();
    if found.len() > 1 { found } else { Vec::new() }
}

// ---------------------------------------------------------------------------------------------
// Rapprochement avec le catalogue

struct Matcher {
    cards: Vec<Card>,
    /// Nom français et nom anglais, comparables.
    names: Vec<Vec<String>>,
    by_id: HashMap<String, usize>,
    by_number: HashMap<String, Vec<usize>>,
    by_name: HashMap<String, Vec<usize>>,
    by_set: HashMap<String, Vec<usize>>,
    /// Nom ou code d'extension comparable → extensions.
    sets: HashMap<String, Vec<String>>,
    released: HashMap<String, Option<NaiveDate>>,
    /// Extensions du jeu mobile : jamais devinées, seulement si le fichier les nomme.
    pocket: HashSet<String>,
    aliases: HashMap<String, String>,
    cardmarket: HashMap<i64, String>,
    tcgplayer: HashMap<i64, String>,
    sealed: HashMap<String, Vec<String>>,
    /// Identifiant -> nom français, nom anglais.
    sealed_names: HashMap<String, [String; 2]>,
    set_names: HashMap<String, [String; 2]>,
}

/// Indices donnés par une ligne.
struct Clues<'a> {
    name: String,
    /// Nom tel qu'écrit, précisions comprises : « nemona armarouge 57 ».
    full_name: String,
    number: String,
    total: Option<String>,
    sets: Vec<&'a str>,
    /// Le fichier nomme une extension, mais elle est inconnue.
    unknown_set: bool,
    /// Langue écrite, quand ses cartes ont leurs propres fiches (japonais, coréen, chinois).
    own_language: Option<CardLanguage>,
}

/// Noms français et anglais d'une carte, puis ceux qui changent en allemand, italien, espagnol ou portugais.
fn names_of(card: &Card) -> Vec<String> {
    let mut names = vec![fold(&card.name_fr)];
    let western = single_language(&card.set_id).is_none();
    let foreign = foreign_names(&card.name_en).filter(|_| western).map(|(_, name)| fold(name));
    for name in std::iter::once(fold(&card.name_en)).chain(foreign) {
        if !names.contains(&name) {
            names.push(name);
        }
    }
    names
}

impl Matcher {
    fn load(db: &PriceDexDb) -> Result<Self, DbError> {
        let cards = db.list_all_cards(usize::MAX)?;
        let sets = db.list_sets(None)?;
        let mut m = Matcher {
            names: cards.iter().map(names_of).collect(),
            by_id: cards.iter().enumerate().map(|(i, c)| (c.id.clone(), i)).collect(),
            by_number: HashMap::new(),
            by_name: HashMap::new(),
            by_set: HashMap::new(),
            sets: HashMap::new(),
            released: sets.iter().map(|s| (s.id.clone(), s.release_date)).collect(),
            pocket: sets.iter().filter(|s| s.series.contains("Pocket")).map(|s| s.id.clone()).collect(),
            aliases: db.catalog_aliases()?,
            cardmarket: db.catalog_ids_by_product("cm_product_id")?,
            tcgplayer: db.catalog_ids_by_product("tcgplayer_id")?,
            sealed: HashMap::new(),
            sealed_names: HashMap::new(),
            set_names: sets.iter().map(|s| (s.id.clone(), [s.name_fr.clone(), s.name_en.clone()])).collect(),
            cards,
        };
        for (i, c) in m.cards.iter().enumerate() {
            m.by_number.entry(number_key(&c.number).0).or_default().push(i);
            m.by_set.entry(c.set_id.clone()).or_default().push(i);
            for name in &m.names[i] {
                m.by_name.entry(name.clone()).or_default().push(i);
            }
        }
        for s in &sets {
            let raw = s.id.strip_prefix("pkmn-").unwrap_or(&s.id);
            let raw = raw.strip_prefix("jp-").unwrap_or(raw);
            for key in [fold(&s.name_fr), fold(&s.name_en), fold(after_colon(&s.name_en)), set_code(raw), set_code(&s.code)] {
                m.add_set_name(key, &s.id);
            }
        }
        for line in SET_ALIASES.lines().filter(|l| !l.starts_with('#')) {
            let mut parts = line.split('\t');
            let (Some(id), Some(code), Some(name)) = (parts.next(), parts.next(), parts.next()) else { continue };
            if m.by_set.contains_key(id) {
                for key in [set_code(code), fold(name), fold(after_colon(name))] {
                    m.add_set_name(key, id);
                }
            }
        }
        for p in db.list_sealed_products()? {
            for key in [fold(&p.name_fr), fold(&p.name_en)] {
                let ids = m.sealed.entry(key).or_default();
                if !ids.contains(&p.id) {
                    ids.push(p.id.clone());
                }
            }
            m.sealed_names.insert(p.id, [p.name_fr, p.name_en]);
        }
        Ok(m)
    }

    fn item(&self, id: &str) -> Option<ImportItem> {
        if let Some(card) = self.by_id.get(id).map(|i| &self.cards[*i]) {
            let [set_fr, set_en] = self.set_names.get(&card.set_id).cloned().unwrap_or_default();
            return Some(ImportItem {
                kind: ItemKind::Card,
                name_fr: card.name_fr.clone(),
                name_en: card.name_en.clone(),
                set_fr,
                set_en,
                number: card.number.clone(),
                image_url: card.image_url.clone(),
                default_finish: card.default_finish,
            });
        }
        let [name_fr, name_en] = self.sealed_names.get(id)?.clone();
        Some(ImportItem {
            kind: ItemKind::Sealed,
            name_fr,
            name_en,
            set_fr: String::new(),
            set_en: String::new(),
            number: String::new(),
            image_url: None,
            default_finish: CardFinish::Normal,
        })
    }

    fn add_set_name(&mut self, key: String, id: &str) {
        if !key.is_empty() {
            let ids = self.sets.entry(key).or_default();
            if !ids.iter().any(|x| x == id) {
                ids.push(id.to_string());
            }
        }
    }

    /// Extensions que désigne un texte : « 151 », « EV3.5 », « SV: Scarlet & Violet 151 », « 151 (MEW) ».
    fn sets_named(&self, raw: &str) -> Vec<&str> {
        let whole = [fold(raw), set_code(raw), fold(after_colon(raw))];
        let parts = raw.split(['(', ')', '[', ']', '|']).flat_map(|p| p.split(['—', '–'])).flat_map(|p| p.split(" - "));
        whole
            .into_iter()
            .chain(parts.flat_map(|p| [fold(p), set_code(p)]))
            .find_map(|key| self.sets.get(&key).filter(|_| !key.is_empty()))
            .map(|ids| ids.iter().map(String::as_str).collect())
            .unwrap_or_default()
    }

    fn row<'c>(
        &self,
        line: u32,
        get: &dyn Fn(Column) -> &'c str,
        version: Option<CardFinish>,
        quantity: u32,
    ) -> Option<ImportRow> {
        if quantity == 0 {
            return None;
        }
        let (raw_name, raw_number, raw_set) = (get(Column::Name), get(Column::Number), get(Column::Set));
        let direct = self.direct_id(get);
        let own_id = get(Column::CatalogId);
        if raw_name.is_empty() && raw_number.is_empty() && own_id.is_empty() && direct.is_none() {
            return None;
        }
        // Le numéro est parfois dans le nom : « Dracaufeu ex - 199/165 ».
        let number_text = if raw_number.is_empty() { number_in_name(raw_name).unwrap_or_default() } else { raw_number };
        let (number, total) = number_key(number_text);
        let written_language = get(Column::Language);
        let known_language = parse_language(written_language);
        let own_language = known_language.filter(|l| !PRINTED_LANGUAGES.contains(l));
        let mut sets = self.sets_named(raw_set);
        if sets.is_empty() {
            sets = self.sets_named(get(Column::SetCode));
        }
        let clues = Clues {
            name: fold(clean_name(raw_name)),
            full_name: fold(raw_name),
            number,
            total,
            unknown_set: sets.is_empty() && !(raw_set.is_empty() && get(Column::SetCode).is_empty()),
            sets,
            own_language,
        };

        let sealed_kind = get(Column::ItemKind).eq_ignore_ascii_case("sealed");
        let (kind, catalog_id, quality, alternatives) = if let Some((kind, id)) = direct {
            (kind, Some(id), ImportMatch::Sure, Vec::new())
        } else if let Some(ids) = self.sealed.get(&clues.name).filter(|_| sealed_kind || clues.number.is_empty()) {
            let quality = if ids.len() == 1 { ImportMatch::Sure } else { ImportMatch::Check };
            let others = ids.iter().skip(1).take(MAX_ALTERNATIVES).cloned().collect();
            (ItemKind::Sealed, ids.first().cloned(), quality, others)
        } else {
            let (sure, found) = self.find(&clues);
            let mut ids: Vec<String> = found.iter().take(MAX_ALTERNATIVES).map(|i| self.cards[*i].id.clone()).collect();
            if ids.is_empty() {
                (ItemKind::Card, None, ImportMatch::NotFound, ids)
            } else {
                let first = ids.remove(0);
                (ItemKind::Card, Some(first), if sure { ImportMatch::Sure } else { ImportMatch::Check }, ids)
            }
        };

        let card = catalog_id.as_ref().and_then(|id| self.by_id.get(id)).map(|i| &self.cards[*i]);
        let card_language = card.and_then(|c| single_language(&c.set_id));
        let language = known_language.or(card_language).unwrap_or(CardLanguage::Fr);
        // Une langue écrite mais inconnue, ou dont la carte n'est pas au catalogue : à vérifier.
        let doubtful = (!written_language.is_empty() && known_language.is_none())
            || (card.is_some() && own_language.is_some() && card_language != own_language);
        let quality = if doubtful && quality == ImportMatch::Sure { ImportMatch::Check } else { quality };
        let finish = version
            .or_else(|| parse_finish(get(Column::Finish)))
            .or_else(|| finish_in_condition(get(Column::Condition)))
            .unwrap_or(CardFinish::Normal);
        let notes = get(Column::Notes);
        let written = [raw_name, raw_set, raw_number].into_iter().filter(|s| !s.is_empty()).collect::<Vec<_>>();
        Some(ImportRow {
            line,
            written: if written.is_empty() { own_id.to_string() } else { written.join(", ") },
            item_kind: kind,
            quality,
            alternatives,
            language,
            finish,
            written_finish: own_id.is_empty().then_some(finish),
            catalog_id,
            condition: parse_condition(get(Column::Condition)),
            graded: parse_grade(get(Column::GradeCompany), get(Column::Grade), get(Column::GradeCert)),
            quantity,
            purchase_price_cents: parse_price_cents(get(Column::Price)),
            purchase_currency: Currency::from_str_code(get(Column::Currency))
                .or_else(|| currency_sign(get(Column::Price)))
                .unwrap_or(Currency::Eur),
            acquired_at: parse_date(get(Column::Date)),
            notes: (!notes.is_empty()).then(|| notes.to_string()),
        })
    }

    /// Identifiant écrit dans le fichier : celui de Pépite, de Cardmarket ou de TCGplayer.
    fn direct_id<'c>(&self, get: &dyn Fn(Column) -> &'c str) -> Option<(ItemKind, String)> {
        let own = get(Column::CatalogId);
        let own = self.aliases.get(own).map_or(own, String::as_str);
        if self.by_id.contains_key(own) {
            return Some((ItemKind::Card, own.to_string()));
        }
        if self.sealed_names.contains_key(own) {
            return Some((ItemKind::Sealed, own.to_string()));
        }
        let product = |c: Column, map: &HashMap<i64, String>| map.get(&get(c).parse::<i64>().ok()?).cloned();
        let id = product(Column::CardmarketId, &self.cardmarket)
            .or_else(|| product(Column::TcgplayerId, &self.tcgplayer))?;
        let kind = if self.by_id.contains_key(&id) { ItemKind::Card } else { ItemKind::Sealed };
        Some((kind, id))
    }

    /// Cartes possibles, la plus probable d'abord ; vrai si la première est certaine.
    fn find(&self, clues: &Clues) -> (bool, Vec<usize>) {
        let same_name = |i: &usize| self.names[*i].iter().any(|n| names_agree(&clues.name, n));
        let numbered: &[usize] = match clues.number.as_str() {
            "" => &[],
            n => self.by_number.get(n).map_or(&[], Vec::as_slice),
        };

        if !clues.sets.is_empty() {
            let sets = self.preferred_sets(clues);
            let in_sets = |i: &usize| sets.contains(&self.cards[*i].set_id.as_str());
            if clues.number.is_empty() {
                let mut found: Vec<usize> =
                    sets.iter().filter_map(|s| self.by_set.get(*s)).flatten().copied().filter(same_name).collect();
                self.sort(&mut found, clues);
                return (found.len() == 1, found);
            }
            let mut here: Vec<usize> = numbered.iter().copied().filter(in_sets).collect();
            if here.is_empty() {
                // Promos : « 123 » dans un fichier, « SWSH123 » dans le catalogue, ou l'inverse.
                let digits = digits_of(&clues.number);
                let same_digits =
                    |i: &usize| !digits.is_empty() && digits_of(&number_key(&self.cards[*i].number).0) == digits;
                here = sets.iter().filter_map(|s| self.by_set.get(*s)).flatten().copied().filter(same_digits).collect();
                here.retain(|i| clues.name.is_empty() || same_name(i));
            }
            let mut named: Vec<usize> = here.iter().copied().filter(same_name).collect();
            if !named.is_empty() {
                self.sort(&mut named, clues);
                let certain = self.closest(&named, clues).len() == 1;
                return (certain, named);
            }
            self.sort(&mut here, clues);
            if clues.name.is_empty() {
                return (here.len() == 1, here);
            }
            // Le numéro et le nom se contredisent : même nom dans l'extension, puis même numéro.
            let mut found: Vec<usize> =
                sets.iter().filter_map(|s| self.by_set.get(*s)).flatten().copied().filter(same_name).collect();
            self.sort(&mut found, clues);
            found.extend(here);
            if found.is_empty() {
                found = self.anywhere(numbered, clues);
            }
            return (false, found);
        }

        let found = self.anywhere(numbered, clues);
        // Même numéro, même total et même nom : une seule carte. Sans extension connue, il faut les trois.
        let same_total = |i: &usize| clues.total.is_none() || number_key(&self.cards[*i].number).1 == clues.total;
        let exact = |i: &usize| self.names[*i].contains(&clues.name) && same_total(i);
        let certain = found.len() == 1
            && found.iter().all(exact)
            && !clues.number.is_empty()
            && (!clues.unknown_set || clues.total.is_some());
        (certain, found)
    }

    /// Cartes de même numéro et de même nom dans tout le catalogue, ou de même nom à défaut de numéro.
    fn anywhere(&self, numbered: &[usize], clues: &Clues) -> Vec<usize> {
        if clues.name.is_empty() {
            return Vec::new();
        }
        let real = |i: &usize| !self.pocket.contains(&self.cards[*i].set_id);
        let mut found: Vec<usize> = if clues.number.is_empty() {
            self.by_name.get(&clues.name).map_or(&[][..], Vec::as_slice).iter().copied().filter(real).collect()
        } else {
            let named = |i: &usize| self.names[*i].iter().any(|n| names_agree(&clues.name, n));
            numbered.iter().copied().filter(real).filter(named).collect()
        };
        if let Some(total) = &clues.total {
            let same_total = |i: &usize| number_key(&self.cards[*i].number).1.as_ref() == Some(total);
            if found.iter().any(same_total) {
                found.retain(same_total);
            }
        }
        // Une carte japonaise n'est proposée d'office que si le fichier le dit.
        let rank = |i: &usize| language_rank(&self.cards[*i].set_id, clues.own_language);
        if let Some(best) = found.iter().map(rank).min() {
            found.retain(|i| rank(i) == best);
        }
        self.sort(&mut found, clues);
        found
    }

    /// Un même code désigne parfois une extension japonaise et une internationale (« SM1 »).
    fn preferred_sets<'a>(&self, clues: &Clues<'a>) -> Vec<&'a str> {
        let rank = |set: &&str| language_rank(set, clues.own_language);
        let best = clues.sets.iter().map(rank).min();
        clues.sets.iter().copied().filter(|set| Some(rank(set)) == best).collect()
    }

    /// Parmi des cartes de même numéro et de même nom, celles qui collent au plus près à ce qui est écrit
    /// (« Nemona - Armarouge 57 » plutôt que « Nemona - Pikachu 41 »).
    fn closest(&self, found: &[usize], clues: &Clues) -> Vec<usize> {
        let best = found.iter().map(|i| self.distance(*i, clues)).min();
        found.iter().copied().filter(|i| Some(self.distance(*i, clues)) == best).collect()
    }

    /// Écart entre une carte et ce qui est écrit : mots en trop ou en moins (« Mirror Holofoil »), puis
    /// total de l'extension.
    fn distance(&self, i: usize, clues: &Clues) -> (usize, bool) {
        let extra = |a: &str, b: &str| {
            a.split(' ').filter(|w| !has_digit(w) && !b.split(' ').any(|x| x == *w)).count()
        };
        let words = self.names[i].iter().map(|n| extra(&clues.full_name, n) + extra(n, &clues.full_name)).min();
        let total = clues.total.is_some() && number_key(&self.cards[i].number).1 != clues.total;
        (words.unwrap_or_default(), total)
    }

    /// La plus proche de ce qui est écrit d'abord, puis les extensions récentes.
    fn sort(&self, found: &mut [usize], clues: &Clues) {
        found.sort_by_key(|i| {
            let released = self.released.get(&self.cards[*i].set_id).copied().flatten();
            (self.distance(*i, clues), std::cmp::Reverse(released), *i)
        });
    }
}

/// Fiches de la langue écrite d'abord (les occidentales si le fichier n'en nomme pas une autre), puis les
/// japonaises : une carte coréenne ou chinoise y a souvent sa jumelle, de même numéro.
fn language_rank(set_id: &str, own_language: Option<CardLanguage>) -> u8 {
    match single_language(set_id) {
        language if language == own_language => 0,
        Some(CardLanguage::Jp) => 1,
        _ => 2,
    }
}

// ---------------------------------------------------------------------------------------------
// Textes

/// Minuscules sans accents ni ponctuation : « Dracaufeu-ex » et « DRACAUFEU EX » deviennent égaux.
pub(crate) fn fold(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for c in raw.chars().flat_map(char::to_lowercase) {
        let folded: &str = match c {
            'à' | 'á' | 'â' | 'ä' | 'ã' | 'å' => "a",
            'ç' => "c",
            'è' | 'é' | 'ê' | 'ë' => "e",
            'ì' | 'í' | 'î' | 'ï' => "i",
            'ñ' => "n",
            'ò' | 'ó' | 'ô' | 'ö' | 'õ' => "o",
            'ù' | 'ú' | 'û' | 'ü' => "u",
            'ý' | 'ÿ' => "y",
            'œ' => "oe",
            'ᵉ' => "e",
            'δ' => " delta ",
            '★' | '☆' => " star ",
            '♀' => " f ",
            '♂' => " m ",
            c if c.is_alphanumeric() => {
                out.push(c);
                continue;
            }
            // « Farfetch'd » et « Farfetchd », mais « d'achat » en deux mots.
            _ => " ",
        };
        out.push_str(folded);
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Ce qui suit le code : « SV10: Destined Rivals » → « Destined Rivals ».
fn after_colon(name: &str) -> &str {
    name.split_once(": ").map_or(name, |(_, n)| n)
}

/// Code d'extension comparable : « SV03.5 », « sv3pt5 » et « EV3.5 » donnent « sv3.5 ». Vide si ce n'en est
/// pas un.
fn set_code(raw: &str) -> String {
    let code: String = raw.trim().to_lowercase().chars().filter(|c| !matches!(c, ' ' | '-' | '_')).collect();
    if code.is_empty() || code.len() > 12 || !code.is_ascii() {
        return String::new();
    }
    let digits_at = code.find(|c: char| c.is_ascii_digit()).unwrap_or(code.len());
    let (letters, rest) = code.split_at(digits_at);
    // Sigles français des mêmes blocs.
    let letters = match letters {
        "ev" => "sv",
        "eb" => "swsh",
        "sl" => "sm",
        "nb" => "bw",
        "hs" => "hgss",
        other => other,
    };
    let rest = rest.replace("pt5", ".5");
    let rest = if letters.is_empty() { rest.as_str() } else { rest.trim_start_matches('0') };
    format!("#{letters}{rest}")
}

/// Numéro comparable et total : « TG01/TG30 » → (« tg1 », « tg30 »), « #004 » → (« 4 », rien).
fn number_key(raw: &str) -> (String, Option<String>) {
    let part = |s: &str| -> String {
        let s: String = s.trim().to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect();
        let at = s.find(|c: char| c.is_ascii_digit()).unwrap_or(s.len());
        let (letters, digits) = s.split_at(at);
        let digits = digits.trim_start_matches('0');
        format!("{letters}{digits}")
    };
    let (number, total) = raw.split_once('/').map_or((raw, None), |(n, t)| (n, Some(t)));
    // « SV2a 001/165 » : le numéro est le dernier mot.
    let number = number.split_whitespace().last().unwrap_or_default();
    (part(number), total.map(part).filter(|t| !t.is_empty()))
}

/// « Dracaufeu ex - 199/165 » → « 199/165 ».
fn number_in_name(name: &str) -> Option<&str> {
    name.split(|c: char| c.is_whitespace() || matches!(c, '(' | ')' | '[' | ']' | ','))
        .map(|w| w.trim_start_matches('#'))
        .find(|w| w.split_once('/').is_some_and(|(a, b)| has_digit(a) && has_digit(b)))
}

/// Chiffres de fin d'un numéro : « swsh123 » → « 123 ».
fn digits_of(number: &str) -> &str {
    let at = number.find(|c: char| c.is_ascii_digit()).unwrap_or(number.len());
    number[at..].trim_start_matches('0')
}

fn has_digit(s: &str) -> bool {
    s.chars().any(|c| c.is_ascii_digit())
}

/// Nom sans les précisions ajoutées par les vendeurs : « Pikachu (Master Ball) - 025/165 » → « Pikachu ».
fn clean_name(raw: &str) -> &str {
    let end = raw.find(['(', '[', '#']).filter(|i| *i > 0).unwrap_or(raw.len());
    let name = raw[..end].trim();
    match name.rsplit_once(" - ") {
        Some((before, last)) if has_digit(last) => before.trim(),
        _ => name,
    }
}

/// Même nom, ou l'un contient tous les mots de l'autre. « Dracaufeu » et « Dracaufeu ex » sont deux cartes.
fn names_agree(written: &str, card: &str) -> bool {
    if written.is_empty() || card.is_empty() {
        return false;
    }
    if written.split(' ').flat_map(str::bytes).eq(card.split(' ').flat_map(str::bytes)) {
        return true;
    }
    // « ex », « V » ou « GX » changent la carte : ces mots doivent être des deux côtés.
    const KINDS: [&str; 8] = ["ex", "gx", "v", "vmax", "vstar", "mega", "m", "break"];
    let has = |name: &str, word: &str| name.split(' ').any(|w| w == word);
    if KINDS.iter().any(|k| has(written, k) != has(card, k)) {
        return false;
    }
    written.split(' ').all(|w| has(card, w)) || card.split(' ').all(|w| has(written, w))
}

fn parse_quantity(raw: &str) -> u32 {
    let clean = raw.trim().trim_start_matches(['x', 'X', '×']).trim().replace(',', ".");
    if clean.is_empty() {
        return 1;
    }
    clean.parse::<f64>().map_or(1, |n| n.clamp(0.0, 9_999.0).round() as u32)
}

/// Prix en centimes : « 12,50 € », « $1,234.56 », « 1 234,56 », « 1.234,56 ».
fn parse_price_cents(raw: &str) -> Option<i64> {
    let digits: String = raw.chars().filter(|c| c.is_ascii_digit() || matches!(c, ',' | '.')).collect();
    if !has_digit(&digits) {
        return None;
    }
    // Le dernier séparateur est décimal, sauf s'il isole trois chiffres (« 1,234 », mais pas « 0,345 »).
    let decimal = digits.rfind([',', '.']).filter(|i| digits.len() - i - 1 != 3 || &digits[..*i] == "0");
    let clean: String = digits
        .char_indices()
        .filter_map(|(i, c)| match c {
            ',' | '.' => (Some(i) == decimal).then_some('.'),
            c => Some(c),
        })
        .collect();
    clean.parse::<f64>().ok().map(|v| (v * 100.0).round() as i64)
}

fn currency_sign(price: &str) -> Option<Currency> {
    if price.contains('$') {
        Some(Currency::Usd)
    } else if price.contains('£') {
        Some(Currency::Gbp)
    } else {
        None
    }
}

fn parse_date(raw: &str) -> Option<NaiveDate> {
    let day = raw.trim().split(['T', ' ']).next()?;
    ["%Y-%m-%d", "%d/%m/%Y", "%d-%m-%Y", "%d.%m.%Y", "%Y/%m/%d", "%m/%d/%Y"]
        .iter()
        .find_map(|f| NaiveDate::parse_from_str(day, f).ok())
        .filter(|d| *d >= NaiveDate::from_ymd_opt(1996, 1, 1).unwrap_or_default())
}

/// Langue écrite en code ou en toutes lettres (« DE », « Allemand », « German », « Deutsch »).
fn parse_language(raw: &str) -> Option<CardLanguage> {
    const STARTS: [(&str, CardLanguage); 21] = [
        ("fr", CardLanguage::Fr),
        ("en", CardLanguage::En),
        ("angl", CardLanguage::En),
        ("ingl", CardLanguage::En),
        ("ja", CardLanguage::Jp),
        ("jp", CardLanguage::Jp),
        ("allem", CardLanguage::De),
        ("germ", CardLanguage::De),
        ("deu", CardLanguage::De),
        ("esp", CardLanguage::Es),
        ("spa", CardLanguage::Es),
        ("ital", CardLanguage::It),
        ("port", CardLanguage::Pt),
        ("bra", CardLanguage::Pt),
        ("core", CardLanguage::Kr),
        ("kor", CardLanguage::Kr),
        ("chin", CardLanguage::Zh),
        ("simplified chin", CardLanguage::Zh),
        ("traditional chin", CardLanguage::Tw),
        ("s chin", CardLanguage::Zh),
        ("t chin", CardLanguage::Tw),
    ];
    let s = fold(raw);
    // « Chinois traditionnel », « Chinese (Traditional) »…
    if s.contains("chin") && s.contains("trad") {
        return Some(CardLanguage::Tw);
    }
    if matches!(s.as_str(), "us" | "uk" | "gb") {
        return Some(CardLanguage::En);
    }
    CardLanguage::from_str_code(&s)
        .or_else(|| STARTS.iter().find(|(start, _)| s.starts_with(start)).map(|(_, language)| *language))
}

/// TCGplayer écrit la version à la suite de l'état : « Near Mint Reverse Holofoil ».
fn finish_in_condition(raw: &str) -> Option<CardFinish> {
    let s = fold(raw);
    ["foil", "holo", "reverse", "1st edition", "unlimited"].iter().any(|w| s.contains(w)).then(|| parse_finish(raw))?
}

fn parse_condition(raw: &str) -> CardCondition {
    let s = fold(raw);
    // TCGplayer écrit la version à la suite de l'état : « Near Mint Holofoil ».
    let starts = |names: &[&str]| names.iter().any(|n| s == *n || s.starts_with(&format!("{n} ")));
    if let Some(code) = CardCondition::from_str_code(&s) {
        code
    } else if s.is_empty() || starts(&["nm", "near mint", "proche du neuf", "quasi neuf", "comme neuf"]) {
        CardCondition::NM
    } else if starts(&["mt", "m", "mint", "neuf", "neuve"]) {
        CardCondition::MT
    } else if starts(&["ex", "exc", "excellent", "excellente", "lightly played", "tres bon", "tres bonne"]) {
        CardCondition::EX
    } else if starts(&["gd", "good", "bon", "bonne", "bon etat", "mp", "moderately played", "correct"]) {
        CardCondition::GD
    } else if starts(&["light played", "legerement jouee", "legerement joue"]) {
        CardCondition::LP
    } else if starts(&["pl", "played", "jouee", "joue", "hp", "heavily played", "usee", "use"]) {
        CardCondition::PL
    } else if starts(&["po", "poor", "dmg", "damaged", "abimee", "abime", "mauvais"]) {
        CardCondition::PO
    } else {
        CardCondition::NM
    }
}

fn parse_finish(raw: &str) -> Option<CardFinish> {
    let s = fold(raw);
    let has = |words: &[&str]| words.iter().any(|w| s.contains(w));
    Some(if s.is_empty() {
        return None;
    } else if has(&["master ball", "masterball"]) {
        CardFinish::MasterBall
    } else if has(&["poke ball", "pokeball"]) {
        CardFinish::PokeBall
    } else if has(&["1st", "1ere", "1re", "first", "edition 1", "ed1", "ed 1"]) {
        CardFinish::FirstEdition
    } else if has(&["reverse"]) || matches!(s.as_str(), "1" | "oui" | "yes" | "true" | "vrai") {
        CardFinish::ReverseHolo
    } else if has(&["normal", "non holo", "standard"]) || (s.contains("unlimited") && !has(&["holo", "foil"])) {
        CardFinish::Normal
    } else if has(&["holo", "foil"]) {
        CardFinish::Holo
    } else if has(&["alt", "sir", "sar", "illustration"]) {
        CardFinish::AltArt
    } else {
        return CardFinish::from_str_code(raw.trim());
    })
}

/// Note d'une carte gradée : colonnes séparées (« PSA » + « 10 ») ou réunies (« PSA 10 »).
fn parse_grade(company: &str, grade: &str, cert: &str) -> Option<GradedInfo> {
    let all = format!("{company} {grade}");
    let words: Vec<&str> = all.split(|c: char| c.is_whitespace() || c == ':').filter(|w| !w.is_empty()).collect();
    let company = words.iter().find_map(|w| GradingCompany::from_str_code(w))?;
    let score = words.iter().find_map(|w| w.replace(',', ".").parse::<f32>().ok())?;
    (1.0..=10.0).contains(&score).then(|| GradedInfo {
        company,
        grade: score,
        cert_number: (!cert.is_empty()).then(|| cert.to_string()),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use pricedex_domain::{CardSet, TcgGame};

    /// Deux extensions qui partagent des numéros et des noms, comme dans le vrai catalogue.
    fn catalog() -> PriceDexDb {
        let db = PriceDexDb::open_in_memory().unwrap();
        for (id, code, fr, en) in [
            ("pkmn-sv03.5", "SV03.5", "151", "151"),
            ("pkmn-swsh7", "SWSH7", "Évolution Céleste", "Evolving Skies"),
            ("pkmn-swshp", "SWSHP", "Promos Épée et Bouclier", "SWSH Black Star Promos"),
            ("pkmn-jp-SV2a", "SV2A", "SV2a: Pokemon Card 151", "SV2a: Pokemon Card 151"),
        ] {
            db.upsert_set(&CardSet {
                id: id.into(),
                game: TcgGame::Pokemon,
                code: code.into(),
                name_fr: fr.into(),
                name_en: en.into(),
                series: "Test".into(),
                total_cards: 200,
                release_date: None,
            })
            .unwrap();
        }
        for (id, set, number, fr, en, finish) in [
            ("sv-199", "pkmn-sv03.5", "199/165", "Dracaufeu ex", "Charizard ex", CardFinish::AltArt),
            ("sv-6", "pkmn-sv03.5", "006/165", "Dracaufeu ex", "Charizard ex", CardFinish::Normal),
            ("sv-4", "pkmn-sv03.5", "004/165", "Salamèche", "Charmander", CardFinish::Normal),
            ("sky-4", "pkmn-swsh7", "004/203", "Salamèche", "Charmander", CardFinish::Normal),
            ("sky-25", "pkmn-swsh7", "025/203", "Pikachu", "Pikachu", CardFinish::Holo),
            ("promo-20", "pkmn-swshp", "SWSH020", "Pikachu", "Pikachu", CardFinish::Normal),
            ("jp-6", "pkmn-jp-SV2a", "006/165", "Dracaufeu ex", "Charizard ex", CardFinish::Normal),
        ] {
            db.upsert_card(&Card {
                id: id.into(),
                game: TcgGame::Pokemon,
                set_id: set.into(),
                number: number.into(),
                name_fr: fr.into(),
                name_en: en.into(),
                name_jp: None,
                rarity: "Common".into(),
                illustrator: None,
                pokedex_number: None,
                default_finish: finish,
                image_url: None,
                visual_hash: None,
            })
            .unwrap();
        }
        db
    }

    fn read(csv: &str) -> Vec<ImportRow> {
        catalog().read_collection_file(csv.as_bytes()).unwrap().rows
    }

    fn ids(rows: &[ImportRow]) -> Vec<(Option<&str>, ImportMatch)> {
        rows.iter().map(|r| (r.catalog_id.as_deref(), r.quality)).collect()
    }

    #[test]
    fn the_set_decides_between_two_cards_with_the_same_number_and_name() {
        let rows = read(
            "Extension;Numéro;Nom;Quantité;État;Langue;Version\n\
             151;4;Salamèche;2;Near Mint;Français;Reverse\n\
             Évolution Céleste;4;Salamèche;1;Excellent;Anglais;\n\
             EV3.5;199/165;DRACAUFEU-EX;1;Mint;Français;Holo\n",
        );
        assert_eq!(
            ids(&rows),
            [
                (Some("sv-4"), ImportMatch::Sure),
                (Some("sky-4"), ImportMatch::Sure),
                (Some("sv-199"), ImportMatch::Sure),
            ]
        );
        assert_eq!((rows[0].quantity, rows[0].finish), (2, CardFinish::ReverseHolo));
        assert_eq!((rows[1].language, rows[1].condition), (CardLanguage::En, CardCondition::EX));
        // Une illustration alternative notée « Holo » reste ce qu'elle est.
        assert_eq!((rows[2].finish, rows[2].condition), (CardFinish::AltArt, CardCondition::MT));
    }

    #[test]
    fn an_ambiguous_line_is_never_guessed() {
        let rows = read("Nom;Numéro\nSalamèche;4\nSalamèche;004/203\nMewtwo;150\nSalamèche;\n");
        assert_eq!(rows[0].quality, ImportMatch::Check);
        assert_eq!(rows[0].alternatives.len(), 1);
        assert_eq!(ids(&rows[1..3]), [(Some("sky-4"), ImportMatch::Sure), (None, ImportMatch::NotFound)]);
        assert_eq!(rows[3].quality, ImportMatch::Check);
        // Le numéro et le nom se contredisent.
        let rows = read("Nom;Numéro;Extension\nDracaufeu ex;4;151\n");
        assert_eq!(rows[0].quality, ImportMatch::Check);
        assert!(rows[0].alternatives.contains(&"sv-4".to_string()));
    }

    #[test]
    fn the_formats_of_other_applications_are_read() {
        // TCGplayer : numéro répété dans le nom, extension précédée de son bloc.
        let rows = read(
            "Quantity,Name,Set,Card Number,Set Code,Printing,Condition,Language\n\
             3,Charizard ex - 199/165,SV: Scarlet & Violet 151,199/165,MEW,Holofoil,Near Mint Holofoil,English\n\
             1,Pikachu (Cosmos Holo),SWSH07: Evolving Skies,025/203,EVS,Holofoil,Lightly Played,English\n\
             1,Charizard ex - 006/165,SV2a: Pokemon Card 151,006/165,SV2a,Normal,Near Mint,Japanese\n",
        );
        assert_eq!(
            ids(&rows),
            [
                (Some("sv-199"), ImportMatch::Sure),
                (Some("sky-25"), ImportMatch::Sure),
                (Some("jp-6"), ImportMatch::Sure),
            ]
        );
        assert_eq!((rows[0].quantity, rows[0].condition), (3, CardCondition::NM));
        assert_eq!((rows[1].condition, rows[1].finish), (CardCondition::EX, CardFinish::Holo));

        // Portefeuille avec note et prix d'achat ; la cote du jour n'est pas prise pour le prix payé.
        let rows = read(
            "Product Name,Set,Card Number,Grade,Card Condition,Average Cost Paid,Quantity,Market Price,Date Added\n\
             Pikachu,Evolving Skies,25,PSA 9.5,,\"$1,234.56\",1,99,2024-05-02\n",
        );
        let grade = rows[0].graded.as_ref().unwrap();
        assert_eq!((grade.company, grade.grade), (GradingCompany::Psa, 9.5));
        assert_eq!((rows[0].purchase_price_cents, rows[0].purchase_currency), (Some(123_456), Currency::Usd));
        assert_eq!(rows[0].acquired_at, NaiveDate::from_ymd_opt(2024, 5, 2));

        // Une colonne par version : une ligne donne deux exemplaires, les cases vides aucun.
        let rows = read("Série;N°;Nom;Normale;Reverse\n151;4;Salamèche;2;1\n151;6;Dracaufeu ex;;1\n");
        let copies: Vec<_> = rows.iter().map(|r| (r.line, r.finish, r.quantity)).collect();
        assert_eq!(
            copies,
            [(2, CardFinish::Normal, 2), (2, CardFinish::ReverseHolo, 1), (3, CardFinish::ReverseHolo, 1)]
        );
    }

    #[test]
    fn promos_are_found_with_or_without_their_prefix() {
        let rows = read("Nom;Extension;Numéro\nPikachu;SWSH Black Star Promos;20\nPikachu;SWSHP;SWSH020\n");
        assert_eq!(ids(&rows), [(Some("promo-20"), ImportMatch::Sure), (Some("promo-20"), ImportMatch::Sure)]);
    }

    #[test]
    fn windows_utf16_and_titled_files_are_read() {
        let text = "Ma collection\n\nNom;Extension;Numéro\nSalamèche;Évolution Céleste;4\n";
        let windows = encoding_rs::WINDOWS_1252.encode(text).0.into_owned();
        let utf16: Vec<u8> = [0xFF, 0xFE].into_iter().chain(text.encode_utf16().flat_map(u16::to_le_bytes)).collect();
        for bytes in [windows, utf16, format!("sep=;\n{}", &text[15..]).into_bytes()] {
            let rows = catalog().read_collection_file(&bytes).unwrap().rows;
            assert_eq!(ids(&rows), [(Some("sky-4"), ImportMatch::Sure)]);
        }
        assert!(catalog().read_collection_file(b"bonjour").is_err());
        assert!(catalog().read_collection_file(b"").is_err());
    }

    #[test]
    fn excel_workbooks_are_read() {
        let rows = catalog().read_collection_file(include_bytes!("../data/essai-import.xlsx")).unwrap().rows;
        assert_eq!(ids(&rows), [(Some("sky-4"), ImportMatch::Sure), (Some("sv-199"), ImportMatch::Sure)]);
        assert_eq!((rows[0].quantity, rows[0].purchase_price_cents), (3, Some(250)));
        assert_eq!(rows[0].acquired_at, NaiveDate::from_ymd_opt(2025, 3, 14));
    }

    #[test]
    fn a_backup_comes_back_identical_and_is_flagged_when_already_there() {
        let db = catalog();
        let first = db
            .read_collection_file(
                "Nom;Extension;Numéro;Version;Grade;Prix;Date;Notes\n\
                 Pikachu;SWSH7;25;Normale;PSA 10;12,50 €;02/05/2024;Reçue abîmée ?\n"
                    .as_bytes(),
            )
            .unwrap();
        assert!(!first.already_owned(&first.rows[0], "sky-25"));
        assert_eq!(db.import_rows(&first.rows).unwrap(), 1);

        let saved = db.export_collection_csv().unwrap();
        let again = db.read_collection_file(saved.as_bytes()).unwrap();
        assert!(again.already_owned(&again.rows[0], "sky-25"));
        let other = catalog();
        assert_eq!(other.import_rows(&other.read_collection_file(saved.as_bytes()).unwrap().rows).unwrap(), 1);
        assert_eq!(other.export_collection_csv().unwrap(), saved);

        // Un identifiant disparu du catalogue : le nom, l'extension et le numéro prennent le relais.
        let renamed = db.read_collection_file(saved.replace("sky-25", "ancien-id").as_bytes()).unwrap();
        assert_eq!(ids(&renamed.rows), [(Some("sky-25"), ImportMatch::Sure)]);
        assert_eq!(renamed.items["sky-25"].set_fr, "Évolution Céleste");
    }

    /// Une extension inconnue ne laisse que le numéro : le total écrit doit être celui de la carte.
    #[test]
    fn a_card_from_an_unknown_set_is_not_taken_for_another_one() {
        let rows = read(
            "Extension,Numéro,Nom,Langue\n\
             Inconnue,25/142,Pikachu,FR\n\
             Inconnue,25/203,Pikachu,FR\n\
             ,25/142,Pikachu,FR\n",
        );
        assert_eq!(
            rows.iter().map(|r| r.quality).collect::<Vec<_>>(),
            [ImportMatch::Check, ImportMatch::Sure, ImportMatch::Check]
        );
    }

    #[test]
    fn languages_and_versions_are_read_wherever_they_are_written() {
        let rows = read(
            "Set,Number,Name,Language,Condition\n\
             151,4,Charmander,German,Near Mint Reverse Holofoil\n\
             151,4,Charmander,Allemand,Near Mint\n\
             151,4,Charmander,Klingon,Altered\n\
             151,4,Charmander,Anglais,Lightly Played 1st Edition Holofoil\n\
             151,4,Charmander,Español,Near Mint Unlimited Holofoil\n",
        );
        let read: Vec<_> = rows.iter().map(|r| (r.language, r.finish, r.quality)).collect();
        assert_eq!(
            read,
            [
                (CardLanguage::De, CardFinish::ReverseHolo, ImportMatch::Sure),
                (CardLanguage::De, CardFinish::Normal, ImportMatch::Sure),
                (CardLanguage::Fr, CardFinish::Normal, ImportMatch::Check),
                (CardLanguage::En, CardFinish::FirstEdition, ImportMatch::Sure),
                (CardLanguage::Es, CardFinish::Holo, ImportMatch::Sure),
            ]
        );
    }

    /// Une carte coréenne ou chinoise est cherchée parmi les siennes, sinon rapprochée de la japonaise : à
    /// vérifier alors, ce n'est pas la même fiche.
    #[test]
    fn an_asian_card_is_not_taken_for_a_western_one() {
        let rows = read(
            "Set,Number,Name,Language\n\
             SV2A,6,Charizard ex,Japanese\n\
             ,6/165,Charizard ex,Korean\n\
             ,6/165,Charizard ex,Chinese (Traditional)\n\
             ,6/165,Charizard ex,Portuguese\n",
        );
        let read: Vec<_> = rows.iter().map(|r| (r.catalog_id.as_deref(), r.language, r.quality)).collect();
        assert_eq!(
            read,
            [
                (Some("jp-6"), CardLanguage::Jp, ImportMatch::Sure),
                (Some("jp-6"), CardLanguage::Kr, ImportMatch::Check),
                (Some("jp-6"), CardLanguage::Tw, ImportMatch::Check),
                (Some("sv-6"), CardLanguage::Pt, ImportMatch::Sure),
            ]
        );
    }

    /// Un numéro de produit à 0 veut dire « inconnu », dans un fichier comme dans le catalogue.
    #[test]
    fn a_product_number_of_zero_designates_nothing() {
        let db = catalog();
        db.lock().unwrap().execute("INSERT INTO market_refs (catalog_id, cm_product_id) VALUES ('sky-25', 0)", []).unwrap();
        let file = "Cardmarket ID,Set,Number,Name\n0,151,4,Charmander\n";
        let rows = db.read_collection_file(file.as_bytes()).unwrap().rows;
        assert_eq!(ids(&rows), [(Some("sv-4"), ImportMatch::Sure)]);
    }

    #[test]
    fn excel_numbers_keep_their_decimal_point() {
        for (number, cents) in [(12.345, 1_235), (12.5, 1_250), (1_234.0, 123_400), (0.345, 35)] {
            assert_eq!(parse_price_cents(&cell_text(&Data::Float(number))), Some(cents), "{number}");
        }
        assert_eq!(parse_price_cents("0,345 €"), Some(35));
        assert_eq!(parse_price_cents("1,234"), Some(123_400));
    }

    #[test]
    fn prices_are_read_in_french_and_in_english() {
        for (raw, cents) in [
            ("12,50 €", 1250),
            ("$1,234.56", 123_456),
            ("1 234,56", 123_456),
            ("1.234,56", 123_456),
            ("1,234", 123_400),
            ("7", 700),
            ("0.5", 50),
        ] {
            assert_eq!(parse_price_cents(raw), Some(cents), "{raw}");
        }
        assert_eq!(parse_price_cents("-"), None);
    }
}
