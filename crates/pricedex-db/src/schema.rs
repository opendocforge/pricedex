pub const MIGRATION_V1: &str = r#"
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS schema_meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS card_sets (
    id TEXT PRIMARY KEY,
    game TEXT NOT NULL,
    code TEXT NOT NULL,
    name_fr TEXT NOT NULL,
    name_en TEXT NOT NULL,
    series TEXT NOT NULL,
    total_cards INTEGER NOT NULL,
    release_date TEXT
);

CREATE TABLE IF NOT EXISTS cards (
    id TEXT PRIMARY KEY,
    game TEXT NOT NULL,
    set_id TEXT NOT NULL REFERENCES card_sets(id) ON DELETE CASCADE,
    number TEXT NOT NULL,
    name_fr TEXT NOT NULL,
    name_en TEXT NOT NULL,
    name_jp TEXT,
    rarity TEXT NOT NULL,
    illustrator TEXT,
    pokedex_number INTEGER,
    default_finish TEXT NOT NULL,
    image_url TEXT,
    visual_hash TEXT
);

CREATE INDEX IF NOT EXISTS idx_cards_set ON cards(set_id);
CREATE INDEX IF NOT EXISTS idx_cards_game_number ON cards(game, number);
CREATE INDEX IF NOT EXISTS idx_cards_illustrator ON cards(illustrator);
CREATE INDEX IF NOT EXISTS idx_cards_pokedex ON cards(pokedex_number);

CREATE VIRTUAL TABLE IF NOT EXISTS cards_fts USING fts5(
    card_id UNINDEXED,
    name_fr,
    name_en,
    name_jp,
    number,
    set_code,
    illustrator,
    rarity
);

CREATE TABLE IF NOT EXISTS sealed_products (
    id TEXT PRIMARY KEY,
    game TEXT NOT NULL,
    set_id TEXT REFERENCES card_sets(id) ON DELETE SET NULL,
    name_fr TEXT NOT NULL,
    name_en TEXT NOT NULL,
    category TEXT NOT NULL,
    ean_barcode TEXT,
    language TEXT NOT NULL,
    msrp_eur_cents INTEGER
);

CREATE INDEX IF NOT EXISTS idx_sealed_ean ON sealed_products(ean_barcode);

