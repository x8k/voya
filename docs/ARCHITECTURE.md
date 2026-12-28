# Architettura Brezza

## Flusso

```text
NotificationListenerService / notifica demo
  -> NotificationCenter
  -> PendingNotificationStore + NotificationEventDispatcher
  -> CombadgeService -> doppio beep, senza TTS

Pulsante simulato / input di test / Digital assistant app
  -> MainActivity oppure AssistantActivity
  -> HeadsetVoiceSession (HFP BVRA, SCO/BLE) se richiesta
  -> CombadgeController
  -> VoiceCommandPolicy
  -> MistralAssistantGatewayProvider
       -> MistralSettingsStore: endpoint, modello, demo
       -> CredentialStore: chiave decifrata solo on demand
  -> MistralAssistantGateway -> HTTPS -> Mistral Chat Completions
  -> MistralResponseParser -> AssistantDirective validata
  -> AppDirectiveHandler
  -> TTS oppure notifica di conferma chiamata

ConfigurationActivity
  -> MistralSettingsStore + AndroidKeystoreCredentialStore
  -> MistralModelService -> GET /v1/models -> spinner filtrato
```

Non esistono moduli backend, server loopback o comunicazioni app-server. `MainActivity` contiene soltanto azioni operative e il riepilogo; `ConfigurationActivity` è l'unico punto di configurazione.

## Credenziali

`CredentialStore` isola il dominio dall'implementazione Android. `AndroidKeystoreCredentialStore` genera una chiave AES-256 in Android Keystore, richiede StrongBox quando disponibile e cifra la chiave API con AES-GCM, IV casuale e AAD. Il payload versionato contiene soltanto IV e cifrato; la chiave API in chiaro non viene salvata nelle preferenze.

`ConfigurationActivity` non popola il campo con il segreto esistente. Il provider lo legge e decifra soltanto quando deve creare un gateway Mistral. Backup, device transfer, autofill e screenshot della pagina sono disabilitati. Su dispositivo rooted o compromesso resta il limite intrinseco di un'app che deve usare direttamente una chiave API.

## Confini e SOLID

| Principio | Applicazione |
|---|---|
| Single Responsibility | `NotificationCenter` riceve e sanifica; lo store conserva; il formatter prepara il parlato; il controller coordina il colloquio; client HTTP, parser, catalogo e credential store hanno responsabilità separate. |
| Open/Closed | Nuovi canali chiamati o sorgenti vocali si aggiungono tramite direttivo e adapter senza modificare il dominio. |
| Liskov Substitution | Ogni `AssistantGateway`, `SpeechInput`, `SpeechOutput`, settings store e credential store può essere sostituito da un fake rispettando lo stesso contratto. |
| Interface Segregation | Lettura notifica, sintesi vocale, input vocale, alert, impostazioni e credenziali hanno porte separate. |
| Dependency Inversion | Il dominio `core` non importa Android; activity, Keystore, SharedPreferences e HTTP sono adapter nella composizione dell'applicazione. |

## Direttive

Mistral restituisce una risposta Chat Completions. Il parser accetta soltanto gli strumenti dichiarati e l'app valida di nuovo tipo e numero prima dell'esecuzione:

```json
{"type":"read_latest_notification"}
{"type":"dial_phone","number":"+393331234567"}
{"type":"open_signal_chat","number":"+393331234567"}
{"type":"speak","text":"Testo da pronunciare"}
```

Questi JSON sono la rappresentazione interna delle direttive, non un servizio HTTP esposto. Mistral non riceve permessi Android e non esegue tool direttamente. Phone e Signal richiedono sempre conferma.

## Catalogo modelli

Il predefinito è `ministral-3b-latest`, scelto perché la documentazione Mistral indica function calling e il prezzo più basso tra le opzioni proposte. Il catalogo iniziale include anche `mistral-5-nano` e `mistral-5-flash`. L'aggiornamento opzionale legge `/v1/models`, supporta sia una radice array sia l'inviluppo `data` e filtra per `completion_chat=true` e `function_calling=true`.

## Workstream XP

Il launcher di subagent non è disponibile nella sessione, quindi il lavoro è stato eseguito in incrementi coordinati, senza simulare agent paralleli:

1. **Domain first**: policy, store, value object e controller con fake.
2. **Android adapter**: listener, servizio, audio, UI e conferme.
3. **Direct Mistral**: richiesta, response parser, catalogo modelli e contratto HTTP loopback nei test JVM.
4. **Secure configuration**: activity unica, settings store e credenziali Keystore/StrongBox.
5. **Delivery**: rimozione backend, documentazione, checklist device e CI Android singola.

Definition of Done di ogni incremento: test nuovi verdi, test precedenti verdi, `assembleDebug`, `lintDebug`, diff senza segreti e commit separato.

## Test

- Unit test puri per wake word, “leggi”, sanitizzazione, store, formattazione, numeri, Signal link e demo.
- Test del controller con executor diretti e fake per input, gateway, handler e output.
- Test HTTP JVM con `HttpServer` su `127.0.0.1` e porta effimera: richiesta Chat Completions, header Bearer, function calling, errori e `GET /v1/models`.
- Test del catalogo per filtri e formati della risposta; test del payload cifrato per formato e tampering.
- Test del provider con settings e credential store fake, inclusa la modalità demo senza lettura del segreto.
- Build APK e lint Android obbligatori; nessun job Python o backend.
- Keystore, StrongBox, backup, microfono, Bluetooth, notification access e Signal richiedono prove device separati perché non sono simulabili completamente sulla JVM.
