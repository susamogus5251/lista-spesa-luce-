# SpesaVicino

Applicazione Android in Kotlin e Jetpack Compose per la gestione di una **lista della spesa familiare sincronizzata peer-to-peer (P2P)** senza server centrale, con notifiche in tempo reale e ricerca dei negozi vicini dove acquistare il maggior numero di articoli diversi in un unico viaggio.

## Funzionalità principali

- **Profilo locale senza account Google**: registrazione con nome utente e identificativo univoco (`SPV-XXXXXX`).
- **Sincronizzazione Peer-to-Peer (P2P)**: rilevamento automatico su rete Wi-Fi locale (`NsdManager` + TCP) e connessione manuale tramite `IP:Porta`, senza alcun server centrale.
- **Gestione completa della famiglia**: creazione e rinomina della famiglia, codice invito rigenerabile, cambio famiglia, uscita, gestione dei ruoli (`Admin` / `Membro`) e rimozione dei membri.
- **Notifiche in tempo reale**: avvisi immediati locali e notifiche Android quando un familiare aggiunge o spunta un articolo.
- **Negozi vicini & Offerte**: ricerca tramite GPS o località manuale su OpenStreetMap con calcolo di quanti articoli diversi della lista sono acquistabili in ciascun negozio e segnalazione di offerte indicative.

## Generazione automatica dell'APK su GitHub

Il repository include il workflow GitHub Actions `.github/workflows/android-apk.yml` che esegue automaticamente i test e compila l'APK installabile:

1. Carica il progetto su GitHub (branch `main` o `master`).
2. Vai nella scheda **Actions** del repository su GitHub: il workflow **Build SpesaVicino APK** parte automaticamente ad ogni push o pull request (oppure puoi avviarlo manualmente con **Run workflow**).
3. Al termine dell'esecuzione, scarica l'artifact **`SpesaVicino-debug-apk`** (`SpesaVicino-debug.apk`) e installalo direttamente sul dispositivo Android.
4. *(Opzionale)* Se crei un tag Git (es. `v1.0.0`), GitHub creerà automaticamente una **Release** con il file `.apk` allegato.

### APK Release firmato (opzionale)

Per generare automaticamente anche `SpesaVicino-release.apk` in CI, aggiungi nei **Settings -> Secrets and variables -> Actions** del repository GitHub:

- `KEYSTORE_BASE64`: il file `.jks` di firma (alias `upload`) codificato in Base64
- `STORE_PASSWORD`: la password del keystore
- `KEY_PASSWORD`: la password della chiave `upload`

## Build locale da terminale

```bash
# 1. Decodifica il keystore di debug (necessario la prima volta)
base64 -d debug.keystore.base64 > debug.keystore

# 2. Rendi eseguibile il wrapper Gradle (Linux/macOS)
chmod +x gradlew

# 3. Esegui i test e genera l'APK
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

L'APK generato sarà disponibile in `app/build/outputs/apk/debug/app-debug.apk`.
