# Voya

App Android per un assistente vocale in stile Combadge. Mistral interpreta il comando e restituisce un'azione; **Voya valida ed esegue l'azione sul telefono**. Non esiste un backend. Le chiamate richiedono sempre una conferma utente.

## Cosa fa questa versione

- Riceve le notifiche con `NotificationListenerService`, le sanifica e le conserva in memoria senza leggerle immediatamente.
- Riproduce un doppio segnale sul canale voce e apre una finestra di **4 secondi** al termine del segnale.
- Se il pulsante viene premuto entro quella finestra, abilita per una sola sessione la lettura dell'ultima notifica non letta.
- Invia il comando a Mistral Chat Completions con function calling. Fuori dalla finestra il tool `read_latest_notification` non viene offerto e la risposta viene comunque rifiutata se tenta di usarlo.
- Accetta comandi con o senza il prefisso **Compute**, per esempio `chiama +39 333 123 4567` oppure `leggi la notifica`.
- Per Phone apre `ACTION_DIAL` dopo conferma. Per Signal apre la chat `signal.me` dopo conferma; la chiamata Signal viene avviata manualmente dall'utente.
- Usa `STREAM_VOICE_CALL` per TTS e segnali. Un router condiviso seleziona il dispositivo Bluetooth SCO/BLE e mantiene il routing finché esiste almeno un proprietario attivo.
- Può essere impostata come **Digital assistant app** per gestire `ACTION_ASSIST`, `ACTION_VOICE_COMMAND` e il pulsante HFP/BVRA.
- Include input testuale, notifica demo e pulsante Combadge simulato per il collaudo.

## Configurazione minima

La home apre tre pagine separate:

1. **Configurazione Mistral**: endpoint API, token e modello selezionabile da un menu a discesa. I modelli predefiniti mostrano ID e prezzi input/output; per i modelli remoti senza listino noto viene indicato **Costo non disponibile**. **Aggiorna modelli dall'endpoint** esegue `GET /v1/models`, filtra i modelli compatibili con chat e function calling e conserva la selezione se è ancora disponibile. **Testa API e token** verifica separatamente la credenziale senza sostituire l'elenco. Sono disponibili salvataggio e rimozione della chiave.
2. **Permessi**: permessi runtime per microfono, Bluetooth e notifiche, accesso al `NotificationListenerService` e ruolo **Digital assistant app**.
3. **Informazioni app**: nome dell'applicazione, `versionName`, `versionCode`, tipo di build e filename APK previsto dalla build.

Endpoint predefinito: `https://api.mistral.ai/v1/chat/completions`. Modello predefinito: `ministral-3b-latest`. Un endpoint personalizzato riceve il token e i comandi dell'utente: va configurato solo se è fidato. La modalità demo non fa più parte del percorso dell'app.

## Protezione delle credenziali

- La chiave API è cifrata con AES-GCM e una chiave non esportabile in Android Keystore, con StrongBox quando disponibile.
- Il campo token è mascherato e write-only. Autofill e screenshot della pagina sono disabilitati; l'activity è esclusa dai recent tasks.
- Backup e trasferimento dati sono disattivati. Il token viene decifrato in memoria soltanto quando serve una richiesta.
- Android Keystore non protegge da un dispositivo rooted o compromesso.

Dettagli nelle [regole di backup](app/src/main/res/xml/data_extraction_rules.xml) e nell'[adapter Keystore](app/src/main/java/it/x8k/voya/platform/AndroidKeystoreCredentialStore.kt).

## Flusso operativo

### Dal pulsante Combadge

1. L'utente preme il pulsante del badge oppure **Parla** nella notifica persistente.
2. Voya acquisisce il routing audio e avvia l'ascolto. Nella sessione HFP/BVRA usa `startVoiceRecognition(device)`.
3. Il trascritto viene inviato a Mistral con lingua e flag contestuali. Il contenuto della notifica non viene incluso.
4. Mistral restituisce una risposta parlata, `dial_phone`, `open_signal_chat` oppure, solo se consentito, `read_latest_notification`.
5. Voya valida nuovamente la direttiva ed esegue l'azione locale. Phone e Signal mostrano una conferma prima di aprire l'app esterna.

### Dalla notifica verso il Combadge

