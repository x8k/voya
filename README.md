# Voya

App Android per un assistente vocale in stile Gemini/Combadge. Mistral interpreta i comandi generali e restituisce un'azione; **Voya valida ed esegue l'azione sul telefono**. Le chiamate richiedono sempre una conferma dell'utente. Le notifiche attive e le letture specifiche sono invece gestite interamente in locale, senza inviarne il contenuto a Mistral.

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
3. `VoiceCommandPolicy` distingue tre route: comandi locali sulle notifiche, ricerche esplicite con `cerca …`/`search …` e comandi generali. Questi ultimi raggiungono Mistral Chat Completions con comando e lingua: nessun flag o contenuto delle notifiche viene incluso.
4. Per la chat generale, Mistral restituisce una risposta parlata, `dial_phone` oppure `open_signal_chat`. Voya accetta contenuto testuale semplice e chunk `type=text`, ignorando reasoning e altri chunk non testuali. Un eventuale tool legacy `read_latest_notification` viene rifiutato.
5. Voya valida nuovamente la direttiva e confronta Phone/Signal con intento e numero del comando originale. Un tool non coerente attiva una seconda richiesta senza tool; soltanto il testo risultante viene accettato. Le normali risposte Mistral vengono sanificate e limitate a 280 caratteri; durante il TTS **Computer** consente soltanto follow-up speak-only o ricerche; Phone, Signal e notifiche richiedono una nuova PTT. Il comando manuale resta disponibile. Phone e Signal mostrano una conferma prima di aprire l'app esterna.

### Ricerca web tramite agent Mistral

1. **PTT + “cerca meteo a Milano”** oppure **PTT + “search Mistral API”** usa soltanto l'ID agent REST salvato in Configurazione. Il prefisso vuoto chiede un comando; un ID agent vuoto produce un errore locale senza HTTP soltanto quando la ricerca è richiesta, mentre la chat ordinaria continua a funzionare. `cerca notifiche …` è una ricerca esplicita, mentre `leggimi le notifiche …` resta locale.
2. Ogni turno esegue esattamente una `POST /v1/conversations` con Bearer token, `agent_id` configurato, `inputs`, `stream:false` e `store:false`. La request contiene gli input locali precedenti seguiti dalla nuova query, senza dipendere da `conversation_id` o cronologia cloud. Non esiste fallback a Chat Completions, model list, provider alternativi o API di gestione agent.
3. La cronologia è soltanto in memoria, isolata per sessione e modalità, con al massimo 20 messaggi, 4.000 caratteri UTF-16 per messaggio e 16.000 complessivi. L'eviction preserva sempre coppie user/assistant complete; uno scambio oltre il budget non viene conservato. Contiene la query e la risposta assistant non sanificata, limitata ai soli chunk testuali accettati e separata dalla proiezione TTS. Un follow-up automatico nella stessa sessione conserva la cronologia `SEARCH`; nuova PTT, nuova sessione testuale accettata, interrupt, stop e cleanup terminale la cancellano. Errori HTTP/configurazione e risposte vuote dopo la sanificazione non creano entry. Titolo, testo, etichetta app e package delle notifiche non vengono copiati automaticamente dallo store in query, cronologia o payload.
4. Sono accettati soltanto output esatti `type:"message.output"` e `role:"assistant"`. Il testo dell'agent bypassa `MistralResponseParser`, `DirectiveIntentPolicy` e `AppDirectiveHandler`. La proiezione parlata è sanificata e limitata a due frasi/280 caratteri; la cronologia conserva invece il testo grezzo accettato nei limiti di budget, così un follow-up può riferirsi anche a dettagli non pronunciati.
5. La richiesta e la sanificazione usano un executor dedicato. Token di sessione, generation vocale ed execution fence impediscono a risposte o callback obsolete di parlare o scrivere cronologia nella sessione successiva.
6. Nei follow-up automatici da barge-in sono consentiti soltanto ricerca e chat speak-only: Phone, Signal e comandi sulle notifiche richiedono una nuova PTT o l'input testuale. La limitazione vale in tutti i controller. Il riconoscitore vocale non è una barriera anti-eco: audio derivato dall'agent può ancora provocare richieste HTTP di ricerca/chat nei follow-up automatici. Questo rischio residuo è dichiarato e la limitazione non va interpretata come protezione acustica assoluta.

