use std::collections::{HashMap, HashSet};

use pricedex_domain::{foreign_names, single_language, Card, CardLanguage, FOREIGN_LANGUAGES};

use crate::printed_language::LanguageCues;
use crate::{fold_ascii_lower, ScanCandidate, VisualIndex};

/// Set metadata attached to each card inside [`ScanIndex`] so the OCR matcher can use
/// official printed set codes (`MEW`, `OBF`, `PRE`, `SV2A`, …) and copyright release years.
#[derive(Debug, Clone)]
pub struct SetScanMeta {
    pub code: String,
    pub release_year: Option<i32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum MechanicKind {
    None,
    Ex,
    V,
    VMax,
    VStar,
    Gx,
    Mega,
    Break,
    Radiant,
}

#[derive(Debug, Clone)]
struct IndexedCard {
    card_id: String,
    name_fr: String,
    number: String,
    /// Rang dans l'index visuel ; absent si l'image de la carte n'est pas connue.
    visual: Option<usize>,
    /// Réimpression tamponnée (Prize Pack, ligue…), identique à l'originale à un logo près.
    reprint: bool,
    is_jp: bool,
    fr_full: String,
    en_full: String,
    fr_base: String,
    en_base: String,
    /// Noms allemand, italien et espagnol, quand ils diffèrent.
    foreign: Vec<ForeignName>,
    name_jp: Option<String>,
    mechanic: MechanicKind,
    /// Normalized left-of-slash token (`199`, `GG1`, `XY107`, `SVP85`).
    num_left: String,
    /// Normalized right-of-slash denominator (`165`, `70`, `211`), used when glare obscures numerator.
    num_right: Option<String>,
    /// Official printed set codes (e.g. `["MEW", "SV03.5"]` for 151, `["SV2A"]` for JP 151).
    printed_codes: Vec<String>,
    release_year: Option<i32>,
    illustrator_tokens: Vec<String>,
}

#[derive(Debug, Clone)]
struct ForeignName {
    language: CardLanguage,
    full: String,
    base: String,
}

impl IndexedCard {
    /// Un de ses noms, dans n'importe quelle langue, vérifie la condition (nom entier, nom sans « ex », « V »…).
    fn any_name(&self, test: impl Fn(&str, &str) -> bool) -> bool {
        test(&self.fr_full, &self.fr_base)
            || test(&self.en_full, &self.en_base)
            || self.foreign.iter().any(|n| test(&n.full, &n.base))
    }

    /// Longueur du plus long nom que retient `length`.
    fn longest(&self, length: impl Fn(&str, &str) -> usize) -> usize {
        self.foreign
            .iter()
            .map(|n| length(&n.full, &n.base))
            .chain([length(&self.fr_full, &self.fr_base), length(&self.en_full, &self.en_base)])
            .max()
            .unwrap_or(0)
    }

