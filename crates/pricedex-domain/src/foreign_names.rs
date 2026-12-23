//! Noms allemands, italiens, espagnols et portugais des cartes.
//!
//! Le catalogue n'a qu'une fiche pour toutes les langues d'une même impression : même extension, même
//! numéro, même produit Cardmarket. Ces noms servent à la retrouver quand on tape, importe ou
//! photographie « Glurak » au lieu de « Charizard ». Fichier refait par `scripts/card-languages.py`.

use std::collections::HashMap;
use std::sync::LazyLock;

use crate::CardLanguage;

/// Langues du fichier, dans l'ordre de ses colonnes.
pub const FOREIGN_LANGUAGES: [CardLanguage; 4] =
    [CardLanguage::De, CardLanguage::It, CardLanguage::Es, CardLanguage::Pt];

/// Nom anglais → nom dans chaque langue de [`FOREIGN_LANGUAGES`] ; vide quand c'est le même.
type Names = [&'static str; 4];

static NAMES: LazyLock<HashMap<&'static str, Names>> = LazyLock::new(|| {
    include_str!("../data/foreign-names.tsv")
        .lines()
        .filter_map(|line| {
            let mut cells = line.split('\t');
            Some((cells.next()?, [cells.next()?, cells.next()?, cells.next()?, cells.next()?]))
        })
        .collect()
});

/// Noms d'une carte qui diffèrent de son nom anglais, avec leur langue.
pub fn foreign_names(name_en: &str) -> impl Iterator<Item = (CardLanguage, &'static str)> {
    let names = NAMES.get(name_en).copied().unwrap_or_default();
    FOREIGN_LANGUAGES.into_iter().zip(names).filter(|(_, name)| !name.is_empty())
}

/// Tout le fichier : nom anglais et ses traductions.
pub fn all_foreign_names() -> impl Iterator<Item = (&'static str, &'static str)> {
    NAMES.iter().flat_map(|(en, names)| names.iter().filter(|n| !n.is_empty()).map(|n| (*en, *n)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_name_is_known_in_the_languages_where_it_changes() {
        assert_eq!(foreign_names("Charizard").collect::<Vec<_>>(), [(CardLanguage::De, "Glurak")]);
        assert_eq!(
            foreign_names("Potion").collect::<Vec<_>>(),
            [
                (CardLanguage::De, "Trank"),
                (CardLanguage::It, "Pozione"),
                (CardLanguage::Es, "Poción"),
                (CardLanguage::Pt, "Poção")
            ]
        );
        assert_eq!(foreign_names("Pikachu").count(), 0);
        assert!(all_foreign_names().count() > 6_000);
    }
}