CREATE TABLE IF NOT EXISTS binders (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    game TEXT NOT NULL,
    language TEXT NOT NULL,
    mode TEXT NOT NULL,
    target_set_id TEXT REFERENCES card_sets(id) ON DELETE SET NULL,
    target_illustrator TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS collection_entries (
    id TEXT PRIMARY KEY,
    binder_id TEXT REFERENCES binders(id) ON DELETE SET NULL,
    item_kind TEXT NOT NULL,
    catalog_id TEXT NOT NULL,
    language TEXT NOT NULL,
    finish TEXT NOT NULL,
    condition TEXT NOT NULL,
    graded_company TEXT,
    graded_score REAL,
    graded_cert TEXT,
    quantity INTEGER NOT NULL CHECK(quantity > 0),
    purchase_price_cents INTEGER,
    purchase_currency TEXT NOT NULL,
    acquired_at TEXT,
    notes TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_collection_catalog ON collection_entries(item_kind, catalog_id);
CREATE INDEX IF NOT EXISTS idx_collection_binder ON collection_entries(binder_id);

CREATE TABLE IF NOT EXISTS price_quotes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    item_kind TEXT NOT NULL,
    catalog_id TEXT NOT NULL,
    language TEXT NOT NULL,
    finish TEXT NOT NULL,
    graded_key TEXT,
    source TEXT NOT NULL,
    price_cents INTEGER NOT NULL,
    currency TEXT NOT NULL,
    sales_30d INTEGER NOT NULL DEFAULT 0,
    recorded_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_prices_lookup
    ON price_quotes(item_kind, catalog_id, language, finish, graded_key, recorded_at DESC);

-- Dernière cote d'une finition autre que celle du catalogue (ex. la reverse d'une carte
-- normale). À part de price_quotes, pour ne pas mêler deux finitions dans l'historique,
-- les tendances et le tri. Mêmes colonnes, pour réutiliser la lecture des cotations.
CREATE TABLE IF NOT EXISTS finish_quotes (
    item_kind TEXT NOT NULL,
    catalog_id TEXT NOT NULL,
    language TEXT NOT NULL,
    finish TEXT NOT NULL,
    graded_key TEXT,
    source TEXT NOT NULL,
    price_cents INTEGER NOT NULL,
    currency TEXT NOT NULL,
    sales_30d INTEGER NOT NULL DEFAULT 0,
    recorded_at TEXT NOT NULL,
    PRIMARY KEY (item_kind, catalog_id, language, finish, source)
);

-- Identifiants d'un produit chez les places de marché (venus du flux de prix) : liens exacts
-- vers Cardmarket et TCGplayer.
CREATE TABLE IF NOT EXISTS market_refs (
    catalog_id TEXT PRIMARY KEY,
    -- Fin de l'adresse de la carte sur Cardmarket (« Vivid-Voltage/Pikachu-VMAX-VIV44 »).
    cm_path TEXT,
    cm_product_id INTEGER,
    cm_name TEXT,
    -- Autres versions imprimées de la carte (« reverse_holo,first_edition ») ; NULL si inconnues.
    versions TEXT,
    -- À quel point la cote colle aux ventes (`PriceConfidence`) ; NULL si inconnu ou pour quelques centimes.
    confidence TEXT,
    tcgplayer_id INTEGER
);

-- Fiches en double retirées par une mise à jour du catalogue : ancien identifiant -> fiche gardée.
CREATE TABLE IF NOT EXISTS catalog_aliases (
    old_id TEXT PRIMARY KEY,
    new_id TEXT NOT NULL
);

-- Carte coréenne ou chinoise -> carte japonaise de même dessin.
CREATE TABLE IF NOT EXISTS card_twins (
    card_id TEXT PRIMARY KEY,
    twin_id TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_card_twins ON card_twins(twin_id);

-- Extension coréenne ou taïwanaise -> extension japonaise dont elle reprend au moins la moitié des cartes.
CREATE TABLE IF NOT EXISTS set_twins (
    set_id TEXT PRIMARY KEY,
    twin_id TEXT NOT NULL
);

-- Empreintes visuelles des cartes arrivées avec une mise à jour, pour le scanner.
CREATE TABLE IF NOT EXISTS card_vectors (
    card_id TEXT PRIMARY KEY,
    vector BLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS price_alerts (
    id TEXT PRIMARY KEY,
    item_kind TEXT NOT NULL,
    catalog_id TEXT NOT NULL,
    language TEXT NOT NULL,
    direction TEXT NOT NULL,
    threshold_cents INTEGER NOT NULL,
    currency TEXT NOT NULL,
    active INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS wishlist_items (
    catalog_id TEXT NOT NULL,
    language TEXT NOT NULL DEFAULT 'FR',
    target_price_cents INTEGER,
    notes TEXT,
    created_at TEXT NOT NULL,
    PRIMARY KEY (catalog_id, language)
);

CREATE TABLE IF NOT EXISTS sold_entries (
    id TEXT PRIMARY KEY,
    catalog_id TEXT NOT NULL,
    item_kind TEXT NOT NULL,
    display_name TEXT NOT NULL,
    language TEXT NOT NULL,
    finish TEXT NOT NULL,
    condition TEXT NOT NULL,
    quantity INTEGER NOT NULL,
    purchase_price_cents INTEGER,
    sold_price_cents INTEGER NOT NULL,
    currency TEXT NOT NULL,
    sold_at TEXT NOT NULL
);

-- Pierres tombales de la synchronisation cloud : une entrée supprimée ou vendue y reste,
-- datée, pour que la suppression se propage au lieu d'être annulée par une copie plus ancienne.
CREATE TABLE IF NOT EXISTS collection_tombstones (
    id TEXT PRIMARY KEY,
    deleted_at TEXT NOT NULL,
    payload TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS trade_history (
    id TEXT PRIMARY KEY,
    room_code TEXT NOT NULL,
    my_total_cents INTEGER NOT NULL,
    partner_total_cents INTEGER NOT NULL,
    my_summary TEXT NOT NULL,
    partner_summary TEXT NOT NULL,
    completed_at TEXT NOT NULL
);
"#;
