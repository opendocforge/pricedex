# Pépite

> Anciennement **PriceDex**. L'app s'appelle Pépite et a pour identifiant `fr.pepite.app` (Android et iOS). Le dépôt et les noms internes du code (`pricedex-*`, `PriceDexEngine`) gardent l'ancien nom.

Application TCG nouvelle génération (Pokémon TCG en neuf langues + architecture multi-TCG) avec **cœur 100 % Rust** partagé sur **Android (Jetpack Compose)** et **iOS (SwiftUI)** via **Mozilla UniFFI**, plus un **backend Rust Axum**.

## Architecture du Workspace

- `crates/pricedex-domain` — Modèles multi-TCG (`Pokemon`, `OnePiece`, `Lorcana`, `YuGiOh`, `Magic`, `Riftbound`, `FleshAndBlood`), cartes, variantes, produits scellés, cartes gradées, classeurs guidés, cotes et alertes.
- `crates/pricedex-db` — Base locale **offline-first SQLite + FTS5** (recherche instantanée hors-ligne par nom FR/EN/JP/DE/IT/ES/PT, numéro, code d'extension ou illustrateur), catalogue Pokémon de démarrage, progression de Master Set, et **import (CSV, Excel) et export CSV ouverts** ([détails](docs/import-de-collection.md)).
- `crates/pricedex-pricing` — Moteur **Portfolio & P&L** multi-devises, **Indice de liquidité** basé sur les ventes 30j, évaluateur d'alertes de prix, et **calculateur de ROI de gradation** (PSA / PCA / BGS / CGC).
- `crates/pricedex-vision` — Vision par ordinateur **100 % Rust pur** : empreinte visuelle `dHash` pour le scan hors-ligne, **pré-gradation de centrage** (ratios G/D & H/B, éligibilité PSA 10 / BGS Black Label), parseur QR de certificats de slabs et normaliseur EAN/UPC.
- `crates/pricedex-trade` — **Mode Échange (Trade Room)** avec calcul d'équilibre (±5 %) et encodage QR hors-ligne `pricedex://trade/...`.
- `crates/pricedex-ffi` — Bridge **UniFFI** exposant `PriceDexEngine` vers Kotlin (Android) et Swift (iOS) + CLI `uniffi-bindgen`.
- `crates/pricedex-server` — API REST Rust (**Axum**) pour synchronisation du catalogue, historiques de prix, lookup code-barres et ROI de gradation.
- `crates/pricedex-importer` — CLI async d'import du catalogue Pokémon TCG (**FR / EN / JP**) depuis **TCGdex** vers un snapshot SQLite hors-ligne avec pré-calcul optionnel des empreintes visuelles `dHash`.
- `android/` — Application Android native (Kotlin + Jetpack Compose + **Scanner CameraX avec overlay de centrage PSA/BGS**).
- `ios/` — Application iOS native (SwiftUI + **Scanner AVFoundation avec overlay de centrage PSA/BGS** + SwiftPM XCFramework).
- `.github/workflows/ci.yml` — Pipeline CI GitHub Actions (Clippy, tests workspace et génération automatique des bindings Kotlin/Swift).

## Commandes rapides

```bash
# Catalogue des cartes embarqué dans les apps (branche « catalogue », version décrite par catalog/catalog.lock,
# empreinte SHA-256 vérifiée) : à lancer une fois avant de construire l'app iOS.
# Le build Android et la CI le récupèrent seuls.
make catalog

# Changer le numéro de version partout (Cargo, Android, iOS)
scripts/bump-version.sh 0.14.0

# Lancer tous les tests unitaires & d'intégration Rust
make test

# Importer des extensions Pokémon TCG (FR/EN/JP) depuis TCGdex en snapshot hors-ligne
make import-catalog

# Générer les bindings natifs Kotlin (Android) et Swift (iOS) depuis Rust
make bindgen

# Lancer le serveur API Rust localement (http://localhost:8080)
make server

# Compiler les .so Android (nécessite cargo-ndk + Android NDK)
make android-libs

# Compiler le XCFramework iOS (nécessite macOS + Xcode)
make ios-xcframework

# Générer le projet Xcode (app + widget) depuis ios/project.yml (nécessite XcodeGen)
make ios-project
```

## Sources de prix

Voir [docs/sources-de-prix.md](docs/sources-de-prix.md) : d'où viennent les cotes, les extensions sans lien Cardmarket exact et le point sur les cotes japonaises.

Voir [docs/catalogue.md](docs/catalogue.md) : comment les nouvelles extensions arrivent dans l'app et dans le scanner sans nouvelle version.

## Configuration du serveur

Le serveur lit ces variables d'environnement :

| Variable | Rôle | Sans elle |
| --- | --- | --- |
| `DATABASE_URL` | Postgres (Neon…) pour les comptes et la synchronisation | comptes cloud désactivés (503) |
| `PRICEDEX_ALLOW_MEMORY_ACCOUNTS=1` | ouvre les comptes en mémoire, pour le développement local | — |
| `GOOGLE_CLIENT_IDS` | identifiants clients OAuth acceptés comme audience, séparés par des virgules | connexion Google désactivée |
| `BREVO_API_KEY` et `EMAIL_FROM` | envoi des e-mails : adresse à vérifier, mot de passe oublié (voir plus bas) | pas d'e-mail ; l'app masque « Mot de passe oublié ? » |
| `PRICEDEX_ADMIN_TOKEN` | jeton exigé par `POST /api/v1/sync/prices/refresh` et par la page des prix signalés | routes désactivées |
| `PRICEDEX_CORS_ORIGINS` | sites web autorisés à appeler l'API depuis un navigateur | aucun (les apps mobiles n'en ont pas besoin) |