    /// Langue de la carte photographiée.
    fn language(&self, q: &TextQuery) -> Option<CardLanguage> {
        if self.is_jp {
            return Some(CardLanguage::Jp);
        }
        let read = |full: &str, base: &str| {
            (full.len() >= 3 && contains_word_phrase(&q.header_folded, full))
                || (base.len() >= 3 && contains_word_phrase(&q.header_folded, base))
        };
        let english = read(&self.en_full, &self.en_base);
        let own = |language: CardLanguage| self.foreign.iter().find(|n| n.language == language);
        // Sans nom propre à une langue, la carte y porte son nom anglais.
        let foreign = FOREIGN_LANGUAGES.into_iter().filter(|l| own(*l).map_or(english, |n| read(&n.full, &n.base)));
        q.language_cues.language(
            [(CardLanguage::Fr, read(&self.fr_full, &self.fr_base)), (CardLanguage::En, english)]
                .into_iter()
                .filter_map(|(language, named)| named.then_some(language))
                .chain(foreign),
        )
    }
}

/// Pre-indexed offline scanner index built once across the whole catalog.
/// Enables sub-15 ms multi-zone OCR matching with zero inner-loop allocations.
#[derive(Debug, Clone)]
pub struct ScanIndex {
    cards: Vec<IndexedCard>,
    /// Inverted index from canonical `num_norm` (e.g. `199/165`) and promo `num_left` (`XY107`)
    /// to card indices, plus full scan for header-name / set-code queries.
    by_num_norm: HashMap<String, Vec<usize>>,
    by_num_left: HashMap<String, Vec<usize>>,
}

/// Poids de la note d'une carte. Image et texte s'additionnent en logarithme de vraisemblance :
/// la confiance affichée est la part de chaque carte dans le total, « aucune carte connue »
/// compris. Réglés sur 240 photos d'essai, contrôlés sur 240 autres (`scripts/visual-index/`).
#[derive(Debug, Clone, Copy)]
pub struct FusionWeights {
    /// Par point de ressemblance visuelle.
    pub image: f32,
    /// Ressemblance plancher : en dessous, l'image ne dit plus rien et le texte peut trancher.
    pub floor: f32,
    /// Par point de la note du texte lu.
    pub text: f32,
    /// Ressemblance à partir de laquelle l'image seule rend une carte plus probable qu'une inconnue.
    pub unknown: f32,
    /// Retrait des réimpressions tamponnées, rares et indiscernables à l'image.
    pub reprint: f32,
}

impl Default for FusionWeights {
    fn default() -> Self {
        Self { image: 70.0, floor: 0.60, text: 10.0, unknown: 0.86, reprint: 2.0 }
    }
}

/// Texte lu sur la carte, découpé en indices exploitables.
struct TextQuery {
    zones: ParsedZones,
    header_folded: String,
    footer_folded: String,
    all_folded: String,
    numerators: HashSet<String>,
    denominators: HashSet<String>,
    footer_upper_tokens: HashSet<String>,
    all_upper_tokens: HashSet<String>,
    has_jp_chars: bool,
    has_intl_marker: bool,
    language_cues: LanguageCues,
    years: Vec<i32>,
    mechanics: OcrMechanics,
    header_words: Vec<String>,
    exact_num_cards: HashSet<usize>,
    secondary_num_cards: HashSet<usize>,
}

/// Accord entre le texte lu et une carte.
struct TextScore {
    score: f32,
    /// Numéro, code d'extension ou nom retrouvé.
    hit: bool,
    /// Assez d'indices pour proposer la carte sur le texte seul.
    enough: bool,
    name_len: usize,
}

#[derive(Debug, Default)]
struct ParsedZones {
    header_raw: String,
    footer_raw: String,
    all_raw: String,
    has_explicit_zones: bool,
}

impl ScanIndex {
    pub fn build(cards: &[Card], sets: &HashMap<String, SetScanMeta>, visual: &VisualIndex) -> Self {
        let mut indexed = Vec::with_capacity(cards.len());
        let mut by_num_norm: HashMap<String, Vec<usize>> = HashMap::with_capacity(cards.len() / 2);
        let mut by_num_left: HashMap<String, Vec<usize>> = HashMap::with_capacity(cards.len() / 4);

        // Une trentaine d'extensions japonaises figurent deux fois au catalogue (TCGdex et
        // TCGplayer) : seule la fiche TCGdex est proposée.
        let japanese: HashMap<String, Vec<usize>> = cards
            .iter()
            .filter(|c| c.set_id.starts_with("pkmn-jp-") && !c.set_id.starts_with(TCGPLAYER_JP))
            .filter_map(|c| Some((canonicalize_card_number(&c.number).0, visual.position(&c.id)?)))
            .fold(HashMap::new(), |mut map: HashMap<String, Vec<usize>>, (number, position)| {
                map.entry(number).or_default().push(position);
                map
            });
        let is_double = |card: &Card, number: &str| {
            card.set_id.starts_with(TCGPLAYER_JP)
                && visual.position(&card.id).is_some_and(|p| {
                    let own = visual.vector(p);
                    japanese.get(number).is_some_and(|others| others.iter().any(|o| visual.similarity(*o, &own) > 0.93))
                })
        };

        for card in cards {
            // Ni empreinte ni texte lisible ici pour une carte coréenne ou chinoise : c'est sa jumelle
            // japonaise, de même illustration, qui est reconnue.
            if single_language(&card.set_id).is_some_and(|l| l != CardLanguage::Jp) {
                continue;
            }
            let (num_norm, num_left, num_right) = canonicalize_card_number(&card.number);
            if is_double(card, &num_norm) {
                continue;
            }
            let idx = indexed.len();
            let fr_full = fold_ascii_lower(&card.name_fr);
            let en_full = fold_ascii_lower(&card.name_en);
            let (fr_base, mech_fr) = split_base_and_mechanic(&fr_full);
            let (en_base, mech_en) = split_base_and_mechanic(&en_full);
            let foreign = foreign_names(&card.name_en)
                .filter(|_| !card.set_id.starts_with("pkmn-jp-"))
                .map(|(language, name)| {
                    let full = fold_ascii_lower(name);
                    ForeignName { language, base: split_base_and_mechanic(&full).0, full }
                })
                .collect();
            let mechanic = if mech_fr != MechanicKind::None {
                mech_fr
            } else {
                mech_en
            };

            let set_meta = sets.get(&card.set_id);
            let printed_codes = build_printed_set_codes(&card.set_id, set_meta.map(|m| m.code.as_str()));
            let release_year = set_meta.and_then(|m| m.release_year);

            let illustrator_tokens = card
                .illustrator
                .as_deref()
                .map(|s| {
                    fold_ascii_lower(s)
                        .split_whitespace()
                        .filter(|t| t.len() >= 4 && !matches!(*t, "illus" | "graphics"))
                        .map(str::to_string)
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();

            if !num_norm.is_empty() {
                by_num_norm.entry(num_norm.clone()).or_default().push(idx);
            }
            if !num_left.is_empty() {
                by_num_left.entry(num_left.clone()).or_default().push(idx);
            }
            // Classic Collection / reprint cards carry their original vintage number (e.g. "149/147"
            // in rarity "Collection Classique · 149/147") on the physical card face.
            for tok in card.rarity.split(|c: char| c.is_whitespace() || c == '·' || c == '|') {
                if tok.contains('/') && tok.chars().any(|c| c.is_ascii_digit()) {
                    let (alt_norm, alt_left, _) = canonicalize_card_number(tok);
                    if !alt_norm.is_empty() && alt_norm != num_norm {
                        by_num_norm.entry(alt_norm).or_default().push(idx);
                    }
                    if !alt_left.is_empty() && alt_left != num_left {
                        by_num_left.entry(alt_left).or_default().push(idx);
                    }
                }
            }

            indexed.push(IndexedCard {
                card_id: card.id.clone(),
                name_fr: card.name_fr.clone(),
                number: card.number.clone(),
                visual: visual.position(&card.id),
                reprint: is_stamped_reprint(&card.set_id),
                is_jp: card.set_id.starts_with("pkmn-jp-"),
                fr_full,
                en_full,
                fr_base,
                en_base,
                foreign,
                name_jp: card.name_jp.clone(),
                mechanic,
                num_left,
                num_right,
                printed_codes,
                release_year,
                illustrator_tokens,
            });
        }

        Self {
            cards: indexed,
            by_num_norm,
            by_num_left,
        }
    }

    pub fn len(&self) -> usize {
        self.cards.len()
    }

    pub fn is_empty(&self) -> bool {
        self.cards.is_empty()
    }

    /// Identifie une carte sur le texte lu seul. Accepte un texte balisé par zone (`[HEADER]`,
    /// `[FOOTER]`, `[BODY]`) ou brut.
    pub fn match_text(&self, ocr_text: &str, top_k: usize) -> Vec<ScanCandidate> {
        let query = self.text_query(ocr_text);
        let mut scored: Vec<(usize, f32, usize)> = self
            .cards
            .iter()
            .enumerate()
            .filter_map(|(idx, card)| {
                let t = score_text(idx, card, &query);
                (t.enough && t.score >= 0.36).then_some((idx, t.score, t.name_len))
            })
            .collect();
        // Note brute, même au-delà de 1 : quatre indices concordants passent devant deux. À égalité,
        // la carte d'origine passe devant sa réimpression.
        scored.sort_by(|a, b| {
            let reprint = |idx: usize| self.cards[idx].reprint;
            b.1.total_cmp(&a.1).then_with(|| b.2.cmp(&a.2)).then_with(|| reprint(a.0).cmp(&reprint(b.0)))
        });
        scored.truncate(top_k.max(1));
        scored.into_iter().map(|(idx, score, _)| self.candidate(idx, score.clamp(0.0, 0.99), true, Some(&query))).collect()
    }

    /// Identifie la carte d'une photo : ressemblance visuelle de chaque carte du catalogue
    /// (voir [`VisualIndex::similarities`]) et texte lu sur la carte redressée, s'il y en a.
    /// Une confiance de 0,9 veut dire « juste neuf fois sur dix » ; rien n'est proposé quand
    /// aucune carte connue ne colle.
    pub fn match_photo(&self, similarities: &[f32], ocr_text: Option<&str>, top_k: usize) -> Vec<ScanCandidate> {
        self.match_photo_with(similarities, ocr_text, top_k, FusionWeights::default())
    }

    pub fn match_photo_with(
        &self,
        similarities: &[f32],
        ocr_text: Option<&str>,
        top_k: usize,
        w: FusionWeights,
    ) -> Vec<ScanCandidate> {
        let query = ocr_text.filter(|t| !t.trim().is_empty()).map(|t| self.text_query(t));
        let mut scored: Vec<(usize, f32, bool)> = self
            .cards
            .iter()
            .enumerate()
            .map(|(idx, card)| {
                let similarity = card.visual.and_then(|p| similarities.get(p)).map_or(w.floor, |s| s.max(w.floor));
                let text = query.as_ref().map(|q| score_text(idx, card, q));
                let score = w.image * similarity + w.text * text.as_ref().map_or(0.0, |t| t.score)
                    - if card.reprint { w.reprint } else { 0.0 };
                (idx, score, text.is_some_and(|t| t.hit))
            })
            .collect();
        let unknown = w.image * w.unknown;
        let top = scored.iter().map(|s| s.1).fold(unknown, f32::max);
        let total = scored.iter().map(|s| (s.1 - top).exp()).sum::<f32>() + (unknown - top).exp();
        scored.sort_by(|a, b| b.1.total_cmp(&a.1));
        scored
            .into_iter()
            .take(top_k.max(1))
            .map(|(idx, score, hit)| (idx, (score - top).exp() / total, hit))
            .take_while(|(_, confidence, _)| *confidence >= MIN_CONFIDENCE)
            .map(|(idx, confidence, hit)| self.candidate(idx, confidence.min(0.99), hit, query.as_ref()))
            .collect()
    }

    fn candidate(&self, idx: usize, confidence: f32, matched_by_ocr: bool, query: Option<&TextQuery>) -> ScanCandidate {
        let card = &self.cards[idx];
        ScanCandidate {
            card_id: card.card_id.clone(),
            name_fr: card.name_fr.clone(),
            number: card.number.clone(),
            confidence,
            matched_by_ocr,
            language: query.and_then(|q| card.language(q)),
        }
    }

    fn text_query(&self, ocr_text: &str) -> TextQuery {
        let zones = parse_ocr_zones(ocr_text);
        let header_folded = fold_ascii_lower(&zones.header_raw);
        let footer_folded = fold_ascii_lower(&zones.footer_raw);
        let all_folded = fold_ascii_lower(&zones.all_raw);

        // Extract primary & secondary numbers prioritizing [FOOTER].
        let (footer_primary, footer_secondary) = extract_numbers_v2(&zones.footer_raw, true);
        let (all_primary, _) = if zones.has_explicit_zones {
            extract_numbers_v2(&zones.all_raw, false)
        } else {
            (Vec::new(), Vec::new())
        };

        let mut primary_numbers: Vec<String> = footer_primary;
        for n in all_primary {
            if !primary_numbers.contains(&n) {
                primary_numbers.push(n);
            }
        }
        let secondary_numbers: Vec<String> = footer_secondary
            .into_iter()
            .filter(|n| !primary_numbers.contains(n))
            .collect();

        // Extract standalone numerator & denominator candidates from slash numbers
        let mut numerators: HashSet<String> = HashSet::new();
        let mut denominators: HashSet<String> = HashSet::new();
        for n in primary_numbers.iter().chain(secondary_numbers.iter()) {
            if let Some((l, r)) = n.split_once('/') {
                if l.len() >= 2 {
                    numerators.insert(l.to_string());
                }
                if r.len() >= 2 {
                    denominators.insert(r.to_string());
                }
            } else if n.len() >= 3 {
                numerators.insert(n.clone());
            }
        }

        // Uppercase tokens in footer (for printed set codes like MEW, OBF, PRE, SV2A, S8B)
        let footer_upper_tokens = extract_set_code_tokens(&zones.footer_raw);
        let all_upper_tokens = if zones.has_explicit_zones {
            extract_set_code_tokens(&zones.all_raw)
        } else {
            footer_upper_tokens.clone()
        };

        // Also capture standalone digits next to a recognized footer token (e.g., "MEW FR 199" if "/165" was glare-lost)
        extract_trailing_footer_numerators(&zones.footer_raw, &mut numerators);

        // Language & script cues
        let ocr_has_jp_chars = zones.all_raw.chars().any(|ch| {
            ('\u{3040}'..='\u{309F}').contains(&ch)
                || ('\u{30A0}'..='\u{30FF}').contains(&ch)
                || ('\u{4E00}'..='\u{9FFF}').contains(&ch)
        });
        let language_cues = LanguageCues::read(&all_folded);
        let ocr_has_intl_lang_marker = footer_upper_tokens.iter().any(|t| {
            matches!(t.as_str(), "FR" | "EN" | "DE" | "ES" | "IT" | "PT")
        }) || contains_word_phrase(&all_folded, "pv")
            || contains_word_phrase(&all_folded, "hp")
            || contains_word_phrase(&all_folded, "dresseur")
            || contains_word_phrase(&all_folded, "trainer")
            || language_cues.language([]).is_some();

        let ocr_years = extract_copyright_years(&zones.footer_raw, &zones.all_raw);
        let ocr_mech = detect_mechanics_in_ocr(&header_folded, &all_folded);

        // Clean header words for fuzzy Levenshtein matching (excluding noise like "base", "pv", numbers)
        let header_words: Vec<String> = header_folded
            .split_whitespace()
            .filter(|w| w.len() >= 4 && !is_header_noise(w) && !w.chars().all(|c| c.is_ascii_digit()))
            .map(str::to_string)
            .collect();

        // Pre-compute fast lookup sets for exact number hits
        let mut exact_num_cards: HashSet<usize> = HashSet::new();
        let mut secondary_num_cards: HashSet<usize> = HashSet::new();
        for n in &primary_numbers {
            if let Some(list) = self.by_num_norm.get(n) {
                exact_num_cards.extend(list.iter().copied());
            }
            if !n.contains('/') {
                if let Some(list) = self.by_num_left.get(n) {
                    exact_num_cards.extend(list.iter().copied());
                }
            }
        }
        for n in &secondary_numbers {
            if let Some(list) = self.by_num_norm.get(n) {
                secondary_num_cards.extend(list.iter().copied());
            }
            if !n.contains('/') {
                if let Some(list) = self.by_num_left.get(n) {
                    secondary_num_cards.extend(list.iter().copied());
                }
            }
        }

        TextQuery {
            zones,
            header_folded,
            footer_folded,
            all_folded,
            numerators,
            denominators,
            footer_upper_tokens,
            all_upper_tokens,
            has_jp_chars: ocr_has_jp_chars,
            has_intl_marker: ocr_has_intl_lang_marker,
            language_cues,
            years: ocr_years,
            mechanics: ocr_mech,
            header_words,
            exact_num_cards,
            secondary_num_cards,
        }
    }
}

/// En dessous, une proposition n'aide plus personne.
const MIN_CONFIDENCE: f32 = 0.02;

/// Extensions japonaises reprises de TCGplayer.
const TCGPLAYER_JP: &str = "pkmn-jp-tcg";

/// Séries qui réimpriment des cartes existantes avec un simple tampon, un autre dos ou en géant
/// (« Jumbo »), et énergies de base qu'aucun numéro ne distingue.
fn is_stamped_reprint(set_id: &str) -> bool {
    const REPRINTS: [&str; 12] = [
        "pkmn-prize-pack",
        "pkmn-league",
        "pkmn-aap",
        "pkmn-ba22",
        "pkmn-deckex",
        "pkmn-prof",
        "pkmn-wcd",
        "pkmn-jumbo",
        "pkmn-fpp",
        "pkmn-nrg",
        "pkmn-jp-nrg",
        "pkmn-jp-tcg23740",
    ];
    REPRINTS.contains(&set_id)
}

/// Note l'accord entre le texte lu et une carte : numéro, code d'extension, nom, mécanique,
/// année, illustrateur et langue.
fn score_text(idx: usize, card: &IndexedCard, q: &TextQuery) -> TextScore {
    let mut score = 0.0f32;
    let mut anchor_count = 0u8;
    let mut number_matched = false;
    let mut set_matched = false;
    let mut name_matched = false;
    let mut name_match_len = 0usize;

    // --- ANCHOR 1: Collector / Promo Number ---
    if q.exact_num_cards.contains(&idx) {
        score += 0.56;
        number_matched = true;
        anchor_count += 1;
    } else if q.secondary_num_cards.contains(&idx) {
        score += 0.42;
        number_matched = true;
        anchor_count += 1;
    } else {
        if !q.numerators.is_empty()
            && card.num_left.len() >= 2
            && q.numerators.contains(&card.num_left)
        {
            // Partial numerator-only hit (e.g. "/165" obscured by holo glare)
            score += 0.16;
        }
        if !q.denominators.is_empty()
            && card.num_right.as_deref().is_some_and(|r| q.denominators.contains(r))
        {
            // Set denominator matches (e.g. "/165" when glare hid the numerator digits)
            score += 0.10;
        }
    }

    // --- ANCHOR 2: Official Printed Set Code (MEW, OBF, PRE, SV2A, S8B…) ---
    if !card.printed_codes.is_empty() && (!q.footer_upper_tokens.is_empty() || !q.all_upper_tokens.is_empty()) {
        let in_footer = card.printed_codes.iter().any(|code| {
            q.footer_upper_tokens.contains(code.as_str())
        });
        // For non-ambiguous codes (>= 3 chars and not "MEW" Pokémon name), also accept body hit
        let in_body = !in_footer
            && card.printed_codes.iter().any(|code| {
                code.len() >= 3
                    && code != "MEW"
                    && q.all_upper_tokens.contains(code.as_str())
            });
        if in_footer {
            score += 0.28;
            set_matched = true;
            anchor_count += 1;
        } else if in_body {
            score += 0.18;
            set_matched = true;
            anchor_count += 1;
        }
    }

    // --- ANCHOR 3: Card Name in [HEADER] (Exact + Base/Mechanic + Fuzzy) ---
    if !q.all_folded.is_empty() || q.has_jp_chars {
        let jp_hit = card
            .name_jp
            .as_deref()
            .is_some_and(|jp| !jp.is_empty() && q.zones.all_raw.contains(jp));

        let full_in_header = card.any_name(|full, _| full.len() >= 3 && contains_word_phrase(&q.header_folded, full));

        if full_in_header || jp_hit {
            name_match_len = card.longest(|full, _| full.len());
            score += 0.44 + (name_match_len.min(18) as f32 * 0.003);
            name_matched = true;
            anchor_count += 1;
        } else {
            // Check base name in header (critical when holographic EX/V/VMAX/GX badge is missed by OCR!)
            let base_in_header = card.any_name(|_, base| base.len() >= 3 && contains_word_phrase(&q.header_folded, base));

            if base_in_header {
                name_match_len = card.longest(|_, base| base.len());
                let mech_corroborated = card.mechanic != MechanicKind::None
                    && q.mechanics.matches(card.mechanic);
                let mech_boost = if mech_corroborated { 0.43 } else if card.mechanic != MechanicKind::None { 0.34 } else { 0.42 };
                score += mech_boost + (name_match_len.min(18) as f32 * 0.002);
                name_matched = true;
                anchor_count += 1;
            } else if !q.header_words.is_empty() && (number_matched || set_matched || !card.fr_base.contains(' ')) {
                // Fuzzy OCR tolerance (1 edit for len 5..=7, 2 edits for len >= 8) on single-word base names
                // or first word of multi-word names when corroborated by number/set.
                if card.any_name(|_, base| fuzzy_header_name_hit(&q.header_words, base)) {
                    name_match_len = card.longest(|_, base| base.len());
                    score += 0.30;
                    name_matched = true;
                    anchor_count += 1;
                }
            }

            // Body fallback (only strong if number or set also matched, prevents attack-text false matches!)
            if !name_matched && !q.all_folded.is_empty() {
                let full_in_body = card.any_name(|full, _| full.len() >= 4 && contains_word_phrase(&q.all_folded, full));
                if full_in_body {
                    name_match_len = card.longest(|full, _| full.len());
                    score += if number_matched || set_matched { 0.28 } else { 0.12 };
                    if number_matched || set_matched {
                        name_matched = true;
                        anchor_count += 1;
                    }
                }
            }
        }
    }

    let ocr_hit = number_matched || set_matched || name_matched;

    // --- ANCHOR 4: Mechanic consistency adjustment ---
    if card.mechanic == MechanicKind::None && q.mechanics.any_special() && name_matched {
        // OCR explicitly read EX/V/VMAX/GX (e.g. "Règle pour les Pokémon-EX"), so penalize plain non-EX print!
        score -= 0.08;
    } else if card.mechanic != MechanicKind::None && q.mechanics.matches(card.mechanic) && !name_matched {
        score += 0.04;
    }

    // --- ANCHOR 5: Copyright Year (©2023 vs card_sets.release_date) ---
    if !q.years.is_empty() {
        if let Some(rel_year) = card.release_year {
            let min_diff = q.years
                .iter()
                .map(|&y| (y - rel_year).abs())
                .min()
                .unwrap_or(99);
            if min_diff == 0 {
                score += 0.12;
                anchor_count += 1;
            } else if min_diff == 1 {
                score += 0.06;
            } else if min_diff >= 4 {
                score -= 0.12;
            }
        }
    }

    // --- ANCHOR 6: Illustrator (bottom-left "Illus. ...") ---
    if !card.illustrator_tokens.is_empty()
        && !q.all_folded.is_empty()
        && card
            .illustrator_tokens
            .iter()
            .any(|tok| contains_word_phrase(&q.footer_folded, tok) || contains_word_phrase(&q.all_folded, tok))
    {
        score += 0.14;
        anchor_count += 1;
    }

    // --- Language / JP vs International alignment ---
    if card.is_jp {
        if q.has_jp_chars || (set_matched && card.is_jp) {
            score += 0.08;
        } else if q.has_intl_marker {
            score -= 0.14;
        } else {
            score -= 0.05;
        }
    } else if q.has_jp_chars && !q.has_intl_marker {
        score -= 0.10;
    }

    // --- Multi-anchor synergy bonus (e.g. Number + Name OR Set + Number = rock solid!) ---
    if number_matched && name_matched {
        score += 0.08;
    }
    if number_matched && set_matched {
        score += 0.10;
    }
    // Un indice faible isolé (code d'extension seul…) ne suffit pas à proposer une carte.
    let enough = number_matched || name_matched || anchor_count >= 2;
    TextScore { score, hit: ocr_hit, enough, name_len: name_match_len }
}

fn parse_ocr_zones(raw: &str) -> ParsedZones {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return ParsedZones::default();
    }
    if trimmed.contains("[HEADER]") || trimmed.contains("[FOOTER]") || trimmed.contains("[BODY]") {
        let mut header_lines = Vec::new();
        let mut footer_lines = Vec::new();
        let mut body_lines = Vec::new();
        let mut section = 0u8; // 1 = header, 2 = footer, 3 = body
        for line in trimmed.lines() {
            let l = line.trim();
            if l.is_empty() {
                continue;
            }
            match l {
                "[HEADER]" => section = 1,
                "[FOOTER]" => section = 2,
                "[BODY]" => section = 3,
                _ => match section {
                    1 => header_lines.push(l),
                    2 => footer_lines.push(l),
                    _ => body_lines.push(l),
                },
            }
        }
        let header_raw = header_lines.join("\n");
        let footer_raw = footer_lines.join("\n");
        let mut all_parts = Vec::new();
        if !header_raw.is_empty() {
            all_parts.push(header_raw.as_str());
        }
        if !footer_raw.is_empty() {
            all_parts.push(footer_raw.as_str());
        }
        let body_joined = body_lines.join("\n");
        if !body_joined.is_empty() {
            all_parts.push(body_joined.as_str());
        }
        ParsedZones {
            all_raw: all_parts.join("\n"),
            header_raw,
            footer_raw,
            has_explicit_zones: true,
        }
    } else {
        let header_raw = trimmed
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .take(4)
            .collect::<Vec<_>>()
            .join("\n");
        ParsedZones {
            header_raw,
            footer_raw: trimmed.to_string(),
            all_raw: trimmed.to_string(),
            has_explicit_zones: false,
        }
    }
}

/// Canonicalizes a card number so physical card prints match DB rows across ALL eras:
/// - `"025/165"` -> `("25/165", "25", Some("165"))`
/// - `"GG01/GG70"` -> `("GG1/70", "GG1", Some("70"))` (matches DB `"GG01/70"`!)
/// - `"TG05/TG30"` -> `("TG5/30", "TG5", Some("30"))`
/// - `"SV049/SV122"` -> `("SV49/122", "SV49", Some("122"))`
/// - `"XY107/211"` -> `("XY107/211", "XY107", Some("211"))`
/// - `"SVP 085"` -> `("SVP85", "SVP85", None)`
pub fn canonicalize_card_number(num: &str) -> (String, String, Option<String>) {
    let cleaned = num.trim().to_ascii_uppercase().replace(' ', "");
    if let Some((l_raw, r_raw)) = cleaned.split_once('/') {
        let (l_pref, l_dig) = split_alpha_prefix(l_raw);
        let (r_pref, r_dig) = split_alpha_prefix(r_raw);
        let l_norm = format!("{l_pref}{}", trim_leading_zeros(l_dig));
        // Strip repeated gallery prefix from denominator (GG01/GG70 -> GG1/70, TG12/TG30 -> TG12/30)
        let r_norm = if !l_pref.is_empty() && r_pref == l_pref {
            trim_leading_zeros(r_dig).to_string()
        } else {
            format!("{r_pref}{}", trim_leading_zeros(r_dig))
        };
        let norm = format!("{l_norm}/{r_norm}");
        (norm, l_norm, Some(r_norm))
    } else {
        let (pref, dig) = split_alpha_prefix(&cleaned);
        let norm = if !pref.is_empty() && !dig.is_empty() && dig.chars().all(|c| c.is_ascii_digit()) {
            format!("{pref}{}", trim_leading_zeros(dig))
        } else {
            cleaned
        };
        (norm.clone(), norm, None)
    }
}

fn split_alpha_prefix(s: &str) -> (&str, &str) {
    let split_idx = s
        .find(|c: char| c.is_ascii_digit())
        .unwrap_or(s.len());
    (&s[..split_idx], &s[split_idx..])
}

fn trim_leading_zeros(s: &str) -> &str {
    if s.is_empty() {
        return "";
    }
    if s.chars().all(|c| c.is_ascii_digit()) {
        let t = s.trim_start_matches('0');
        if t.is_empty() { "0" } else { t }
    } else {
        s
    }
}

fn fix_digit_confusions_strict(token: &str) -> String {
    let digits = token.chars().filter(|c| c.is_ascii_digit()).count();
    if digits == 0 {
        return token.to_string();
    }
    let mut out = String::with_capacity(token.len());
    let chars: Vec<char> = token.chars().collect();
    for (i, &c) in chars.iter().enumerate() {
        let prev_digit = i > 0 && chars[i - 1].is_ascii_digit();
        let next_digit = i + 1 < chars.len() && chars[i + 1].is_ascii_digit();
        let mapped = match c {
            'O' | 'o' | 'Q' => '0',
            'I' | 'l' | '!' => '1',
            'S' | 's' if prev_digit || next_digit => '5',
            'B' if prev_digit && next_digit => '8',
            'Z' if prev_digit && next_digit => '2',
            _ => c,
        };
        out.push(mapped);
    }
    out
}

/// Extracts primary (explicit slash/promo) and secondary (glare-repaired footer) collector numbers.
fn extract_numbers_v2(text: &str, is_footer: bool) -> (Vec<String>, Vec<String>) {
    let mut primary = Vec::new();
    let mut secondary = Vec::new();

    let raw_tokens: Vec<&str> = text
        .split(|c: char| c.is_whitespace() || matches!(c, ',' | ';' | '•' | '·' | '(' | ')' | '[' | ']'))
        .filter(|s| !s.is_empty())
        .collect();

    let mut merged: Vec<String> = Vec::with_capacity(raw_tokens.len());
    let mut i = 0;
    while i < raw_tokens.len() {
        // Merge spaced slashes: "199 / 165", "025 | 165"
        if i + 2 < raw_tokens.len() && matches!(raw_tokens[i + 1], "/" | "|" | "\\") {
            merged.push(format!("{}/{}", raw_tokens[i], raw_tokens[i + 2]));
            i += 3;
            continue;
        }
        // Merge split promo prefixes: "SVP 085", "XY 107", "SWSH 260", "MEP 012", "SM 158", "TG 05"
        if i + 1 < raw_tokens.len() {
            let p_up = raw_tokens[i].to_ascii_uppercase();
            if matches!(
                p_up.as_str(),
                "SVP" | "SWSH" | "MEP" | "XY" | "SM" | "BW" | "DP" | "HGSS" | "GG" | "TG" | "SV"
            ) {
                let next_fixed = fix_digit_confusions_strict(raw_tokens[i + 1]);
                if !next_fixed.is_empty()
                    && next_fixed.chars().all(|c| c.is_ascii_digit() || c == '/')
                    && next_fixed.chars().any(|c| c.is_ascii_digit())
                {
                    merged.push(format!("{p_up}{next_fixed}"));
                }
            }
        }
        merged.push(raw_tokens[i].replace(['|', '\\'], "/"));
        i += 1;
    }

    for token in &merged {
        let clean = token.trim_matches(|c: char| !c.is_ascii_alphanumeric() && c != '/' && c != '-');
        if let Some((left, right)) = clean.split_once('/') {
            let l_fix = fix_digit_confusions_strict(left);
            let r_fix = fix_digit_confusions_strict(right);
            let l_ok = !l_fix.is_empty() && l_fix.len() <= 7 && l_fix.chars().any(|c| c.is_ascii_digit());
            let r_ok = !r_fix.is_empty()
                && r_fix.len() <= 6
                && r_fix.chars().any(|c| c.is_ascii_digit())
                && r_fix.chars().all(|c| c.is_ascii_alphanumeric());
            if l_ok && r_ok {
                let (norm, _, _) = canonicalize_card_number(&format!("{l_fix}/{r_fix}"));
                if !primary.contains(&norm) {
                    primary.push(norm);
                }
            }
            continue;
        }

        // Standalone promo / One Piece codes: XY107, SWSH260, SVP085, MEP012, SM158, BW50, OP05-119
        let up = clean.to_ascii_uppercase();
        let is_promo = (up.starts_with("XY")
            || up.starts_with("SWSH")
            || up.starts_with("SVP")
            || up.starts_with("MEP")
            || up.starts_with("SM")
            || up.starts_with("BW")
            || up.starts_with("DP")
            || up.starts_with("HGSS")
            || up.starts_with("OP")
            || up.starts_with("ST")
            || up.starts_with("EB"))
            && up.len() >= 4
            && up.len() <= 10
            && up.chars().any(|c| c.is_ascii_digit());
        if is_promo {
            let fixed = fix_digit_confusions_strict(&up);
            let (norm, _, _) = canonicalize_card_number(&fixed);
            if !primary.contains(&norm) {
                primary.push(norm);
            }
            continue;
        }

        // Footer glare rescue 1: slash misread as '1' or '7' in a 7-char numeric string ("1991165" -> "199/165")
        if is_footer && clean.len() == 7 {
            let fixed = fix_digit_confusions_strict(clean);
            let bytes = fixed.as_bytes();
            if bytes.len() == 7
                && bytes.iter().all(|b| b.is_ascii_digit())
                && matches!(bytes[3], b'1' | b'7')
            {
                let l = &fixed[0..3];
                let r = &fixed[4..7];
                if let Ok(r_val) = r.parse::<u32>() {
                    if (30..=320).contains(&r_val) {
                        let (norm, _, _) = canonicalize_card_number(&format!("{l}/{r}"));
                        if !secondary.contains(&norm) {
                            secondary.push(norm);
                        }
                    }
                }
            }
        }
    }

    // Footer glare rescue 2: slash completely vanished -> two adjacent 2-3 digit numbers ("199 165")
    if is_footer {
        for win in raw_tokens.windows(2) {
            let a = fix_digit_confusions_strict(win[0].trim_matches(|c: char| !c.is_ascii_alphanumeric()));
            let b = fix_digit_confusions_strict(win[1].trim_matches(|c: char| !c.is_ascii_alphanumeric()));
            if (1..=3).contains(&a.len())
                && (2..=3).contains(&b.len())
                && a.chars().all(|c| c.is_ascii_digit())
                && b.chars().all(|c| c.is_ascii_digit())
            {
                if let (Ok(av), Ok(bv)) = (a.parse::<u32>(), b.parse::<u32>()) {
                    if (1..=350).contains(&av) && (30..=320).contains(&bv) {
                        let (norm, _, _) = canonicalize_card_number(&format!("{av}/{bv}"));
                        if !primary.contains(&norm) && !secondary.contains(&norm) {
                            secondary.push(norm);
                        }
                    }
                }
            }
        }
    }

    (primary, secondary)
}

fn extract_trailing_footer_numerators(footer_raw: &str, out: &mut HashSet<String>) {
    for tok in footer_raw.split_whitespace() {
        let clean = tok.trim_matches(|c: char| !c.is_ascii_alphanumeric());
        if (2..=3).contains(&clean.len()) && clean.chars().all(|c| c.is_ascii_digit()) {
            let trimmed = trim_leading_zeros(clean);
            if let Ok(v) = trimmed.parse::<u32>() {
                if (1..=350).contains(&v) {
                    out.insert(trimmed.to_string());
                }
            }
        }
    }
}

fn extract_set_code_tokens(text: &str) -> HashSet<String> {
    let mut tokens = HashSet::new();
    for raw in text.split(|c: char| !c.is_ascii_alphanumeric() && c != '.' && c != '-') {
        let t = raw.trim_matches(|c: char| c == '.' || c == '-').to_ascii_uppercase();
        if (2..=10).contains(&t.len()) && t.chars().any(|c| c.is_ascii_alphabetic()) {
            tokens.insert(t);
        }
    }
    tokens
}

fn extract_copyright_years(footer_raw: &str, all_raw: &str) -> Vec<i32> {
    let mut years = Vec::new();
    for src in [footer_raw, all_raw] {
        for raw in src.split(|c: char| !c.is_ascii_digit()) {
            if raw.len() == 4 {
                if let Ok(y) = raw.parse::<i32>() {
                    if (1995..=2028).contains(&y) && !years.contains(&y) {
                        years.push(y);
                    }
                }
            }
        }
        if !years.is_empty() {
            break;
        }
    }
    years
}

#[derive(Debug, Default)]
struct OcrMechanics {
    ex: bool,
    v: bool,
    vmax: bool,
    vstar: bool,
    gx: bool,
    mega: bool,
}

impl OcrMechanics {
    fn any_special(&self) -> bool {
        self.ex || self.v || self.vmax || self.vstar || self.gx || self.mega
    }

