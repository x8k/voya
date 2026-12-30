# Architettura Voya

## Flussi principali

```text
NotificationListenerService / notifica demo
  -> StatusBarNotificationMapper: StatusBarNotification.key (fallback package:id) + app label
  -> NotificationCenter: sanificazione e filtro package proprio/group summary
  -> PendingNotificationStore: massimo 20 slot attivi versionati
  -> NotificationEventDispatcher: Added / Updated / Removed / Reconciled
       -> CombadgeService -> ToneAlertPlayer soltanto per Added
       -> MainActivity -> refresh dallo snapshot autorevole dello store

Pulsante Combadge / input di test / Digital assistant app
  -> MainActivity, CombadgeService oppure AssistantActivity
  -> BluetoothAudioRouter e, per HFP/BVRA, HeadsetVoiceSession
  -> CombadgeController -> VoiceCommandPolicy: Computer opzionale
       ├─ intent notifiche -> LocalNotificationCommandProcessor
       │    -> matching locale univoco -> SpeechSequencer -> TTS di sessione
       │    -> markRead atomico soltanto dopo il DONE naturale finale
       │    -> assente/ambiguo/invalido -> TTS terminale senza barge-in
       │       -> chiusura della sessione e nuova PTT richiesta
       ├─ cerca/search esplicito -> MistralAssistantGatewayProvider.search
       │    -> MistralConfigurationManager.readSearchConfiguration: endpoint, token e ID agent
       │    -> MistralConversationService.search -> una POST /v1/conversations per turno
       │    -> ConversationHistory SEARCH volatile + query corrente in inputs[]
       │    -> soli message.output/assistant -> sanitizer -> TTS diretto, mai direttiva
       └─ comando generale -> MistralAssistantGatewayProvider
            -> MistralSettingsStore: endpoint e modello per la chat; ID agent separato per la ricerca
            -> CredentialStore: chiave decifrata solo on demand
            -> MistralAssistantGateway -> HTTPS -> Mistral Chat Completions
            -> MistralResponseParser: Speak / Phone / Signal; legacy read rifiutato
            -> DirectiveIntentPolicy e fallback testuale con tool_choice=none
            -> AppDirectiveHandler -> TTS oppure conferma Phone/Signal

ConfigurationActivity
  -> MistralSettingsStore + AndroidKeystoreCredentialStore
  -> MistralModelCatalog + MistralModelAdapter -> Spinner con ID e prezzi
  -> Aggiorna modelli: MistralModelService.list() -> GET /v1/models
  -> Testa API e token: testCredential() -> GET /v1/models
       + testModel(modello selezionato) -> POST /v1/chat/completions
       -> testo oppure reasoning valido; non è una prova function calling
  -> Testa agent di ricerca: MistralConversationService.ask(agentId, prompt fisso)
       -> POST /v1/conversations con agent_id, inputs[message.input], stream:false, store:false
       -> soltanto outputs[type=message.output] con contenuto testuale
       -> nessuno fallback Chat Completions, nessuna API di gestione agent, nessuna azione Android

PermissionsActivity
  -> permessi runtime, Notification Listener Settings e AssistantRoleManager
```

Non esistono moduli backend o server locali. `MainActivity` contiene azioni operative e riepilogo; configurazione Mistral e permessi sono in due activity separate.

## Store e lettura locale delle notifiche

`StatusBarNotificationMapper` usa `StatusBarNotification.key` come identità stabile e ripiega su `package:id`; `postTime` resta un metadato e non partecipa all'identità. Risolve anche l'etichetta app con fallback al package. `EXTRA_BIG_TEXT` viene preferito soltanto se non vuoto, altrimenti il mapper usa `EXTRA_TEXT`. Il listener applica lo stesso upsert a post e update, rimuove le entry in `onNotificationRemoved` e riconcilia lo store con `activeNotifications` in `onListenerConnected`. Un update che diventa vuoto o group summary rimuove il precedente contenuto.

`InMemoryPendingNotificationStore` conserva al massimo 20 slot, ordinati per versione di post/update ed esposti in snapshot immutabili dal più recente. Il salvataggio identico è un no-op. Un update del contenuto incrementa la versione e ripristina lo stato non letto; una variazione del solo timestamp preserva la lettura. La riconciliazione identica non incrementa versioni né invalida i callback. L'eviction elimina la versione più vecchia.

