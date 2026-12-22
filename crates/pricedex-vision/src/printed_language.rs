//! Langue dans laquelle une carte est imprimée, d'après le texte lu : mots de jeu (« Faiblesse »,
//! « Weakness », « Schwäche »…), sigle des points de vie et nom de la carte.

use pricedex_domain::CardLanguage;

/// Langues reconnues. La dernière, le portugais, n'est pas suivie par l'app : elle n'est là que pour ne
/// pas prendre une carte portugaise pour une espagnole.
const LANGUAGES: [Option<CardLanguage>; 6] = [
    Some(CardLanguage::Fr),
    Some(CardLanguage::En),
    Some(CardLanguage::De),
    Some(CardLanguage::It),
    Some(CardLanguage::Es),
    None,
];
const FR: u8 = 1;
const EN: u8 = 1 << 1;
const DE: u8 = 1 << 2;
const IT: u8 = 1 << 3;
const ES: u8 = 1 << 4;
const PT: u8 = 1 << 5;

/// Mots imprimés sur les cartes, sans accents : langues où on les trouve, et leur poids.
const CUES: &[(&str, u8, u8)] = &[
    // Points de vie
    ("pv", FR, 1), ("hp", EN, 1), ("kp", DE, 1), ("ps", IT | ES | PT, 1),
    // Faiblesse, résistance, retraite (« résistance » se lit pareil en français et en anglais)
    ("faiblesse", FR, 2), ("weakness", EN, 2), ("schwache", DE, 2), ("debolezza", IT, 2), ("debilidad", ES, 2), ("fraqueza", PT, 2),
    ("resistenz", DE, 2), ("resistenza", IT, 2), ("resistencia", ES | PT, 2),
    ("retraite", FR, 2), ("retreat", EN, 2), ("ruckzug", DE, 2), ("ritirata", IT, 2), ("retirada", ES, 2), ("recuo", PT, 2),
    // Évolution et stade
    ("evolves", EN, 2), ("entwickelt", DE, 2), ("evolve", IT, 1), ("evoluciona", ES, 2), ("evolui", PT, 2),
    ("niveau", FR, 1), ("stage", EN, 1), ("basic", EN, 1), ("phase", DE, 1), ("fase", IT | ES, 1), ("basico", ES | PT, 1),
    // Talents, dégâts, adversaire
    ("talent", FR, 1), ("ability", EN, 2), ("fahigkeit", DE, 2), ("abilita", IT, 2), ("habilidad", ES, 2), ("habilidade", PT, 2),
    ("degats", FR, 2), ("damage", EN, 2), ("schaden", DE, 2), ("schadenspunkte", DE, 2), ("danni", IT, 2), ("dano", ES | PT, 2),
    ("adversaire", FR, 2), ("opponent", EN, 2), ("gegners", DE, 2), ("avversario", IT, 2), ("rival", ES, 1), ("oponente", PT, 2),
    // Cartes Dresseur et Énergie
    ("dresseur", FR, 2), ("trainer", EN | DE, 1), ("allenatore", IT, 2), ("entrenador", ES, 2), ("treinador", PT, 2),
    ("supporter", FR | EN, 1), ("unterstutzung", DE, 2), ("aiuto", IT, 2), ("partidario", ES, 2),
    ("energy", EN, 1), ("energie", FR | DE, 1), ("energia", IT | ES | PT, 1),
    ("piochez", FR, 2), ("votre", FR, 1), ("your", EN, 1), ("ziehe", DE, 2), ("deines", DE, 1), ("pesca", IT, 2), ("mazzo", IT, 2), ("baraja", ES, 2),
];

/// Indices relevés sur une carte.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct LanguageCues([u8; 6]);

impl LanguageCues {
    /// `folded` : texte en minuscules, sans accents ni ponctuation. Un mot répété ne compte qu'une fois.
    pub(crate) fn read(folded: &str) -> Self {
        let mut scores = [0u8; 6];
        let mut seen = vec![false; CUES.len()];
        for word in folded.split(' ') {
            // « PV120 », « 120HP » : le nombre colle souvent au sigle.
            let word = word.trim_matches(|c: char| c.is_ascii_digit());
            let exact = CUES.iter().position(|(cue, ..)| *cue == word);
            // Une lettre mal lue passe dans un mot long, s'il ne ressemble pas à deux langues.
            let Some(i) = exact.or_else(|| {
                let mut close = CUES.iter().enumerate().filter(|(_, (cue, ..))| {
                    cue.len() >= 8 && crate::ocr_index::levenshtein_bounded(cue.as_bytes(), word.as_bytes(), 1) <= 1
                });
                close.next().filter(|_| close.next().is_none()).map(|(i, _)| i)
            }) else {
                continue;
            };
            if !std::mem::replace(&mut seen[i], true) {
                add(&mut scores, CUES[i].1, CUES[i].2);
            }
        }
        Self(scores)
    }

    /// Langue de la carte, en comptant celles où elle porte le nom lu. `None` si rien ne tranche.
    pub(crate) fn language(self, named_in: impl IntoIterator<Item = CardLanguage>) -> Option<CardLanguage> {
        let mut scores = self.0;
        let mut names = 0u8;
        for language in named_in {
            if let Some(i) = LANGUAGES.iter().position(|l| *l == Some(language)) {
                names |= 1 << i;
            }
        }
        add(&mut scores, names, 3);
        let best = scores.iter().copied().max().unwrap_or(0);
        let mut first = (0..scores.len()).filter(|i| scores[*i] == best);
        let winner = first.next()?;
        if best < 2 || first.next().is_some() { None } else { LANGUAGES[winner] }
    }
}

fn add(scores: &mut [u8; 6], languages: u8, weight: u8) {
    for (i, score) in scores.iter_mut().enumerate() {
        if languages & (1 << i) != 0 {
            *score = score.saturating_add(weight);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fold_ascii_lower;

    fn language(text: &str, named_in: &[CardLanguage]) -> Option<CardLanguage> {
        LanguageCues::read(&fold_ascii_lower(text)).language(named_in.iter().copied())
    }

    #[test]
    fn game_words_give_the_language() {
        use CardLanguage::*;
        assert_eq!(language("PV 120 Faiblesse ×2 Résistance Retraite", &[]), Some(Fr));
        assert_eq!(language("120 HP weakness resistance retreat cost", &[]), Some(En));
        assert_eq!(language("KP120 Schwäche Resistenz Rückzug", &[]), Some(De));
        assert_eq!(language("PS 120 Debolezza Resistenza Ritirata", &[]), Some(It));
        assert_eq!(language("PS 120 Debilidad Resistencia Retirada", &[]), Some(Es));
        // Portugais : pas une langue de l'app, et surtout pas de l'espagnol.
        assert_eq!(language("PS 120 Fraqueza Resistência Recuo Habilidade", &[]), None);
    }

    #[test]
    fn a_misread_letter_or_a_shared_name_is_not_enough_to_be_wrong() {
        use CardLanguage::*;
        assert_eq!(language("Faiblessc PV120", &[]), Some(Fr));
        assert_eq!(language("199/165", &[]), None);
        assert_eq!(language("Pikachu", &[Fr, En, De, It, Es]), None);
        assert_eq!(language("Dracaufeu", &[Fr]), Some(Fr));
        // « Charizard » s'écrit pareil en anglais, en italien et en espagnol.
        assert_eq!(language("Charizard", &[En, It, Es]), None);
        assert_eq!(language("Charizard HP 330", &[En, It, Es]), Some(En));
    }
}
