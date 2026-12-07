# HTMod pour Windows

Application Windows pour les talkies-walkies Bluetooth de la famille **Benshi**, testée sur le **Radtel RT-660** (firmware 147). Le même protocole est utilisé par les VR-N76, UV-PRO et GA-5WB, qui ne sont pas encore testés.

HTMod se connecte au poste en Bluetooth et décode sur le PC l'audio qu'il reçoit (APRS, balises SARSAT 406 MHz, radiosondes, POCSAG, SSTV). Il pilote aussi le poste : VFO, canaux, squelch, volume, PTT et suivi Doppler des satellites. Une **interface web** permet de tout faire depuis un téléphone ou une tablette du réseau local.

![HTMod : carte APRS avec le vent animé](docs/carte.jpg)

> **Émission radio.** POCSAG et SSTV ne s'émettent que dans les bandes radioamateur (144–146 et 430–440 MHz), après confirmation. Le PTT vocal émet sur le canal du poste, comme son propre bouton PTT. Vous restez responsable du respect de la réglementation et de votre licence.

**Sommaire** : [Installation](#installation) · [Se connecter au poste](#se-connecter-au-poste) · [Fonctions](#fonctions) · [Interface web](#interface-web) · [Compilation](#compilation) · [Organisation du code](#organisation-du-code)

---

## Installation

1. Téléchargez l'installateur [`HTMod-Setup.exe`](HTMod-Setup.exe) (dossier `pc` du dépôt), ou la dernière version dans les [Releases](https://github.com/Jlecouffe/HTMOD/releases/latest).
2. Lancez-le : il propose de créer une icône sur le Bureau. Les mises à jour s'installent ensuite depuis **Options › Rechercher une mise à jour**.

Configuration requise : Windows 10 ou 11, avec Bluetooth classique.

## Se connecter au poste

**Avant la première connexion :**
- Appairez le poste une seule fois, dans **Paramètres Windows › Bluetooth et appareils › Ajouter un appareil**. Allumez le poste et laissez son Bluetooth actif.
- **Coupez le Bluetooth du téléphone** (ou fermez l'appli constructeur) : le poste n'accepte qu'une connexion à la fois.

<table>
<tr>
<td width="33%" valign="top"><img src="docs/connexion-1-choisir.jpg" alt="Étape 1"></td>
<td width="33%" valign="top"><img src="docs/connexion-2-liste.jpg" alt="Étape 2"></td>
<td width="33%" valign="top"><img src="docs/connexion-3-connecte.jpg" alt="Étape 3"></td>
</tr>
<tr>
<td valign="top"><b>1.</b> Dans la carte <b>RADIO</b>, cliquez sur l'adresse du poste, en orange (<code>Poste ›</code> au premier lancement).</td>
<td valign="top"><b>2.</b> Choisissez votre poste parmi les appareils appairés. <i>Actualiser la liste</i> relit les appareils de Windows.</td>
<td valign="top"><b>3.</b> Cliquez sur <b>SE CONNECTER</b>. La pastille passe à <b>CONNECTÉ</b>, et le canal reçu s'affiche dans <b>Réception</b>.</td>
</tr>
</table>

HTMod se souvient du poste choisi. Si la liaison se coupe, il réessaie toutes les 15 s, jusqu'à ce que vous cliquiez sur **DÉCONNECTER**.

**En cas de problème :**
- *Aucun appareil appairé* : refaites l'appairage dans Windows, puis cliquez sur *Actualiser la liste*.
- *La connexion échoue* : vérifiez que le téléphone n'est plus connecté au poste, puis éteignez et rallumez le poste.
- Le **JOURNAL** détaille chaque étape : « connected 0 gaia » pour les commandes, « connected 1 » pour l'audio.

## Fonctions

### RD-55 Pro / RT-950 Pro (firmware Sarsat)

Dans la carte **RADIO**, le bouton **RT-950** (à côté de BLUETOOTH et PORT COM) se connecte à un
Baofeng RD-55 Pro ou un Radtel RT-950 Pro sous firmware Sarsat, par son module Bluetooth basse
consommation `WX_UART2BLE` (sur le poste : **Service › BT › ON** ; pas d'appairage Windows, le
module est trouvé par son annonce). Quand ce poste est choisi, HTMod ne montre que ses catégories,
les mêmes que son appli Android : **ÉTAT** (fréquence, dBm, mode, journal), **ÉCRAN** (les trois
VFO du RT-950, choix du VFO, télécommande de mode et de fréquence), **DÉCODEURS** (le miroir du
journal des décodeurs du poste, filtrable par catégorie : SARSAT, APRS, POCSAG, sondes, SSTV, ISM,
Marine, ACARS), **APRS** (messages avec ack, report 121,5 / balise 406, stations entendues,
trafic), **POCSAG** (le tableau des messages POCSAG / FLEX décodés par le poste, comme l'onglet
POCSAG du mode normal), **CARTE** (la carte commune de l'appli, avec toutes ses options — COUV,
VENT, TOPO, NUIT… ; les points GPS entendus par le poste — stations APRS, balises SARSAT, sondes,
navires AIS — s'y posent en ambre, à côté de ceux du RT-660 qui gardent leurs couleurs par type ;
les touches **RT-660** et **RT-950** cochent chaque radio, et la couverture APRS est tracée par
radio, dans la couleur de ses épingles), **SSTV** (l'image que
le poste reçoit, tirée ligne à ligne, et l'émission de la photo stockée), **PHOTO** (envoi d'une
photo dans le poste pour la SSTV) et **CANAUX** (lire, créer, modifier, supprimer les canaux
mémoire). Tout le décodage reste dans le poste : HTMod le reflète et le pilote (protocole
`btlink` du firmware, le lien passe à 115200 bauds sur le RT-950). Un seul appareil à la fois :
coupez l'appli du téléphone avant de vous connecter.

### Carte
Carte OpenStreetMap avec mode **NUIT**, fond **TOPO** et **VENT** animé (Open-Meteo, 10 m). Elle affiche les stations APRS, balises SARSAT et radiosondes, avec leur trace et une fiche détaillée au clic. Les trames APRS des 24 dernières heures sont rechargées au démarrage.

### APRS
Trames reçues par le TNC du poste et par le démodulateur AFSK 1200 du PC : positions (Mic-E et format compressé compris), objets, messages, télémétrie, et relevés **météo** décodés en unités métriques (température, humidité, pression, vent et rafales, pluie, neige, ensoleillement), avec ou sans position. Un double-clic montre la station sur la carte.

**TNC KISS sur port COM** : dans la carte RADIO, sous **SE CONNECTER**, choisissez **PORT COM** au lieu de **BLUETOOTH**. Sélectionnez ensuite le port et le débit, puis cliquez sur **SE CONNECTER**. Cela fonctionne avec un TNC matériel en mode KISS, un adaptateur USB-série, un Bluetooth SPP ou Direwolf via un port virtuel. Si le port était ouvert à la fermeture, HTMod le rouvre au démarrage. Les trames reçues rejoignent le tableau APRS et la carte, avec l'origine « KISS ».

**Émission** : HTMod relit les réglages APRS du poste : indicatif et SSID, symbole, commentaire, intervalle, chemin et position GPS. À défaut de GPS, il utilise la position d'observation de l'onglet Satellites. **ÉMETTRE TRAME** envoie une balise de position, ou le champ d'information saisi (statut, message…). L'interrupteur **Balise automatique** répète la balise à l'intervalle réglé dans le poste. La trame passe par le TNC du poste, qui l'émet en AFSK 1200 dès que le canal est libre. Elle part sur le canal nommé « APRS » s'il existe, sinon sur celui du VFO A, et uniquement en bande radioamateur.

![APRS](docs/aprs.jpg)

### Décodages SARSAT et radiosondes
Les balises de détresse 406 MHz et les radiosondes (RS41, DFM…) sont décodées quand le canal reçu s'appelle « SARSAT » ou « Radiosonde ». On peut aussi forcer le décodage avec les touches **SARSAT** et **SONDE**. Chaque décodage déclenche une notification Windows, une ligne dans `decodages.csv` et un enregistrement WAV.

### Bandscope
Le poste balaie de ±100 kHz à ±1 MHz autour de la fréquence, avec un pas de 6,25, 8,33, 12,5 ou 25 kHz. HTMod relève le S-mètre à chaque pas et affiche la cascade des balayages. Un double-clic permet d'écouter une fréquence. Rien n'est écrit dans la mémoire du poste.

![Bandscope](docs/bandscope.jpg)

### POCSAG
Réception permanente à 512, 1200 et 2400 bauds avec correction d'erreurs BCH. Émission de messages alphanumériques ou numériques, vers DAPNET par exemple.

**Réception du POCSAG par le poste (RT-660).** La voie audio Bluetooth des postes Benshi coupe tout sous 290 Hz (filtre anti-CTCSS en mur de brique, −30 à −50 dB), résonne pendant 10 à 20 ms et, avec l'excursion standard de 4,5 kHz, écrête l'audio : un décodeur POCSAG classique n'y décode rien. HTMod simule le poste : sa réponse a été **mesurée sur un RT-660** (séquences pseudo-aléatoires émises par un générateur de test), et un **détecteur de Viterbi** (256 états) compare le signal reçu aux formes d'onde prédites, écrêtage compris. L'horloge et le gain se calent sur le préambule. Testé sur de vraies trames reçues par un RT-660 : 512, 1200 et 2400 bauds, excursions 3,5 à 4,5 kHz, tous les mots BCH valides, et aucune fausse détection sur le bruit. **Condition : activez « Audio plat (sans désaccentuation) » sur le canal POCSAG** (clic droit › Modifier le canal) ; avec la désaccentuation, le décodage échoue. Coupez aussi la double veille : en double veille, le poste manque des émissions. Le journal indique `[POSTE]` pour ces décodages.

**POCSAG en AFSK entre postes Benshi.** L'interrupteur **Modulation AFSK 1200/2200 Hz** émet les mêmes trames sur une sous-porteuse dans la bande (bit 1 = 1200 Hz, bit 0 = 2200 Hz), à 512 ou 1200 bauds ; la réception AFSK est permanente (« 512 bd AFSK » dans le tableau). Un pager du commerce n'entend pas l'AFSK : il faut HTMod (ou équivalent) aux deux bouts.

**Messages POCSAG vers un groupe WhatsApp.** **Options › MESSAGES POCSAG → WHATSAPP…** envoie chaque message reçu dans un groupe WhatsApp. C'est gratuit et sans compte supplémentaire : le PC est relié à votre WhatsApp comme WhatsApp Web. Touchez **RELIER**, puis dans WhatsApp sur le téléphone ouvrez **Réglages › Appareils connectés › Connecter un appareil** et scannez le QR code affiché par HTMod. Ensuite **LISTER MES GROUPES**, choisissez le groupe, et éventuellement un filtre de RIC (`25814, 25819` ou `25800-25899`). **ENVOYER UN TEST** vérifie l'ensemble. Le pont `wabridge.exe` (dossier `bridge/wa`, bibliothèque libre [whatsmeow](https://github.com/tulir/whatsmeow)) est un client WhatsApp non officiel : réservez-le à un usage personnel et modéré. La session est gardée dans `%LOCALAPPDATA%\HTMod\whatsapp`, hors de Documents, pour que les clés du compte ne soient pas synchronisées.

![POCSAG](docs/pocsag.jpg)

### SSTV
- **Réception** automatique (Robot 36/72, Martin M1/M2, Scottie S1/S2/DX, PD 90 à 240) avec correction de l'inclinaison. Les images sont enregistrées en PNG et rangées dans une galerie.
- **Émission** d'une image de votre choix ou d'une mire de test, avec un texte incrusté (votre indicatif par exemple).

![SSTV](docs/sstv.jpg)

### VFO, poste et canaux
- Double veille : écoute du VFO A et du VFO B.
- Volume et squelch du poste.
- **PTT** maintenu avec le micro du PC.
- Groupes et canaux mémoire, et accord sur une fréquence libre.
- **Clic droit sur un canal** :
  - **Modifier le canal** (nom, fréquences, CTCSS/DCS, puissance, largeur, FM/AM, scan, émission interdite) et l'écrire dans le poste. Les réglages non modifiés sont recopiés à l'octet près.
  - Mettre le canal sur le VFO A ou B.
  - **Exporter le groupe en CSV**, au format HTCommander.
- **AJOUTER UNE FRÉQUENCE** : enregistre une nouvelle fréquence dans le premier canal libre du groupe affiché.
- **RENOMMER LE GROUPE** : change le nom du groupe affiché (10 caractères au plus) dans le poste.

![VFO](docs/vfo.jpg)

### Satellites
Les satellites viennent de plusieurs sources : le serveur de Benshi, une base FM/SSTV intégrée, les TLE de CelesTrak et vos propres ajouts. L'onglet calcule l'orbite (SGP4/SDP4), les passages sur 24 h, la trace au sol et l'empreinte. On peut filtrer sur la SSTV et sur l'élévation minimale. **SUIVRE AVEC LE POSTE** corrige le Doppler en continu.

![Satellites](docs/satellites.jpg)

### Langue

Le bouton avec le drapeau, à côté de **Réglages et outils**, propose **Français**, **English** et **Italiano**. HTMod redémarre pour appliquer le choix, qui vaut aussi pour l'interface web. La liaison avec le poste est rouverte automatiquement ; sur l'interface web, il faut ressaisir le code d'accès. Au premier lancement, HTMod prend la langue de Windows (l'anglais si elle n'est pas proposée). Les traductions sont dans `res/com/htmod/i18n.txt`.

### Mise à jour du firmware du poste
**Réglages et outils › Mise à jour du firmware du poste…** envoie au poste un firmware choisi sur le disque (fichier `.bin` Qualcomm, conteneur `APPUHDR2`). HTMod emploie la même méthode que l'appli officielle Benshi : le protocole Qualcomm GAIA « VM Upgrade » (commandes `0x0640` à `0x0642` du vendeur `0x000A`), sur la liaison Bluetooth classique déjà ouverte avec le poste.

Le poste écrit l'image dans sa seconde mémoire et la vérifie (variante, signature). Il redémarre ensuite dessus, puis HTMod demande de **valider** le nouveau firmware. Tant qu'il n'est pas validé, le poste peut revenir à l'ancien. Une coupure pendant l'envoi reprend automatiquement à la reconnexion.

Le bouton **TESTER LA LIAISON** ouvre puis referme une session de mise à jour sans rien écrire dans le poste. Avant de flasher : poste chargé à plus de 50 %, aucune autre appli connectée, et un firmware prévu pour ce modèle.

### Journal et options
- **Écouter sur le PC**, avec une option pour couper le son des trames APRS. Les trames restent décodées.
- Enregistrement des WAV.
- Serveur web.

Le **JOURNAL** affiche en direct tout ce qui se passe.

![Journal](docs/journal.jpg)

## Interface web

Dans **Options**, l'interrupteur **Serveur web (réseau local)** affiche une adresse (par exemple `http://192.168.1.10:8080`) et un **code d'accès à 6 chiffres**. Ouvrez cette adresse sur un téléphone, une tablette ou un autre PC du même réseau, puis saisissez le code.

<img src="docs/mobile.png" width="260" align="right" alt="Interface web sur téléphone">

- La page reprend **toute l'application** avec le même design : colonne radio et 9 onglets. Elle est rendue nativement par le navigateur.
- L'état arrive en direct, et chaque action passe par la même fonction que le bouton de l'appli. Le PC et le navigateur restent synchronisés.
- **SON** diffuse dans le navigateur l'audio reçu par le poste. Il faut appuyer à chaque ouverture de la page, car les navigateurs l'exigent.
- Le **PTT** utilise le micro du PC : les navigateurs n'autorisent le micro qu'en HTTPS.
- Si les autres appareils n'arrivent pas à se connecter, cliquez sur **AUTORISER DANS LE PARE-FEU** dans Options. Windows demande confirmation, puis crée une règle avec `netsh`.

<br clear="right">

## Windows Defender

`HTMod.exe` et `btbridge.exe` ne sont pas signés numériquement. Defender peut donc les juger suspects par heuristique (détections en `!ml`). HTMod ne lance aucun script et ne modifie le pare-feu que si vous cliquez sur le bouton prévu. En cas de faux positif, vous pouvez le signaler à Microsoft sur <https://www.microsoft.com/wdsi/filesubmission>.

## Compilation

Prérequis :
- **JDK 17**, avec `javac`, `jar` et `jpackage` ;
- le compilateur C# de **.NET Framework 4**, `csc.exe`, présent sur tout Windows 10/11 ;
- **Go** (go.dev) dans `<Bsht>\tools\go`, pour le pont WhatsApp `wabridge.exe` : facultatif (sans Go, l'envoi WhatsApp est indisponible) ; les modules sont téléchargés au premier build ;
- pour les tests, les enregistrements de [HTCommander](https://github.com/Ylianst/HTCommander) (`HTCommander-main/src/test`).

```powershell
powershell -ExecutionPolicy Bypass -File pc\build.ps1          # compile, teste, empaquette
powershell -ExecutionPolicy Bypass -File pc\build.ps1 -NoTest  # sans les tests
```

Les chemins du JDK et des dossiers voisins sont définis en tête de `pc\build.ps1` : adaptez-les à votre machine.

La version vient de `VERSION` dans `App.java`. Pour publier une version, augmentez ce numéro, commitez et poussez, puis lancez `build.ps1 -Release -Notes "Nouveautés…"` (GitHub CLI requis, après `gh auth login`). Le script crée la Release `v<version>` avec `HTMod-Setup.exe` et son empreinte `HTMod-Setup.exe.sha256`. Au démarrage, puis une fois par jour, les HTMod installés la détectent (**Options › Rechercher une mise à jour**). Ils téléchargent l'installateur, vérifient l'empreinte, l'installent au même endroit et redémarrent.

Le résultat se trouve dans `dist\HTMod\HTMod.exe`, ainsi que dans `dist\HTMod-windows.zip`. Si **Inno Setup 6** est installé (`winget install JRSoftware.InnoSetup`), le script produit aussi l'installateur `HTMod-Setup.exe` (script `installer\HTMod.iss`), qui propose de créer une icône sur le Bureau.

Les tests fonctionnent sans poste : SBC, protocole GAIA, APRS/AFSK, POCSAG (bande de base et AFSK), SSTV (9 modes, avec bruit et horloge décalée), SGP4 (vérifié sur les vecteurs officiels SGP4-VER), encodage des canaux mémoire.

Pour travailler sur l'interface web sans recompiler, définissez `HTMOD_WEBDIR=res\com\htmod` : les pages sont alors relues sur le disque à chaque requête.

## Organisation du code

```
bridge/BtBridge.cs      pont Bluetooth (RFCOMM SPP et canal audio « BS AOC », BLE en secours) ; règle de pare-feu à la demande
bridge/wa/main.go       pont WhatsApp (whatsmeow) : liaison par QR code ou par code, groupes, envoi des messages POCSAG
                        (aussi compilé pour Android : dns_android.go)
src/com/htmod/
  App.java              fenêtre principale, colonne radio, onglets, liaison avec le serveur web
  Radio.java            protocole GAIA : réglages, canaux (lecture et écriture), groupes, VFO, état, volume, squelch, audio
  Sbc*.java             codec audio SBC (32 kHz) ; Transmitter.java : émission audio et PTT
  Aprs.java, Ax25.java, Afsk1200.java, AprsMute.java
  Pocsag.java, Sstv.java, Decoders.java (SARSAT, radiosondes)
  WhatsApp.java, WhatsAppDialog.java          messages POCSAG vers un groupe WhatsApp (pilote wabridge.exe)
  Bandscope.java, VfoPanel.java, PocsagPanel.java, SstvPanel.java, SatPanel.java
  Sgp4.java, SatTrack.java, SatCatalog.java   orbites, passages, catalogues de satellites
  MapPanel.java, WindLayer.java               carte à tuiles et vent animé
  WebServer.java, Json.java, Firewall.java    serveur web local (API JSON, SSE, tuiles, audio)
  Shack.java            habillage « shack de nuit » (touches en relief, puits, pastilles)
res/com/htmod/web/      interface web (index.html, app.css, map.js, views.js, app.js)
test/                   tests sans poste (WinTest)
docs/                   captures d'écran du README
```

Ce dossier `pc` contient aussi le cœur Java commun (protocole du poste, décodeurs, traductions `res/com/htmod/i18n.txt`) que l'appli Android du dossier [`APK`](../APK) réutilise.

## Remerciements

- [HTCommander](https://github.com/Ylianst/HTCommander) (Ylian Saint-Hilaire) : documentation du protocole Benshi, du codec SBC et du format CSV des canaux.
- Habillage repris de l'application *Radtel Tools*.
- Calcul d'orbite d'après le SGP4 de David Vallado (*Revisiting Spacetrack Report #3*).
- Données et services : © contributeurs OpenStreetMap, OpenTopoMap, Open-Meteo, CelesTrak, SatNOGS, serveur satellites Benshi.

## Licence

À préciser par l'auteur avant publication. Ajoutez un fichier `LICENSE`, par exemple MIT ou GPL-3.0.
