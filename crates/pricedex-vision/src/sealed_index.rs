//! Produit scellé reconnu d'après son image et le texte imprimé sur sa boîte.
//!
//! L'image départage les coffrets et les tins, presque sans texte ; le texte donne l'extension
//! quand la photo du catalogue montre la boîte autrement. Le texte des emballages est stylisé : la lecture le rend souvent collé (« BURNINGSHADOWS ») ou
//! abîmé (« DARKEPLORERS »). Chaque mot du catalogue est donc cherché dans les lignes sans espaces,
//! à quelques lettres près, et compte d'autant plus qu'il est rare.

use std::collections::HashMap;

use crate::VisualIndex;

/// Produit du catalogue, sous ses deux noms.
pub struct SealedName<'a> {
    pub id: &'a str,
    pub name_fr: &'a str,
    pub name_en: &'a str,
    pub category: &'a str,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SealedMatch {
    pub id: String,
    /// Probabilité que ce soit le bon produit, entre 0 et 1.
    pub confidence: f32,
}

struct Entry {
    id: String,
    /// Rang dans l'index visuel des scellés ; absent si l'image n'est pas connue.
    visual: Option<usize>,
    /// Rang de chaque mot dans `words`, pour le nom français et le nom anglais.
    names: [Vec<usize>; 2],
}

pub struct SealedIndex {
    words: Vec<(String, f32)>,
    entries: Vec<Entry>,
}

/// Part du poids d'un mot retirée quand il manque : le nom du catalogue dit souvent plus que la
/// boîte. Jamais plus de `MISSING_CAP` fois les mots trouvés, pour ne rien conclure d'une boîte muette.
const MISSING: f32 = 0.35;
const MISSING_CAP: f32 = 0.6;
/// Image et texte s'additionnent en logarithme de vraisemblance, comme pour les cartes.
const IMAGE: f32 = 45.0;
const TEXT: f32 = 0.8;
/// Ressemblance plancher : en dessous, l'image ne dit plus rien et le texte peut trancher.
const FLOOR: f32 = 0.70;
/// Ressemblance à partir de laquelle l'image seule rend un produit plus probable qu'un inconnu.
const UNKNOWN: f32 = 0.86;
/// En dessous, une proposition n'aide plus personne.
const MIN_CONFIDENCE: f32 = 0.03;

/// Mots présents sur presque toutes les boîtes, ou qui ne parlent pas du produit.
const NOISE: [&str; 12] = ["pokemon", "tcg", "trading", "card", "game", "the", "and", "of", "de", "du", "des", "la"];

impl SealedIndex {
    pub fn build<'a>(products: impl IntoIterator<Item = SealedName<'a>>, visual: &VisualIndex) -> Self {
        let mut ranks: HashMap<String, usize> = HashMap::new();
        let mut counts: Vec<u32> = Vec::new();
        let mut entries = Vec::new();
        for p in products {
            // La boîte écrit en toutes lettres ce que le catalogue abrège.
            let french = match p.category {
                "elite_trainer_box" => format!("{} coffret dresseur elite", p.name_fr),
                _ => p.name_fr.to_string(),
            };
            let mut seen = Vec::new();
            let names = [french.as_str(), p.name_en].map(|name| {
                let mut words: Vec<usize> = tokens(name)
                    .filter(|w| !NOISE.contains(&w.as_str()) && (w.len() > 1 || w == "v"))
                    .map(|w| {
                        let next = ranks.len();
                        let rank = *ranks.entry(w).or_insert(next);
                        if rank == counts.len() {
                            counts.push(0);
                        }
                        if !seen.contains(&rank) {
                            seen.push(rank);
                            counts[rank] += 1;
                        }
                        rank
                    })
                    .collect();
                words.sort_unstable();
                words.dedup();
                words
            });
            entries.push(Entry { id: p.id.to_string(), visual: visual.position(p.id), names });
        }
        let total = entries.len() as f32;
        let mut words = vec![(String::new(), 0.0); ranks.len()];
        for (word, rank) in ranks {
            let weight = (total / counts[rank] as f32).ln().max(0.1) * (word.len() as f32 / 7.0).clamp(0.4, 1.0);
            words[rank] = (word, weight);
        }
        Self { words, entries }
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// Produits les plus probables, le meilleur d'abord ; vide si aucun ne colle. `similarities` :
    /// ressemblance de chaque produit de l'index visuel (voir [`crate::locate_product`]), vide sans image.
    pub fn identify(&self, similarities: &[f32], text: &str, top_k: usize) -> Vec<SealedMatch> {
        let lines: Vec<Vec<u8>> =
            text.lines().map(|l| tokens(l).filter(|w| !is_logo(w)).collect::<String>().into_bytes()).filter(|l| l.len() >= 3).collect();
        let alone: Vec<String> = tokens(text).collect();
        let present: Vec<f32> = self.words.iter().map(|(w, _)| presence(w, &lines, &alone)).collect();
        let written = |name: &Vec<usize>| {
            let (mut found, mut missing) = (0.0, 0.0);
            for &w in name {
                found += self.words[w].1 * present[w];
                missing += self.words[w].1 * (1.0 - present[w]);
            }
            found - (MISSING * missing).min(MISSING_CAP * found)
        };

        let mut scored: Vec<(usize, f32)> = self
            .entries
            .iter()
            .enumerate()
            .map(|(i, e)| {
                let image = e.visual.and_then(|p| similarities.get(p)).map_or(FLOOR, |s| s.max(FLOOR));
                (i, IMAGE * image + TEXT * written(&e.names[0]).max(written(&e.names[1])))
            })
            .collect();
        let unknown = IMAGE * UNKNOWN;
        let top = scored.iter().map(|s| s.1).fold(unknown, f32::max);
        let total = scored.iter().map(|s| (s.1 - top).exp()).sum::<f32>() + (unknown - top).exp();
        scored.sort_by(|a, b| b.1.total_cmp(&a.1));
        scored
            .into_iter()
            .take(top_k)
            .map(|(i, score)| SealedMatch { id: self.entries[i].id.clone(), confidence: ((score - top).exp() / total).min(0.99) })
            .take_while(|m| m.confidence >= MIN_CONFIDENCE)
            .collect()
    }
}

