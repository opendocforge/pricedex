# Sources de prix

Le flux quotidien (`.github/workflows/prices.yml`, binaire `pricedex-pricefeed`) assemble :

| Source | Ce qu'elle apporte | Conditions |
|---|---|---|
| TCGdex | catalogue FR / EN / JP, prix TCGplayer des cartes, `idProduct` Cardmarket | API ouverte |
| Guide des prix Cardmarket (fichiers publics) | cotes du jour des cartes et des scellés, historique | fichiers publiés par Cardmarket |
| Listes de produits Cardmarket (fichiers publics) | scellés que TCGplayer n'a pas, versions Poké Ball, Master Ball et Prize Pack, cartes en chinois simplifié et leurs cotes | fichiers publiés par Cardmarket |
| tcgcsv.com | prix TCGplayer des scellés et des cartes absents de Cardmarket | miroir public des prix TCGplayer : une copie par jour, requêtes espacées, jamais depuis l'app |

## Cotes aberrantes et cartes mal rattachées

Les prix fictifs que des vendeurs affichent pour ne pas vendre (« 9 999,99 », « 999,00 ») sont retirés, sauf si un autre prix du même produit les confirme à un facteur trois près.

Une seule vente hors norme suffit à fausser la « tendance » publiée par Cardmarket. Le flux la compare
à la médiane des autres prix connus de la carte (moyennes sur 1, 7 et 30 jours, prix le plus bas,
TCGplayer converti en euros). Au-delà d'un écart de 3 (10 quand un seul autre prix est connu), et si l'un
des deux prix atteint 1 €, la médiane remplace la tendance. L'entrée porte alors `"e": true` et l'app
l'affiche comme « estimation ».

Dans quelques extensions, TCGdex donne à une carte le produit Cardmarket d'une autre. Le flux retrouve le
bon produit par l'ordre des numéros, mais ne le retient que si son prix confirme la correspondance.

Les règles et leurs seuils sont dans `crates/pricedex-db/src/feed.rs` (`correct_outliers`) et dans
`pricedex-importer`.

## Versions d'une carte (reverse, 1re édition, Poké Ball…)

L'app ne propose que les versions réellement imprimées, chacune avec un prix relevé : aucun coefficient.

- La cote principale est celle de la version du catalogue (`t`), la reverse vient de Cardmarket (`rt`).
- La liste des autres versions vient de TCGplayer : ses sous-types (« Reverse Holofoil », « 1st Edition »…) et
  ses fiches séparées pour les motifs (« Poke Ball Pattern », « Master Ball Pattern », « Mirror Foil »…). Le
  champ `x` du flux donne, pour chaque version, son prix américain en centimes de dollar ; 0 = imprimée mais
  aucune vente connue, `{}` = une seule version, champ absent = on ne sait pas.
- Le champ `y` donne la cote Cardmarket, en centimes d'euro, des versions qu'on sait y retrouver. L'app la
  prend d'abord ; sinon elle convertit le prix américain et le signale « É.-U. ».
- Une reverse japonaise que le catalogue range déjà comme une carte à part n'est pas répétée ici.

Sur Cardmarket, les reverses à motif d'une extension sont dans une seconde extension, sous le nom de la carte
simple et sans dire quel motif porte chaque fiche (table `PATTERN_EXPANSIONS`, à compléter quand une nouvelle
extension en a). Ce sont les prix qui les départagent :

- Poké Ball ou Master Ball : la Master Ball est la plus chère des deux. Vérifié sur 606 cartes : l'écart médian
  avec le marché américain est de 3 %.
- Symbole Énergie ou Ball : les deux valent souvent presque la même chose, et prennent alors la même cote ; si
  l'écart est net, l'ordre est celui des prix américains ; s'il ne se lit pas là-bas, la version garde son
  prix américain.
- « Battle Region » et « Incandescent Arcana » n'ont que des reverses Poké Ball : c'est la colonne « reverse »
  de la fiche.

Les cartes « Prize Pack » (réimpressions au logo « Play! Pokémon ») sont reliées à la fiche de leur série : la
carte d'origine, retrouvée par son numéro et son nom, donne le nom exact de la fiche. Une carte présente dans
plusieurs séries prend la première, rien n'indiquant sa série sur la carte. Les énergies de base et les cartes
dont deux tirages portent le même nom gardent leur prix américain.

