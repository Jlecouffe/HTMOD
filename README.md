# HTMod

Applications pour les talkies-walkies Bluetooth de la famille **Benshi** (testées sur le **Radtel RT-660**) : décodage de l'audio reçu (APRS, POCSAG, SSTV, balises SARSAT 406 MHz, radiosondes), pilotage du poste (VFO, canaux, squelch, volume, PTT, Doppler des satellites) et envoi des messages POCSAG vers un groupe WhatsApp.

Le dépôt contient deux applications :

| Dossier | Application | Version | Téléchargement |
|---|---|---|---|
| [`pc`](pc) | **HTMod pour Windows** (10 / 11) | 1.6 | [`pc/HTMod-Setup.exe`](pc/HTMod-Setup.exe) ou les [Releases](https://github.com/Jlecouffe/HTMOD/releases/latest) |
| [`APK`](APK) | **HTMod pour Android** (8.0 et plus) | 3.0 | [`APK/HTMod-Android-3.0.apk`](APK/HTMod-Android-3.0.apk) |

Chaque dossier a son propre mode d'emploi : [pc/README.md](pc/README.md) et [APK/README.md](APK/README.md).

L'appli Android réutilise le cœur Java de la partie PC (`pc/src` : protocole du poste et décodeurs), ses traductions (`pc/res/com/htmod/i18n.txt`, français / anglais / italien) et son pont WhatsApp (`pc/bridge/wa`).

> **Émission radio.** POCSAG, SSTV et APRS ne s'émettent que dans les bandes radioamateur (144–146 et 430–440 MHz), après confirmation. Vous restez responsable du respect de la réglementation et de votre licence.