    fn matches(&self, k: MechanicKind) -> bool {
        match k {
            MechanicKind::None => !self.any_special(),
            MechanicKind::Ex => self.ex,
            MechanicKind::V => self.v,
            MechanicKind::VMax => self.vmax,
            MechanicKind::VStar => self.vstar,
            MechanicKind::Gx => self.gx,
            MechanicKind::Mega => self.mega,
            MechanicKind::Break | MechanicKind::Radiant => false,
        }
    }
}

fn detect_mechanics_in_ocr(header_folded: &str, all_folded: &str) -> OcrMechanics {
    OcrMechanics {
        ex: contains_word_phrase(header_folded, "ex")
            || contains_word_phrase(all_folded, "pokemon ex")
            || contains_word_phrase(all_folded, "ex rule")
            || contains_word_phrase(all_folded, "regle pour les pokemon ex")
            || contains_word_phrase(all_folded, "regle des pokemon ex"),
        vmax: contains_word_phrase(header_folded, "vmax")
            || contains_word_phrase(all_folded, "pokemon vmax")
            || contains_word_phrase(all_folded, "vmax rule"),
        vstar: contains_word_phrase(header_folded, "vstar")
            || contains_word_phrase(all_folded, "pokemon vstar")
            || contains_word_phrase(all_folded, "puissance vstar")
            || contains_word_phrase(all_folded, "vstar power"),
        gx: contains_word_phrase(header_folded, "gx")
            || contains_word_phrase(all_folded, "pokemon gx")
            || contains_word_phrase(all_folded, "attaque gx"),
        v: contains_word_phrase(header_folded, "v")
            || contains_word_phrase(all_folded, "pokemon v")
            || contains_word_phrase(all_folded, "regle v")
            || contains_word_phrase(all_folded, "v rule"),
        mega: contains_word_phrase(header_folded, "mega")
            || contains_word_phrase(all_folded, "evolution mega")
            || contains_word_phrase(all_folded, "mega evolution"),
    }
}

fn split_base_and_mechanic(folded_name: &str) -> (String, MechanicKind) {
    let words: Vec<&str> = folded_name.split_whitespace().collect();
    if words.is_empty() {
        return (String::new(), MechanicKind::None);
    }

    let mut start = 0usize;
    let mut end = words.len();
    let mut mech = MechanicKind::None;

    if words.len() >= 2 && matches!(words[0], "m" | "mega") {
        mech = MechanicKind::Mega;
        start = 1;
    } else if words.len() >= 2 && matches!(words[0], "radiant" | "radieux") {
        mech = MechanicKind::Radiant;
        start = 1;
    }

    if end > start + 1 {
        match words[end - 1] {
            "vmax" => {
                mech = MechanicKind::VMax;
                end -= 1;
            }
            "vstar" => {
                mech = MechanicKind::VStar;
                end -= 1;
            }
            "gx" => {
                mech = MechanicKind::Gx;
                end -= 1;
            }
            "ex" => {
                if mech == MechanicKind::None {
                    mech = MechanicKind::Ex;
                }
                end -= 1;
            }
            "v" => {
                mech = MechanicKind::V;
                end -= 1;
            }
            "break" | "turbo" => {
                mech = MechanicKind::Break;
                end -= 1;
            }
            "radieux" | "radiant" => {
                mech = MechanicKind::Radiant;
                end -= 1;
            }
            _ => {}
        }
    }

    (words[start..end].join(" "), mech)
}

fn is_header_noise(word: &str) -> bool {
    matches!(
        word,
        "base"
            | "basic"
            | "niveau"
            | "stage"
            | "evolution"
            | "pokemon"
            | "dresseur"
            | "trainer"
            | "supporter"
            | "objet"
            | "item"
            | "stade"
            | "stadium"
            | "outil"
            | "energie"
            | "energy"
            | "talent"
            | "ability"
            | "faiblesse"
            | "weakness"
            | "retraite"
            | "retreat"
    )
}

fn fuzzy_header_name_hit(header_words: &[String], target: &str) -> bool {
    // Match single-word Pokémon names (len >= 5) directly against individual header words
    if target.len() < 5 || target.contains(' ') {
        return false;
    }
    let max_dist = if target.len() >= 8 { 2 } else { 1 };
    let tb = target.as_bytes();
    header_words.iter().any(|hw| {
        let hb = hw.as_bytes();
        // Fast character-anchor filter: first or last char must match (eliminates 95% of non-matches in O(1))
        hb.len().abs_diff(tb.len()) <= max_dist
            && (hb[0] == tb[0] || hb[hb.len() - 1] == tb[tb.len() - 1])
            && levenshtein_bounded(hb, tb, max_dist) <= max_dist
    })
}

pub(crate) fn levenshtein_bounded(a: &[u8], b: &[u8], max_dist: usize) -> usize {
    let m = a.len();
    let n = b.len();
    if m.abs_diff(n) > max_dist {
        return max_dist + 1;
    }
    let mut prev: Vec<usize> = (0..=n).collect();
    let mut curr = vec![0usize; n + 1];
    for i in 1..=m {
        curr[0] = i;
        let mut row_min = curr[0];
        for j in 1..=n {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            curr[j] = (prev[j] + 1)
                .min(curr[j - 1] + 1)
                .min(prev[j - 1] + cost);
            if curr[j] < row_min {
                row_min = curr[j];
            }
        }
        if row_min > max_dist {
            return max_dist + 1;
        }
        std::mem::swap(&mut prev, &mut curr);
    }
    prev[n]
}

fn contains_word_phrase(haystack: &str, needle: &str) -> bool {
    if needle.is_empty() || haystack.len() < needle.len() {
        return false;
    }
    let hb = haystack.as_bytes();
    let nb = needle.as_bytes();
    let mut start = 0usize;
    while let Some(pos) = haystack[start..].find(needle) {
        let abs = start + pos;
        let left_ok = abs == 0 || hb[abs - 1] == b' ';
        let right_idx = abs + nb.len();
        let right_ok = right_idx == hb.len() || hb[right_idx] == b' ';
        if left_ok && right_ok {
            return true;
        }
        start = abs + 1;
    }
    false
}

/// Builds all official printed set codes for a given `set_id` (both international 3-letter codes
/// printed on modern Scarlet & Violet / Mega / SWSH / SM / XY cards AND Japanese set codes).
fn build_printed_set_codes(set_id: &str, db_code: Option<&str>) -> Vec<String> {
    let mut codes: Vec<String> = Vec::new();
    let mut push = |c: &str| {
        let up = c.trim().to_ascii_uppercase();
        if up.len() >= 2
            && !matches!(up.as_str(), "FR" | "EN" | "JP" | "DE" | "ES" | "IT" | "PT" | "PV" | "HP" | "EX" | "GX")
            && !codes.contains(&up)
        {
            codes.push(up);
        }
    };

    if let Some(c) = db_code {
        push(c);
    }

    let tail = set_id
        .strip_prefix("pkmn-jp-")
        .or_else(|| set_id.strip_prefix("pkmn-"))
        .unwrap_or(set_id);
    if !tail.starts_with("tcg") && tail.len() >= 2 {
        push(tail);
    }

    // Official 3-letter codes printed at bottom-left of physical Pokémon TCG cards
    let official: &[&str] = match set_id {
        // Scarlet & Violet era (printed bottom-left as e.g. "MEW FR 199/165")
        "pkmn-sv01" | "pkmn-sv1" => &["SVI"],
        "pkmn-sv02" | "pkmn-sv2" => &["PAL"],
        "pkmn-sv03" | "pkmn-sv3" => &["OBF"],
        "pkmn-sv03.5" | "pkmn-sv3pt5" => &["MEW"],
        "pkmn-sv04" | "pkmn-sv4" => &["PAR"],
        "pkmn-sv04.5" | "pkmn-sv4pt5" => &["PAF"],
        "pkmn-sv05" | "pkmn-sv5" => &["TEF"],
        "pkmn-sv06" | "pkmn-sv6" => &["TWM"],
        "pkmn-sv06.5" | "pkmn-sv6pt5" => &["SFA"],
        "pkmn-sv07" | "pkmn-sv7" => &["SCR"],
        "pkmn-sv08" | "pkmn-sv8" => &["SSP"],
        "pkmn-sv08.5" | "pkmn-sv8pt5" => &["PRE"],
        "pkmn-sv09" | "pkmn-sv9" => &["JTG"],
        "pkmn-sv10" => &["DRI"],
        "pkmn-sv10.5b" => &["BLK"],
        "pkmn-sv10.5w" => &["WHT"],
        "pkmn-svp" => &["SVP"],
        "pkmn-sve" => &["SVE"],
        // Mega Evolution & 30th Anniversary (2025-2026)
        "pkmn-me01" => &["MEG", "ME01"],
        "pkmn-me02" => &["PFL", "ME02"],
        "pkmn-me02.5" => &["ASC", "ME02.5"],
        "pkmn-me03" => &["POR", "ME03"],
        "pkmn-me04" => &["CRI", "CHR", "ME04"],
        "pkmn-me05" => &["PBL", "PTB", "ME05"],
        "pkmn-me06" => &["DLR", "ME06"],
        "pkmn-me07" => &["FLO", "ME07"],
        "pkmn-30th" | "pkmn-30th-c" => &["30C"],
        "pkmn-mep" => &["MEP"],
        "pkmn-mee" => &["MEE"],
        // Sword & Shield era
        "pkmn-swsh1" => &["SSH"],
        "pkmn-swsh2" => &["RCL"],
        "pkmn-swsh3" => &["DAA"],
        "pkmn-swsh3.5" => &["CPA"],
        "pkmn-swsh4" => &["VIV"],
        "pkmn-swsh4.5" | "pkmn-swsh4.5sv" => &["SHF"],
        "pkmn-swsh5" => &["BST"],
        "pkmn-swsh6" => &["CRE"],
        "pkmn-swsh7" => &["EVS"],
        "pkmn-swsh8" => &["FST"],
        "pkmn-cel25" | "pkmn-cel25cc" => &["CEL"],
        "pkmn-swsh9" | "pkmn-swsh9tg" => &["BRS"],
        "pkmn-swsh10" | "pkmn-swsh10tg" => &["ASR"],
        "pkmn-swsh10.5" => &["PGO"],
        "pkmn-swsh11" | "pkmn-swsh11tg" => &["LOR"],
        "pkmn-swsh12" | "pkmn-swsh12tg" => &["SIT"],
        "pkmn-swsh12.5" | "pkmn-swsh12.5gg" => &["CRZ"],
        "pkmn-swshp" => &["SWSH"],
        // Sun & Moon era
        "pkmn-sm1" => &["SUM"],
        "pkmn-sm2" => &["GRI"],
        "pkmn-sm3" => &["BUS"],
        "pkmn-sm3.5" => &["SLG"],
        "pkmn-sm4" => &["CIN"],
        "pkmn-sm5" => &["UPR"],
        "pkmn-sm6" => &["FLI"],
        "pkmn-sm7" => &["CES"],
        "pkmn-sm7.5" => &["DRM"],
        "pkmn-sm8" => &["LOT"],
        "pkmn-sm9" => &["TEU"],
        "pkmn-det1" => &["DET"],
        "pkmn-sm10" => &["UNB"],
        "pkmn-sm11" => &["UNM"],
        "pkmn-sm115" | "pkmn-sma" => &["HIF"],
        "pkmn-sm12" => &["CEC"],
        // XY era
        "pkmn-xy1" => &["XY"],
        "pkmn-xy2" => &["FLF"],
        "pkmn-xy3" => &["FFI"],
        "pkmn-xy4" => &["PHF"],
        "pkmn-xy5" => &["PRC"],
        "pkmn-xy6" => &["ROS"],
        "pkmn-xy7" => &["AOR"],
        "pkmn-xy8" => &["BKT"],
        "pkmn-xy9" => &["BKP"],
        "pkmn-g1" => &["GEN"],
        "pkmn-xy10" => &["FCO"],
        "pkmn-xy11" => &["STS"],
        "pkmn-xy12" => &["EVO"],
        _ => &[],
    };

    for &c in official {
        push(c);
    }
    codes
}

#[cfg(test)]
mod tests {
    use super::*;
    use pricedex_domain::{CardFinish, TcgGame};