Il matching normalizza soltanto etichetta app, titolo e package, mai il testo privato. `NotificationLookup.Unique` conserva snapshot, versione e query. `markRead` verifica sotto lo stesso lock che la versione è ancora attiva e che la query ha ancora esattamente una corrispondenza prima di impostare `read=true`; update, rimozione, eviction o un nuovo match concorrente fanno fallire l'operazione.

`LocalNotificationCommandProcessor` prepara al massimo tre riepiloghi app+titolo oppure i chunk del contenuto univoco. `NotificationSpeechFormatter` usa `sanitizeFullDetailed`, propaga `contentComplete` e divide il testo completo in utterance da al massimo due frasi/279 caratteri. Ogni campo sorgente viene validato e sanificato indipendentemente; soltanto dopo i campi vengono uniti, senza un secondo cleanup, così nessun pattern può formarsi attraverso i confini. Valida le coppie surrogate nel testo sorgente prima del cleanup e nuovamente nel risultato prima del chunking: UTF-16 malformato, anche dentro markup che verrebbe rimosso, produce contenuto incomplete senza chunk, e un confine che cadrebbe tra high e low surrogate viene spostato indietro di un'unità, preservando il code point e il limite UTF-16. Il risultato deve inoltre contenere almeno una lettera o un numero Unicode: output vuoti o composti soltanto da separatori sono `contentComplete=false`, senza utterance né match, e il processor usa sempre il piano terminale con nuova PTT. Se il contenuto è incompleto, non produce chunk: il processor restituisce un feedback terminale generico con nuova PTT richiesta e senza match, quindi il controller non esegue il piano di lettura né il marking. `prepareActiveNotifications` e `prepareReadNotification` catturano subito snapshot immutabili; un piano `Ready` viene eseguito immediatamente, mentre `Active` e `Content` deferiscono soltanto la formattazione. Quest'ultima usa `notificationExecutor`, separato dall'`ioExecutor` Mistral, con fence cooperativi controllati durante cleanup e chunking: una cancellazione interrompe la preparazione senza pubblicarla. `callbackExecutor` riverifica token e `notificationSequence` sotto `stateLock`, poi `revalidate` confronta lo snapshot originale con identità, versioni e univocità correnti: se non è più valido viene usato il feedback terminale, e un piano obsoleto non tocca la sessione sostitutiva. Il comando conserva l'`InputLease` fino alla selezione o pubblicazione; un piano normale ritira soltanto quella stessa identità, mentre uno terminale ferma l'input prima del TTS, senza che uno stop tardivo possa colpire una lease sostitutiva. Il taglio dei chunk usa indici e `substring`, senza `drop` ripetuti né copie quadratiche. `SpeechSequencer` serializza le utterance con ticket di generazione su Speak/Complete, barrier per sostituzione/cancellazione e drain iterativo anche per output sincroni o catene rientranti. Callback duplicati o obsoleti sono ignorati; un'eccezione in un callback non perde il lavoro rientrante già accettato e viene rilanciata dopo il drain. Il controller interrompe l'audio e invalida il batch su interrupt o nuova sessione.

Il marking attraversa anche un fence del controller: session token e `notificationSequence` vengono controllati sotto `stateLock`, lo stesso lock usato da interrupt e dai nuovi comandi. Una lettura che completa prima dell'interrupt può essere registrata; una che completa dopo non può segnare come letta un contenuto obsoleto. Errori e `STOPPED` non segnano mai la notifica come letta.

Per query assente, ambigua o malformata, il controller usa un percorso TTS terminale separato: non avvia barge-in, pronuncia lo stesso messaggio generico senza dettagli e chiude la sessione al termine. Una nuova PTT durante il feedback invalida il callback precedente e mantiene la nuova sessione. Dopo la chiusura serve una nuova PTT: l'input testuale non può riaprire la sessione né aggirare questo vincolo.

I comandi locali non chiamano neppure `AssistantGatewayProvider.get()`. Per i comandi generali la richiesta Mistral contiene soltanto command e locale oltre a modello e tool Phone/Signal: nessun flag o contenuto delle notifiche è disponibile al gateway.

## Ricerca runtime con agent Conversations

