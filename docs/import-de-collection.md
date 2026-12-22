# Importer une collection

« Plus » → « Importer une collection », ou l'accueil tant que la collection est vide. Le code est dans
`crates/pricedex-db/src/collection_import.rs`, le même pour Android et iPhone.

## Ce qui est lu

- CSV et texte : virgule, point-virgule, tabulation ou `|`, en UTF-8, UTF-16 ou Windows-1252 ;
- Excel (`.xlsx`, `.xls`, `.xlsb`) et OpenDocument (`.ods`) : la première feuille qui contient des colonnes reconnues ;
- la sauvegarde CSV de Pépite, rendue à l'identique.

Les colonnes sont reconnues par leur titre, en français ou en anglais (`TITLES`). Une colonne de cote
(« Market Price ») est ignorée : ce n'est pas le prix payé. Les fichiers à une colonne par version (« Normale »,
« Reverse ») donnent un exemplaire par case remplie.

## Comment une ligne trouve sa carte

1. L'identifiant, s'il y en a un : Pépite, Cardmarket (`idProduct`) ou TCGplayer.
2. L'extension (nom, code ou sigle officiel), le numéro et le nom, qui doivent concorder.
3. Sans extension connue : le numéro, le total (« /165 ») et le nom exact.

Quand ces indices ne désignent pas une seule carte, la ligne est « à vérifier » et l'utilisateur choisit parmi
huit cartes au plus. Rien n'est enregistré avant sa confirmation, et tout l'est d'un coup ou pas du tout.

Mesuré sur 22 000 lignes tirées du catalogue et des listes de produits TCGplayer : 8 lignes données pour sûres ne
désignaient pas la carte attendue, toutes sur des cartes que TCGplayer vend sous deux fiches.

| Fichier | Lignes sûres |
| --- | --- |
| TCGplayer, anglais (nom, extension, numéro) | 97 % |
| TCGplayer, japonais | 99,8 % |
| Tableur français (nom, extension, numéro sans total) | 96 % |
| Nom et numéro complet, sans extension | 75 % |
| Nom et extension, sans numéro | 61 % |

Les formats de PokéCardex, PokéItem, Collectr et Dex ne sont pas documentés : leurs titres de colonnes probables
sont prévus, mais aucun vrai fichier exporté par ces applications n'a encore été essayé.

## Autres noms des extensions

`crates/pricedex-db/data/set_aliases.tsv` donne le sigle officiel (« MEW ») et le nom TCGplayer de chaque extension.
Il vient des listes publiques de TCGCSV, rapprochées du catalogue par numéro de produit. Une extension absente de ce
fichier reste reconnue par ses noms français et anglais et par son code.