    fn sample_card(
        id: &str,
        set_id: &str,
        number: &str,
        name_fr: &str,
        name_en: &str,
        illustrator: Option<&str>,
    ) -> Card {
        Card {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: set_id.into(),
            number: number.into(),
            name_fr: name_fr.into(),
            name_en: name_en.into(),
            name_jp: None,
            rarity: "Rare".into(),
            illustrator: illustrator.map(str::to_string),
            pokedex_number: None,
            default_finish: CardFinish::Normal,
            image_url: None,
            visual_hash: None,
        }
    }

    #[test]
    fn a_german_card_is_found_by_its_own_name_and_says_its_language() {
        let mut cards = vec![card_named("pkmn-sv03.5-6", "Dracaufeu-ex", "Charizard ex", "006/165")];
        cards.push(card_named("pkmn-sv03.5-9", "Tortank-ex", "Blastoise ex", "009/165"));
        let idx = ScanIndex::build(&cards, &HashMap::new(), VisualIndex::embedded());
        let read = |text: &str| {
            let best = idx.match_text(text, 3).into_iter().next().expect("une carte");
            (best.card_id, best.language)
        };
        let german = "[HEADER]\nGlurak-ex KP 330\n[BODY]\nSchwäche Resistenz Rückzug";
        assert_eq!(read(german), ("pkmn-sv03.5-6".into(), Some(CardLanguage::De)));
        assert_eq!(read("[HEADER]\nTurtok-ex\n[BODY]"), ("pkmn-sv03.5-9".into(), Some(CardLanguage::De)));
        // Même nom en anglais, en italien et en espagnol : seuls les mots de la carte tranchent.
        assert_eq!(read("[HEADER]\nCharizard-ex PS 330\n[BODY]\nDebilidad").1, Some(CardLanguage::Es));
        assert_eq!(read("[HEADER]\nCharizard-ex\n[BODY]").1, None);
        assert_eq!(read("[HEADER]\nDracaufeu-ex\n[BODY]").1, Some(CardLanguage::Fr));
    }