`VoiceCommandPolicy` riconosce soltanto il prefisso esplicito `cerca` oppure `search`, con wake word opzionale, e lo valuta prima del matching lessicale delle notifiche: `cerca notifiche …` può quindi raggiungere l'agent, mentre `leggi/leggimi … notifiche …` resta locale. Un prefisso senza query produce `RequestCommand`. Anche i prefissi seguiti da punteggiatura restano nel percorso dedicato: una query con lettere o numeri usa `Search`, altrimenti `RequestCommand`, senza fallback alla chat. Una parola come `searching` resta chat generale.

`AssistantGatewayProvider.search` è separato da `get()` e ha un default fail-closed per i fake e gli altri provider. `MistralAssistantGatewayProvider` usa `readSearchConfiguration` sotto il medesimo `configurationLock` della chat: valida endpoint e ID agent normalizzato, verifica il marker della credenziale prima della decifrazione e non modifica `readGateway`. ID agent vuoto e query vuota sono errori locali senza HTTP; l'ID vuoto non disabilita la chat ordinaria.

`MistralConversationService.ask` delega alla stessa implementazione con cronologia vuota, preservando il payload del pulsante di test. `search` aggiunge prima gli entry precedenti e poi la query corrente: user = `object:entry`, `type:message.input`, `role:user`; assistant = `object:entry`, `type:message.output`, `role:assistant`; il contenuto testuale è obbligatorio e viene trimmed. Ogni turno invia tutti questi input locali con `agent_id`, `stream:false` e `store:false`, senza `conversation_id`, model list, Chat Completions, management API, redirect o secondo scambio. La response accetta soltanto output esatti `message.output`/`assistant` con contenuto testuale.

`ConversationHistory` è soltanto in memoria, con chiave `(SessionToken, ConversationMode)`, al massimo 20 messaggi, 4.000 caratteri UTF-16 per messaggio e 16.000 complessivi. Append ed eviction accettano soltanto coppie user/assistant complete; la capacità dispari viene arrotondata per difetto e uno scambio oltre il budget non viene conservato. Il controller cattura lo snapshot `SEARCH` prima della richiesta e conserva la risposta grezza accettata, separata dalla proiezione TTS sanificata. Nei tre host Android `searchExecutor` è dedicato e chiuso nel destroy; il default del costruttore usa `ioExecutor` per i test e i caller legacy. Provider e sanificazione sono seguiti da fence su token, `speechGeneration` e `notificationSequence`, riverificati anche in `callbackExecutor`. Solo un risultato corrente accoda la coppia e chiama `speakWithBargeInLocked(..., sanitize=false)`. Errori e output vuoti dopo cleanup parlano un feedback ma non scrivono cronologia.

La cronologia della vecchia sessione viene cancellata in `startSessionLocked`, nella nuova sessione testuale accettata, in `stopInternalLocked` e nel cleanup terminale vincente. `resetSpeechLocked` non la cancella indiscriminatamente: un follow-up di barge-in conserva lo stesso token e può riusare lo storico `SEARCH`. MainActivity, CombadgeService e AssistantActivity possiedono ciascuno un `searchExecutor` single-thread e lo chiudono nei rispettivi destroy.

## Limite dei follow-up automatici

`onBargeInTranscript` passa `automaticFollowUp=true` a `handleTranscriptLocked`. In questa modalità sono consentiti `Search`, feedback testuali e chat il cui esito è `AssistantDirective.Speak`; una direttiva Phone/Signal viene sostituita dal prompt che richiede PTT senza raggiungere `AppDirectiveHandler`. I rami ReadActiveNotifications, ReadNotification e InvalidNotification vengono rifiutati prima di preparare o eseguire il processor locale. Una nuova PTT o `onTranscript` usa invece il percorso completo precedente. La regola vale per il barge-in automatico di tutti i controller, così un altro controller non può aggirarla tramite l'output condiviso.

Il riconoscitore non prova l'origine umana dell'audio: echo, riverbero o Bluetooth possono ancora generare una richiesta HTTP di ricerca/chat speak-only nei follow-up automatici. Il rischio residuo è accettato e documentato; il fence blocca le azioni Phone/Signal/notifiche, non promette protezione anti-eco.

## Conferme Phone e Signal