Les jetons de session expirent après 90 jours et ne sont stockés que sous forme d'empreinte SHA-256. Une adresse est limitée à 60 tentatives de connexion ou d'inscription par quart d'heure, et un compte à 10 mots de passe faux. `POST /api/v1/auth/logout` révoque le jeton présenté.

`DELETE /api/v1/auth/account` supprime le compte du jeton présenté, sa collection en ligne et toutes ses sessions ; les apps l'appellent depuis « Supprimer mon compte ». La politique de confidentialité ([`PRIVACY.md`](PRIVACY.md)) est servie sur `/privacy` : c'est l'adresse à donner aux fiches Google Play et App Store, après avoir complété le responsable et le contact. La page `/account/delete` permet de supprimer son compte sans l'app ; Google Play demande son adresse dans « Sécurité des données ».

« Signaler une erreur de prix », dans les apps, écrit dans la table `price_reports` par `POST /api/v1/price-reports` : sans compte ni donnée personnelle, 20 envois par heure et par adresse, effacé au bout d'un an. La page `/admin/price-reports` les montre par carte et permet d'effacer ceux qui sont traités ; elle demande le `PRICEDEX_ADMIN_TOKEN`. Tant que le serveur ne répond pas, les apps gardent le signalement et réessaient.

Pour les e-mails, il faut un compte [Brevo](https://www.brevo.com) (300 messages gratuits par jour) : y valider l'adresse d'expédition, créer une clé d'API, puis renseigner `BREVO_API_KEY` et `EMAIL_FROM` (par exemple `Pépite <compte@mondomaine.fr>`) chez l'hébergeur. La clé ne va jamais dans le dépôt.

## Application iOS

`ios/project.yml` décrit le projet Xcode : l'app `fr.pepite.app` et ses widgets `fr.pepite.app.widget`. Les deux partagent l'App Group `group.fr.pepite.app`, par lequel l'app transmet aux widgets ce qu'ils montrent (valeur de la collection, extension épinglée, hausses et baisses). Avant la première compilation sur un appareil :

1. renseigner `DEVELOPMENT_TEAM` dans `ios/project.yml` (ou dans Xcode, Signing & Capabilities) ;
2. déclarer les deux identifiants et l'App Group dans le compte Apple Developer ;
3. `make ios-project`, puis ouvrir `ios/PriceDex.xcodeproj`.

La CI macOS génère ce projet avec Xcode 26 (exigé par l'App Store), ouvre l'app sur le simulateur (capture jointe au passage), lance les tests de `ios/PriceDexTests` et compile l'app pour un vrai iPhone, sans signature. Elle vérifie aussi le manifeste de confidentialité (`scripts/check-ios-app.py`) et que chaque phrase a sa traduction anglaise (`scripts/check-ios-english.py`).

## Mesurer le scanner sur de vraies photos

`cargo run --release -p pricedex-ffi --example scan_photos -- <dossier>` passe des photos de cartes au moteur de l'app et donne le taux de réussite par situation (pochette, classeur, reflet…), avec sa marge d'erreur. Le mode d'emploi est en tête de `crates/pricedex-ffi/examples/scan_photos.rs`. Il faut environ 300 photos variées pour un chiffre solide. Les photos restent hors du dépôt : elles montrent des illustrations protégées.

## Index visuel du scanner

Le scanner compare la photo à une empreinte de 64 octets par carte, rangée dans `crates/pricedex-vision/data/visual-index.bin` et compilée dans l'app : il marche hors ligne. Une carte absente de cet index ne peut pas être reconnue sur une photo. Avant chaque version, ajouter les nouvelles cartes du catalogue :

```bash
cargo run --release -p pricedex-importer --bin pricedex-visualindex -- --catalog catalogue.db
```

Quand l'image d'une carte a été corrigée ou retirée, passer son identifiant à `--redo` pour refaire ou oublier son empreinte.

`scripts/visual-index/train.py` réapprend tout l'index ; ce n'est utile que pour changer la méthode.

Les cartes allemandes, italiennes, espagnoles et portugaises partagent la fiche de la carte française ou anglaise (même numéro, même produit Cardmarket). Deux fichiers de `crates/pricedex-domain/data`, compilés dans l'app, disent ce qui change d'une langue à l'autre : `foreign-names.tsv` donne le nom imprimé (recherche, import, scanner) et `card-images.tsv` les cartes dont l'image existe dans chaque langue (fiche carte, classeurs). À refaire quand plusieurs extensions sont sorties :

```bash
scripts/card-languages.py android/app/src/main/assets/pricedex-catalog.db
```

### Cartes gradées et produits scellés

Quand la photo montre une carte dans son boîtier, le scanner lit l'étiquette au-dessus d'elle (société, note, numéro de certificat). Une note illisible n'est jamais devinée : l'app la demande. Quand aucune carte n'est reconnue avec certitude, il compare la photo aux boîtes, coffrets et boosters de `sealed-index.bin` et au texte imprimé dessus. Cet index se réapprend quand le catalogue gagne des produits :

```bash
python3 scripts/visual-index/sealed.py catalogue.db dossier-de-travail crates/pricedex-vision/data/sealed-index.bin
```

Mesures faites sur des photos fabriquées à partir d'images du catalogue, avec des étiquettes imitées ; elles restent à confirmer sur de vraies photos :

| Situation | Résultat |
| --- | --- |
| Carte dans un boîtier (77 photos) | bonne carte 76 fois |
| Étiquette (80 photos) | société lue 79 fois, note 70 fois, certificat 79 fois, aucune erreur de note ni de certificat |
| Produit scellé, image seule (233 photos) | bon produit en premier 216 fois |
| Produit scellé, image et texte (110 photos) | bon produit en premier 100 fois, rien de proposé 6 fois |

## Signature de l'APK de publication

Sans clé, `assembleRelease` signe avec la clé de débogage : l'APK s'installe mais ne peut pas mettre à jour une version signée autrement, ni être publié. Pour signer avec la clé de publication, la CI lit quatre secrets GitHub (Settings → Secrets and variables → Actions) :

| Secret | Contenu |
| --- | --- |
| `PRICEDEX_KEYSTORE_BASE64` | le fichier `.jks` encodé : `base64 -w0 release.jks` |
| `PRICEDEX_KEYSTORE_PASSWORD` | mot de passe du keystore |
| `PRICEDEX_KEY_ALIAS` | alias de la clé |
| `PRICEDEX_KEY_PASSWORD` | mot de passe de la clé |

En local, les mêmes noms se passent en variables d'environnement, avec `PRICEDEX_KEYSTORE_PATH` à la place du base64. Le keystore ne doit jamais être versionné (`*.jks` est ignoré par git) ; gardez-en une sauvegarde hors ligne, sa perte empêche toute mise à jour de l'app.