    #[test]
    fn the_original_comes_before_its_giant_reprint() {
        let cards = vec![
            sample_card("pkmn-jumbo-1", "pkmn-jumbo", "XY102", "Dragmara EX", "Aurorus EX", Some("5ban Graphics")),
            sample_card("pkmn-xyp-XY102", "pkmn-xyp", "XY102", "Dragmara EX", "Aurorus EX", Some("5ban Graphics")),
        ];
        let idx = ScanIndex::build(&cards, &HashMap::new(), VisualIndex::embedded());
        for text in ["[HEADER]\nDragmara EX\n[BODY]", "[HEADER]\nDragmara EX\n[BODY]\n[FOOTER]\nXY102"] {
            assert_eq!(idx.match_text(text, 3)[0].card_id, "pkmn-xyp-XY102", "{text}");
        }
    }

    fn card_named(id: &str, fr: &str, en: &str, number: &str) -> Card {
        Card {
            id: id.into(),
            game: pricedex_domain::TcgGame::Pokemon,
            set_id: "pkmn-sv03.5".into(),
            number: number.into(),
            name_fr: fr.into(),
            name_en: en.into(),
            name_jp: None,
            rarity: "Double Rare".into(),
            illustrator: None,
            pokedex_number: None,
            default_finish: pricedex_domain::CardFinish::Holo,
            image_url: None,
            visual_hash: None,
        }
    }