1. Arriva una notifica e Voya la salva come non letta.
2. Il badge emette il doppio segnale tramite il routing audio condiviso.
3. Circa 500 ms dopo l'inizio del segnale si apre una finestra di 4 secondi.
4. Se l'utente preme il pulsante entro la scadenza, la finestra viene consumata una sola volta e Voya ascolta.
5. L'utente può chiedere di leggere la notifica. Mistral può selezionare il tool di lettura e Voya pronuncia il testo localmente tramite TTS, segnando la notifica come letta.
6. Se il pulsante arriva dopo 4 secondi, o senza una notifica precedente, la lettura non viene abilitata.

## Compilazione e installazione

Requisiti: JDK 17, Android SDK Platform 37 e Build Tools 36.

```bash
./gradlew --no-daemon test assembleDebug assembleRelease lintDebug lintRelease
adb install -r app/build/outputs/apk/debug/voya_v*-debug.apk
```

Il file APK segue il formato `voya_v<versionName>-<versionCode>-<buildType>.apk`. Con la configurazione attuale il debug è `voya_v0.1.0-1-debug.apk` e la release è `voya_v0.1.0-1-release.apk`. La pagina **Informazioni app** legge nome, versione, build e tipo dall'applicazione installata; il filename è calcolato con la stessa regola Gradle, perché Android non conserva il nome del file dopo l'installazione.

La CI in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) esegue test, build e lint. Su `push` e avvio manuale pubblica l'APK debug rinominato come artifact `voya-debug-apk`, conservato per 30 giorni.

## Test automatici

`./gradlew test` include test JVM e test Robolectric su API 35, compatibili con JDK 17. La suite copre il menu dei modelli con ID e prezzi, selezione e salvataggio, modelli custom, distinzione tra aggiornamento modelli e test delle credenziali, navigazione home, informazioni app, notifiche e conferme Phone/Signal, direttiva di lettura, mapper e store delle notifiche, permessi, blocco dell'assistente senza ruolo, endpoint e persistenza delle impostazioni.

Questi test usano fake e non richiedono una chiave Mistral reale. Non dimostrano il funzionamento di Keystore/StrongBox, rete Mistral, microfono, TTS, Bluetooth o badge reale: per questi restano obbligatorie le prove su device in [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md). La presenza di un test non dimostra che il run sia stato completato; l'esito va verificato nella CI del commit.

## Attivazione dal badge

1. Apri **Permessi** e concedi il ruolo **Digital assistant app**.
2. Collega il badge in HFP. Se il pulsante invia BVRA, Android può avviare `ACTION_VOICE_COMMAND`.
3. Voya avvia il riconoscimento vocale, il routing Bluetooth e l'ascolto. **Compute** è opzionale.
4. **Interrompi** oppure il timeout di 60 secondi rilascia riconoscimento vocale e routing audio.

Senza ruolo assistente concesso, `AssistantActivity` non attiva il microfono. **Usa microfono del telefono** permette di collaudare gli intent senza badge.

Riferimenti: [BluetoothHeadset](https://developer.android.com/reference/android/bluetooth/BluetoothHeadset), [TextToSpeech.Engine](https://developer.android.com/reference/android/speech/tts/TextToSpeech.Engine) e [Android Keystore](https://developer.android.com/privacy-and-security/keystore).

## Privacy

- Il comando testuale viene inviato direttamente all'endpoint Mistral configurato.
- A Mistral arrivano `has_pending_notification` e `allow_notification_read`, non titolo o testo della notifica.
- La lettura avviene localmente con Android TTS dopo un comando esplicito nella finestra consentita.
- Nessuna credenziale viene salvata nel repository o in chiaro nelle SharedPreferences.

## Limiti deliberati

- Il protocollo reale del badge non è stato verificato. Se non usa BVRA serve un adapter per il suo protocollo proprietario.
- L'ascolto è push-to-talk, non una hotword sempre attiva. Android può richiedere una activity visibile per microfono e audio in background.
- Signal non espone un'API pubblica documentata per avviare chiamate arbitrarie. Il [codice Signal](https://github.com/signalapp/Signal-Android/blob/main/app/src/main/java/org/thoughtcrime/securesms/util/CommunicationActions.java) apre una conversazione dal link `signal.me`; Voya fa lo stesso e non simula una chiamata automatica. Serve un numero E.164 con `+`.
- Le notifiche sono in memoria e vanno perse alla morte del processo.
- L'icona è una risorsa vettoriale originale in stile delta Starfleet, non il file ufficiale del marchio Star Trek.
- Routing Bluetooth, TTS e pulsante reale richiedono collaudo hardware; la sola analisi statica non dimostra il comportamento sul device.

## Architettura e collaudo

Vedi [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) e [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md).
