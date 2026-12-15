use chrono::{Duration, NaiveDate, Utc};
use pricedex_domain::{
    Binder, BinderMode, Card, CardFinish, CardLanguage, CardSet, Currency, ItemKind, PriceQuote,
    PriceSource, SealedCategory, SealedProduct, TcgGame,
};

use crate::{DbError, PriceDexDb};

/// Seeds a realistic Pokémon TCG (FR/EN/JP) starter catalog with cards, sealed items,
/// price histories, and default binders so the app is usable offline immediately.
pub fn seed_pokemon_starter_catalog(db: &PriceDexDb) -> Result<(), DbError> {
    if !db.list_sets(Some(TcgGame::Pokemon))?.is_empty() {
        return Ok(());
    }

    let sets = vec![
        CardSet {
            id: "pkmn-sv3pt5".into(),
            game: TcgGame::Pokemon,
            code: "MEW".into(),
            name_fr: "Écarlate et Violet — 151".into(),
            name_en: "Scarlet & Violet — 151".into(),
            series: "Écarlate et Violet".into(),
            total_cards: 207,
            release_date: NaiveDate::from_ymd_opt(2023, 9, 22),
        },
        CardSet {
            id: "pkmn-sv8pt5".into(),
            game: TcgGame::Pokemon,
            code: "PRE".into(),
            name_fr: "Écarlate et Violet — Évolutions Prismatiques".into(),
            name_en: "Scarlet & Violet — Prismatic Evolutions".into(),
            series: "Écarlate et Violet".into(),
            total_cards: 180,
            release_date: NaiveDate::from_ymd_opt(2025, 1, 17),
        },
        CardSet {
            id: "pkmn-swsh7".into(),
            game: TcgGame::Pokemon,
            code: "EVS".into(),
            name_fr: "Épée et Bouclier — Évolution Céleste".into(),
            name_en: "Sword & Shield — Evolving Skies".into(),
            series: "Épée et Bouclier".into(),
            total_cards: 237,
            release_date: NaiveDate::from_ymd_opt(2021, 8, 27),
        },
        CardSet {
            id: "pkmn-base1".into(),
            game: TcgGame::Pokemon,
            code: "BS".into(),
            name_fr: "Set de Base".into(),
            name_en: "Base Set".into(),
            series: "Wizards of the Coast".into(),
            total_cards: 102,
            release_date: NaiveDate::from_ymd_opt(1999, 11, 18),
        },
    ];

    for set in &sets {
        db.upsert_set(set)?;
    }

    let cards = vec![
        Card {
            id: "pkmn-sv3pt5-199".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv3pt5".into(),
            number: "199/165".into(),
            name_fr: "Dracaufeu ex".into(),
            name_en: "Charizard ex".into(),
            name_jp: Some("リザードンex".into()),
            rarity: "Special Illustration Rare".into(),
            illustrator: Some("miki kudo".into()),
            pokedex_number: Some(6),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://assets.tcgdex.net/fr/sv/sv03.5/199/high.webp".into()),
            visual_hash: Some(0x9a3c_5e11_4b22_78f0),
        },
        Card {
            id: "pkmn-sv3pt5-198".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv3pt5".into(),
            number: "198/165".into(),
            name_fr: "Florizarre ex".into(),
            name_en: "Venusaur ex".into(),
            name_jp: Some("フシギバナex".into()),
            rarity: "Special Illustration Rare".into(),
            illustrator: Some("Yoriyuki Ikegami".into()),
            pokedex_number: Some(3),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://assets.tcgdex.net/fr/sv/sv03.5/198/high.webp".into()),
            visual_hash: Some(0x41b7_209a_cc83_10ef),
        },
        Card {
            id: "pkmn-sv3pt5-200".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv3pt5".into(),
            number: "200/165".into(),
            name_fr: "Tortank ex".into(),
            name_en: "Blastoise ex".into(),
            name_jp: Some("カメックスex".into()),
            rarity: "Special Illustration Rare".into(),
            illustrator: Some("Mitsuhiro Arita".into()),
            pokedex_number: Some(9),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://assets.tcgdex.net/fr/sv/sv03.5/200/high.webp".into()),
            visual_hash: Some(0x1f0a_88d4_5531_9c2b),
        },
        Card {
            id: "pkmn-sv3pt5-173".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv3pt5".into(),
            number: "173/165".into(),
            name_fr: "Pikachu".into(),
            name_en: "Pikachu".into(),
            name_jp: Some("ピカチュウ".into()),
            rarity: "Illustration Rare".into(),
            illustrator: Some("Hiroyuki Yamamoto".into()),
            pokedex_number: Some(25),
            default_finish: CardFinish::FullArt,
            image_url: Some("https://assets.tcgdex.net/fr/sv/sv03.5/173/high.webp".into()),
            visual_hash: Some(0xe7c1_9044_23ab_05de),
        },
        Card {
            id: "pkmn-sv8pt5-161".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv8pt5".into(),
            number: "161/131".into(),
            name_fr: "Noctali ex".into(),
            name_en: "Umbreon ex".into(),
            name_jp: Some("ブラッキーex".into()),
            rarity: "Special Illustration Rare".into(),
            illustrator: Some("YASHIRO Nanaco".into()),
            pokedex_number: Some(197),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://assets.tcgdex.net/fr/sv/sv08.5/161/high.webp".into()),
            visual_hash: Some(0x7d82_00fe_4a91_bb10),
        },
        Card {
            id: "pkmn-swsh7-215".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-swsh7".into(),
            number: "215/203".into(),
            name_fr: "Noctali VMAX".into(),
            name_en: "Umbreon VMAX".into(),
            name_jp: Some("ブラッキーVMAX".into()),
            rarity: "Secret Rare Alt Art".into(),
            illustrator: Some("KEIICHIRO ITO".into()),
            pokedex_number: Some(197),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://assets.tcgdex.net/fr/swsh/swsh7/215/high.webp".into()),
            visual_hash: Some(0x52af_e130_987c_41a2),
        },
        Card {
            id: "pkmn-base1-4".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-base1".into(),
            number: "4/102".into(),
            name_fr: "Dracaufeu".into(),
            name_en: "Charizard".into(),
            name_jp: Some("リザードン".into()),
            rarity: "Rare Holo".into(),
            illustrator: Some("Mitsuhiro Arita".into()),
            pokedex_number: Some(6),
            default_finish: CardFinish::Holo,
            image_url: Some("https://assets.tcgdex.net/fr/base/base1/4/high.webp".into()),
            visual_hash: Some(0xa009_74bc_11d5_fe88),
        },
    ];

    for card in &cards {
        db.upsert_card(card)?;
    }

    let sealed_products = vec![
        SealedProduct {
            id: "sealed-sv3pt5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: Some("pkmn-sv3pt5".into()),
            name_fr: "Coffret Dresseur d'Élite — Écarlate et Violet 151".into(),
            name_en: "Elite Trainer Box — Scarlet & Violet 151".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650556845".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
        SealedProduct {
            id: "sealed-swsh7-display-fr".into(),
            game: TcgGame::Pokemon,
            set_id: Some("pkmn-swsh7".into()),
            name_fr: "Display 36 Boosters — Évolution Céleste".into(),
            name_en: "Booster Box (36 Packs) — Evolving Skies".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0820650554124".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(19999),
        },
        SealedProduct {
            id: "sealed-sv8pt5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: Some("pkmn-sv8pt5".into()),
            name_fr: "Coffret Dresseur d'Élite — Évolutions Prismatiques".into(),
            name_en: "Elite Trainer Box — Prismatic Evolutions".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650559129".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
        SealedProduct {
            id: "sealed-sv08-display-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Display 36 Boosters — Étincelles Déferlantes".into(),
            name_en: "Booster Box (36 Packs) — Surging Sparks".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("0820650558801".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(19999),
        },
        SealedProduct {
            id: "sealed-swsh12pt5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Dresseur d'Élite — Zénith Suprême".into(),
            name_en: "Elite Trainer Box — Crown Zenith".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650555992".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
        SealedProduct {
            id: "sealed-sv3pt5-upc-fr".into(),
            game: TcgGame::Pokemon,
            set_id: Some("pkmn-sv3pt5".into()),
            name_fr: "Coffret Ultra-Premium Mew — 151 (FR)".into(),
            name_en: "Ultra-Premium Collection — 151".into(),
            category: SealedCategory::CollectionBox,
            ean_barcode: Some("0820650556890".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(13999),
        },
        SealedProduct {
            id: "sealed-sv2a-box-jp".into(),
            game: TcgGame::Pokemon,
            set_id: Some("pkmn-sv3pt5".into()),
            name_fr: "Booster Box Pokémon Card 151 (JP Scellée)".into(),
            name_en: "Pokemon Card 151 Booster Box (JP Sealed)".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: Some("4521329346045".into()),
            language: CardLanguage::Jp,
            msrp_eur_cents: Some(4500),
        },
        SealedProduct {
            id: "sealed-sv04pt5-etb-fr".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Coffret Dresseur d'Élite — Destinées de Paldea".into(),
            name_en: "Elite Trainer Box — Paldean Fates".into(),
            category: SealedCategory::EliteTrainerBox,
            ean_barcode: Some("0820650557422".into()),
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(5999),
        },
    ];

    for sealed in &sealed_products {
        db.upsert_sealed_product(sealed)?;
    }

    let now = Utc::now();
    // Seed multi-language & graded price history (30 days ago + today)
    let quotes = vec![
        // Dracaufeu ex 151 (FR, EN, JP, PSA 10)
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 17500, Currency::Eur, 42, now - Duration::days(30)),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 19800, Currency::Eur, 58, now),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::En, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 16200, Currency::Eur, 84, now),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::Jp, CardFinish::AltArt, None, PriceSource::MercariJp, 23500, Currency::Jpy, 95, now),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::Fr, CardFinish::AltArt, Some("PSA:10.0"), PriceSource::EbaySoldAvg, 49500, Currency::Eur, 14, now),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-199", CardLanguage::Fr, CardFinish::AltArt, Some("PSA:9.0"), PriceSource::EbaySoldAvg, 21000, Currency::Eur, 19, now),
        // Florizarre ex 151
        make_quote(ItemKind::Card, "pkmn-sv3pt5-198", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 5800, Currency::Eur, 31, now - Duration::days(30)),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-198", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 6400, Currency::Eur, 37, now),
        // Tortank ex 151
        make_quote(ItemKind::Card, "pkmn-sv3pt5-200", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 6200, Currency::Eur, 28, now - Duration::days(30)),
        make_quote(ItemKind::Card, "pkmn-sv3pt5-200", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 6950, Currency::Eur, 41, now),
        // Pikachu 151
        make_quote(ItemKind::Card, "pkmn-sv3pt5-173", CardLanguage::Fr, CardFinish::FullArt, None, PriceSource::CardmarketFloorNm, 2850, Currency::Eur, 66, now),
        // Noctali ex PRE
        make_quote(ItemKind::Card, "pkmn-sv8pt5-161", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 118000, Currency::Eur, 22, now),
        // Noctali VMAX EVS (Moonbreon)
        make_quote(ItemKind::Card, "pkmn-swsh7-215", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 105000, Currency::Eur, 16, now - Duration::days(30)),
        make_quote(ItemKind::Card, "pkmn-swsh7-215", CardLanguage::Fr, CardFinish::AltArt, None, PriceSource::CardmarketFloorNm, 112500, Currency::Eur, 19, now),
        make_quote(ItemKind::Card, "pkmn-swsh7-215", CardLanguage::Fr, CardFinish::AltArt, Some("PSA:10.0"), PriceSource::EbaySoldAvg, 235000, Currency::Eur, 8, now),
        // Dracaufeu Set de Base
        make_quote(ItemKind::Card, "pkmn-base1-4", CardLanguage::Fr, CardFinish::Holo, None, PriceSource::CardmarketFloorNm, 36000, Currency::Eur, 11, now),
        // Sealed products
        make_quote(ItemKind::Sealed, "sealed-sv3pt5-etb-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 11500, Currency::Eur, 48, now - Duration::days(30)),
        make_quote(ItemKind::Sealed, "sealed-sv3pt5-etb-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 13200, Currency::Eur, 61, now),
        make_quote(ItemKind::Sealed, "sealed-swsh7-display-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 98000, Currency::Eur, 9, now),
        make_quote(ItemKind::Sealed, "sealed-sv8pt5-etb-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 11900, Currency::Eur, 54, now),
        make_quote(ItemKind::Sealed, "sealed-sv08-display-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 23500, Currency::Eur, 39, now),
        make_quote(ItemKind::Sealed, "sealed-swsh12pt5-etb-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 8900, Currency::Eur, 44, now),
        make_quote(ItemKind::Sealed, "sealed-sv3pt5-upc-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 24900, Currency::Eur, 33, now),
        make_quote(ItemKind::Sealed, "sealed-sv2a-box-jp", CardLanguage::Jp, CardFinish::Normal, None, PriceSource::CardmarketTrend, 10800, Currency::Eur, 72, now),
        make_quote(ItemKind::Sealed, "sealed-sv04pt5-etb-fr", CardLanguage::Fr, CardFinish::Normal, None, PriceSource::CardmarketTrend, 8200, Currency::Eur, 38, now),
    ];

    for quote in &quotes {
        db.insert_price_quote(quote)?;
    }

    // Create a default Master Set binder for 151 FR
    db.upsert_binder(&Binder {
        id: "binder-default-151-fr".into(),
        name: "Master Set 151 (FR)".into(),
        game: TcgGame::Pokemon,
        language: CardLanguage::Fr,
        mode: BinderMode::MasterSet,
        target_set_id: Some("pkmn-sv3pt5".into()),
        target_illustrator: None,
        created_at: now,
    })?;

    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn make_quote(
    item_kind: ItemKind,
    catalog_id: &str,
    language: CardLanguage,
    finish: CardFinish,
    graded_key: Option<&str>,
    source: PriceSource,
    price_cents: i64,
    currency: Currency,
    sales_30d: u32,
    recorded_at: chrono::DateTime<Utc>,
) -> PriceQuote {
    PriceQuote {
        item_kind,
        catalog_id: catalog_id.into(),
        language,
        finish,
        graded_key: graded_key.map(str::to_string),
        source,
        price_cents,
        currency,
        sales_30d,
        recorded_at,
    }
}