    #[test]
    fn matches_mewtwo_ex_promo_even_when_ocr_misses_metallic_ex_badge() {
        let cards = vec![
            sample_card("pkmn-base1-10", "pkmn-base1", "10/102", "Mewtwo", "Mewtwo", Some("Ken Sugimori")),
            sample_card("pkmn-xyp-XY107", "pkmn-xyp", "XY107/211", "Mewtwo EX", "Mewtwo EX", Some("5ban Graphics")),
            sample_card("pkmn-sv03.5-150", "pkmn-sv03.5", "150/165", "Mewtwo", "Mewtwo", Some("AKIRA EGAWA")),
        ];
        let mut sets = HashMap::new();
        sets.insert("pkmn-base1".into(), SetScanMeta { code: "BASE1".into(), release_year: Some(1999) });
        sets.insert("pkmn-xyp".into(), SetScanMeta { code: "XYP".into(), release_year: Some(2016) });
        sets.insert("pkmn-sv03.5".into(), SetScanMeta { code: "SV03.5".into(), release_year: Some(2023) });

        let idx = ScanIndex::build(&cards, &sets, VisualIndex::embedded());
        let ocr = "[HEADER]\nBASE Mewtwo PV 170\n[FOOTER]\nIllus. 5ban Graphics XY107\n©2016 Pokémon Règle pour les Pokémon-EX";
        let res = idx.match_text(ocr, 3);
        assert_eq!(res[0].card_id, "pkmn-xyp-XY107");
        assert!(res[0].confidence >= 0.95);
    }

