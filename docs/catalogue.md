# Mise à jour du catalogue

L'app est livrée avec un catalogue complet (`pricedex-catalog.db`). Les nouvelles extensions n'attendent pas
la version suivante de l'app : chaque jour, le travail `.github/workflows/prices.yml` publie sur la branche
`price-feed`, à côté des prix :

- `catalog.json` : la révision du catalogue (une ligne) ;
- `catalog-update.json` : tout ce qui a changé depuis le catalogue livré (environ 200 Ko compressés).

À chaque synchronisation des prix, l'app lit `catalog.json`. Si la révision a changé, elle télécharge la mise
à jour, l'applique en une transaction, puis demande les prix : les nouvelles cartes sont cotées tout de suite.
Une mise à jour se suffit à elle-même ; en sauter plusieurs ne change rien.

## Ce qu'elle contient

Format et application : `crates/pricedex-db/src/catalog_update.rs`.

- les extensions, cartes et scellés nouveaux ou corrigés (noms, numéros, raretés, images) ;
- l'empreinte de chaque nouvelle carte, pour que le scanner la reconnaisse ;
- les doublons retirés, avec la carte ou l'extension qui les remplace. La collection, les souhaits, les
  alertes, les ventes et les classeurs suivent ; une sauvegarde ou un autre appareil qui connaît encore
  l'ancien identifiant est converti à l'arrivée (table `catalog_aliases`) ;
- les cartes vendues à l'unité qui étaient rangées parmi les scellés (`moved_sealed`) : la fiche de scellé
  disparaît et la collection suit vers la carte. Les versions de l'app antérieures à 0.16.0 ignorent ce champ.
  Un scellé peut aussi y en remplacer un autre (à partir de 0.17.0).

## D'où elle vient

`pricedex-catalogupdate` part du catalogue livré, y applique la mise à jour de la veille, puis :

1. relit chez TCGdex les extensions absentes, incomplètes ou parues il y a moins de 180 jours ;
2. lit les extensions japonaises, les raretés et les scellés de TCGplayer (copie publique tcgcsv.com, une
   fois par jour, partagée avec le flux de prix) ;
3. fusionne les extensions japonaises présentes deux fois, sous le nom de TCGdex et sous celui de TCGplayer ;
4. corrige les cartes livrées avec l'image d'une autre (liste dans `crates/pricedex-importer/data/card_images.tsv`) et passe
   chez Scrydex les images de pokemontcg.io, dont le service ferme le 1er mars 2027 ;
5. ajoute les cartes sans numéro et les cartes Jumbo (section suivante) ;
6. ajoute les scellés que seul Cardmarket vend, et corrige ceux du catalogue livré (section « Scellés ») ;
7. traduit les noms japonais à partir des cartes déjà traduites du catalogue ;
8. télécharge l'image des nouvelles cartes le temps d'en calculer l'empreinte (elle n'est pas gardée).

Une mise à jour plus petite que la précédente de plus de 10 % est refusée. En cas d'échec, celle de la veille
reste en ligne et les prix sont publiés quand même, avec un avertissement dans le journal.

Pour tout recalculer sans repartir de la veille : lancer le travail à la main avec `rebuild_catalog`.

## Cartes sans numéro et cartes Jumbo

Code : `crates/pricedex-importer/src/catalog_builder/loose_cards.rs`. Tout vient de TCGplayer.

- **Anciennes extensions japonaises** (Diamond & Pearl 2006-2008, distributeurs, City Gym, promos) : aucune
  carte n'y porte de numéro. Le numéro reste vide au catalogue et l'app ne l'affiche pas.
- **Énergies de base sans numéro** d'une extension numérotée : réunies dans « Énergies sans numéro », avec
  leur extension d'origine entre parenthèses. Dans l'extension, elles fausseraient le total de cartes.
- **Cartes Jumbo** (`pkmn-jumbo`) : nom français, espèce et illustrateur viennent de la carte d'origine (même
  nom, même numéro) ; « (Jumbo) » suit le nom. Cardmarket n'a pas d'extension Jumbo : leur prix est celui du
  marché américain.

