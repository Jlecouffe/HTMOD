# HTMod pour Android (APK)

Appli native pour téléphone Android (8.0 et plus), pour les talkies-walkies Bluetooth de la famille **Benshi**, testée sur le **Radtel RT-660** avec un Galaxy A34 (Android 15). Elle fonctionne seule, sans PC ni serveur.

> **Émission radio.** POCSAG, SSTV et APRS ne s'émettent que dans les bandes radioamateur (144–146 et 430–440 MHz), après confirmation. Vous restez responsable du respect de la réglementation et de votre licence.

## Installation

1. Téléchargez [`HTMod-Android-5.1.apk`](HTMod-Android-5.1.apk) sur le téléphone. Son empreinte SHA-256 est dans `HTMod-Android-5.1.apk.sha256`.
2. Ouvrez-le et autorisez l'installation d'applis de cette source.
3. Au premier lancement, choisissez la langue (français, anglais, italien), puis acceptez les autorisations : **Appareils à proximité** (Bluetooth), **Notifications**, **Micro** (émission vocale) et **Position** (carte, satellites, APRS).
4. Appairez le poste dans les réglages Bluetooth du téléphone, puis onglet **RADIO** › choisissez le poste › **SE CONNECTER**.

Le poste n'accepte qu'une liaison : fermez l'appli du constructeur et HTMod sur le PC.

## Fonctions

- **RADIO** : liaison Bluetooth persistante (reconnexion automatique), VFO A / B, volume, squelch, son du poste sur le haut-parleur du téléphone, PTT avec le micro du téléphone.
- **POCSAG** : décodage permanent 512 / 1200 / 2400 bauds, alerte à chaque message, fiche du message, émission POCSAG.
- **CARTE** : stations APRS, radiosondes, balises SARSAT et satellites sur OpenStreetMap ou OpenTopoMap ; position du téléphone (point bleu), carte centrée dessus à l'ouverture, touche ◎.
- **APRS** : trafic reçu, balise de position (GPS du poste, sinon GPS du téléphone), émission de trames ; onglet **RÉGLAGES** pour modifier tous les réglages APRS du poste (indicatif, SSID, symbole, commentaire, chemin, intervalle, SmartBeacon, format, envoi au PTT, tension, relais, durée de vie), écrits dans le poste puis relus.
- **PLUS** :
  - canaux et fréquence (lecture, modification, accord libre) ;
  - décodages SARSAT 406 MHz et radiosondes ;
  - bandscope ;
  - SSTV : réception automatique (Robot, Martin, Scottie, PD), images enregistrées aussi dans la **Galerie** (Images/HTMod), émission ;
  - satellites : passages, Doppler, suivi avec le poste, position d'observation = GPS du téléphone ;
  - **WhatsApp** : chaque message POCSAG reçu envoyé automatiquement vers un groupe WhatsApp, comme sur le PC. Liaison **sans QR code** : HTMod affiche un code à 8 caractères à taper dans WhatsApp › Appareils connectés › Connecter un appareil › « Connecter avec le numéro de téléphone » ;
  - journal, réglages, décodage de fichiers WAV.

HTMod reste actif en arrière-plan (notification permanente) : **QUITTER** dans la notification pour l'arrêter.

## Compilation

L'appli se construit sans Gradle, avec le compilateur Kotlin d'Android Studio, le JDK 17, le SDK Android et Go (pont WhatsApp) du dossier `<Bsht>\tools` :

```powershell
powershell -ExecutionPolicy Bypass -File APK\build.ps1 -NoInstall          # construit APK\build\HTMod-android.apk
powershell -ExecutionPolicy Bypass -File APK\build.ps1 -Device ip:port     # construit et installe par adb
```

Le script réutilise le cœur Java de la partie PC (`pc/src` : protocole du poste, décodeurs APRS / POCSAG / SSTV / SARSAT / sondes, satellites), les traductions `pc/res/com/htmod/i18n.txt` et le pont WhatsApp `pc/bridge/wa`, compilé pour Android arm64 et livré dans l'APK (`lib/arm64-v8a/libwabridge.so`).

La clé de signature (`APK\keystore`, hors dépôt) doit rester la même : sans elle, les mises à jour ne s'installent pas par-dessus l'ancienne version.

## Organisation du code

```
kotlin/com/htmod/
  MainActivity.kt         fenêtre, onglets, autorisations
  HtService.kt, Engine.kt service de premier plan et moteur (liaison, décodeurs, carte, journal, son)
  BtLink.kt               liaison Bluetooth (SPP et canal audio « BS AOC », BLE en secours)
  RadioScreen.kt, VfoMod.kt, ChannelsScreen.kt, Transmitter.kt
  PocsagScreen.kt, PocsagMod.kt, PocsagMute.kt
  MapScreen.kt, MapView.kt, MapStore.kt, PhoneGps.kt
  AprsScreen.kt, AprsTxMod.kt
  SstvScreen.kt, SstvMod.kt, SstvArt.kt, PhoneGallery.kt
  SatScreen.kt, SatMod.kt, BandscopeScreen.kt, BandscopeMod.kt
  WhatsAppScreen.kt, WhatsAppMod.kt
  MoreScreens.kt, Ui.kt, Tr.kt, Prefs.kt, Net.kt, Img.kt
resapp/                   icône de notification
tools/                    génération des icônes de l'appli (logo HTMod)
AndroidManifest.xml
build.ps1
```
