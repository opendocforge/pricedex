use pricedex_domain::{Card, CardSet, TcgGame};

use super::*;

/// Carte du catalogue libre, telle qu'elle est dans ses fichiers.
fn open(json: Value) -> OpenCard {
    serde_json::from_value(json).unwrap()
}

/// Pokémon : extension, numéro sur 3, nom, espèce, dessin.
fn pokemon(set: &str, number: u32, name: &str, species: u32, face: &str) -> OpenCard {
    open(serde_json::json!({
        "name": name, "card_type": "Pokémon", "set_name": set, "set_full_name": format!("{set} 이름"),
        "number": format!("{number:03}"), "set_total": "005", "pokedex_number": species, "card_key": face,
        "rarity": "C", "author": ["Naoyo Kimura"], "ko_id": format!("BS2024012{number:03}"),
        "img": format!("https://cards.image.pokemonkorea.co.kr/data/wmimages/{set}/{set}_{number:03}.png"),
    }))
}

fn trainer_card(set: &str, number: u32, name: &str, kind: &str) -> OpenCard {
    OpenCard { name: name.into(), card_type: kind.into(), species: String::new(), face: String::new(), ..pokemon(set, number, "", 0, "") }
}

fn ours(set: &str, number: u32, name_en: &str, name_fr: &str, species: Option<u32>) -> Card {
    Card {
        id: format!("{set}-{number:03}"),
        game: TcgGame::Pokemon,
        set_id: set.into(),
        number: format!("{number:03}/005"),
        name_fr: name_fr.into(),
        name_en: name_en.into(),
        name_jp: None,
        rarity: "Common".into(),
        illustrator: None,
        pokedex_number: species,
        default_finish: CardFinish::Normal,
        image_url: None,
        visual_hash: None,
    }
}

fn our_set(id: &str, code: &str, name: &str) -> CardSet {
    CardSet {
        id: id.into(),
        game: TcgGame::Pokemon,
        code: code.into(),
        name_fr: name.into(),
        name_en: name.into(),
        series: "Japon · Écarlate & Violet (SV)".into(),
        total_cards: 5,
        release_date: NaiveDate::from_ymd_opt(2024, 3, 1),
    }
}

/// Une extension japonaise de cinq cartes, et la même dans le catalogue libre.
fn japanese() -> (Vec<Card>, Vec<CardSet>, Vec<OpenCard>) {
    let id = "pkmn-jp-tcg1";
    let cards = vec![
        ours(id, 1, "Bulbasaur", "Bulbizarre", Some(1)),
        ours(id, 2, "Charmander", "Salamèche", Some(4)),
        ours(id, 3, "Squirtle ex", "Carapuce-ex", Some(7)),
        ours(id, 4, "Switch", "Échange", None),
        ours(id, 5, "Level Ball", "Niveau Ball", None),
        // Les noms français des Dresseurs viennent des cartes occidentales.
        ours("pkmn-sv1", 1, "Switch", "Échange", None),
        ours("pkmn-sv1", 2, "Level Ball", "Niveau Ball", None),
    ];
    let japan = vec![
        pokemon("SV9z", 1, "フシギダネ", 1, "1|60|A"),
        pokemon("SV9z", 2, "ヒトカゲ", 4, "4|60|B"),
        pokemon("SV9z", 3, "ゼニガメex", 7, "7|60|C"),
        trainer_card("SV9z", 4, "ポケモンいれかえ", "グッズ"),
        trainer_card("SV9z", 5, "レベルボール", "グッズ"),
    ];
    (cards, vec![our_set(id, "SV", "SV9z: Test Party")], japan)
}

fn korean() -> Vec<OpenCard> {
    vec![
        pokemon("SV9z", 1, "이상해씨", 1, "1|60|A"),
        pokemon("SV9z", 2, "파이리", 4, "4|60|B"),
        pokemon("SV9z", 3, "꼬부기 ex", 7, "7|60|C"),
        // L'ordre alphabétique n'est pas le même : les deux Dresseurs ont échangé leurs numéros.
        trainer_card("SV9z", 4, "레벨볼", "아이템"),
        trainer_card("SV9z", 5, "포켓몬 교체", "아이템"),
    ]
}