Jumbo, énergies et première impression japonaise de 1996 reprennent l'illustration d'autres cartes. Elles
n'ont donc pas d'empreinte : le scanner propose la carte d'origine, et celles-ci s'ajoutent par la recherche.

Un produit TCGplayer est une carte s'il a une rareté ; un scellé n'en a pas.

## Scellés

Cardmarket vend un millier de produits que TCGplayer n'a pas : displays de 18 boosters, tins européennes,
planches japonaises… Ils entrent au catalogue avec le numéro de leur fiche (`pkmn-sealed-cm271439`).

- Seuls les produits dont le prix tient debout, et qui ne ressemblent à aucun scellé du catalogue.
- Pas avant 30 jours : TCGplayer a souvent le même produit quelques jours plus tard. S'il l'ajoute après,
  sa fiche (image, code-barres) prend la suite et la collection suit.
- Pas les produits chinois, coréens, indonésiens et thaïs, que Cardmarket ne signale pas toujours : une
  extension récente sans carte « code en ligne » et sans carte de notre catalogue est écartée.
- La catégorie des scellés du catalogue livré est relue d'après leur nom (« Booster Pack » était rangé parmi
  les « Tins »), et les noms français fautifs sont réparés.

## Cartes coréennes et chinoises

Elles ne sont pas dans le catalogue livré : l'utilisateur les ajoute, langue par langue, depuis Collection
(« Autres langues »). Le même travail quotidien publie dans `languages/`, sur la branche `price-feed` :

- `packs.json` : le sommaire, avec la révision de chaque langue et son nombre de cartes ;
- `pack-kr.json`, `pack-tw.json`, `pack-cn.json` : extensions, cartes et scellés de la langue ;
- `prices-cn.json` : cotes en euros des cartes en chinois simplifié ;
- `LICENSE-PTCG-database.txt` : la licence du catalogue libre, qui doit accompagner ses données.

À chaque synchronisation, l'app met à jour les langues installées dont la révision a changé. Elle installe
aussi une langue que la collection contient déjà (sauvegarde restaurée, autre appareil). Retirer une langue
garde les cartes de la collection, des souhaits et des alertes.

| Langue | Source | Cote |
|---|---|---|
| Coréen, chinois traditionnel | [PTCG-database](https://github.com/type-null/PTCG-database) (licence MIT) | aucune ; celle de la carte japonaise de même dessin sert de repère et ne compte pas dans le total |
| Chinois simplifié | listes publiques de Cardmarket | Cardmarket ; ni numéro ni image |

Code : `crates/pricedex-importer/src/asian_cards.rs` et `chinese_cards.rs`, programme `pricedex-langpacks`,
format `crates/pricedex-db/src/language_packs.rs`. Une source en panne, ou qui rend 10 % de cartes en moins,
laisse le fichier de la veille en place.

Le nom français vient de l'espèce ou de la carte japonaise. Quand une extension ou un Dresseur n'a pas de nom,
le journal du travail le signale ; il s'ajoute à la main dans `crates/pricedex-importer/data/` :

- `asian_sets.tsv` : noms des extensions coréennes et taïwanaises ;
- `asian_trainers.tsv` : noms des Dresseurs, Objets et Énergies ;
- `chinese_sets.tsv` : extensions en chinois simplifié que Cardmarket ne nomme pas.

```bash
scripts/fetch-open-cards.sh /tmp/open-cards
cargo run --release -p pricedex-importer --bin pricedex-langpacks -- \
  --catalog /tmp/catalog.db --source /tmp/open-cards --cardmarket-dir /tmp/cardmarket --out /tmp/languages
```

## Essayer sur sa machine

```bash
scripts/fetch-catalog.sh --out /tmp/catalog.db
cargo run --release -p pricedex-importer --bin pricedex-catalogupdate -- \
  --catalog /tmp/catalog.db --tcgcsv-dir /tmp/tcgcsv --cardmarket-dir /tmp/cardmarket \
  --previous-feed prices.json --out /tmp/catalog-update.json
```

`prices.json` est le flux de la veille (branche `price-feed`) : il dit quelle carte correspond à quelle fiche
Cardmarket. Le catalogue passé en paramètre est modifié sur place : travailler sur une copie.
