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
  l'ancien identifiant est converti à l'arrivée (table `catalog_aliases`).

## D'où elle vient

`pricedex-catalogupdate` part du catalogue livré, y applique la mise à jour de la veille, puis :

1. relit chez TCGdex les extensions absentes, incomplètes ou parues il y a moins de 180 jours ;
2. lit les extensions japonaises, les raretés et les scellés de TCGplayer (copie publique tcgcsv.com, une
   fois par jour, partagée avec le flux de prix) ;
3. fusionne les extensions japonaises présentes deux fois, sous le nom de TCGdex et sous celui de TCGplayer ;
4. corrige les cartes livrées avec l'image d'une autre (liste dans `crates/pricedex-importer/data/card_images.tsv`) et passe
   chez Scrydex les images de pokemontcg.io, dont le service ferme le 1er mars 2027 ;
5. traduit les noms japonais à partir des cartes déjà traduites du catalogue ;
6. télécharge l'image des nouvelles cartes le temps d'en calculer l'empreinte (elle n'est pas gardée).

Une mise à jour plus petite que la précédente de plus de 10 % est refusée. En cas d'échec, celle de la veille
reste en ligne et les prix sont publiés quand même, avec un avertissement dans le journal.

Pour tout recalculer sans repartir de la veille : lancer le travail à la main avec `rebuild_catalog`.

## Essayer sur sa machine

```bash
scripts/fetch-catalog.sh --out /tmp/catalog.db
cargo run --release -p pricedex-importer --bin pricedex-catalogupdate -- \
  --catalog /tmp/catalog.db --tcgcsv-dir /tmp/tcgcsv --out /tmp/catalog-update.json
```

Le catalogue passé en paramètre est modifié sur place : travailler sur une copie.
