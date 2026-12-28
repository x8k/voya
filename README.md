# Brezza

App Android unica per un assistente vocale in stile combadge. **Compute** interpreta i comandi tramite le API Mistral direttamente dal telefono; non esiste un frontend separato, un backend o un server locale. Android esegue solo azioni consentite e con conferma utente.

## Cosa fa questa versione

- Riceve nuove notifiche con `NotificationListenerService` e riproduce un doppio segnale sonoro, senza leggerne il contenuto.
- Su comando **“leggi”**, con una notifica non letta in attesa, legge il testo tramite TTS.
- Chiama direttamente Mistral Chat Completions con function calling per interpretare i comandi.
- Riconosce **“Compute”** dopo l'attivazione push-to-talk e interpreta comandi come:
  - `Compute chiama +39 333 123 4567`;
  - `Compute chiama su Signal +39 333 123 4567`.
- Per Phone apre il dialer dopo conferma; per Signal apre la chat ufficiale `signal.me`, dalla quale l'utente avvia la chiamata.
- Può essere impostata come **Digital assistant app**: gestisce `ACTION_ASSIST` e `ACTION_VOICE_COMMAND`, con ack `startVoiceRecognition`/`stopVoiceRecognition` e routing audio Bluetooth per il pulsante HFP/BVRA.
- Include comandi testuali, notifica demo e pulsante combadge simulato.

## Configurazione

Tutte le impostazioni e le azioni di configurazione sono raggiungibili esclusivamente dalla pagina **Configurazione Mistral** nella home:

