# Voya

App Android per un assistente vocale in stile Gemini/Combadge. Mistral interpreta il comando e restituisce un'azione; **Voya valida ed esegue l'azione sul telefono**. Le chiamate richiedono sempre una conferma dell'utente.

Versione corrente: **0.7.0** (versionCode **7**).

## Configurazione minima

La home apre tre pagine separate:

1. **Configurazione Mistral**: endpoint API, token e modello selezionabile da un menu a discesa. I modelli predefiniti mostrano ID e prezzi input/output; per i modelli remoti senza listino noto viene indicato **Costo non disponibile**. **Aggiorna modelli dall'endpoint** esegue `GET /v1/models`, filtra i modelli compatibili con chat e function calling e conserva la selezione anche se il modello non è più presente nel catalogo remoto. **Testa API e token** esegue `GET /v1/models` e una richiesta Chat Completions sul modello selezionato, senza sostituire l'elenco; il salvataggio resta un passaggio separato. Una risposta di reasoning valida è accettata anche se il limite di token interrompe la generazione prima del testo finale. Il test verifica raggiungibilità e risposta chat. Sono disponibili salvataggio e rimozione della chiave. Il campo **ID agent per ricerche web** accetta l'ID REST dell'agent, non il nome `voya-assistant`, e può restare vuoto per usare la chat normale. **Testa agent di ricerca** è separato dal test chat: usa endpoint, token e ID attualmente presenti nei campi senza salvare, invia una sola `POST /v1/conversations` con `agent_id`, un input locale fisso, `stream:false` e `store:false`, e richiede una risposta testuale in `outputs[]` con tipo `message.output` e ruolo `assistant`; i redirect HTTP non vengono seguiti e OkHttp non può emettere una seconda richiesta automatica. Non chiama Chat Completions, `GET /v1/models` o API di gestione agent e non trasforma l'output in azioni. Un ID vuoto produce un errore locale senza HTTP; il test può richiamare gli strumenti dell'agent e consumare utilizzo API.
2. **Permessi**: permessi runtime per microfono, Bluetooth e notifiche, accesso al `NotificationListenerService` e ruolo **Digital assistant app**.
3. **Informazioni app**: nome dell'applicazione, `versionName`, build version `AAAAMMGG-<sha5>`, `versionCode`, tipo di build e filename APK previsto dalla build.

Endpoint predefinito: `https://api.mistral.ai/v1/chat/completions`. Modello predefinito: `ministral-3b-latest`. Un endpoint personalizzato riceve il token e i comandi dell'utente: va configurato solo se è fidato. Per evitare di divulgare la credenziale salvata, un endpoint modificato richiede il reinserimento del token durante salvataggio e test; il fallback al token salvato è consentito soltanto sullo stesso endpoint. Le azioni demo della home non sostituiscono il percorso Mistral live né sono presenti nella pagina Configurazione.

## Protezione delle credenziali

- La chiave API è cifrata con AES-GCM e una chiave non esportabile in Android Keystore, con StrongBox quando disponibile.
- La credenziale è associata all'endpoint canonico. Snapshot e salvataggi sono serializzati; una discrepanza da salvataggio interrotto blocca HTTP finché il token non viene reinserito. Le credenziali legacy senza associazione non vengono decifrate: dopo l'aggiornamento è necessario reinserire il token per associarlo esplicitamente all'endpoint.
- L'ID agent è un identificatore, non una credenziale. Sia le impostazioni sia i metadati della credenziale sono esclusi da backup e trasferimento.
- Il campo token è mascherato e write-only. Autofill e screenshot della pagina sono disabilitati; l'activity è esclusa dai recent tasks.
- Backup e trasferimento dati sono disattivati. Il token viene decifrato in memoria soltanto quando serve una richiesta.
- La chiusura della Configurazione annulla le richieste HTTP obsolete e blocca le operazioni in coda prima di ogni scrittura; un'operazione già iniziata può terminare, ma non aggiorna la vecchia UI. I redirect non vengono seguiti.
- Android Keystore non protegge da un dispositivo rooted o compromesso.

Dettagli nelle [regole di backup](app/src/main/res/xml/data_extraction_rules.xml) e nell'[adapter Keystore](app/src/main/java/it/x8k/voya/platform/AndroidKeystoreCredentialStore.kt).

## Flusso operativo

### Dal pulsante Combadge

1. L'utente preme il pulsante del badge oppure **Parla** nella notifica persistente.
2. Voya acquisisce il routing audio e avvia l'ascolto. Nella sessione HFP/BVRA usa `startVoiceRecognition(device)`.
3. Il trascritto viene inviato a Mistral con lingua e flag contestuali. Il contenuto della notifica non viene incluso.
4. Mistral restituisce una risposta parlata, `dial_phone`, `open_signal_chat` oppure, solo se consentito, `read_latest_notification`. Voya accetta sia contenuto testuale semplice sia chunk `type=text`, ignorando reasoning e altri chunk non testuali.
5. Voya valida nuovamente la direttiva e confronta Phone/Signal con intento e numero del comando originale. Un tool non coerente attiva una seconda richiesta senza tool; soltanto il testo risultante viene accettato. Il parlato viene sanificato e limitato a 280 caratteri; durante il TTS è possibile interromperlo con **Computer** o con il comando manuale. Phone e Signal mostrano una conferma prima di aprire l'app esterna.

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