### Lettura locale delle notifiche

1. Il listener conserva fino a 20 notifiche attive con identità stabile (`StatusBarNotification.key`, fallback `package:id`), etichetta dell'app e stato di lettura. Aggiornamenti, rimozioni e riconciliazione alla riconnessione aggiornano lo stesso slot; il doppio segnale è dedicato soltanto alle nuove notifiche.
2. **PTT + “leggimi le notifiche attive”** legge al massimo tre riepiloghi recenti, ciascuno con etichetta app e titolo, in sequenza e senza marcare nulla come letto. Non viene effettuata alcuna richiesta alla gateway Mistral.
3. **PTT + “leggimi la notifica della e-mail”** cerca una corrispondenza univoca locale su etichetta app, titolo o package. Nessun risultato o più risultati producono lo stesso messaggio terminale privo di contenuto: nessun microfono di barge-in viene aperto e serve una nuova pressione PTT con una richiesta più specifica. Anche l'input testuale non può aggirare questo vincolo né riaprire la sessione terminata.
4. Per una corrispondenza univoca, Voya pronuncia il contenuto completo in chunk sequenziali. La preparazione cattura uno snapshot immutabile: i piani `Ready` vengono pubblicati subito, mentre riepiloghi e contenuti usano un executor dedicato separato da quello Mistral e fence cooperativi. La pubblicazione ricontrolla token, esecuzione e validità/unicità dello snapshot originale, così interrupt e nuova PTT non attendono la formattazione e un piano obsoleto non può pubblicare contenuto sostituito. L'handoff conserva e ritira per identità la sola input lease del comando; il feedback terminale la ferma prima del TTS. La notifica viene segnata come letta soltanto dopo il `DONE` naturale dell'ultimo chunk e solo se identità, versione e univocità sono ancora validi. Se il cleanup esaurisce i limiti senza poter preservare il contenuto, Voya emette soltanto un messaggio terminale generico, richiede una nuova PTT, non pronuncia alcun chunk alterato e non segna la notifica come letta. Ogni campo viene validato e sanificato separatamente prima di essere unito, senza una seconda pulizia che possa formare markup tra i confini. Il testo sanificato deve conservare almeno una lettera o un numero: output vuoti o composti soltanto da separatori attivano il feedback terminale senza match e senza marking. I chunk non spezzano mai una coppia surrogate valida; surrogate non accoppiati rendono il contenuto incomplete e attivano lo stesso feedback terminale senza marking. Errori, stop, interruzioni, update o rimozioni non la segnano come letta.
5. Contenuto, titolo ed etichetta delle notifiche non vengono copiati automaticamente nelle richieste Mistral o in una cronologia di conversazione.

## Compilazione e installazione

Requisiti: JDK 17, Android SDK Platform 37 e Build Tools 36.

```bash
./gradlew --no-daemon test assembleDebug assembleRelease lintDebug lintRelease
adb install -r app/build/outputs/apk/debug/voya_v*-debug.apk
```

Il file APK segue il formato `voya_v<versionName>-<AAAAMMGG>-<sha5>-<versionCode>-<buildType>.apk`. La build version usa la data UTC del commit e le prime cinque cifre del suo SHA; la CI esporta entrambi prima della compilazione e il fallback Git locale usa lo stesso formato `AAAAMMGG-<sha5>`, senza suffissi. Con la versione corrente il pattern è `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-debug.apk` per il debug e `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-release.apk` per la release. La pagina **Informazioni app** mostra la stessa build version e calcola il filename con la stessa regola Gradle, perché Android non conserva il nome del file dopo l'installazione.