    #[test]
    fn matches_printed_set_code_mew_and_fuzzy_name_and_galarian_gallery() {
        let cards = vec![
            sample_card("pkmn-sv03.5-199", "pkmn-sv03.5", "199/165", "Dracaufeu ex", "Charizard ex", Some("miki kudo")),
            sample_card("pkmn-sv03-223", "pkmn-sv03", "223/197", "Dracaufeu ex", "Charizard ex", Some("AKIRA EGAWA")),
            sample_card("pkmn-swsh12.5gg-GG01", "pkmn-swsh12.5gg", "GG01/70", "Voltorbe de Hisui", "Hisuian Voltorb", Some("kantaro")),
            sample_card("pkmn-jp-SV2a-199", "pkmn-jp-SV2a", "199/165", "Dracaufeu ex", "Charizard ex", Some("miki kudo")),
        ];
        let mut sets = HashMap::new();
        sets.insert("pkmn-sv03.5".into(), SetScanMeta { code: "SV03.5".into(), release_year: Some(2023) });
        sets.insert("pkmn-sv03".into(), SetScanMeta { code: "SV03".into(), release_year: Some(2023) });
        sets.insert("pkmn-swsh12.5gg".into(), SetScanMeta { code: "SWSH12.5GG".into(), release_year: Some(2023) });
        sets.insert("pkmn-jp-SV2a".into(), SetScanMeta { code: "SV2A".into(), release_year: Some(2023) });

        let idx = ScanIndex::build(&cards, &sets, VisualIndex::embedded());

        // 1. Official printed code MEW FR + typo in name + missing slash ("1991165")
        let ocr_151 = "[HEADER]\nNIVEAU 2 Dracaufeux PV 330\n[FOOTER]\nMEW FR 1991165 ©2023";
        let r1 = idx.match_text(ocr_151, 3);
        assert_eq!(r1[0].card_id, "pkmn-sv03.5-199");

        // 2. Japanese card identified purely via Latin footer code SV2A + number!
        let ocr_jp = "[HEADER]\n330\n[FOOTER]\nSV2A 199/165 ©2023";
        let r2 = idx.match_text(ocr_jp, 3);
        assert_eq!(r2[0].card_id, "pkmn-jp-SV2a-199");

        // 3. Galarian Gallery GG01/GG70 matches DB GG01/70!
        let ocr_gg = "[HEADER]\nBASE Voltorbe de Hisui PV 50\n[FOOTER]\nGG01/GG70";
        let r3 = idx.match_text(ocr_gg, 3);
        assert_eq!(r3[0].card_id, "pkmn-swsh12.5gg-GG01");
    }

