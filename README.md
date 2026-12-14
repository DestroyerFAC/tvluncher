# TV Luncher

Un lanceur (launcher) Android TV minimaliste, pensé pour le **Player TV de Free**,
dans l'esprit de l'interface Apple TV : un fond d'écran, l'heure, une rangée
d'applications, et rien d'autre.

Aucune publicité, aucun bandeau sponsorisé, aucune analyse, aucun traceur.

## Ce que ça fait

- **Style Galerie** (par défaut) : une image libre de droits en plein écran,
  renouvelée chaque jour, avec son cartel (auteur, licence, titre) : tableaux du
  domaine public, photos de nature ou d'espace, ou un mélange des trois. Grande
  horloge, date et météo en haut à gauche ; panneau rapide en haut à droite
  (fond, horloge, météo, noms des apps, œuvre suivante, écran de veille,
  actualiser, « œuvre seule », volume). Le style **Classique** garde un fond
  d'écran fixe.
- **Toutes les applications sous le dock**, comme sur tvOS : la première rangée
  de la grille dépasse sous le dock ; flèche bas, l'écran glisse vers le haut et
  la grille le remplit, flèche haut depuis la première rangée pour revenir.
- **Profils** (« Qui regarde ? », pastille *Profil* du panneau) : chacun a son
  nom, sa couleur, son dock et ses applications visibles. Appui long ou touche
  Menu sur un profil pour choisir ses applications, le renommer ou le supprimer.
- **Une rangée de favoris** en plein écran, tuiles 16:9 qui utilisent la bannière
  officielle de chaque application TV. La tuile sélectionnée grossit, se soulève
  et reste centrée pendant que la rangée défile dessous.
- **Toutes les applications**, y compris celles installées manuellement qui ne
  déclarent que `CATEGORY_LAUNCHER` et restent donc invisibles dans le lanceur
  d'origine.
- **Bandeau heure / date / météo** optionnel, façon Apple TV.
- **Fonds d'écran vectoriels** intégrés (ou votre propre image).
- **Écran de veille galerie** : diaporama des tableaux et photos déjà téléchargés,
  fondu enchaîné toutes les 90 s, léger mouvement, heure et cartel.
- **« Qui regarde ? » au démarrage** et à la sortie de veille (avec au moins deux
  profils ; désactivable dans les réglages).
- **Mode déplacement** dans le dock : appui long → Déplacer, puis ◀ ▶.
- **Météo sur 5 jours** depuis la pastille Météo.
- **Recherche instantanée** (bouton loupe ou touche Recherche) : clavier sur une
  ligne, résultats dès la première lettre, sans tenir compte des accents.
- **Couleurs assorties** : le dock et le panneau prennent une teinte tirée de
  l'image de fond.
- **Mode nuit** (21 h – 7 h) : fond et interface assombris ; désactivable.
- **Feu de cheminée** : un vrai feu filmé, *Valley Forge Yule Log* (National
  Park Service, domaine public), lu depuis Wikimedia Commons avec son vrai
  crépitement ; dix minutes sont gardées en cache puis tournent en boucle sans
  plus rien télécharger. Hors connexion, un feu de secours prend le relais :
  une boucle de 16 s sans raccord rendue par `scripts/fire/fire.py`, avec un
  crépitement synthétisé en direct (`scripts/fire/crackle.py` en est le
  prototype). Le feu continue dans l'écran de veille. Du 1er décembre au 6 janvier, l'accueil l'allume automatiquement puis
  revient au fond d'avant. Le son se coupe dans les réglages.
- **Noël** : source *Noël* (trois dessins intégrés — nuit enneigée, guirlandes,
  sapin — et des photos libres de Wikimedia Commons) et neige animée,
  désactivable ; jamais de neige devant le feu. Les dessins sont générés par
  `scripts/xmas_wallpapers.py`.
- **Gestion des applications** : favoris, masquage, infos système, désinstallation.

## Installation

Le dépôt ne contient pas d'APK. Deux façons d'en obtenir un :

**A. Directement sur la box, sans ordinateur.** Installez l'application
*Downloader* depuis le Play Store de la box, autorisez-la à installer des
applications, puis saisissez :

```
github.com/DestroyerFAC/tvluncher/releases/latest/download/tvluncher.apk
```

Ce lien sert toujours la dernière version construite par GitHub Actions.
Une fois installée, l'application vérifie elle-même ce lien (au plus toutes les
6 h, ou via Réglages → Rechercher une mise à jour) et propose la mise à jour :
un clic suffit, Android demande seulement de confirmer l'installation. Les
versions sont signées avec la clé `app/sideload.keystore` du dépôt, donc une
mise à jour s'installe par-dessus la précédente. Cette clé est publique : elle
garantit la continuité des mises à jour, pas l'identité de l'auteur.

