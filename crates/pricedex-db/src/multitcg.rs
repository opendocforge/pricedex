//! Catalogue Multi-TCG embarqué (One Piece Card Game + Disney Lorcana) — 100 % gratuit,
//! fusionné de manière idempotente au démarrage sans altérer la collection existante.

use chrono::{Duration, NaiveDate, Utc};
use pricedex_domain::{
    Card, CardFinish, CardLanguage, CardSet, Currency, ItemKind, PriceQuote, PriceSource,
    SealedCategory, SealedProduct, TcgGame,
};

use crate::{DbError, PriceDexDb};

pub fn seed_multitcg_catalog(db: &PriceDexDb) -> Result<(), DbError> {
    // Idempotent : ne ré-insère pas les cotes si OP-01 est déjà présent.
    if !db.list_sets(Some(TcgGame::OnePiece))?.is_empty()
        && !db.list_sets(Some(TcgGame::Lorcana))?.is_empty()
    {
        return Ok(());
    }

    let sets = vec![
        CardSet {
            id: "op-op01".into(),
            game: TcgGame::OnePiece,
            code: "OP01".into(),
            name_fr: "One Piece — Romance Dawn".into(),
            name_en: "One Piece — Romance Dawn".into(),
            series: "One Piece Card Game".into(),
            total_cards: 121,
            release_date: NaiveDate::from_ymd_opt(2022, 12, 2),
        },
        CardSet {
            id: "op-op05".into(),
            game: TcgGame::OnePiece,
            code: "OP05".into(),
            name_fr: "One Piece — Awakening of the New Era".into(),
            name_en: "One Piece — Awakening of the New Era".into(),
            series: "One Piece Card Game".into(),
            total_cards: 119,
            release_date: NaiveDate::from_ymd_opt(2023, 12, 8),
        },
        CardSet {
            id: "op-op09".into(),
            game: TcgGame::OnePiece,
            code: "OP09".into(),
            name_fr: "One Piece — Les Nouveaux Empereurs".into(),
            name_en: "One Piece — Emperors in the New World".into(),
            series: "One Piece Card Game".into(),
            total_cards: 119,
            release_date: NaiveDate::from_ymd_opt(2024, 12, 13),
        },
        CardSet {
            id: "lor-tfc".into(),
            game: TcgGame::Lorcana,
            code: "TFC".into(),
            name_fr: "Lorcana — Premier Chapitre".into(),
            name_en: "Lorcana — The First Chapter".into(),
            series: "Disney Lorcana".into(),
            total_cards: 204,
            release_date: NaiveDate::from_ymd_opt(2023, 8, 18),
        },
        CardSet {
            id: "lor-azur".into(),
            game: TcgGame::Lorcana,
            code: "AZS".into(),
            name_fr: "Lorcana — La Mer Azurite".into(),
            name_en: "Lorcana — Azurite Sea".into(),
            series: "Disney Lorcana".into(),
            total_cards: 204,
            release_date: NaiveDate::from_ymd_opt(2024, 11, 15),
        },
    ];
    for s in &sets {
        db.upsert_set(s)?;
    }

    let cards = vec![
        // One Piece Card Game
        Card {
            id: "op-op01-120-manga".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op01".into(),
            number: "OP01-120".into(),
            name_fr: "Shanks (Manga Rare)".into(),
            name_en: "Shanks (Manga Rare)".into(),
            name_jp: Some("シャンクス".into()),
            rarity: "Manga Rare".into(),
            illustrator: Some("Eiichiro Oda".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP01-120_p2.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op01-016".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op01".into(),
            number: "OP01-016".into(),
            name_fr: "Nami (Parallel Alt Art)".into(),
            name_en: "Nami (Parallel Alt Art)".into(),
            name_jp: Some("ナミ".into()),
            rarity: "Rare Alt".into(),
            illustrator: Some("Sunohara".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP01-016_p1.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op01-025".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op01".into(),
            number: "OP01-025".into(),
            name_fr: "Roronoa Zoro (SR Alt Art)".into(),
            name_en: "Roronoa Zoro (SR Alt Art)".into(),
            name_jp: Some("ロロノア・ゾロ".into()),
            rarity: "SR Alt".into(),
            illustrator: Some("AKIRA EGAWA".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP01-025_p1.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op05-119-manga".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op05".into(),
            number: "OP05-119".into(),
            name_fr: "Monkey D. Luffy Gear 5 (Manga Rare)".into(),
            name_en: "Monkey.D.Luffy Gear 5 (Manga Rare)".into(),
            name_jp: Some("モンキー・D・ルフィ".into()),
            rarity: "Manga Rare".into(),
            illustrator: Some("Eiichiro Oda".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP05-119_p2.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op05-069".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op05".into(),
            number: "OP05-069".into(),
            name_fr: "Trafalgar Law (Manga Rare)".into(),
            name_en: "Trafalgar Law (Manga Rare)".into(),
            name_jp: Some("トラファルガー・ロー".into()),
            rarity: "Manga Rare".into(),
            illustrator: Some("Eiichiro Oda".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP05-069_p2.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op09-093".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op09".into(),
            number: "OP09-093".into(),
            name_fr: "Marshall D. Teach (Manga Rare)".into(),
            name_en: "Marshall.D.Teach (Manga Rare)".into(),
            name_jp: Some("マーシャル・D・ティーチ".into()),
            rarity: "Manga Rare".into(),
            illustrator: Some("Eiichiro Oda".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP09-093_p2.png".into()),
            visual_hash: None,
        },
        Card {
            id: "op-op09-118".into(),
            game: TcgGame::OnePiece,
            set_id: "op-op09".into(),
            number: "OP09-118".into(),
            name_fr: "Gol D. Roger (Gold Manga)".into(),
            name_en: "Gol.D.Roger (Gold Manga)".into(),
            name_jp: Some("ゴール・D・ロジャー".into()),
            rarity: "Gold Manga".into(),
            illustrator: Some("Eiichiro Oda".into()),
            pokedex_number: None,
            default_finish: CardFinish::SecretRare,
            image_url: Some("https://en.onepiece-cardgame.com/images/cardlist/card/OP09-118_p2.png".into()),
            visual_hash: None,
        },
        // Disney Lorcana
        Card {
            id: "lor-tfc-207".into(),
            game: TcgGame::Lorcana,
            set_id: "lor-tfc".into(),
            number: "207/204".into(),
            name_fr: "Elsa — Esprit de l'Hiver (Enchantée)".into(),
            name_en: "Elsa — Spirit of Winter (Enchanted)".into(),
            name_jp: None,
            rarity: "Enchantée".into(),
            illustrator: Some("Matthew Robert Davies".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: None,
            visual_hash: None,
        },
        Card {
            id: "lor-tfc-205".into(),
            game: TcgGame::Lorcana,
            set_id: "lor-tfc".into(),
            number: "205/204".into(),
            name_fr: "Hadès — Roi de l'Olympe (Enchantée)".into(),
            name_en: "Hades — King of Olympus (Enchanted)".into(),
            name_jp: None,
            rarity: "Enchantée".into(),
            illustrator: Some("Alex Accorsi".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: None,
            visual_hash: None,
        },
        Card {
            id: "lor-tfc-206".into(),
            game: TcgGame::Lorcana,
            set_id: "lor-tfc".into(),
            number: "206/204".into(),
            name_fr: "Stitch — Surfeur Insouciant (Enchantée)".into(),
            name_en: "Stitch — Carefree Surfer (Enchanted)".into(),
            name_jp: None,
            rarity: "Enchantée".into(),
            illustrator: Some("Milica Celikovic".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: None,
            visual_hash: None,
        },
        Card {
            id: "lor-tfc-214".into(),
            game: TcgGame::Lorcana,
            set_id: "lor-tfc".into(),
            number: "214/204".into(),
            name_fr: "Belle — Étrange Demoiselle (Enchantée)".into(),
            name_en: "Belle — Strange but Special (Enchanted)".into(),
            name_jp: None,
            rarity: "Enchantée".into(),
            illustrator: Some("Alice Pisoni".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: None,
            visual_hash: None,
        },
        Card {
            id: "lor-azur-213".into(),
            game: TcgGame::Lorcana,
            set_id: "lor-azur".into(),
            number: "213/204".into(),
            name_fr: "Baymax — Compagnon blindé (Enchantée)".into(),
            name_en: "Baymax — Armored Companion (Enchanted)".into(),
            name_jp: None,
            rarity: "Enchantée".into(),
            illustrator: Some("Brianna Garcia".into()),
            pokedex_number: None,
            default_finish: CardFinish::AltArt,
            image_url: None,
            visual_hash: None,
        },
    ];
    for c in &cards {
        db.upsert_card(c)?;
    }

    let sealed = vec![
        SealedProduct {
            id: "sealed-op05-display-en".into(),
            game: TcgGame::OnePiece,
            set_id: Some("op-op05".into()),
            name_fr: "Display 24 Boosters — One Piece OP-05".into(),
            name_en: "Booster Box (24 Packs) — One Piece OP-05".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0810059783416".into()),
            language: CardLanguage::En,
            msrp_eur_cents: Some(11999),
        },
        SealedProduct {
            id: "sealed-lor-tfc-display-fr".into(),
            game: TcgGame::Lorcana,
            set_id: Some("lor-tfc".into()),
            name_fr: "Display 24 Boosters — Lorcana Premier Chapitre (FR)".into(),
            name_en: "Booster Box (24 Packs) — Lorcana First Chapter".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("4050368982124".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(14399),
        },
    ];
    for s in &sealed {
        db.upsert_sealed_product(s)?;
    }

    let now = Utc::now();
    let quotes = [
        ("op-op01-120-manga", 78000i64, 84000i64),
        ("op-op01-016", 13500, 14900),
        ("op-op01-025", 9200, 9800),
        ("op-op05-119-manga", 245000, 268000),
        ("op-op05-069", 54000, 58500),
        ("op-op09-093", 48000, 51500),
        ("op-op09-118", 295000, 315000),
        ("lor-tfc-207", 79000, 86500),
        ("lor-tfc-205", 13500, 14200),
        ("lor-tfc-206", 17500, 18900),
        ("lor-tfc-214", 19800, 21200),
        ("lor-azur-213", 12400, 13600),
    ];
    for (id, prev, curr) in quotes {
        db.insert_price_quote(&PriceQuote {
            item_kind: ItemKind::Card,
            catalog_id: id.into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            graded_key: None,
            source: PriceSource::CardmarketTrend,
            price_cents: prev,
            currency: Currency::Eur,
            sales_30d: 18,
            recorded_at: now - Duration::days(30),
        })?;
        db.insert_price_quote(&PriceQuote {
            item_kind: ItemKind::Card,
            catalog_id: id.into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            graded_key: None,
            source: PriceSource::CardmarketTrend,
            price_cents: curr,
            currency: Currency::Eur,
            sales_30d: 24,
            recorded_at: now,
        })?;
    }

    for (sid, curr) in [("sealed-op05-display-en", 24500i64), ("sealed-lor-tfc-display-fr", 29500i64)] {
        db.insert_price_quote(&PriceQuote {
            item_kind: ItemKind::Sealed,
            catalog_id: sid.into(),
            language: CardLanguage::Fr,
            finish: CardFinish::Normal,
            graded_key: None,
            source: PriceSource::CardmarketTrend,
            price_cents: curr,
            currency: Currency::Eur,
            sales_30d: 31,
            recorded_at: now,
        })?;
    }

    Ok(())
}