1. **Chiave API Mistral**: il campo è mascherato e write-only. Lasciandolo vuoto si mantiene la chiave già salvata; per sostituirla si inserisce una nuova chiave e si salva. È disponibile anche la rimozione sicura.
2. **Endpoint API**: predefinito `https://api.mistral.ai/v1/chat/completions`, come nella [documentazione Mistral](https://docs.mistral.ai/api/endpoint/chat). Su un dispositivo reale sono accettati endpoint HTTPS; HTTP non è abilitato nell'app.
3. **Modello**: spinner con modelli compatibili con chat e function calling. Il predefinito è **Ministral 3 (3B)** (`ministral-3b-latest`), la scelta più economica tra quelle proposte: $0,10/M token input e $0,10/M output. Sono presenti anche **Mistral 5 Nano** e **Mistral 5 Flash**. Prezzi e capacità sono quelli della [documentazione ufficiale](https://docs.mistral.ai/inference/pricing).
4. **Aggiorna modelli dall'endpoint**: interroga `GET /v1/models` e mostra soltanto i modelli con `completion_chat` e `function_calling` abilitati. Il modello scelto va poi salvato.
5. **Accesso notifiche** e **Digital assistant app**: anche queste due azioni di configurazione sono nella stessa pagina, non nella home.
6. **Modalità demo locale**: opzionale e anch'essa presente solo in Configurazione; quando attiva non chiama Mistral e non richiede una chiave.

Un endpoint personalizzato riceve la chiave API nell'header `Authorization` e i comandi dell'utente: va configurato solo se è un endpoint fidato.

## Protezione delle credenziali

- La chiave API è cifrata con **AES-GCM a 256 bit**, IV casuale di 96 bit, tag di autenticazione di 128 bit e Additional Authenticated Data specifico di Brezza.
- La chiave di cifratura è generata in **Android Keystore** e non è esportabile. Su Android 9+ viene richiesto **StrongBox KeyMint** quando il dispositivo lo supporta; in caso di indisponibilità si usa il Keystore di sistema.
- Nella UI la chiave non viene mai riletta in chiaro. Autofill è disabilitato per il campo, la pagina usa `FLAG_SECURE` ed è esclusa dai recent tasks.
- Il cifrato risiede in SharedPreferences private. `allowBackup` è disattivato e le regole escludono credenziali e impostazioni da cloud backup e trasferimento dispositivo.
- La chiave API viene decifrata in memoria soltanto quando serve una richiesta Mistral. L'architettura senza backend elimina il server, ma non può proteggere il segreto da un dispositivo rooted o compromesso: Android Keystore protegge la chiave di cifratura, non rende impossibile ogni compromissione dell'app in esecuzione.

Dettagli nelle [regole di backup](app/src/main/res/xml/data_extraction_rules.xml) e nell'[adapter Keystore](app/src/main/java/it/x8k/brezza/platform/AndroidKeystoreCredentialStore.kt).

## Requisiti e compilazione

- JDK 17.
- Android SDK Platform **37.0** e Build Tools **36.0.0**.
- Nessuna libreria Python o servizio esterno oltre alle API Mistral configurate.

```bash
./gradlew --no-daemon test assembleDebug assembleRelease lintDebug lintRelease
```

APK debug: `app/build/outputs/apk/debug/app-debug.apk`.

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Prova in modalità demo

1. Installa e apri Brezza.
2. Apri **Configurazione Mistral** e attiva **Modalità demo locale**.
3. Sempre in Configurazione, concedi **Accesso notifiche**.
4. Torna nella home e tocca **Attiva combadge**, concedendo microfono/notifiche.
5. Tocca **Simula notifica Signal**: deve partire il doppio beep, senza lettura.
6. Tocca **Simula pulsante combadge** e di' **“leggi”**, oppure inserisci `leggi` nel campo di test.
7. Invia `Compute chiama +39 333 123 4567`: apri la notifica di conferma e verifica il dialer.
8. Invia `Compute chiama su Signal +39 333 123 4567`: conferma e verifica l'apertura della chat Signal.

Per usare Mistral reale, disattiva la demo, inserisci la chiave e salva la configurazione. Le credenziali reali non vengono usate né richieste dalla CI.

## Attivazione dal badge

1. Apri **Configurazione Mistral** e tocca **Imposta come Digital assistant app**, quindi concedi il ruolo di assistente predefinito.
2. Collega il badge in HFP e premi il pulsante: se invia BVRA, Android avvia `ACTION_VOICE_COMMAND`.
3. Brezza chiama `startVoiceRecognition(device)`, apre la sessione audio e avvia l'ascolto. Di' **“Compute”** seguito dal comando, oppure **“leggi”** con una notifica in attesa.
4. **Interrompi** oppure il timeout di 60 secondi rilascia riconoscimento vocale e routing audio.

Senza ruolo assistente concesso, `AssistantActivity` non attiva il microfono. Il pulsante **Usa microfono del telefono** permette di collaudare gli intent senza badge.

Riferimenti: [ruolo assistente Android](https://developer.android.com/reference/androidx/core/role/RoleManagerCompat), [flusso AOSP HFP](https://android.googlesource.com/platform/packages/apps/Bluetooth/+/main/src/com/android/bluetooth/hfp/HeadsetSystemInterface.java), [BluetoothHeadset](https://developer.android.com/reference/android/bluetooth/BluetoothHeadset) e [Android Keystore](https://developer.android.com/privacy-and-security/keystore).

## Privacy

- Il comando vocale testuale viene inviato direttamente all'endpoint Mistral configurato.
- Il contenuto delle notifiche non viene inviato a Mistral: viaggia solo il booleano `has_pending_notification`.
- La lettura avviene localmente con Android TTS dopo il comando utente.
- Nessuna credenziale viene salvata nel repository o in chiaro nelle SharedPreferences.
- Le richieste usano `Cache-Control: no-store`; HTTP error e log non contengono la chiave API.

## Limiti deliberati

- L'attivazione reale usa il ruolo Digital assistant app e gli intent di sistema, ma deve essere verificata sul badge: se non invia BVRA servirà il suo protocollo specifico.
- L'ascolto è push-to-talk, non una hotword sempre attiva. L'attivazione da badge apre una activity visibile per rispettare le limitazioni Android su microfono e audio in background.
- La compatibilità del badge con Siri non permette a Brezza di sostituire Siri su iOS: eventualmente servirà un'integrazione SiriKit/Shortcuts separata.
- Phone non effettua chiamate silenziose: usa `ACTION_DIAL`. Signal non espone un'API pubblica per chiamate arbitrarie: nessuna automazione tramite accessibilità.
- Le notifiche sono in memoria e vanno perse alla morte del processo. Formati messaging personalizzati possono richiedere mapper aggiuntivi.
- Proton è escluso da questo incremento.

## Architettura e collaudo

Vedi [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) e [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md). La CI in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) esegue soltanto build, lint e test dell'unica app Android.