fn korean_pack(open: &[OpenCard]) -> AsianCards {
    let (cards, sets, japan) = japanese();
    build_pack(CardLanguage::Kr, open, &Japan::new(&cards, &sets, &japan))
}

#[test]
fn a_foreign_set_takes_its_names_from_the_japanese_one() {
    let result = korean_pack(&korean());
    let set = &result.pack.sets[0];
    assert_eq!((set.id.as_str(), set.code.as_str(), set.name_fr.as_str()), ("pkmn-kr-SV9z", "SV9Z", "Test Party"));
    assert_eq!(set.series, "Corée · Écarlate & Violet (SV)");
    // Seules l'année et l'ordre de sortie sont connus.
    assert_eq!(set.release_date.as_deref(), Some("2024-01-12"));
    let read: Vec<_> = result
        .pack
        .cards
        .iter()
        .map(|c| (c.id.as_str(), c.name_fr.as_deref().unwrap(), c.twin.as_deref().unwrap()))
        .collect();
    assert_eq!(
        read,
        [
            ("pkmn-kr-SV9z-001", "Bulbizarre", "pkmn-jp-tcg1-001"),
            ("pkmn-kr-SV9z-002", "Salamèche", "pkmn-jp-tcg1-002"),
            ("pkmn-kr-SV9z-003", "Carapuce-ex", "pkmn-jp-tcg1-003"),
            // Un Dresseur se relie par son nom, jamais par son numéro.
            ("pkmn-kr-SV9z-004", "Niveau Ball", "pkmn-jp-tcg1-005"),
            ("pkmn-kr-SV9z-005", "Échange", "pkmn-jp-tcg1-004"),
        ]
    );
    assert!(result.unnamed_cards.is_empty() && result.unnamed_sets.is_empty());
    let first = &result.pack.cards[0];
    assert_eq!((first.number.as_deref(), first.name_jp.as_deref()), (Some("001/005"), Some("이상해씨")));
    assert_eq!((first.rarity.as_deref(), first.illustrator.as_deref()), (Some("Common"), Some("Naoyo Kimura")));
    assert_eq!(
        first.image_url.as_deref(),
        Some("https://pokemoncard.co.kr/public-assets/home/data/cards.image_www/data/wmimages/SV9z/SV9z_001.webp")
    );
}

#[test]
fn a_mirror_print_is_not_another_card_but_another_name_is() {
    let mut open = korean();
    let mirror = OpenCard { img: open[0].img.replace(".png", "_m.png"), ..open[0].clone() };
    let other = OpenCard { name: "파이리 V".into(), ..open[0].clone() };
    open.insert(0, mirror);
    open.push(other);
    let pack = korean_pack(&open).pack;
    let first: Vec<_> = pack.cards.iter().filter(|c| c.id.starts_with("pkmn-kr-SV9z-001")).collect();
    assert_eq!(first.len(), 2);
    assert!(first[0].image_url.as_deref().unwrap().ends_with("SV9z_001.webp"), "la normale est gardée");
    assert_eq!(first[1].id, "pkmn-kr-SV9z-001-2");
}

#[test]
fn promos_link_by_drawing_never_by_number() {
    let mut open = korean();
    let promo = |number: u32, name: &str, species: u32, face: &str| OpenCard {
        set_total: "SV-P".into(),
        ..pokemon("promo", number, name, species, face)
    };
    open.push(promo(1, "이상해씨", 1, "1|60|A"));
    open.push(promo(2, "파이리", 4, "dessin inconnu"));
    let pack = korean_pack(&open).pack;
    let card = |id: &str| pack.cards.iter().find(|c| c.id == id).unwrap();
    let known = card("pkmn-kr-SV-P-001");
    assert_eq!((known.number.as_deref(), known.name_fr.as_deref()), (Some("001/SV-P"), Some("Bulbizarre")));
    // Même dessin, mais l'original n'est pas une promo : son prix ne dit rien de celle-ci.
    assert_eq!(known.twin, None);
    assert_eq!(card("pkmn-kr-SV-P-002").twin, None);
    assert_eq!(pack.sets.iter().find(|s| s.id == "pkmn-kr-SV-P").unwrap().name_fr, "Promos Écarlate & Violet");
}