Il file APK segue il formato `voya_v<versionName>-<AAAAMMGG>-<sha5>-<versionCode>-<buildType>.apk`. La build version usa la data UTC del commit e le prime cinque cifre del suo SHA; la CI esporta entrambi prima della compilazione e il fallback Git locale usa lo stesso formato `AAAAMMGG-<sha5>`, senza suffissi. Con la versione corrente il pattern è `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-debug.apk` per il debug e `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-release.apk` per la release. La pagina **Informazioni app** mostra la stessa build version e calcola il filename con la stessa regola Gradle, perché Android non conserva il nome del file dopo l'installazione.

La CI in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) esegue test, build e lint. Su `push` e avvio manuale pubblica l'APK debug rinominato come artifact `voya-debug-apk`, conservato per 30 giorni.

## Test automatici

`./gradlew test` include test JVM e test Robolectric su API 35, compatibili con JDK 17. La suite copre il menu dei modelli con ID e prezzi, selezione e salvataggio, modelli custom, test di credenziale e modello selezionato, conservazione della selezione durante il refresh, sanitizzazione del parlato, interruzione vocale e manuale, contenuto Mistral a chunk, navigazione home, informazioni app, notifiche e conferme Phone/Signal, direttiva di lettura, mapper e store delle notifiche, permessi, blocco dell'assistente senza ruolo, endpoint e persistenza delle impostazioni. Le regressioni del comando verificano che una domanda generica non esegua un tool Phone errato, che un numero non dettato venga rifiutato, che gli argomenti Phone/Signal malformati attivino il fallback e che il fallback senza tool rifiuti ulteriori tool call. Errori di servizio e letture fuori finestra non vengono convertiti in fallback. I test dell'agent verificano path, Bearer token, payload Conversations con `stream:false` e `store:false`, sola lettura di `outputs[]` testuali, rifiuto di risposte malformate, ID vuoto senza HTTP e assenza di fallback Chat Completions o gestione agent; i test Robolectric coprono valori non salvati, persistenza, stato occupato e protezione della credenziale su endpoint modificato.

I test di `AndroidSpeechInput` coprono anche code start/stop/close, callback tardivi o duplicati, sostituzione del recognizer, errori di permesso/disponibilità e cleanup dopo fallimenti.

Questi test usano fake e non richiedono una chiave Mistral reale. Non dimostrano il funzionamento di Keystore/StrongBox, rete Mistral, microfono, TTS, Bluetooth o badge reale: per questi restano obbligatorie le prove su device in [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md). La presenza di un test non dimostra che il run sia stato completato; l'esito va verificato nella CI del commit.

## Attivazione dal badge

1. Apri **Permessi** e concedi il ruolo **Digital assistant app**.
2. Collega il badge in HFP. Se il pulsante invia BVRA, Android può avviare `ACTION_VOICE_COMMAND`.
3. Voya avvia il riconoscimento vocale, il routing Bluetooth e l'ascolto. **Computer** è opzionale per i comandi normali.
4. Durante il TTS, **Computer** interrompe la lettura e permette di dettare un nuovo comando. **Interrompi lettura** è il fallback manuale; **Chiudi sessione** termina invece la sessione. Il timeout di 60 secondi rilascia riconoscimento vocale e routing audio.

Senza ruolo assistente concesso, `AssistantActivity` non attiva il microfono. **Usa microfono del telefono** permette di collaudare gli intent senza badge.

