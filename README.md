# Data SIM Guard

Application Android (11+) qui force les données mobiles à rester sur la SIM choisie.
Si un basculement est détecté, elle remet aussitôt la data sur la SIM par défaut.

## Pourquoi Shizuku est indispensable

Changer la SIM data nécessite la permission système `MODIFY_PHONE_STATE`, qu'Android
refuse aux applications installées normalement. L'app passe par **Shizuku**, qui exécute
les appels avec les droits ADB (sans root). Avec un téléphone rooté, Shizuku fonctionne
aussi en mode root et redémarre tout seul au boot.

## Installation

1. Ouvrir le dossier dans **Android Studio** (Ladybug ou plus récent), laisser la synchro
   Gradle se faire, puis *Run* sur le téléphone (ou *Build → Build APK*).
2. Installer **Shizuku** (Play Store : `moe.shizuku.privileged.api`).
3. Démarrer Shizuku :
   - Android 11+ : Options développeur → *Débogage sans fil* → dans Shizuku « Démarrer via
     le débogage sans fil » (appairage la première fois).
   - ou depuis un PC : `adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`
4. Dans Data SIM Guard :
   - accepter la permission *Téléphone* et les notifications ;
   - **Autoriser l'app dans Shizuku** ;
   - choisir la SIM ;
   - **Exclure de l'optimisation batterie** (important, sinon le système peut tuer le service) ;
   - **Démarrer la surveillance**.

## Ce qui est détecté

| Source | Rôle |
|---|---|
| Broadcast `ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED` | changement de la SIM data par défaut (réaction immédiate) |
| `TelephonyCallback.ActiveDataSubscriptionIdListener` | changement de la SIM réellement utilisée |
| `OnSubscriptionsChangedListener` | SIM insérée, retirée, activée ou désactivée |
| Contrôle toutes les 20 s + à l'allumage de l'écran | filet de sécurité si un événement est manqué |

En cas d'écart, l'app rappelle `ISub.setDefaultDataSubId(cible)`, vérifie 2,5 s plus tard
et réessaie jusqu'à 5 fois (puis pause de 5 min). Chaque basculement est noté dans le
journal et signalé par une notification.

## Limites

- **Après un redémarrage sans root**, Shizuku s'arrête : le service redémarre et détecte
  les basculements, mais il ne peut plus les corriger tant que Shizuku n'est pas relancé
  (une notification le signale).
- **Basculement temporaire pendant un appel** sur l'autre SIM : c'est le modem qui gère,
  la SIM par défaut ne change pas. L'app le note dans le journal sans intervenir.
- **« Basculer automatiquement les données mobiles » (Android 14+)** : l'option à cocher
  la désactive via `ITelephony.setMobileDataPolicyEnabledStatus`. Les fonctions des
  surcouches constructeur (Samsung « Commutation de données intelligente », Xiaomi
  « Double SIM intelligent »…) doivent être coupées à la main dans les réglages.
- Les API internes utilisées peuvent changer selon la version d'Android ou le constructeur ;
  en cas d'échec, l'erreur exacte apparaît dans le journal.
# datasimguard