La CI in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) esegue test, build e lint. Su `push` e avvio manuale pubblica l'APK debug rinominato come artifact `voya-debug-apk`, conservato per 30 giorni.

## Test automatici

`./gradlew test` include test JVM e test Robolectric su API 35, compatibili con JDK 17. La suite copre configurazione e modelli con ID e prezzi, selezione e salvataggio, modelli custom e refresh, test di credenziale e modello, sanitizzazione, interruzione vocale e manuale, contenuto Mistral a chunk, navigazione home, informazioni app, conferme Phone/Signal, permessi, endpoint e persistenza. I test dell'agent verificano path, Bearer token, payload Conversations con `stream:false` e `store:false`, sola lettura di `outputs[]` testuali, singolo scambio HTTP, cancellazione prima della connessione, risposte malformate, ID vuoto senza HTTP e assenza di fallback Chat Completions o gestione agent; i test Robolectric coprono valori non salvati, persistenza, stato occupato, ciclo di chiusura e protezione della credenziale su endpoint modificato. I test runtime di ricerca verificano payload multi-turn, prefissi con punteggiatura, ID agent configurato, errori locali senza HTTP, cronologia grezza separata dal TTS, budget e eviction a coppie, cleanup di sessione, fence contro callback obsolete e follow-up automatici limitati a ricerca/chat speak-only. Coprono anche trascrizioni derivate dall'agent che tentano Phone o letture notifiche e l'assenza di copia automatica dei campi delle notifiche nei payload. Per le notifiche verifica identità stabile, update/rimozione/riconciliazione, limite delle 20 entry, matching univoco, tre riepiloghi sequenziali, chunk senza troncamento con scanner lineari e cleanup limitato, feedback terminale senza marking quando il contenuto è incompleto, e marking soltanto dopo il `DONE` naturale finale. I test del controller verificano zero chiamate al provider per gli intent locali, feedback terminale senza barge-in e nuova PTT dopo ambiguità; quelli del sequencer coprono callback duplicati o tardivi, output sincroni, errori e catene rientranti con eccezioni. Test owner-aware verificano start e TTS obsoleti, stop tardivi e isolamento tra controller con output condiviso. Il fence `SessionCleanupOwner`, confinato al thread main, verifica cleanup terminale una sola volta e soppressione di callback o timeout obsoleti dopo una nuova PTT. Le regressioni Mistral conservano la validazione Phone/Signal e il fallback senza tool, verificano che il tool legacy di lettura sia rifiutato senza fallback e che flag o contenuto delle notifiche non compaiano nei payload.

I test di `AndroidSpeechInput` e `AndroidSpeechOutput` coprono anche code start/stop/close, callback tardivi o duplicati, sostituzione del recognizer, errori di permesso/disponibilità, cleanup dopo fallimenti e fence owner valutate all'allocazione e nel dispatch sul main looper. Le callback input rifiutate, anche dopo il claim terminale, lasciano lo stop dell'owner disponibile finché il cleanup hardware non viene eseguito; il sanitizer è verificato con 100.000 livelli di markup annidato, delimitatori non chiusi con timeout, seconda passata idempotente e divieto di marking per contenuto incompleto. Formatter e controller coprono anche un milione di delimitatori con timeout, preparazione asincrona senza blocco di interrupt o gateway, riverifica dello snapshot originale, soppressione di piani obsoleti e retirement per identità della sola input lease del comando.

Questi test usano fake e non richiedono una chiave Mistral reale. Non dimostrano il funzionamento di Keystore/StrongBox, rete Mistral, microfono, TTS, Bluetooth o badge reale: per questi restano obbligatorie le prove su device in [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md). La presenza di un test non dimostra che il run sia stato completato; l'esito va verificato nella CI del commit.

## Attivazione dal badge