/// Mots en minuscules sans accent.
fn tokens(text: &str) -> impl Iterator<Item = String> + '_ {
    let folded: String = text
        .chars()
        .flat_map(char::to_lowercase)
        .map(|c| match c {
            'à' | 'â' | 'ä' => 'a',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'î' | 'ï' => 'i',
            'ô' | 'ö' => 'o',
            'û' | 'ù' | 'ü' => 'u',
            'ç' => 'c',
            c => c,
        })
        .collect();
    folded.split(|c: char| !c.is_ascii_alphanumeric()).filter(|w| !w.is_empty()).map(str::to_string).collect::<Vec<_>>().into_iter()
}

/// Un mot est-il écrit sur la boîte ? 1 : tel quel ; moins : à quelques lettres près.
fn presence(word: &str, lines: &[Vec<u8>], alone: &[String]) -> f32 {
    // « ex », « gx », « 151 » : trop courts pour être cherchés au milieu d'autres lettres.
    if word.len() <= 3 {
        return if alone.iter().any(|a| a == word) { 1.0 } else { 0.0 };
    }
    let allowed = match word.len() {
        0..=4 => 0,
        5..=7 => 1,
        n => n / 4,
    };
    let edits = lines.iter().map(|l| edits_within(word.as_bytes(), l, allowed)).min().unwrap_or(usize::MAX);
    if edits > allowed {
        return 0.0;
    }
    1.0 - 2.0 * edits as f32 / word.len() as f32
}

/// Plus petit nombre de lettres à changer pour trouver `word` quelque part dans `line`.
fn edits_within(word: &[u8], line: &[u8], allowed: usize) -> usize {
    if line.len() + allowed < word.len() {
        return usize::MAX;
    }
    let mut column: Vec<usize> = (0..=word.len()).collect();
    let mut best = column[word.len()];
    for &c in line {
        let mut diagonal = column[0];
        for i in 1..=word.len() {
            let up = column[i];
            column[i] = (diagonal + usize::from(word[i - 1] != c)).min(up + 1).min(column[i - 1] + 1);
            diagonal = up;
        }
        best = best.min(column[word.len()]);
    }
    best
}

/// Le logo « Pokémon », présent partout et lu de travers (« PoKeMoy »).
fn is_logo(word: &str) -> bool {
    (6..=8).contains(&word.len()) && word.starts_with("po") && edits_within(b"pokemon", word.as_bytes(), 2) <= 2
}

#[cfg(test)]
mod tests {
    use super::*;

    fn index() -> SealedIndex {
        let product = |id, name_fr, name_en, category| SealedName { id, name_fr, name_en, category };
        let mut products = vec![
            product("burning-pack", "Ombres Ardentes Booster", "Burning Shadows Booster Pack", "blister"),
            product("burning-etb", "Ombres Ardentes ETB", "Burning Shadows Elite Trainer Box", "elite_trainer_box"),
            product("dark-box", "Explorateurs Obscurs Display", "Dark Explorers Booster Box", "booster_box"),
        ];
        // De quoi rendre « booster » courant et les noms d'extension rares.
        products.extend((0..400).map(|_| product("other", "Autre Booster Display", "Other Booster Box Pack", "blister")));
        SealedIndex::build(products, VisualIndex::embedded_sealed())
    }

    #[test]
    fn stuck_or_misread_words_are_still_recognised() {
        let index = index();
        let first = |text: &str| index.identify(&[], text, 3).first().map(|m| m.id.clone());
        assert_eq!(first("PoKeMoy\nBURNINGSHADOWS\n10 ADDITIONAL GAME CARDS").as_deref(), Some("burning-pack"));
        assert_eq!(first("OMBRES ARDENTES\nCOFFRET DRESSEUR D'ÉLITE").as_deref(), Some("burning-etb"));
        assert_eq!(first("DARKEPLORERS\nPOKCMON").as_deref(), Some("dark-box"));
    }

    #[test]
    fn a_box_without_readable_text_is_not_guessed() {
        let index = index();
        for text in ["", "PoKeMoy\nTRADING CARD GAME", "Potage de légumes\nIngrédients : eau, carottes"] {
            assert_eq!(index.identify(&[], text, 3), vec![], "{text}");
        }
    }
}