Les règles sont dans `crates/pricedex-importer/src/versions.rs` et `cardmarket_versions.rs`.

## Niveau de confiance

Chaque cote d'au moins 0,50 € porte un niveau, montré par trois barres à côté du prix. Il vient des prix que le
flux publie déjà (`crates/pricedex-domain/src/price_confidence.rs`) :

- fiable : la tendance et les ventes des 7 et 30 derniers jours tiennent dans 25 %, l'annonce la moins chère
  n'est pas plus de 2,5 fois sous la cote, et le marché américain est du même ordre ;
- correcte : les prix s'accordent à 50 % près, ou seules les annonces sont connues ;
- fragile : ventes ou annonces contradictoires, cote reconstituée, prix américain converti ou simple annonce.

`pricedex-accuracy` mesure ce que vaut ce niveau : il compare la cote d'un jour aux ventes apparues ensuite dans
les guides Cardmarket des jours suivants. Mesure du 19 au 23 décembre 2026, sur 7 636 cartes d'au moins 2 € :

| Niveau | Cartes | Écart médian avec les ventes suivantes |
| --- | --- | --- |
| fiable | 2 086 | 12 % |
| correcte | 2 904 | 22 % |
| fragile | 2 646 | 54 % |

À refaire sur une période plus longue quand le flux aura plus d'historique, et avant de changer un seuil.

## Précision des prix

Chaque jour, le flux compare les cotes de la veille aux ventes que Cardmarket a publiées depuis
(`crates/pricedex-db/src/accuracy.rs`). Seules comptent les cartes à 2 € et plus restées sur la même fiche, dont
la moyenne des ventes du jour a changé. `accuracy.json`, sur la branche `price-feed`, garde trente jours de
comparaisons : pour chaque niveau de confiance, le nombre de cotes à moins de 1 %, 2 %… des ventes. Le résumé
(champ `accuracy` de `prices.json`) est ce que montre l'app dans Plus, « Précision des prix ».

- L'écart médian est arrondi au pour cent supérieur : « à moins de 23 % » reste vrai.
- Il majore celui d'une carte en bon état : les moyennes de Cardmarket mélangent états et langues. Un chiffre
  propre aux cartes françaises demande une source qui sépare les langues.
- Les scellés n'y sont pas : Cardmarket ne publie pas leurs ventes.

Essayé le 23 décembre 2026 : prendre la moyenne sur 7 ou 30 jours, ou la médiane des trois, à la place de la
tendance ne gagne qu'un à deux points. La cote reste donc la tendance Cardmarket.

## Prix du jour

TCGdex dit à quelle fiche Cardmarket correspond une carte, mais recopie ses prix avec parfois un jour de retard :
le 23 décembre 2026, neuf cartes sur dix dont le prix avait bougé affichaient encore celui du 22. Les prix
viennent donc du guide du jour que Cardmarket publie ; ceux de TCGdex ne servent que pour une fiche sans vente
dans ce guide.

## Historique depuis février 2024 (marché américain)

Cardmarket ne publie que les prix du jour : la courbe européenne commence le jour où le flux l'a relevée
(21 décembre 2026) et s'allonge chaque jour. tcgcsv.com garde en revanche une archive par jour des prix
TCGplayer depuis le 8 février 2024.

`pricedex-ushistory` lit une archive par semaine et écrit `us/<extension>.json` sur la branche `price-feed`
(même format que `history/`, série `u` en centimes de dollar) : prix des ventes de la version du catalogue,
jamais une annonce. La première exécution lit environ 150 archives, espacées de deux secondes ; les suivantes
en ajoutent une par semaine. Un relevé isolé, trois fois au-dessus ou au-dessous de ses deux voisins, est
effacé. L'app montre ces prix à part, sous « États-Unis », convertis au taux du jour.

Pour les relire en entier (cartes rattachées depuis à une fiche TCGplayer) : lancer le workflow avec
« rebuild_us_history ».

## Scellés jamais vendus

Sans vente connue, TCGplayer ne donne que des annonces. Une annonce seule n'est pas une cote (une caisse de
boosters à 188 888,88 $) ; s'il y en a plusieurs, la moins chère sert de prix, et seulement si Cardmarket ne
cote pas le produit. La valeur figée du catalogue n'est plus reprise au-delà de 1 000 €.

