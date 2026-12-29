# Architettura Voya

## Flussi principali

```text
NotificationListenerService / notifica demo
  -> NotificationCenter: sanificazione e filtro package proprio
  -> PendingNotificationStore + NotificationEventDispatcher
  -> CombadgeService
       -> ToneAlertPlayer: doppio beep su STREAM_VOICE_CALL
       -> NotificationInteractionWindow: apertura dopo 500 ms, durata 4.000 ms

Pulsante Combadge / input di test / Digital assistant app
  -> MainActivity, CombadgeService oppure AssistantActivity
  -> BluetoothAudioRouter e, per HFP/BVRA, HeadsetVoiceSession
  -> CombadgeController: consuma la finestra al massimo una volta
  -> VoiceCommandPolicy: Computer opzionale, nessun bypass locale per “leggi”
  -> MistralAssistantGatewayProvider
       -> MistralSettingsStore: endpoint e modello per la chat; ID agent separato per il test dedicato
       -> CredentialStore: chiave decifrata solo on demand
  -> MistralAssistantGateway -> HTTPS -> Mistral Chat Completions
  -> MistralResponseParser: valida tool e argomenti; legge solo chunk di testo, non reasoning
  -> DirectiveIntentPolicy: confronta intento e numero con il comando originale
  -> fallback testuale con tool_choice=none se il tool Phone/Signal non è coerente o ha argomenti invalidi
  -> CombadgeController: blocca una lettura non consentita
  -> AppDirectiveHandler
       -> TTS locale oppure notifica di conferma Phone/Signal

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

## Finestra di interazione con la notifica

`NotificationInteractionWindow` conserva soltanto una scadenza, non il contenuto della notifica. `open()` rinnova la scadenza a 4 secondi. `consume()` la azzera e restituisce true soltanto se la pressione arriva entro il limite. `clear()` annulla la finestra quando il servizio termina.

Il controller trasforma il consumo in `AssistantContext.allowNotificationRead` per una sola trascrizione. La richiesta Mistral contiene:

```json
{
  "command": "leggi la notifica",
  "has_pending_notification": true,
  "allow_notification_read": true,
  "locale": "it-IT"
}
```

Il tool di lettura viene dichiarato soltanto quando entrambi i flag sono true. Il parser e il controller rifiutano comunque una direttiva di lettura fuori finestra. `ReadLatestNotificationUseCase` accetta soltanto una notifica ancora non letta e la segna come letta dopo il recupero.

## Conferme Phone e Signal

`CallConfirmationRegistry` emette un token casuale con timestamp monotono, associato al canale e al numero normalizzati della `CallRequest`, e conserva soltanto la richiesta più recente. Il token scade dopo 30 secondi in modo irreversibile; una nuova richiesta, una cancellazione, un orologio che torna indietro o un riavvio del processo invalidano i token precedenti. `CallConfirmationActivity` controlla la coppia token+richiesta sia all'apertura sia prima di consumarla atomicamente per l'intent esterno. Il notifier usa un solo slot di notifica e `PendingIntent.FLAG_CANCEL_CURRENT`, così una nuova conferma sostituisce la precedente invece di lasciare azioni concorrenti. Emissione del token, creazione del `PendingIntent` e pubblicazione della notifica avvengono nella stessa transazione sincronizzata del registry; la scadenza viene valutata prima di qualsiasi mismatch. Restano soltanto `ACTION_DIAL` e `ACTION_VIEW`: nessuna chiamata parte senza conferma esplicita.

## Audio Bluetooth condiviso

`BluetoothAudioRouter` usa un insieme di proprietari. Il primo proprietario imposta `MODE_IN_COMMUNICATION` e seleziona, quando disponibile, un dispositivo `TYPE_BLUETOOTH_SCO` o `TYPE_BLE_HEADSET`. Su versioni precedenti usa il routing SCO legacy. L'ultimo rilascio ripristina `MODE_NORMAL`.

Proprietari separati evitano che il timeout di una activity interrompa il TTS del servizio o viceversa. `AndroidSpeechOutput` acquisisce il routing per ogni utterance e lo rilascia su `onDone` o `onError`. `ToneAlertPlayer` lo mantiene per tutto il doppio segnale. `HeadsetVoiceSession` lo mantiene per la sessione BVRA.

TTS usa `TextToSpeech.Engine.KEY_PARAM_STREAM` con `AudioManager.STREAM_VOICE_CALL`; anche il `ToneGenerator` usa lo stesso stream. La selezione effettiva del device e la qualità audio richiedono una prova hardware.

## Parlato conciso e interruzione

`SpeechTextSanitizer` rimuove Markdown, link, emoji ed emoticon, converte le interruzioni di riga in pausa e limita il testo a due frasi e 280 caratteri. Il prompt Mistral richiede una o due frasi in stile computer di bordo; il sanitizer resta il controllo locale obbligatorio perché il prompt non è una garanzia. La richiesta principale conserva un limite di 512 token per non troncare tool call o reasoning prima della risposta; il limite del testo parlato resta applicato localmente. Il test del modello usa 32 token e accetta una risposta reasoning valida anche senza testo finale. Tutte le richieste omettono `temperature`: la [documentazione Chat Completions](https://docs.mistral.ai/api/endpoint/chat) indica che il default varia per modello, e i modelli Mistral 5 rifiutano `temperature=0` perché controllata da `reasoning_effort`.

Ogni `CombadgeController` riceve una factory e crea un `AppDirectiveHandler` con un output di sessione. Questo output passa da `CombadgeController`, che avvia il riconoscimento su `TextToSpeech.onStart`. La parola `Computer` è riconosciuta sia nei risultati parziali sia nel risultato finale; prefissi diversi non vengono interpretati come wake word. Un `SessionToken` identifica la sessione e `speechGeneration` identifica la singola operazione vocale; `stateLock` serializza ammissione e transizioni. Ogni continuation Mistral/TTS conserva token e generation originali, senza rileggere l'identity di una sessione più recente. I timeout conservano il `SessionToken`: `stopSession(token)` rende no-op un runnable scaduto di una sessione precedente; MainActivity usa `isCurrentSession(token)` prima del solo rilascio del routing. Interrupt e input testuale cancellano il timeout e rilasciano il proprio owner immediatamente; una pressione ripetuta riprende `currentSessionToken()` per riarmare il watchdog senza prolungare una sessione diversa. **Interrompi lettura** chiama `interrupt()` senza chiudere il servizio; **Chiudi sessione** e **Stop servizio** restano azioni distinte.

`AndroidSpeechInput` alloca la `generation` all'ingresso di start/stop/close e rivalida ogni consegna sul main looper. Ogni start accettato distrugge il recognizer precedente e ne crea uno nuovo, così i callback hardware non possono passare da una sessione all'altra tramite il listener. Risultati finali ed errori usano un CAS sulla generation per consegnare un solo esito terminale; start falliti e fence-out distruggono il controller appena creato. `close()` è terminale, non blocca il caller e ritenta la pulizia a ogni chiamata se `destroy()` fallisce.

`AndroidSpeechOutput` è condiviso e serializza le utterance. Una nuova sessione che esegue un reset può interrompere il TTS altrui; non esiste un mixer per più sessioni vocali contemporanee. Il comportamento con activity, servizio e badge attivi insieme richiede collaudo device.

## Credenziali

`CredentialStore` isola il dominio dall'implementazione Android. `AndroidKeystoreCredentialStore` genera una chiave AES-256 in Android Keystore, richiede StrongBox quando disponibile e cifra il token con AES-GCM, IV casuale e AAD. Il payload versionato contiene soltanto IV e cifrato.

`ConfigurationActivity` non popola il campo con il segreto esistente. Backup, device transfer, autofill e screenshot sono disabilitati. Su dispositivo rooted o compromesso resta il limite intrinseco di un'app che usa direttamente una chiave API.

Endpoint, modello e ID agent vengono validati prima di qualsiasi scrittura. `MistralConfigurationManager` serializza snapshot e salvataggi con uno stesso lock e associa la credenziale all'endpoint canonico tramite un marker in `voya_credentials`. Il marker viene scritto prima della credenziale e le impostazioni soltanto dopo; letture e fallback verificano la corrispondenza prima di decifrare. Un salvataggio interrotto può lasciare i due store non atomici, ma la discrepanza risultante blocca HTTP finché l'utente non reinserisce la credenziale: non viene dichiarata una transazione cross-store. Le scritture usano `commit()` sincrono. Una credenziale legacy senza marker non viene decifrata: serve il reinserimento esplicito del token, che scrive una nuova associazione prima di qualsiasi HTTP. Se l'endpoint cambia, salvataggio e test richiedono il token esplicito.

`MistralRequestScope` registra la chiamata HTTP dell'operazione di Configurazione. `onDestroy()` imposta la generation chiusa e annulla lo scope senza attendere il lock sul thread main; i fence del manager, eseguiti mentre tengono lo stesso lock, bloccano le operazioni in coda prima di ogni lettura o scrittura. Un'operazione già linearizzata prima della chiusura può terminare, ma i callback UI successivi vengono ignorati. `MistralHttp` usa OkHttp `Call.cancel()`, sicuro tra thread, con redirect e retry di connessione disabilitati; un interceptor di rete dedicato a ogni chiamata rifiuta qualunque secondo scambio, compresi i follow-up automatici generati dalle risposte: una risposta 3xx è un errore e non inoltra token o body a un'altra destinazione.

## Direttive e confini di esecuzione

Mistral restituisce una risposta Chat Completions. Sono ammesse soltanto queste direttive interne:

```json
{"type":"read_latest_notification"}
{"type":"dial_phone","number":"+393331234567"}
{"type":"open_signal_chat","number":"+393331234567"}
{"type":"speak","text":"Testo da pronunciare"}
```

Mistral non riceve permessi Android e non esegue tool direttamente. Voya valida tipo, contesto e numero prima dell'esecuzione. L'output del client Conversations è separato: viene letto soltanto come testo da `outputs[type=message.output, role=assistant]` e non passa da `MistralResponseParser`, `DirectiveIntentPolicy` o `AppDirectiveHandler`, quindi non può produrre direttive Phone, Signal o notifiche. `DirectiveIntentPolicy` consente `dial_phone` soltanto se il comando normalizzato contiene un intento Phone, nessun riferimento a Signal e un numero con le stesse cifre dettate dall'utente. Consente `open_signal_chat` soltanto con un riferimento esplicito a Signal e lo stesso numero E.164. In entrambi i casi la direttiva eseguita contiene il numero normalizzato estratto dal comando, non la riformulazione del modello: per Phone questo preserva anche il `+` quando il modello lo omette. Un tool non coerente o con argomenti Phone/Signal invalidi non viene restituito al controller: `MistralAssistantGateway` ripete la richiesta con `tool_choice=none`, senza `tools`, e il parser rifiuta qualsiasi tool call anche in quella risposta. Questa eccezione specifica non intercetta errori HTTP, autenticazione, rete o lettura notifiche fuori finestra. Phone usa `ACTION_DIAL` dopo conferma. Signal apre un link `signal.me` con numero E.164 dopo conferma; il `+` resta non codificato, come richiesto dal parser Signal. La chiamata viene avviata dall'utente in Signal.

## Test ed evidenze

- Test JVM per finestra temporale, policy, controller, store, normalizzazione, endpoint, formattazione, numeri e direttive.
- Test HTTP con `HttpServer` su loopback per Bearer token, function calling, errori, parse della risposta, soli chunk `type=text`, reasoning senza testo finale e `GET /v1/models` più POST di test del modello.
- Test HTTP dedikati a `POST /v1/conversations`: path e JSON esatti, `agent_id`, input `message.input`, `stream:false`, `store:false`, output stringa/chunk con ruolo `assistant`, rifiuto di tool/reference, ruoli errati e risposte malformate, ID vuoto senza HTTP, redirect disabilitati, un solo POST con 409 e 503 con `Retry-After: 0`, un solo GET con 503 con `Retry-After: 0`, zero tentativi di connessione e zero connessioni accettate quando la cancellazione arriva prima di `execute()` e nessun fallback. Il flag `store:false` è asserto lato client, non una prova della retention server.
- Test di `MistralConfigurationManager` per marker legacy mancante, discrepanza fail-closed prima della decifrazione, endpoint canonici equivalenti, ordine marker/credenziale/impostazioni, closure in coda e tra scritture, errori e interleaving deterministico save/read.
- Test JVM per sanitizer, wake word `Computer`, risultati parziali e finali, interruzione manuale e callback tardive.
- Test Robolectric su API 35 per dropdown e prezzi dei modelli, selezione e persistenza, aggiornamento modelli con client fake, test credenziale e modello, test agent con valori non salvati, ID vuoto locale, stato occupato/doppio tocco, destroy durante un'operazione in corso, protezione della credenziale su endpoint modificato, navigazione home, informazioni app, notifiche e conferme Phone/Signal, permessi, blocco dell'assistente senza ruolo, impostazioni e mapper delle notifiche.
- Test che verificano la presenza del tool di lettura solo nel contesto autorizzato e il suo rifiuto fuori finestra.
- Test di `DirectiveIntentPolicy` per domande generiche, numeri dettati e non dettati, formato locale/internazionale, distinzione Phone/Signal e falsi positivi lessicali.
- Test HTTP che simulano tool Phone/Signal errati o malformati, verificano il fallback `tool_choice=none` senza `temperature`, rifiutano un secondo tool call e verificano che errori di servizio e notifiche fuori finestra non attivino il fallback.
- Test Robolectric dedicati ad `AndroidSpeechInput` per code start/stop/close, callback tardivi o duplicati, ordering hardware, errori di avvio e retry di `destroy()`.
- Build APK, lint e test demandati alla CI. Un test scritto non è prova che il run sia stato completato.
- Keystore, StrongBox, microfono, Bluetooth, notification access, TTS e Signal richiedono prove su device. Il badge reale richiede una verifica separata del protocollo HFP/BVRA o proprietario.
