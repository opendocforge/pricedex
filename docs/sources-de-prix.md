# Sources de prix

Le flux quotidien (`.github/workflows/prices.yml`, binaire `pricedex-pricefeed`) assemble :

| Source | Ce qu'elle apporte | Conditions |
|---|---|---|
| TCGdex | catalogue FR / EN / JP, cotes Cardmarket et TCGplayer des cartes, `idProduct` Cardmarket | API ouverte |
| Guide des prix Cardmarket (fichiers publics) | cotes des produits scellés, historique | fichiers publiés par Cardmarket |
| pokemontcg.io | identifiants qui ouvrent la fiche exacte d'une carte sur Cardmarket | API gratuite, limitée en débit |
| tcgcsv.com | prix TCGplayer des produits scellés | miroir public des prix TCGplayer |

## Cotes aberrantes et cartes mal rattachées

Une seule vente hors norme suffit à fausser la « tendance » publiée par Cardmarket. Le flux la compare
à la médiane des autres prix connus de la carte (moyennes sur 1, 7 et 30 jours, prix le plus bas,
TCGplayer converti en euros). Au-delà d'un écart de 3 (10 quand un seul autre prix est connu), et si l'un
des deux prix atteint 1 €, la médiane remplace la tendance. L'entrée porte alors `"e": true` et l'app
l'affiche comme « estimation ».

Dans quelques extensions, TCGdex donne à une carte le produit Cardmarket d'une autre. Le flux retrouve le
bon produit par l'ordre des numéros, mais ne le retient que si son prix confirme la correspondance.

Les règles et leurs seuils sont dans `crates/pricedex-db/src/feed.rs` (`correct_outliers`) et dans
`pricedex-importer`.

## Extensions sans lien Cardmarket exact

Sur 242 extensions non japonaises, 15 viennent du jeu mobile Pokémon Pocket (cartes numériques, sans
fiche Cardmarket) : elles sont exclues du décompte. Deux liens que les règles automatiques ne trouvaient
pas sont posés à la main (`PTCG_MANUAL_SETS` dans `market_sources.rs`). Les autres (kits du dresseur,
McDonald's 2013 / 2018 / 2019 / 2023 / 2024, Battle Academy, promos de ligue…) n'existent pas sur
pokemontcg.io : l'app propose alors « Chercher sur Cardmarket ».

## Cartes japonaises : pas de source ajoutée (décembre 2026)

Les cartes japonaises gardent la cote Cardmarket quand elle existe ; sinon l'app affiche « Cote non
disponible pour les cartes japonaises » au lieu d'un montant. Aucune source japonaise n'est
branchée, faute de source à la fois gratuite et autorisée pour un flux public :

- **Yuyu-tei, Card Rush, SNKRDUNK** : pas d'API publique, les sites filtrent les robots (Cloudflare,
  blocage des IP de centres de données) et aucun ne publie d'autorisation de reprendre ses prix. Écarté
  sans accord écrit de la boutique.
- **PriceCharting** : API payante ; les données doivent être effacées à la fin de l'abonnement, ce qui
  ne va pas avec un historique publié sur la branche `price-feed`.
- **PokemonPriceTracker** : API payante avec cotes japonaises ; la revente ou la redistribution des
  données brutes est interdite sans accord écrit. Utilisable seulement dans l'app, via le serveur,
  avec un abonnement.

Brancher une source payante demande un abonnement au nom du projet et une clé côté serveur (jamais dans
l'app ni dans le flux public) : c'est une décision du propriétaire du projet.