**B. En local**, avec le SDK Android (ou Android Studio) :

```bash
./gradlew assembleRelease
```

Puis, la box étant en mode débogage :

```bash
./scripts/install.sh 192.168.1.42   # l'IP de votre Player
```

Le détail (activation du débogage, attribution du rôle « écran d'accueil »,
récupération en cas de problème) est dans **[docs/INSTALLATION.md](docs/INSTALLATION.md)**.

## Bouton Accueil de la télécommande (Player Free)

Sur le Player Free, Android TV ne laisse pas choisir l'écran d'accueil : le
bouton Accueil reste lié au lanceur d'origine. Sans ordinateur, activez le
service fourni : **Paramètres → Préférences de l'appareil → Accessibilité →
TV Luncher : bouton Accueil → Activer**. Un appui sur Accueil ouvre TV Luncher ; et si le lanceur d'origine passe malgré tout au
premier plan, TV Luncher s'affiche à sa place. Le service intercepte la touche
Accueil (et seulement elle : les autres touches passent sans être lues) ; il ne
voit jamais le contenu de l'écran.

Avec un ordinateur, `./scripts/tv-tune.sh` désactive le lanceur d'origine et
rend ce service inutile.

## Supprimer les publicités

Le lanceur lui-même n'affiche rien de sponsorisé. Les bandeaux publicitaires que
vous voyez aujourd'hui viennent du lanceur Google installé sur la box. Une fois
TV Luncher défini comme écran d'accueil et vérifié :

```bash
./scripts/tv-tune.sh          # désactive le lanceur d'origine (réversible)
./scripts/tv-tune.sh --revert # remet tout en place
```

Le script **refuse de s'exécuter** tant que TV Luncher n'est pas l'écran d'accueil
actif, pour ne pas laisser la box sans interface. Rien n'est désinstallé :
`pm disable-user` masque simplement un paquet pour l'utilisateur courant.

## Pourquoi c'est fluide

Les choix qui comptent sur une box à faible puissance sont détaillés dans
**[docs/PERFORMANCE.md](docs/PERFORMANCE.md)**. En résumé :

- vues classiques, une seule activité, aucun fragment, aucun défilement imbriqué ;
- seules `scale`, `alpha` et `translationZ` sont animées, sur une couche
  matérielle : un déplacement du focus ne déclenche ni mesure ni mise en page ;
- icônes et bannières décodées hors du thread principal, à la taille d'affichage,
  dans un cache borné à un huitième du tas ;
- fonds d'écran vectoriels : rien à décoder, rien à garder en mémoire ;
- la liste des applications est préchargée au démarrage du processus, donc la
  première image affichée contient déjà la rangée.

## Fiabilité

Un lanceur est la seule application dont on ne peut pas sortir : s'il tombe,
l'écran reste noir et la télécommande ne répond plus. D'où :

- un garde-fou qui relance l'accueil au lieu de tuer le processus — mais qui rend
  la main au système si un second plantage survient dans les 20 secondes, pour ne
  pas boucler ;
- tout lancement d'application passe par un point unique qui absorbe les
  applications désinstallées entre l'affichage de la tuile et l'appui sur OK ;
- la liste se remet à jour sur les diffusions d'installation/désinstallation, et
  se recharge à chaque retour à l'accueil au cas où l'une aurait été perdue.

## Vie privée

| | |
|---|---|
| Publicités | aucune |
| Analyse / télémétrie | aucune |
| Permissions | `INTERNET` (tableau du jour et météo), `ACCESS_NETWORK_STATE`, `REQUEST_DELETE_PACKAGES`, `RECEIVE_BOOT_COMPLETED` |
| Requêtes réseau | `artic.edu` et `wikimedia.org` (un catalogue par source et par semaine, une image par jour) **en style Galerie** ; `open-meteo.com` toutes les 30 min **si la météo est activée** |

Les tableaux viennent de l'Art Institute of Chicago (collection ouverte, licence
CC0), les photos des « images de qualité » de Wikimedia Commons (licences libres,
auteur et licence affichés à l'écran) : aucune clé, aucun compte, rien sur le
spectateur n'est transmis. Ils sont
mis en cache, donc le dernier tableau reste affiché sans connexion. En style
Classique sans météo, l'application ne contacte aucun serveur.

## Développement

```
app/src/main/kotlin/fr/tvluncher/launcher/
├── data/     découverte des apps, cache d'icônes, préférences, météo
├── ui/       accueil, grille des apps, réglages, tuiles
├── dream/    écran de veille
└── util/     focus, lancement sécurisé, garde anti-crash
```

- Kotlin, vues AndroidX classiques (pas de Compose), aucune dépendance tierce
- `minSdk 26` (Android 8), `targetSdk 35`
- Chaînes en français par défaut, anglais dans `values-en/`

## Licence

MIT — voir [LICENSE](LICENSE).
