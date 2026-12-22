# Fiches des stores

Textes prêts à coller dans la Play Console et App Store Connect. La disposition des fichiers suit
celle de fastlane (`supply` pour Google Play, `deliver` pour l'App Store), pour pouvoir les envoyer
plus tard depuis la CI sans les recopier.

| Fichier | Limite |
| --- | --- |
| `play/*/title.txt` | 30 caractères |
| `play/*/short_description.txt` | 80 caractères |
| `play/*/full_description.txt` | 4 000 caractères |
| `app-store/*/name.txt`, `subtitle.txt` | 30 caractères chacun |
| `app-store/*/keywords.txt` | 100 caractères, séparés par des virgules |
| `app-store/*/promotional_text.txt` | 170 caractères |
| `app-store/*/description.txt` | 4 000 caractères |

`scripts/check-store-texts.sh` vérifie ces limites.

## Marques : règles suivies

Les stores refusent souvent les apps qui laissent croire à un lien avec Nintendo, Creatures,
GAME FREAK ou The Pokémon Company. Ces textes s'en tiennent donc à un usage descriptif :

- « Pokémon » n'apparaît ni dans le nom, ni dans le sous-titre, ni dans l'icône. Il n'est employé
  que pour dire de quelles cartes il s'agit (« cartes Pokémon »), et jamais dans les mots-clés
  App Store, où Apple le refuse pour une app non officielle.
- Pas de « Pokédex », de Poké Ball, de logo officiel ni de personnage dans l'icône et les visuels.
- Chaque description se termine par la mention d'indépendance, aussi affichée dans l'app (menu Plus)
  et sur les pages web du serveur.
- Captures d'écran : préférer des cartes floutées ou des photos de ses propres cartes, plutôt que
  les visuels officiels en grand.
- Pas de « gratuit » dans le nom, le sous-titre ni la description courte : Apple et Google refusent les
  mentions de prix à ces endroits. La description longue peut le dire.
- Les nombres de cartes et de scellés viennent du catalogue : les vérifier avant chaque envoi.
- Les noms de concurrents (PokéItem, PokéCardex) ne figurent que dans l'app, pour l'import de leurs
  fichiers CSV, jamais dans les fiches.

## Adresses à renseigner

- Politique de confidentialité : `https://pricedex-api-1iqs.onrender.com/privacy` (en ligne une fois
  le serveur redéployé).
- Suppression du compte, demandée par Google Play dans « Sécurité des données » :
  `https://pricedex-api-1iqs.onrender.com/account/delete` (même condition).
- Contact : une adresse e-mail dédiée au support, à créer.