    /// Ressemblances d'une photo : `like` pour ces cartes, presque rien pour les autres.
    fn similarities(like: &[(&str, f32)]) -> Vec<f32> {
        let visual = VisualIndex::embedded();
        let mut all = vec![0.2; visual.len()];
        for (id, s) in like {
            all[visual.position(id).expect("carte de l'index")] = *s;
        }
        all
    }

    fn charizard_and_gardevoir() -> ScanIndex {
        let cards = [
            sample_card("pkmn-sv03.5-199", "pkmn-sv03.5", "199/165", "Dracaufeu ex", "Charizard ex", None),
            sample_card("pkmn-sv01-189", "pkmn-sv01", "189/198", "Gardevoir ex", "Gardevoir ex", None),
        ];
        ScanIndex::build(&cards, &HashMap::new(), VisualIndex::embedded())
    }

    #[test]
    fn clear_image_is_not_outranked_by_a_lone_misread_number() {
        // Photo nette de Dracaufeu ex (151) : nom lu, numéro mal lu et tombé sur une autre carte.
        let ocr = "[HEADER]\nDracaufeu ex PV 330\n[FOOTER]\n189/198";
        let photo = similarities(&[("pkmn-sv03.5-199", 0.96), ("pkmn-sv01-189", 0.55)]);
        let res = charizard_and_gardevoir().match_photo(&photo, Some(ocr), 3);
        assert_eq!(res[0].card_id, "pkmn-sv03.5-199");
        assert!(res[0].confidence >= 0.95 && res[0].matched_by_ocr);
    }

    #[test]
    fn text_decides_between_two_cards_with_the_same_picture() {
        let photo = similarities(&[("pkmn-sv03.5-199", 0.95), ("pkmn-sv01-189", 0.95)]);
        let index = charizard_and_gardevoir();
        let unsure = index.match_photo(&photo, None, 3);
        assert!(unsure.len() == 2 && unsure[0].confidence < 0.6, "{unsure:?}");
        let sure = index.match_photo(&photo, Some("[FOOTER]\n189/198"), 3);
        assert_eq!(sure[0].card_id, "pkmn-sv01-189");
        assert!(sure[0].confidence >= 0.9);
    }

    #[test]
    fn nothing_is_proposed_when_no_known_card_looks_like_the_photo() {
        let photo = similarities(&[("pkmn-sv03.5-199", 0.66), ("pkmn-sv01-189", 0.61)]);
        assert!(charizard_and_gardevoir().match_photo(&photo, None, 3).is_empty());
        assert!(charizard_and_gardevoir().match_photo(&photo, Some("  \n"), 3).is_empty());
    }

    #[test]
    fn matches_30th_classic_lugia_by_vintage_number_and_30c_code() {
        let mut classic = sample_card(
            "pkmn-30th-c-029",
            "pkmn-30th-c",
            "029/30",
            "Lugia",
            "Lugia",
            Some("Kouki Saitou"),
        );
        classic.rarity = "Collection Classique · 149/147".into();
        let vintage = sample_card(
            "pkmn-ecard2-149",
            "pkmn-ecard2",
            "149/147",
            "Lugia",
            "Lugia",
            Some("Kouki Saitou"),
        );
        let mut sets = HashMap::new();
        sets.insert(
            "pkmn-30th-c".into(),
            SetScanMeta { code: "30C".into(), release_year: Some(2026) },
        );
        sets.insert(
            "pkmn-ecard2".into(),
            SetScanMeta { code: "ECARD2".into(), release_year: Some(2003) },
        );

        let idx = ScanIndex::build(&[vintage, classic], &sets, VisualIndex::embedded());
        let ocr = "[HEADER]\nBASE Lugia PV 80\n[FOOTER]\n30C FR 149/147 ©2026 Pokémon";
        let res = idx.match_text(ocr, 3);
        assert_eq!(res[0].card_id, "pkmn-30th-c-029");
        assert!(res[0].confidence >= 0.95);
    }
}
