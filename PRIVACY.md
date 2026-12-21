# Politique de confidentialité de Pépite

Dernière mise à jour : 21 décembre 2026

Cette politique décrit les données que l'application Pépite (Android et iOS) et son serveur
traitent, pourquoi, et comment les supprimer. Elle est aussi servie par le serveur à l'adresse
`/privacy`.

Responsable du traitement : [nom ou raison sociale à compléter]

Contact : [adresse e-mail de contact à compléter]

## En bref

- Votre collection reste sur votre téléphone, sauf si vous activez la synchronisation cloud.
- Le scanner analyse les images sur l'appareil. Aucune photo n'est envoyée.
- Pas de publicité, pas d'outil de mesure d'audience, pas de revente de données.
- Vous pouvez supprimer votre compte cloud depuis l'application, à tout moment.

## Données gardées sur votre appareil

La collection, les classeurs, les alertes de prix, l'historique des échanges et les réglages sont
enregistrés dans le stockage privé de l'application. Sur Android, ils ne sont pas inclus dans les
sauvegardes automatiques. Sur iOS, ils font partie de la sauvegarde iCloud de l'appareil si vous
l'avez activée. Ils disparaissent quand vous désinstallez l'application.

## Caméra

La caméra sert à lire les cartes et les codes-barres. Les images sont analysées sur le téléphone
par les modules de reconnaissance ML Kit de Google, puis oubliées : elles ne sont ni enregistrées
ni envoyées. Comme indiqué par Google, ML Kit peut transmettre à Google des statistiques
techniques sur son propre fonctionnement (performances, erreurs), sans les images.

## Notifications

Les alertes de prix sont calculées sur le téléphone. Aucune donnée n'est envoyée pour les
déclencher.

## Compte et synchronisation cloud (facultatif)

Si vous créez un compte pour synchroniser plusieurs appareils, le serveur Pépite conserve :

- votre adresse e-mail ;
- une empreinte de votre mot de passe (Argon2) : le mot de passe lui-même n'est jamais conservé ;
- des empreintes de vos jetons de session, valables 90 jours ;
- votre collection : références des cartes et produits, langue, finition, état, gradation,
  quantité, prix d'achat, dates et notes.

Ces données servent uniquement à la synchronisation. Elles sont gardées jusqu'à la suppression du
compte. Le bouton « Supprimer mon compte », dans la synchronisation cloud, efface le compte, la
collection en ligne et toutes les sessions ouvertes. La collection présente sur vos appareils
n'est pas touchée.

Si la connexion avec Google est activée sur le serveur, celui-ci vérifie votre jeton auprès de
Google et n'en garde que l'adresse e-mail.

## Partage public d'une collection

Le partage crée une page publique, accessible à toute personne qui a le lien. Elle contient le
titre et le nom d'affichage que vous choisissez, et pour chaque objet : nom, numéro, langue, état,
quantité, prix et image. Ce partage n'est pas rattaché à votre compte. Pour le faire retirer,
écrivez à l'adresse de contact en indiquant le lien.

## Connexions à d'autres services

- Les cotes sont téléchargées depuis GitHub (raw.githubusercontent.com).
- Les images des cartes viennent de TCGdex (assets.tcgdex.net) et de TCGplayer.
- Les liens « Cardmarket », « eBay » et « Vinted » ouvrent ces sites dans votre navigateur.

Ces services voient votre adresse IP, comme pour toute page web. Ils appliquent leur propre
politique de confidentialité.

## Rapports de plantage

Si l'application se ferme de façon inattendue, un rapport est enregistré sur le téléphone : détail
de l'erreur, version de l'application, modèle et version du système. Sur iOS, ce rapport est
fourni par le service de diagnostic intégré à iOS (MetricKit). Au lancement suivant, vous
choisissez de l'envoyer (par l'application de votre choix) ou de le supprimer. Il ne contient
aucune donnée de collection et n'est jamais envoyé sans votre action.

## Serveur et hébergement

Le serveur est hébergé chez Render ; la base de données chez un hébergeur PostgreSQL. Les adresses
IP des requêtes servent à limiter les tentatives de connexion : elles sont gardées en mémoire
15 minutes au plus, puis oubliées. Les journaux techniques de l'hébergeur peuvent les contenir plus
longtemps, selon sa propre politique.

## Vos droits

Conformément au RGPD, vous pouvez accéder à vos données, les rectifier, les exporter ou les
supprimer. L'application permet l'export CSV de la collection et, dans la synchronisation cloud,
l'export de toutes les données du compte (« Exporter mes données », fichier JSON) et la suppression
du compte. Pour toute autre demande, écrivez à l'adresse de contact. Vous pouvez aussi saisir la CNIL
(www.cnil.fr).

## Enfants

Pépite ne demande pas l'âge et ne vise pas spécialement les enfants. La création d'un compte
cloud est réservée aux personnes de 15 ans ou plus, ou autorisées par un parent.

## Modifications

Toute modification de cette politique sera publiée ici, avec sa date.