Riferimenti: [BluetoothHeadset](https://developer.android.com/reference/android/bluetooth/BluetoothHeadset), [TextToSpeech.Engine](https://developer.android.com/reference/android/speech/tts/TextToSpeech.Engine), [RecognitionListener](https://developer.android.com/reference/android/speech/RecognitionListener), [Mistral Chat Completions](https://docs.mistral.ai/api/endpoint/chat), [Mistral Conversations](https://docs.mistral.ai/api/endpoint/beta/conversations), [Mistral Reasoning](https://docs.mistral.ai/capabilities/reasoning) e [Android Keystore](https://developer.android.com/privacy-and-security/keystore).

## Privacy

- Il comando testuale viene inviato direttamente all'endpoint Mistral configurato.
- Il test agent invia soltanto un prompt fisso locale, senza notifiche, contatti o cronologia; il suo output resta testo e non viene mai mappato a azioni Android. `store:false` è verificato nel payload dei test, ma retention, logging, costi e comportamento live degli strumenti richiedono una verifica separata sull'account.
- A Mistral arrivano `has_pending_notification` e `allow_notification_read`, non titolo o testo della notifica.
- La lettura avviene localmente con Android TTS dopo un comando esplicito nella finestra consentita.
- Nessuna credenziale viene salvata nel repository o in chiaro nelle SharedPreferences.

## Limiti deliberati

- Si da per definito che il combadge usi HFP/BVRA.
- I comandi normali sono push-to-talk. Il riconoscimento della parola **Computer** è attivo solo durante il TTS, non è una hotword sempre attiva e dipende dal riconoscimento vocale e dal routing audio del device. Android può richiedere una activity visibile per microfono e audio in background.
- Signal non espone un'API pubblica documentata per avviare chiamate arbitrarie.
  ToDo: Il [codice Signal](https://github.com/signalapp/Signal-Android/blob/main/app/src/main/java/org/thoughtcrime/securesms/util/CommunicationActions.java) apre una conversazione dal link `signal.me`; Voya fa lo stesso e non simula una chiamata automatica. Testare con un utente reale
- Per Phone il numero deve essere presente nel medesimo comando. Voya non usa rubrica, cronologia o memoria di conversazioni e non aggiunge prefissi non dettati.
  ToDo: Accedere alla rubrica, solo il nome del contatto va dato, Voya deve fare una richiesta di disambiguazione qualora ci siano più numeri, se no usare quello di default.
- Senza uno strumento specifico, il prompt vieta di inventare dati in tempo reale. Questa istruzione non è una garanzia: le risposte live restano da collaudare.
- Le notifiche sono in memoria e vanno perse alla morte del processo.
- L'icona è una risorsa vettoriale originale in stile delta Starfleet, non il file ufficiale del marchio Star Trek.

## Cosa fa questa versione

- Riceve le notifiche con `NotificationListenerService`, le sanifica e le conserva in memoria senza leggerle immediatamente.
- Riproduce un doppio segnale sul canale voce e apre una finestra di **4 secondi** al termine del segnale.
- Se il pulsante viene premuto entro quella finestra, abilita per una sola sessione la lettura dell'ultima notifica non letta.
- Invia il comando a Mistral Chat Completions con function calling. Fuori dalla finestra, il tool `read_latest_notification` non viene offerto e la risposta viene comunque rifiutata se tenta di usarlo.
- Prima di eseguire Phone o Signal, verifica che il comando contenga l'intento esplicito e un numero compatibile con quello restituito dal modello. L'esecuzione usa sempre il numero normalizzato estratto dal comando; per Phone questo preserva il `+` anche se il modello lo omette. Se il tool non è coerente o i suoi argomenti Phone/Signal non sono validi, ripete la richiesta con `tool_choice=none` e accetta soltanto una risposta testuale.
- Omette `temperature` nelle richieste Chat Completions, così ogni modello usa il default supportato, inclusi i modelli reasoning Mistral 5.
- Accetta comandi con o senza il prefisso **Computer**, per esempio `chiama +39 333 123 4567` oppure `leggi la notifica`.
- Limita il parlato a testo semplice e conciso, al massimo due frasi e 280 caratteri, rimuovendo Markdown, URL, emoji ed emoticon prima del TTS. Durante la lettura, la parola **Computer** oppure il pulsante **Interrompi lettura** ferma il TTS; il riconoscimento per l'interruzione è attivo soltanto mentre Voya parla.
- Isola ogni sessione di riconoscimento con un `SpeechRecognizer` dedicato: start, stop e close invalidano i callback precedenti, risultati finali ed errori sono accettati una sola volta e le risorse vengono rilasciate anche dopo un avvio non riuscito.
- Per Phone apre `ACTION_DIAL` dopo conferma. Per Signal apre la chat `signal.me` dopo conferma; la chiamata Signal viene avviata manualmente dall'utente.
- Usa `STREAM_VOICE_CALL` per TTS e segnali. Un router condiviso seleziona il dispositivo Bluetooth SCO/BLE e mantiene il routing finché esiste almeno un proprietario attivo.
- Può essere impostata come **Digital assistant app** per gestire `ACTION_ASSIST`, `ACTION_VOICE_COMMAND` e il pulsante HFP/BVRA.
- Include input testuale e azioni demo nella home soltanto per il collaudo; la pagina Configurazione Mistral non espone modalità demo.

## Architettura e collaudo

Vedi [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) e [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md).

## Tested with

* STAR TREK™: The Next Generation Bluetooth® Communicator Badge with Chirp Sound Effect

## Licenza

Il codice sorgente e la documentazione originali di Voya sono distribuiti sotto **GNU General Public License, versione 3 only (GPL-3.0-only)**. La stessa licenza si applica ai sorgenti di test scritti per Voya. Il testo completo è in [LICENSE](LICENSE).

Le librerie di terzi, comprese quelle usate solo per i test, non vengono rilicenziate da Voya e conservano le proprie licenze. Le librerie di test non sono incluse nell'APK. Voya non dichiara che GPL-3.0-only ed EPL-1.0 siano compatibili per un'opera combinata. Le licenze e le notice dei componenti terzi sono indicate in [NOTICE](NOTICE); i testi sono nella directory [licenses](licenses).
