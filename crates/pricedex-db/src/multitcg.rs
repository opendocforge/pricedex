//! Catalogue Multi-TCG embarqué (One Piece Card Game + Disney Lorcana) — 100 % gratuit,
//! fusionné de manière idempotente au démarrage sans altérer la collection existante.

use chrono::{Duration, NaiveDate, Utc};
use pricedex_domain::{
    Card, CardFinish, CardLanguage, CardSet, Currency, ItemKind, PriceQuote, PriceSource,
    SealedCategory, SealedProduct, TcgGame,
};

use crate::{DbError, PriceDexDb};

pub fn seed_multitcg_catalog(db: &PriceDexDb) -> Result<(), DbError> {
    // Idempotent : met à jour les images Multi-TCG même sur les installations existantes.
    if !db.list_sets(Some(TcgGame::OnePiece))?.is_empty()
        && !db.list_sets(Some(TcgGame::Lorcana))?.is_empty()
    {
        backfill_multitcg_images(db)?;
        seed_extended_sealed_v060(db)?;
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

    for c in &multitcg_cards() {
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

    seed_extended_sealed_v060(db)?;
    Ok(())
}

/// Complète le catalogue scellé (Pokémon classique + moderne + One Piece + Lorcana) de façon idempotente.
pub fn seed_extended_sealed_v060(db: &PriceDexDb) -> Result<(), DbError> {
    if db.list_sealed_products()?.len() >= 18 {
        return Ok(());
    }
    let extra_sealed = vec![
        SealedProduct {
            id: "sealed-base1-booster-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Booster Set de Base 1999 (Wizards FR)".into(),
            name_en: "Base Set 1999 Booster Pack (Wizards)".into(),
            category: SealedCategory::Blister,
            ean_barcode: Some("0742818060015".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(350),
        },
        SealedProduct {
            id: "sealed-swsh7-display-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Display 36 Boosters — Évolution Céleste (FR)".into(),
            name_en: "Evolving Skies Booster Box (36 Packs)".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0820650554322".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(17999),
        },
        SealedProduct {
            id: "sealed-swsh7-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Dresseur d'Élite (ETB) — Évolution Céleste (FR)".into(),
            name_en: "Evolving Skies Elite Trainer Box".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650554353".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5499),
        },
        SealedProduct {
            id: "sealed-swsh12.5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Dresseur d'Élite (ETB) — Zénith Suprême (FR)".into(),
            name_en: "Crown Zenith Elite Trainer Box".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650556104".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
        SealedProduct {
            id: "sealed-sv03.5-upc-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Ultra-Premium Mew — Pokémon 151 (FR)".into(),
            name_en: "Pokémon 151 Ultra-Premium Collection Mew".into(),
            category: SealedCategory::CollectionBox,
            ean_barcode: Some("0820650556883".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(14999),
        },
        SealedProduct {
            id: "sealed-sv08.5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Dresseur d'Élite (ETB) — Évolutions Prismatiques (FR)".into(),
            name_en: "Prismatic Evolutions Elite Trainer Box".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650558214".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
        SealedProduct {
            id: "sealed-sv08-display-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Display 36 Boosters — Étincelles Déferlantes (FR)".into(),
            name_en: "Surging Sparks Booster Box (36 Packs)".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0820650557941".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(17999),
        },
        SealedProduct {
            id: "sealed-xy12-display-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Display 36 Boosters — XY Évolutions (FR)".into(),
            name_en: "XY Evolutions Booster Box (36 Packs)".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0820650500817".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(15999),
        },
        SealedProduct {
            id: "sealed-op01-display-en".into(),
            game: TcgGame::OnePiece,
            set_id: Some("op-op01".into()),
            name_fr: "Display 24 Boosters — One Piece OP-01 Romance Dawn".into(),
            name_en: "One Piece OP-01 Romance Dawn Booster Box".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0810059781009".into()),
            language: CardLanguage::En,
            msrp_eur_cents: Some(11999),
        },
        SealedProduct {
            id: "sealed-op09-display-en".into(),
            game: TcgGame::OnePiece,
            set_id: Some("op-op09".into()),
            name_fr: "Display 24 Boosters — One Piece OP-09 Nouveaux Empereurs".into(),
            name_en: "One Piece OP-09 Emperors in the New World Box".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0810059789098".into()),
            language: CardLanguage::En,
            msrp_eur_cents: Some(11999),
        },
        SealedProduct {
            id: "sealed-lor-azur-display-fr".into(),
            game: TcgGame::Lorcana,
            set_id: Some("lor-azur".into()),
            name_fr: "Display 24 Boosters — Lorcana La Mer Azurite (FR)".into(),
            name_en: "Lorcana Azurite Sea Booster Box".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("4050368986122".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(14399),
        },
    ];

    let now = Utc::now();
    let sealed_quotes = [
        ("sealed-base1-booster-fr", 42000i64),
        ("sealed-swsh7-display-fr", 94000),
        ("sealed-swsh7-etb-fr", 21500),
        ("sealed-swsh12.5-etb-fr", 11800),
        ("sealed-sv03.5-upc-fr", 28900),
        ("sealed-sv08.5-etb-fr", 11200),
        ("sealed-sv08-display-fr", 22500),
        ("sealed-xy12-display-fr", 115000),
        ("sealed-op01-display-en", 39000),
        ("sealed-op09-display-en", 13800),
        ("sealed-lor-azur-display-fr", 13200),
    ];

    for s in &extra_sealed {
        db.upsert_sealed_product(s)?;
    }
    for (sid, price) in sealed_quotes {
        db.insert_price_quote(&PriceQuote {
            item_kind: ItemKind::Sealed,
            catalog_id: sid.into(),
            language: CardLanguage::Fr,
            finish: CardFinish::Normal,
            graded_key: None,
            source: PriceSource::CardmarketTrend,
            price_cents: price,
            currency: Currency::Eur,
            sales_30d: 26,
            recorded_at: now,
        })?;
    }
    Ok(())
}

fn backfill_multitcg_images(db: &PriceDexDb) -> Result<(), DbError> {
    for c in &multitcg_cards() {
        db.upsert_card(c)?;
    }
    Ok(())
}

fn multitcg_cards() -> Vec<Card> {
    vec![
        // One Piece Card Game (Limitless CDN — HTTP 200 vérifié)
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP01/OP01-120_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP01/OP01-016_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP01/OP01-025_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP05/OP05-119_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP05/OP05-069_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP09/OP09-093_EN.webp".into()),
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
            image_url: Some("https://limitlesstcg.nyc3.cdn.digitaloceanspaces.com/one-piece/OP09/OP09-118_EN.webp".into()),
            visual_hash: None,
        },
        // Disney Lorcana (Lorcast CDN — vérifié)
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
            image_url: Some("https://cards.lorcast.io/card/digital/normal/crd_cbc18e77d7ec4d50bf19650a9a559686.avif?1709690747".into()),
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
            image_url: Some("https://cards.lorcast.io/card/digital/normal/crd_a9c86e6316084d76a03b32be95977091.avif?1709690747".into()),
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
            image_url: Some("https://cards.lorcast.io/card/digital/normal/crd_35c968e4b25945e897940860221f9d51.avif?1709690747".into()),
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
            image_url: Some("https://cards.lorcast.io/card/digital/normal/crd_021c1d57c42d4fb7836097cbe9eacfb7.avif?1709690747".into()),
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
            image_url: Some("https://cards.lorcast.io/card/digital/normal/crd_b29e4a26e9324724aab37e97a7738476.avif?1730901319".into()),
            visual_hash: None,
        },
    ]
}