#[test]
fn a_card_without_twin_is_named_from_its_words() {
    let mut open = korean();
    open.push(pokemon("AS5a", 1, "이상해씨&알로라 파이리 GX", 1, "x"));
    open.push(pokemon("AS5a", 2, "메가꼬부기 ex", 7, "y"));
    open.push(pokemon("AS5a", 3, "아무개", 0, "z"));
    let result = korean_pack(&open);
    let name = |id: &str| result.pack.cards.iter().find(|c| c.id == id).unwrap().name_en.clone().unwrap();
    assert_eq!(name("pkmn-kr-AS5a-001"), "Bulbasaur & Alolan Charmander GX");
    assert_eq!(name("pkmn-kr-AS5a-002"), "Mega Squirtle ex");
    assert_eq!(name("pkmn-kr-AS5a-003"), "아무개");
    assert_eq!(result.unnamed_cards.len(), 1);
    assert_eq!(result.unnamed_sets.len(), 1);
}

#[test]
fn names_and_numbers_are_read_despite_the_noise() {
    assert_eq!(local_name("꼬부기[물]"), "꼬부기");
    assert_eq!(local_name("아크로마머신플라스마단"), "아크로마머신");
    assert_eq!(trainer_key("에너지 리사이클"), trainer_key("에너지리사이클"));
    assert_eq!(trainer_key("謎擬ＱGX"), "謎擬QGX");
    assert_eq!(split_suffix("리자몽 VSTAR"), ("리자몽", Some("VSTAR")));
    assert_eq!(leading_number("09 8"), Some(98));
    assert_eq!(leading_number("No.151"), Some(151));
    assert_eq!(leading_number("SV-P"), None);
    let promo = OpenCard { number: "112XY-P".into(), ..Default::default() };
    assert_eq!(promo.promo_series(), Some("XY-P"));
    let elsewhere = OpenCard { img: "https://example.com/a.png".into(), ..Default::default() };
    assert_eq!(elsewhere.image(), None);
}

/// Une espèce fausse sur une fiche ne l'emporte pas sur les autres cartes du même nom.
#[test]
fn a_wrong_species_is_outvoted() {
    let mut cards: Vec<OpenCard> = (1..=4).map(|n| pokemon("SV1", n, "파이리", 4, "")).collect();
    cards[2].species = "942".into();
    settle_species(&mut cards);
    assert!(cards.iter().all(|c| c.species() == Some(4)));
}

#[test]
fn the_same_content_gives_the_same_revision() {
    let mut open = korean();
    let first = korean_pack(&open).pack.revision;
    assert_eq!(first, korean_pack(&open).pack.revision);
    open[0].illustrator = "Mitsuhiro Arita".into();
    assert_ne!(first, korean_pack(&open).pack.revision);
}

#[test]
fn every_line_of_the_tables_is_complete() {
    const TRAINERS: &str = include_str!("../../data/asian_trainers.tsv");
    for table in [TRAINERS, include_str!("../../data/asian_sets.tsv")] {
        for line in table.lines() {
            let cells: Vec<&str> = line.split('\t').collect();
            assert!(cells.len() == 4 && cells.iter().all(|c| !c.is_empty()), "{line}");
            assert!(["KR", "TW"].contains(&cells[0]), "{line}");
        }
    }
    let key = |line: &'static str| line.split('\t').take(2).collect::<Vec<_>>();
    let mut names: Vec<_> = TRAINERS.lines().map(key).collect();
    let all = names.len();
    names.sort();
    names.dedup();
    assert_eq!(names.len(), all, "un nom n'a qu'une traduction");
}