`CallConfirmationRegistry` emette un token casuale con timestamp monotono, associato al canale e al numero normalizzati della `CallRequest`, e conserva soltanto la richiesta più recente. Il token scade dopo 30 secondi in modo irreversibile; una nuova richiesta, una cancellazione, un orologio che torna indietro o un riavvio del processo invalidano i token precedenti. `CallConfirmationActivity` controlla la coppia token+richiesta sia all'apertura sia prima di consumarla atomicamente per l'intent esterno. Il notifier usa un solo slot di notifica e `PendingIntent.FLAG_CANCEL_CURRENT`, così una nuova conferma sostituisce la precedente invece di lasciare azioni concorrenti. Emissione del token, creazione del `PendingIntent` e pubblicazione della notifica avvengono nella stessa transazione sincronizzata del registry; la scadenza viene valutata prima di qualsiasi mismatch. Restano soltanto `ACTION_DIAL` e `ACTION_VIEW`: nessuna chiamata parte senza conferma esplicita.

## Audio Bluetooth condiviso

`BluetoothAudioRouter` usa un insieme di proprietari. Il primo proprietario imposta `MODE_IN_COMMUNICATION` e seleziona, quando disponibile, un dispositivo `TYPE_BLUETOOTH_SCO` o `TYPE_BLE_HEADSET`. Su versioni precedenti usa il routing SCO legacy. L'ultimo rilascio ripristina `MODE_NORMAL`.

Proprietari separati evitano che il timeout di una activity interrompa il TTS del servizio o viceversa; MainActivity usa un owner diverso per ogni istanza. `AndroidSpeechOutput` acquisisce il routing per ogni utterance e lo rilascia su `onDone` naturale, `onError`, stop o sostituzione. Espone `DONE`, `ERROR` e `STOPPED`, ignora callback con utterance ID obsoleto e limita gli stop owned alla richiesta con lo stesso owner. `ToneAlertPlayer` mantiene il routing per tutto il doppio segnale. `HeadsetVoiceSession` lo mantiene per la sessione BVRA.

TTS usa `TextToSpeech.Engine.KEY_PARAM_STREAM` con `AudioManager.STREAM_VOICE_CALL`; anche il `ToneGenerator` usa lo stesso stream. La selezione effettiva del device e la qualità audio richiedono una prova hardware.

## Parlato conciso e interruzione

`SpeechTextSanitizer.sanitize` rimuove Markdown, link, emoji ed emoticon, converte le interruzioni di riga in pausa e limita le normali risposte Mistral a due frasi e 280 caratteri. `sanitizeFullDetailed` applica la stessa pulizia senza accorciare il testo e dichiara `contentComplete`; `NotificationSpeechFormatter` lo usa per distribuire il contenuto completo su chunk sequenziali da al massimo due frasi/279 caratteri. Markdown e tag HTML sono sostituiti da scanner lineari con delimitatori precomputati, senza il backtracking quadratico delle regex precedenti nemmeno con delimitatori non chiusi. Sanitizer, scanner e formatter valutano la fence a ogni passaggio e, nei cicli sui caratteri, ogni 4.096 caratteri; `SpeechProcessingCancelled` interrompe cooperativamente un piano obsoleto senza pubblicarlo. Il cleanup si ferma appena il testo è stabile; altrimenti usa al massimo 128 passare oppure 100.000 caratteri cumulativi, seguiti sempre da una verifica finale di stabilità. Se i limiti sono esauriti, il fallback lineare conservativo restituisce `contentComplete=false`: il formatter non emette chunk, il processor usa il feedback terminale di contenuto illeggibile con nuova PTT e il controller non segna la notifica come letta. Il wrapper `sanitizeFull` conserva il fallback testuale per le normali risposte, ma non è usato per il contenuto delle notifiche. Le notifiche usano `speakSanitizedOwned`, quindi controller e Android non applicano una seconda sanificazione e i nuovi confini tra chunk non alterano il contesto delle regex. Il limite di 279 caratteri evita anche la soglia di `shorten`.

