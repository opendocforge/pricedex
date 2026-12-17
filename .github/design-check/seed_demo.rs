//! Collection de démonstration pour les captures d'écran de la CI (non versionné).
use pricedex_ffi::{FfiAddCardRequest, PriceDexEngine};

fn main() {
    let mut args = std::env::args().skip(1);
    let db = args.next().expect("chemin de la base");
    let catalog = args.next().expect("catalogue .db");
    let prices = args.next().expect("prices.json");
    let engine = PriceDexEngine::new(db).expect("ouverture");
    engine.merge_catalog_snapshot(catalog).expect("catalogue");
    let json = std::fs::read_to_string(prices).expect("lecture prix");
    engine.apply_price_feed_json(json.clone()).expect("prix");

    // Cartes Pokémon les mieux cotées qui ont une image : la galerie ressemble à une vraie collection.
    let feed: serde_json::Value = serde_json::from_str(&json).unwrap();
    let mut entries: Vec<(String, i64)> = feed["entries"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|e| Some((e["i"].as_str()?.to_string(), e["t"].as_i64()?)))
        .filter(|(id, t)| id.starts_with("pkmn-sv") && *t > 2_000 && *t < 60_000)
        .collect();
    entries.sort_by(|a, b| b.1.cmp(&a.1));
    let mut added = 0;
    for (id, trend) in entries {
        let Ok(detail) = engine.get_card_detail(id.clone()) else { continue };
        if detail.card.image_url.is_none() {
            continue;
        }
        let req = FfiAddCardRequest {
            catalog_id: id.clone(),
            binder_id: None,
            language: "FR".into(),
            finish: "normal".into(),
            condition: "NM".into(),
            graded_company: None,
            graded_score: None,
            graded_cert: None,
            quantity: if added == 2 { 2 } else { 1 },
            purchase_price_cents: Some(trend * 8 / 10),
            purchase_currency: "EUR".into(),
            notes: None,
        };
        if engine.add_card_to_collection(req).is_ok() {
            println!("{id} {} {}", detail.card.name_fr, trend);
            added += 1;
        }
        if added == 9 {
            break;
        }
    }
    println!("{added} cartes ajoutées");
}
