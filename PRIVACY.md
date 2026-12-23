# Politique de confidentialité de Pépite

Dernière mise à jour : 23 décembre 2026

Cette politique décrit les données que l'application Pépite (Android et iOS) et son serveur
traitent, pourquoi, et comment les supprimer. Elle est aussi servie par le serveur à l'adresse
`/privacy`.

Responsable du traitement : [nom ou raison sociale à compléter]

Contact : [adresse e-mail de contact à compléter]

## En bref

- Votre collection reste sur votre téléphone, sauf si vous activez la synchronisation cloud.
- Le scanner analyse les images sur l'appareil. Aucune photo n'est envoyée.
- Pas de publicité, pas d'outil de mesure d'audience, pas de revente de données.
- Vous pouvez supprimer votre compte cloud à tout moment, depuis l'application ou depuis la page
  web [/account/delete](/account/delete).

## Données gardées sur votre appareil

La collection, les classeurs, les alertes de prix, l'historique des échanges et les réglages sont
enregistrés dans le stockage privé de l'application. Ils disparaissent quand vous la désinstallez.

La sauvegarde de votre téléphone, si vous l'avez activée, les garde pour les retrouver après une
réinstallation ou sur un nouvel appareil :

- sur Android, une copie de la collection, des classeurs, des alertes et des échanges part dans la
  sauvegarde de votre compte Google. Le compte cloud Pépite et ses jetons n'en font pas partie ;
- sur iOS, ces données font partie de la sauvegarde iCloud de l'appareil.

Pépite n'a pas accès à ces sauvegardes. Vous les gérez dans les réglages du téléphone.

## Caméra

La caméra sert à lire les cartes et les codes-barres. Les images sont analysées sur le téléphone
par les modules de reconnaissance ML Kit de Google, puis oubliées : elles ne sont ni enregistrées
ni envoyées. Comme indiqué par Google, ML Kit peut transmettre à Google des statistiques
techniques sur son propre fonctionnement (performances, erreurs), sans les images.

## Notifications

Les alertes de prix sont calculées sur le téléphone, qui télécharge les cotes de temps en temps
même quand l'application est fermée. Aucune donnée n'est envoyée pour les déclencher.

## Compte et synchronisation cloud (facultatif)

Si vous créez un compte pour synchroniser plusieurs appareils, le serveur Pépite conserve :

- votre adresse e-mail, et si elle a été vérifiée ;
- une empreinte de votre mot de passe (Argon2) : le mot de passe lui-même n'est jamais conservé ;
- des empreintes de vos jetons de session, valables 90 jours ;
- votre collection : références des cartes et produits, langue, finition, état, gradation,
  quantité, prix d'achat, dates et notes.

Ces données servent uniquement à la synchronisation. Elles sont gardées jusqu'à la suppression du
compte. Pour le supprimer :

- dans l'application : synchronisation cloud, puis « Supprimer mon compte » ;
- sans l'application : page [/account/delete](/account/delete) de ce serveur, avec l'adresse et le
  mot de passe du compte.

Le compte, la collection en ligne et toutes les sessions ouvertes sont effacés aussitôt. La
collection présente sur vos appareils n'est pas touchée.

L'adresse e-mail sert aussi à vous envoyer deux sortes de messages, et aucun autre : un lien pour
vérifier l'adresse et un lien pour choisir un nouveau mot de passe. Ils sont envoyés par le
service Brevo (France), qui reçoit pour cela l'adresse et le contenu du message.

Si la connexion avec Google est activée sur le serveur, celui-ci vérifie votre jeton auprès de
Google et n'en garde que l'adresse e-mail.

## Partage public d'une collection

Le partage crée une page publique, accessible à toute personne qui a le lien. Elle contient le
titre et le nom d'affichage que vous choisissez, et pour chaque objet : nom, numéro, langue, état,
quantité, prix et image. Ce partage n'est pas rattaché à votre compte. Pour le faire retirer,
écrivez à l'adresse de contact en indiquant le lien.

## Signaler une erreur de prix

Quand vous signalez un prix faux, l'application envoie au serveur Pépite : la carte ou le produit, le
prix affiché, sa source et sa date, le motif choisi, le prix attendu et la remarque si vous les
remplissez, et la version de l'application. Votre nom, votre compte et votre collection n'en font pas
partie : évitez d'écrire des informations personnelles dans la remarque.

Ces signalements servent à corriger les prix. Ils sont effacés une fois traités, et au plus tard au
bout d'un an. Si le serveur ne répond pas, le signalement attend sur le téléphone et repart plus tard.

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
IP des requêtes servent à limiter les tentatives de connexion et les envois en masse : elles sont
gardées en mémoire quelque temps (quinze minutes pour les connexions, une heure pour les signalements
de prix), sans être enregistrées. Les journaux techniques de l'hébergeur peuvent les contenir plus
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