Il prompt Mistral richiede una o due frasi in stile computer di bordo; il sanitizer resta il controllo locale obbligatorio perché il prompt non è una garanzia. La richiesta principale conserva un limite di 512 token per non troncare tool call o reasoning prima della risposta. Il test del modello usa 32 token e accetta una risposta reasoning valida anche senza testo finale. Tutte le richieste omettono `temperature`: la [documentazione Chat Completions](https://docs.mistral.ai/api/endpoint/chat) indica che il default varia per modello, e i modelli Mistral 5 rifiutano `temperature=0` perché controllata da `reasoning_effort`.

Ogni `CombadgeController` pubblica uno `StateSnapshot` volatile immutabile e assegna a ogni riconoscimento/TTS un `InputLease` o `OutputLease` con owner identità univoca. Le fence verso la piattaforma leggono soltanto snapshot e owner volatili, senza acquisire lock; vengono valutate all'ingresso, durante l'allocazione della generation e nel dispatch sul main looper. Le chiamate raw `startOwned`, `speakOwned` e `stopOwned` avvengono fuori da `stateLock`. Uno stop ritardato cattura il solo owner della propria lease: se è già presente una sostituzione, anche su un output condiviso tra controller, è un no-op. Una nuova richiesta vocale può ancora sostituire globalmente l'utterance attiva, preservando un solo flusso audio.

La parola `Computer` è riconosciuta sia nei risultati parziali sia nel risultato finale; prefissi diversi non vengono interpretati come wake word. Un `SessionToken` identifica la sessione e `speechGeneration` identifica la singola operazione vocale. Una PTT ripetuta restituisce atomicamente il token corrente senza avanzare lo snapshot; `onTranscript` restituisce `null` quando serve una nuova PTT e in quel caso non modifica il feedback terminale. I timeout conservano il `SessionToken` e `stopSession(token)` rende no-op un runnable obsoleto. MainActivity, CombadgeService e AssistantActivity registrano il token posseduto in `SessionCleanupOwner`, confinato al thread main che lo crea; timeout e `terminalSessionListener` eseguono il cleanup soltanto per quel token e al massimo una volta. Il listener terminale accoda il cleanup sul main handler. Interrupt, chiusura e input testuale **accettato** cancellano ownership e watchdog; input rifiutato li preserva. **Interrompi lettura** chiama `interrupt()` senza chiudere il servizio; **Chiudi sessione** e **Stop servizio** restano azioni distinte.

`AndroidSpeechInput` supporta operazioni owned con owner identità e fence atomiche non bloccanti. `startOwned` valuta la fence prima e durante l'allocazione della `generation`, poi di nuovo sul main looper prima di distruggere o creare un recognizer. `stopOwned` invalida soltanto l'owner corrispondente e ricontrolla owner/generation nel dispatch, così uno stop obsoleto non può cancellare una sostituzione. Ogni start accettato distrugge il recognizer precedente; risultati finali ed errori consegnano un solo esito terminale. Il claim terminale conserva il tag owner durante la fence finale e lo ritira soltanto dopo una validazione atomica che accetta la callback. Ogni callback rifiutata lascia quindi disponibili `stopOwned`, sostituzione e `close()`. Start falliti e fence-out distruggono soltanto il controller appena creato. `close()` è terminale, non blocca il caller e ritenta la pulizia a ogni chiamata se `destroy()` fallisce.

`AndroidSpeechOutput` è condiviso e conserva owner/fence nelle richieste pending e active. Le richieste `speakSanitizedOwned` saltano soltanto la pulizia ripetuta, conservando owner e fence. La fence viene ricontrollata nel post iniziale, in `speakNow` anche dopo l'attesa del engine, in `onStart` e nel completamento: un esito naturale ottenuto dopo la perdita della fence diventa `STOPPED`. `stopOwned` agisce soltanto su pending/active con lo stesso owner e non tocca engine, routing o callback di un altro owner; lo `stop()` legacy resta globale. Una nuova richiesta sostituisce l'utterance attiva con `QUEUE_FLUSH` e `SpeechSequencer` serializza i batch senza sovrapporli: non esiste un mixer per più sessioni vocali contemporanee. Il comportamento con activity, servizio e badge attivi insieme richiede collaudo device.

## Credenziali

`CredentialStore` isola il dominio dall'implementazione Android. `AndroidKeystoreCredentialStore` genera una chiave AES-256 in Android Keystore, richiede StrongBox quando disponibile e cifra il token con AES-GCM, IV casuale e AAD. Il payload versionato contiene soltanto IV e cifrato.

`ConfigurationActivity` non popola il campo con il segreto esistente. Backup, device transfer, autofill e screenshot sono disabilitati. Su dispositivo rooted o compromesso resta il limite intrinseco di un'app che usa direttamente una chiave API.

Endpoint, modello e ID agent vengono validati prima di qualsiasi scrittura. `MistralConfigurationManager` serializza snapshot e salvataggi con uno stesso lock e associa la credenziale all'endpoint canonico tramite un marker in `voya_credentials`. Il marker viene scritto prima della credenziale e le impostazioni soltanto dopo; letture e fallback verificano la corrispondenza prima di decifrare. Un salvataggio interrotto può lasciare i due store non atomici, ma la discrepanza risultante blocca HTTP finché l'utente non reinserisce la credenziale: non viene dichiarata una transazione cross-store. Le scritture usano `commit()` sincrono. Una credenziale legacy senza marker non viene decifrata: serve il reinserimento esplicito del token, che scrive una nuova associazione prima di qualsiasi HTTP. Se l'endpoint cambia, salvataggio e test richiedono il token esplicito.

`MistralRequestScope` registra la chiamata HTTP dell'operazione di Configurazione. `onDestroy()` imposta la generation chiusa e annulla lo scope senza attendere il lock sul thread main; i fence del manager, eseguiti mentre tengono lo stesso lock, bloccano le operazioni in coda prima di ogni lettura o scrittura. Un'operazione già linearizzata prima della chiusura può terminare, ma i callback UI successivi vengono ignorati. `MistralHttp` usa OkHttp `Call.cancel()`, sicuro tra thread, con redirect e retry di connessione disabilitati; un interceptor di rete dedicato a ogni chiamata rifiuta qualunque secondo scambio, compresi i follow-up automatici generati dalle risposte: una risposta 3xx è un errore e non inoltra token o body a un'altra destinazione.

## Direttive e confini di esecuzione

Mistral restituisce una risposta Chat Completions. Sono ammesse soltanto queste direttive interne:

```json
{"type":"dial_phone","number":"+393331234567"}
{"type":"open_signal_chat","number":"+393331234567"}
{"type":"speak","text":"Testo da pronunciare"}
```

Mistral non riceve permessi Android e non esegue tool direttamente. Voya valida tipo, contesto e numero prima dell'esecuzione. L'output del client Conversations, sia nel test sia nella ricerca runtime, è separato: viene letto soltanto come testo da `outputs[type=message.output, role=assistant]` e non passa da `MistralResponseParser`, `DirectiveIntentPolicy` o `AppDirectiveHandler`, quindi non viene convertito direttamente in direttive Phone, Signal o notifiche. I follow-up automatici applicano invece il limite speak-only documentato sopra. `DirectiveIntentPolicy` consente `dial_phone` soltanto se il comando normalizzato contiene un intento Phone, nessun riferimento a Signal e un numero con le stesse cifre dettate dall'utente. Consente `open_signal_chat` soltanto con un riferimento esplicito a Signal e lo stesso numero E.164. In entrambi i casi la direttiva eseguita contiene il numero normalizzato estratto dal comando, non la riformulazione del modello: per Phone questo preserva anche il `+` quando il modello lo omette. Un tool non coerente o con argomenti Phone/Signal invalidi non viene restituito al controller: `MistralAssistantGateway` ripete la richiesta con `tool_choice=none`, senza `tools`, e il parser rifiuta qualsiasi tool call anche in quella risposta. Il tool legacy `read_latest_notification` non è supportato e viene rifiutato senza fallback; errori HTTP, autenticazione e rete non vengono convertiti in fallback. Phone usa `ACTION_DIAL` dopo conferma. Signal apre un link `signal.me` con numero E.164 dopo conferma; il `+` resta non codificato, come richiesto dal parser Signal. La chiamata viene avviata dall'utente in Signal.

## Test ed evidenze

- Test JVM per identità stabile, versioni, eviction, rimozione/riconciliazione, matching e marking atomico dello store, normalizzazione, endpoint, numeri e direttive.
- Test JVM del controller per zero provider call negli intent locali, tre riepiloghi sequenziali, marking dopo il solo `DONE` finale, feedback terminale senza barge-in, contenuto incompleto da 100.027 caratteri senza chunk alterati né marking, nuova PTT, un milione di delimitatori con timeout, caller, interrupt e gateway non bloccati durante la preparazione, riverifica dello snapshot originale e retirement per identità della sola input lease del comando, soppressione di piani obsoleti e invalidazione su interrupt o nuovo comando.
- Test JVM della ricerca runtime per prefissi con punteggiatura, cronologia grezza separata dal TTS, isolamento per token/modalità, coppie atomiche, capacità e budget, cleanup di sessione, fence delle callback, privacy delle notifiche e follow-up automatici limitati a ricerca/chat speak-only. I casi acustici simulati verificano che Phone e letture notifiche richiedano PTT.
- Test JVM di `SessionCleanupOwner` per cleanup terminale esattamente una volta, eventi obsoleti dopo una nuova PTT, confinement sul thread creatore e cleanup dopo una sessione già chiara dal controller.
- Test JVM di sanitizer, formatter e sequencer per scanner lineari, delimitatori non chiusi con timeout, cleanup limitato, fallback stabile con 100.000 livelli annidati, chunking lineare di un milione di caratteri, confini Unicode senza spezzare coppie surrogate, categorie LETTER_NUMBER/OTHER_NUMBER ammesse, assenza di markup tra campi, UTF-16 malformato, output vuoti o soli separatori senza chunk né match, contenuto incompleto senza chunk né marking, chunk idempotenti senza troncamento, output sincroni, errori, callback duplicati/tardivi, cancellazione, batch rientranti ed eccezioni durante catene rientranti.
- Test JVM owner-aware del controller per start/TTS obsoleti, stop tardivi, isolamento tra controller con output condiviso, PTT ripetuta e input rifiutato.
- Test JVM per le normali risposte, wake word `Computer`, risultati parziali e finali, interruzione manuale e callback tardive.
- Test Robolectric su API 35 per configurazione, modelli e agent: dropdown e prezzi, selezione e persistenza, refresh con client fake, test credenziale e modello, valori agent non salvati, ID vuoto, stato occupato/doppio tocco, destroy durante un'operazione e protezione della credenziale su endpoint modificato. Coprono inoltre mapper e listener con chiave stabile, app label, fallback da BIG_TEXT vuoto e update/removal/riconciliazione; `AndroidSpeechOutput` con owner/fence, `DONE`, `ERROR`, `STOPPED` e sostituzioni; le suite su attività, permessi, informazioni app e conferme.
- Test HTTP con `HttpServer` su loopback per Bearer token, function calling, errori, parse della risposta, soli chunk `type=text`, reasoning e model test. Verificano anche assenza di flag/contenuto delle notifiche e rifiuto del tool legacy senza fallback.
- Test HTTP dedikati a `POST /v1/conversations`: path e JSON esatti, `agent_id`, input user/assistant multi-turn con la query corrente ultima, `stream:false`, `store:false`, output testuale con ruolo `assistant`, rifiuto di tool/reference e risposte malformate, ID vuoto senza HTTP, redirect disabilitati, un solo POST con 409 o 503 e nessun fallback. `store:false` è asserto lato client, non prova la retention server.
- Test di `MistralRequestScope` con una call GET costruita nel test: la cancellazione prima di `execute()` produce zero `connectStart` e zero connessioni accettate. Questa evidenza non viene presentata come test POST Conversations.
- Test di `MistralConfigurationManager` per marker legacy mancante, discrepanza fail-closed prima della decifrazione, endpoint canonici equivalenti, ordine marker/credenziale/impostazioni, closure in coda e tra scritture, errori e interleaving deterministico save/read.
- Test di `DirectiveIntentPolicy` per domande generiche, numeri dettati e non dettati, formato locale/internazionale, distinzione Phone/Signal e falsi positivi lessicali.
- Test Robolectric dedicati ad `AndroidSpeechInput` per code start/stop/close, callback tardivi o duplicati, ordering hardware, owner/fence all'allocazione e nel dispatch, rejection prima e dopo il claim terminale con cleanup hardware, errori di avvio e retry di `destroy()`.
- Build APK, lint e test demandati alla CI. Un test scritto non è prova che il run sia stato completato.
- Keystore, StrongBox, microfono, Bluetooth, notification access, TTS e Signal richiedono prove su device. Il badge reale richiede una verifica separata del protocollo HFP/BVRA o proprietario.
