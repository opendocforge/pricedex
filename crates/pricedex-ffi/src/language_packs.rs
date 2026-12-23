//! Cartes coréennes et chinoises, que l'utilisateur ajoute s'il en collectionne.

use pricedex_db::language_packs::{PackIndex, LANGUAGE_PACK_VERSION, PACK_LANGUAGES};
use pricedex_db::DbError;
use pricedex_domain::{single_language, Card, CardLanguage};

use crate::{versions, FfiError, FfiLanguagePack, PriceDexEngine};

fn database(e: DbError) -> FfiError {
    FfiError::Database { msg: e.to_string() }
}

fn pack_language(code: &str) -> Result<CardLanguage, FfiError> {
    CardLanguage::from_str_code(code)
        .filter(|l| PACK_LANGUAGES.contains(l))
        .ok_or_else(|| FfiError::InvalidArgument { msg: format!("langue inconnue : {code}") })
}

#[uniffi::export]
impl PriceDexEngine {
    /// Langues à proposer, d'après le sommaire publié (`languages/packs.json`). Vide si le sommaire vient d'une
    /// version plus récente de l'app.
    pub fn language_packs(&self, index_json: String) -> Result<Vec<FfiLanguagePack>, FfiError> {
        let index: PackIndex =
            serde_json::from_str(&index_json).map_err(|e| FfiError::InvalidArgument { msg: e.to_string() })?;
        if index.version > LANGUAGE_PACK_VERSION {
            return Ok(Vec::new());
        }
        let missing = self.db.missing_pack_languages().map_err(database)?;
        let mut packs = Vec::new();
        for info in index.packs {
            let Ok(language) = pack_language(&info.language) else { continue };
            let known = self.db.language_pack_revision(language).map_err(database)?;
            packs.push(FfiLanguagePack {
                language: info.language,
                file: info.file,
                prices: info.prices,
                sets: info.sets,
                cards: info.cards,
                sealed: info.sealed,
                installed: known.is_some(),
                outdated: known.map_or(missing.contains(&language), |revision| revision != info.revision),
            });
        }
        Ok(packs)
    }

    /// Langues déjà ajoutées, sans avoir besoin du réseau.
    pub fn installed_language_packs(&self) -> Result<Vec<String>, FfiError> {
        let mut installed = Vec::new();
        for language in PACK_LANGUAGES {
            if self.db.language_pack_revision(language).map_err(database)?.is_some() {
                installed.push(language.as_str().to_string());
            }
        }
        Ok(installed)
    }

    /// Ajoute ou met à jour les cartes d'une langue. Rend leur nombre.
    pub fn apply_language_pack_json(&self, json: String) -> Result<u32, FfiError> {
        self.db.apply_language_pack_json(&json).map(|count| count as u32).map_err(database)
    }

    /// Retire les cartes d'une langue, sauf celles de la collection, des souhaits et des alertes.
    pub fn remove_language_pack(&self, language: String) -> Result<(), FfiError> {
        self.db.remove_language_pack(pack_language(&language)?).map_err(database)
    }
}

