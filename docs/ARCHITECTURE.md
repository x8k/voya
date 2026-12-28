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
  -> VoiceCommandPolicy: Compute opzionale, nessun bypass locale per “leggi”
  -> MistralAssistantGatewayProvider
       -> MistralSettingsStore: endpoint e modello
       -> CredentialStore: chiave decifrata solo on demand
  -> MistralAssistantGateway -> HTTPS -> Mistral Chat Completions
  -> MistralResponseParser: valida tool e argomenti rispetto al contesto
  -> CombadgeController: blocca una lettura non consentita
  -> AppDirectiveHandler
       -> TTS locale oppure notifica di conferma Phone/Signal

ConfigurationActivity
  -> MistralSettingsStore + AndroidKeystoreCredentialStore
  -> MistralModelCatalog + MistralModelAdapter -> Spinner con ID e prezzi
  -> Aggiorna modelli: MistralModelService.list() -> GET /v1/models
  -> Testa API e token: MistralModelService.testCredential() -> GET /v1/models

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

## Audio Bluetooth condiviso

`BluetoothAudioRouter` usa un insieme di proprietari. Il primo proprietario imposta `MODE_IN_COMMUNICATION` e seleziona, quando disponibile, un dispositivo `TYPE_BLUETOOTH_SCO` o `TYPE_BLE_HEADSET`. Su versioni precedenti usa il routing SCO legacy. L'ultimo rilascio ripristina `MODE_NORMAL`.

Proprietari separati evitano che il timeout di una activity interrompa il TTS del servizio o viceversa. `AndroidSpeechOutput` acquisisce il routing per ogni utterance e lo rilascia su `onDone` o `onError`. `ToneAlertPlayer` lo mantiene per tutto il doppio segnale. `HeadsetVoiceSession` lo mantiene per la sessione BVRA.

TTS usa `TextToSpeech.Engine.KEY_PARAM_STREAM` con `AudioManager.STREAM_VOICE_CALL`; anche il `ToneGenerator` usa lo stesso stream. La selezione effettiva del device e la qualità audio richiedono una prova hardware.

## Credenziali

`CredentialStore` isola il dominio dall'implementazione Android. `AndroidKeystoreCredentialStore` genera una chiave AES-256 in Android Keystore, richiede StrongBox quando disponibile e cifra il token con AES-GCM, IV casuale e AAD. Il payload versionato contiene soltanto IV e cifrato.

`ConfigurationActivity` non popola il campo con il segreto esistente. Backup, device transfer, autofill e screenshot sono disabilitati. Su dispositivo rooted o compromesso resta il limite intrinseco di un'app che usa direttamente una chiave API.

## Direttive e confini di esecuzione

Mistral restituisce una risposta Chat Completions. Sono ammesse soltanto queste direttive interne:

```json
{"type":"read_latest_notification"}
{"type":"dial_phone","number":"+393331234567"}
{"type":"open_signal_chat","number":"+393331234567"}
{"type":"speak","text":"Testo da pronunciare"}
```

Mistral non riceve permessi Android e non esegue tool direttamente. Voya valida tipo, contesto e numero prima dell'esecuzione. Phone usa `ACTION_DIAL` dopo conferma. Signal apre un link `signal.me` con numero E.164 dopo conferma; il `+` resta non codificato, come richiesto dal parser Signal. La chiamata viene avviata dall'utente in Signal.

## Test ed evidenze

- Test JVM per finestra temporale, policy, controller, store, normalizzazione, endpoint, formattazione, numeri e direttive.
- Test HTTP con `HttpServer` su loopback per Bearer token, function calling, errori, parse della risposta e `GET /v1/models`.
- Test Robolectric su API 35 per dropdown e prezzi dei modelli, selezione e persistenza, aggiornamento modelli con client fake, test credenziale separato, navigazione home, informazioni app, notifiche e conferme Phone/Signal, permessi, blocco dell'assistente senza ruolo, impostazioni e mapper delle notifiche.
- Test che verificano la presenza del tool di lettura solo nel contesto autorizzato e il suo rifiuto fuori finestra.
- Build APK, lint e test demandati alla CI. Un test scritto non è prova che il run sia stato completato.
- Keystore, StrongBox, microfono, Bluetooth, notification access, TTS e Signal richiedono prove su device. Il badge reale richiede una verifica separata del protocollo HFP/BVRA o proprietario.