1. Apri **Permessi** e concedi il ruolo **Digital assistant app**.
2. Collega il badge in HFP. Se il pulsante invia BVRA, Android può avviare `ACTION_VOICE_COMMAND`.
3. Voya avvia il riconoscimento vocale, il routing Bluetooth e l'ascolto. **Computer** è opzionale per i comandi normali.
4. Durante il TTS, **Computer** interrompe la lettura e consente soltanto follow-up speak-only o ricerche; Phone, Signal e notifiche richiedono una nuova PTT. **Interrompi lettura** è il fallback manuale; **Chiudi sessione** termina invece la sessione. Il timeout di 60 secondi rilascia riconoscimento vocale e routing audio.

Senza ruolo assistente concesso, `AssistantActivity` non attiva il microfono. **Usa microfono del telefono** permette di collaudare gli intent senza badge.

Riferimenti: [BluetoothHeadset](https://developer.android.com/reference/android/bluetooth/BluetoothHeadset), [TextToSpeech.Engine](https://developer.android.com/reference/android/speech/tts/TextToSpeech.Engine), [RecognitionListener](https://developer.android.com/reference/android/speech/RecognitionListener), [Mistral Chat Completions](https://docs.mistral.ai/api/endpoint/chat), [Mistral Conversations](https://docs.mistral.ai/api/endpoint/beta/conversations), [Mistral Reasoning](https://docs.mistral.ai/capabilities/reasoning) e [Android Keystore](https://developer.android.com/privacy-and-security/keystore).

## Privacy

- Il comando testuale dei comandi generali viene inviato direttamente all'endpoint Mistral configurato.
- Il test agent invia soltanto un prompt fisso locale, senza notifiche, contatti o cronologia; il suo output resta testo e non viene mai mappato a azioni Android. `store:false` è verificato nel payload dei test, ma retention, logging, costi e comportamento live degli strumenti richiedono una verifica separata sull'account.
- Le ricerche esplicite inviano la query e la sola cronologia `SEARCH` in memoria all'endpoint configurato. `store:false` è asserto nel payload client, ma non dimostra retention, logging, fatturazione o comportamento degli strumenti lato server.
- Gli intent espliciti sulle notifiche vengono risolti localmente con zero chiamate al provider Mistral. Titolo, testo ed etichetta app non vengono copiati automaticamente dallo store nei payload HTTP o nella cronologia.
- Le notifiche attive sono soltanto in memoria, con un massimo di 20 entry; non viene salvata una cronologia persistente dei contenuti letti.
- Nessuna credenziale viene salvata nel repository o in chiaro nelle SharedPreferences.

## Limiti deliberati

- Si da per definito che il combadge usi HFP/BVRA.
- I comandi normali sono push-to-talk. Il riconoscimento della parola **Computer** è attivo solo durante il TTS, non è una hotword sempre attiva e dipende dal riconoscimento vocale e dal routing audio del device. Android può richiedere una activity visibile per microfono e audio in background.
- Signal non espone un'API pubblica documentata per avviare chiamate arbitrarie.
  ToDo: Il [codice Signal](https://github.com/signalapp/Signal-Android/blob/main/app/src/main/java/org/thoughtcrime/securesms/util/CommunicationActions.java) apre una conversazione dal link `signal.me`; Voya fa lo stesso e non simula una chiamata automatica. Testare con un utente reale
- Per Phone il numero deve essere presente nel medesimo comando. Voya non usa rubrica, cronologia o memoria di conversazioni e non aggiunge prefissi non dettati.
  ToDo: Accedere alla rubrica, solo il nome del contatto va dato, Voya deve fare una richiesta di disambiguazione qualora ci siano più numeri, se no usare quello di default.
- Senza uno strumento specifico, il prompt vieta di inventare dati in tempo reale. Questa istruzione non è una garanzia: le risposte live restano da collaudare.
- L'agent di ricerca può richiamare strumenti e consumare utilizzo API. Qualità, latenza, retention e costo del servizio live richiedono collaudo con il proprio account; il limite di due frasi/280 caratteri può troncare una risposta dettagliata anche quando un follow-up richiede approfondimenti.
- Il riconoscitore vocale non distingue con certezza voce umana ed echo. Nei follow-up automatici sono bloccati Phone, Signal e notifiche, ma un audio derivato dall'agent può ancora causare richieste HTTP di ricerca o chat speak-only.
- Le notifiche sono in memoria, limitate alle 20 più recenti e vanno perse alla morte del processo. Il matching usa etichetta app, titolo e package, mai il testo privato; una richiesta ambigua richiede una nuova PTT più specifica.
- L'icona è una risorsa vettoriale originale in stile delta Starfleet, non il file ufficiale del marchio Star Trek.

## Cosa fa questa versione

- Riceve le notifiche con `NotificationListenerService` e conserva fino a 20 entry attive con identità stabile, etichetta app e stato di lettura; aggiornamenti, rimozioni e riconciliazione aggiornano lo stesso slot.
- Riproduce un doppio segnale sul canale voce soltanto per una nuova notifica, senza finestre temporali o autorizzazioni di lettura.
- Legge localmente al massimo tre riepiloghi delle notifiche attive con etichetta app e titolo, in sequenza e senza marcare nulla come letto.
- Legge il contenuto completo soltanto per una corrispondenza univoca, a chunk sequenziali; la notifica viene segnata come letta soltanto dopo il `DONE` naturale finale. Errori, interruzioni, aggiornamenti, rimozioni o una nuova ambiguità invalidano l'operazione. Richieste assenti o ambigue chiudono la sessione e richiedono una nuova PTT.
- Distingue le ricerche esplicite `cerca …`/`search …` dalla chat e dalle letture locali. Usa l'ID agent configurato con una sola Conversations per turno e una cronologia `SEARCH` volatile, isolata per sessione e limitata per coppie e caratteri.
- Separa la risposta grezza conservata nella cronologia dalla proiezione TTS sanificata. Nei follow-up automatici consente soltanto ricerca e chat speak-only; Phone, Signal e notifiche richiedono una nuova PTT o input testuale.
- Invia a Mistral Chat Completions soltanto i comandi generali, con function calling Phone/Signal. Il tool legacy `read_latest_notification` non viene offerto e, se restituito, è rifiutato senza fallback.
- Prima di eseguire Phone o Signal, verifica che il comando contenga l'intento esplicito e un numero compatibile con quello restituito dal modello. L'esecuzione usa sempre il numero normalizzato estratto dal comando; per Phone questo preserva il `+` anche se il modello lo omette. Se il tool non è coerente o i suoi argomenti Phone/Signal non sono validi, ripete la richiesta con `tool_choice=none` e accetta soltanto una risposta testuale.
- Omette `temperature` nelle richieste Chat Completions, così ogni modello usa il default supportato, inclusi i modelli reasoning Mistral 5.
- Accetta comandi con o senza il prefisso **Computer**, per esempio `chiama +39 333 123 4567` oppure `leggimi le notifiche attive`.
- Limita le normali risposte Mistral a testo semplice e conciso, al massimo due frasi e 280 caratteri, rimuovendo Markdown, URL, emoji ed emoticon prima del TTS. Il contenuto delle notifiche viene sanificato una sola volta con cleanup a budget deterministico e verifica finale di stabilità, distribuito su chunk sequenziali da al massimo 279 caratteri, senza un'ulteriore sanificazione durante il dispatch né troncamento del testo complessivo. Se il cleanup esaurisce i limiti documentati, il contenuto viene marcato come incompleto: nessun chunk alterato viene pronunciato, un messaggio terminale generico richiede una nuova PTT e la notifica non viene segnata come letta. Durante la lettura, la parola **Computer** oppure il pulsante **Interrompi lettura** ferma il TTS; il riconoscimento per l'interruzione è attivo soltanto mentre Voya parla.
- Distingue il completamento naturale della TTS (`DONE`) da errori (`ERROR`) e stop o sostituzioni (`STOPPED`), ignorando callback di utterance obsolete.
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