impl PriceDexEngine {
    /// Autres impressions de la même illustration. Les coréennes et les chinoises ne sont reliées qu'à la
    /// japonaise : elle sert de pivot.
    pub(crate) fn versions_of(&self, card: &Card) -> Result<Vec<Card>, DbError> {
        let other_side = |card: &Card, limit: usize| -> Result<Vec<Card>, DbError> {
            let candidates = self.db.cards_sharing_name_or_dex(card)?;
            Ok(versions::other_language_versions(card, candidates, limit).into_iter().map(|(c, _)| c).collect())
        };
        let twins = |japanese: &Card| -> Result<Vec<Card>, DbError> {
            let ids = self.db.asian_twins(&japanese.id)?;
            ids.iter().filter(|id| **id != card.id).filter_map(|id| self.db.get_card_by_id(id).transpose()).collect()
        };
        match single_language(&card.id) {
            Some(CardLanguage::Kr | CardLanguage::Tw | CardLanguage::Zh) => {
                let japanese = self.db.japanese_twin(&card.id)?;
                let Some(japanese) = japanese.and_then(|id| self.db.get_card_by_id(&id).transpose()).transpose()? else {
                    return Ok(Vec::new());
                };
                let mut found = other_side(&japanese, 1)?;
                let siblings = twins(&japanese)?;
                found.push(japanese);
                found.extend(siblings);
                Ok(found)
            }
            Some(_) => {
                let mut found = other_side(card, 3)?;
                found.extend(twins(card)?);
                Ok(found)
            }
            None => {
                let mut found = other_side(card, 3)?;
                if let Some(closest) = found.first().cloned() {
                    found.extend(twins(&closest)?);
                }
                Ok(found)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const INDEX: &str = r#"{"v":1,"packs":[
        {"language":"KR","revision":"r1","file":"pack-kr.json","sets":1,"cards":2},
        {"language":"ZH","revision":"c1","file":"pack-cn.json","prices":"prices-cn.json","sets":1,"cards":1},
        {"language":"XX","revision":"x","file":"pack-xx.json","sets":1,"cards":1}]}"#;

    fn korean(revision: &str, twin: &str) -> String {
        format!(
            r#"{{"v":1,"language":"KR","revision":"{revision}",
            "sets":[{{"i":"pkmn-kr-SV2a","c":"SV2A","f":"151","e":"151","s":"Corée · SV","t":2}}],
            "cards":[{{"i":"pkmn-kr-SV2a-201","s":"pkmn-kr-SV2a","n":"201/165","f":"Dracaufeu-ex","e":"Charizard ex","j":"리자몽 ex","d":6,"w":"{twin}"}},
                     {{"i":"pkmn-kr-SV2a-001","s":"pkmn-kr-SV2a","n":"001/165","f":"Bulbizarre","e":"Bulbasaur","j":"이상해씨","d":1}}]}}"#
        )
    }

    #[test]
    fn a_language_is_offered_added_updated_and_removed() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let offered = engine.language_packs(INDEX.into()).unwrap();
        assert_eq!(offered.iter().map(|p| p.language.as_str()).collect::<Vec<_>>(), ["KR", "ZH"]);
        assert!(offered.iter().all(|p| !p.installed && !p.outdated));
        assert_eq!(offered[1].prices.as_deref(), Some("prices-cn.json"));

        assert_eq!(engine.apply_language_pack_json(korean("r0", "pkmn-jp-x")).unwrap(), 2);
        let pack = engine.language_packs(INDEX.into()).unwrap().remove(0);
        assert!(pack.installed && pack.outdated, "r1 est parue");
        engine.apply_language_pack_json(korean("r1", "pkmn-jp-x")).unwrap();
        assert!(!engine.language_packs(INDEX.into()).unwrap()[0].outdated);
        assert_eq!(engine.installed_language_packs().unwrap(), ["KR"]);

        engine.remove_language_pack("KR".into()).unwrap();
        assert!(engine.installed_language_packs().unwrap().is_empty());
        assert!(engine.get_card_detail("pkmn-kr-SV2a-001".into()).is_err());
        assert!(engine.remove_language_pack("FR".into()).is_err());
        assert!(engine.language_packs(r#"{"v":9,"packs":[]}"#.into()).unwrap().is_empty());
    }

    /// La version japonaise donne un repère, jamais une cote.
    #[test]
    fn a_korean_card_shows_the_japanese_price_only_as_a_reference() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let japanese = Card {
            id: "pkmn-jp-SV2a-201".into(),
            set_id: "pkmn-jp-SV2a".into(),
            ..engine.db.list_all_cards(1).unwrap().remove(0)
        };
        let set = pricedex_domain::CardSet { id: japanese.set_id.clone(), ..engine.db.list_sets(None).unwrap().remove(0) };
        engine.db.upsert_set(&set).unwrap();
        engine.db.upsert_card(&japanese).unwrap();
        let feed = r#"{"version":1,"generated_at":"2026-12-23T12:00:00Z","source":"test","entries":[{"i":"pkmn-jp-SV2a-201","t":120}]}"#;
        engine.apply_price_feed_json(feed.into()).unwrap();
        engine.apply_language_pack_json(korean("r1", &japanese.id)).unwrap();
        let detail = engine.get_card_detail("pkmn-kr-SV2a-201".into()).unwrap();
        assert_eq!(detail.no_price_reason.as_deref(), Some("language"));
        assert_eq!(detail.card.market_price_eur_cents, None);
        let reference = detail.japanese_reference.unwrap();
        assert_eq!(reference.id, japanese.id);
        assert_eq!(reference.market_price_eur_cents, Some(120));

        let ids = |id: &str| -> Vec<String> {
            engine.list_card_versions(id.into()).unwrap().into_iter().map(|c| c.id).collect()
        };
        assert!(ids("pkmn-kr-SV2a-201").contains(&japanese.id));
        assert!(ids(&japanese.id).contains(&"pkmn-kr-SV2a-201".to_string()));
        let alone = engine.get_card_detail("pkmn-kr-SV2a-001".into()).unwrap();
        assert!(alone.japanese_reference.is_none() && ids("pkmn-kr-SV2a-001").is_empty());
    }
}