## Scellés reliés à Cardmarket

`match_sealed` (`cardmarket_sealed.rs`) relie un scellé à son produit Cardmarket. Les deux marchés ne nomment
pas les produits pareil (« Destined Rivals: Togekiss Premium Checklane Blister », « Destined Rivals Single Pack
Blister [Togekiss] ») : on compare à part le contenant, le nombre de boosters et le sujet, entre produits de
la même extension. Ce sont les cartes déjà reliées qui disent quelle extension se cache derrière un numéro.

- Un mot de trop peut désigner un autre produit : « 30th Celebration » n'est pas « Celebrations », « Costco »
  est une édition à part, un carton « 24 Sleeved Booster » en contient 24 quand celui de TCGplayer en
  contient 144. Dans le doute, le scellé garde son prix américain.
- Une extension n'a qu'un display et qu'un booster ordinaires de chaque côté : c'est le même produit, quelle
  que soit la traduction du nom japonais.
- Une cote ne compte que si un autre prix la confirme, à un facteur 3 près. Un display ancien se vend une fois
  par an, et sa tendance peut valoir 0,02 € : la moyenne des ventes la remplace, marquée « estimation », et
  sinon le scellé n'a pas de cote.

Les produits que seul Cardmarket vend entrent au catalogue : voir `docs/catalogue.md`.

## Lien vers la fiche Cardmarket

L'adresse de chaque carte est gardée dans `crates/pricedex-importer/data/cardmarket_links.tsv` et part dans le
flux (champ `c`) ; l'app l'ouvre directement. `scripts/cardmarket-links.py` l'a relevée en suivant les
redirections de pokemontcg.io, dont le service ferme le 1er mars 2027.

Une adresse n'est gardée que si elle finit par le numéro de la carte, ou si elle n'est que son nom et que ce
nom est unique dans l'extension. Sans adresse (kits du dresseur, promos de
ligue, extensions récentes, japonaises…), l'app propose « Chercher sur Cardmarket ». Le lien par numéro de
produit (`?idProduct=…`) est bloqué par Cardmarket : ne pas s'en servir.

## Cartes que TCGdex ne cote pas (japonaises, anciennes extensions, promos)

TCGdex ne donne aucune cote pour les cartes japonaises et pour une partie des cartes françaises et
anglaises. Le générateur du flux les rattache lui-même, chaque jour, à leur fiche Cardmarket :

1. **Extension** : `crates/pricedex-importer/data/cardmarket_expansions.tsv` associe chaque extension du
   catalogue à une extension Cardmarket (`idExpansion`), ou à plusieurs. Le fichier est relu à la main ; un scellé du même
   `idExpansion` donne le nom de l'extension. Une extension absente du fichier est rattachée d'office si une
   seule extension Cardmarket lui ressemble nettement ; le journal du flux dit alors « à relire ».
2. **Carte** : même nom (en anglais, celui de TCGplayer quand le catalogue n'a que le nom japonais) et même
   place dans l'extension (`card_match.rs`). Les versions miroir reprennent les colonnes « reverse » de la
   fiche. `data/cardmarket_cards.tsv` fixe les quelques cartes que Cardmarket range dans l'autre ordre.
3. **Prix** : la tendance et les moyennes de Cardmarket. Une fiche sans aucune vente n'a pas de cote : elle ne
   porte qu'une annonce, parfois à 95 000 €.
4. **À défaut**, le prix de marché américain (ventes TCGplayer, copie publique tcgcsv.com), converti en euros
   et affiché comme tel (« TCGplayer, États-Unis »).

Les cartes sans numéro (extensions japonaises de 2006-2008, `docs/catalogue.md`) se rattachent par leur nom
seul. Plusieurs cartes du même nom restent sans lien, sauf si leur nom dit leur place dans le deck.

Relevé du 22 décembre 2026 : 29 388 cartes de plus cotées sur Cardmarket, 4 812 au prix américain. Il reste
environ 1 600 cartes sans aucun prix, hors cartes numériques Pokémon Pocket.

Pour une nouvelle extension : `cargo run -p pricedex-importer --example match_expansions` (mode d'emploi en
tête du fichier) propose les rattachements à relire.

### Sources japonaises écartées (décembre 2026)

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
