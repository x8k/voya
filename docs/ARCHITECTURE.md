# Architettura Brezza

## Flusso

```text
NotificationListenerService / notifica demo
  -> NotificationCenter
  -> PendingNotificationStore + NotificationEventDispatcher
  -> CombadgeService -> doppio beep, senza TTS

Pulsante simulato / input di test
  -> CombadgeController
  -> VoiceCommandPolicy
  -> DemoAssistantGateway oppure backend -> Mistral Function Calling
  -> AssistantDirective validata
  -> AppDirectiveHandler
  -> TTS oppure notifica di conferma chiamata
```

## Confini e SOLID

| Principio | Applicazione |
|---|---|
| Single Responsibility | `NotificationCenter` riceve e sanifica; lo store conserva; il formatter prepara il parlato; il controller coordina il colloquio. |
| Open/Closed | Nuovi canali chiamati o sorgenti vocali si aggiungono tramite direttivo e adapter senza modificare il dominio. |
| Liskov Substitution | Ogni `AssistantGateway`, `SpeechInput`, `SpeechOutput` e store può essere sostituito da un fake rispettando lo stesso contratto. |
| Interface Segregation | Le porte sono piccole: lettura notifica, sintesi vocale, input vocale, alert e notifica chiamata sono separati. |
| Dependency Inversion | Il dominio `core` non importa Android; activity, service, HTTP e TTS sono adapter nella composizione dell'applicazione. |

## Direttive

Il backend restituisce uno di questi JSON; l'app valida di nuovo tipo e numero prima dell'esecuzione:

```json
{"type":"read_latest_notification"}
{"type":"dial_phone","number":"+393331234567"}
{"type":"open_signal_chat","number":"+393331234567"}
{"type":"speak","text":"Testo da pronunciare"}
```

Mistral non riceve permessi Android e non esegue tool direttamente. Il backend trasforma il function call in una direttiva; l'app mostra una conferma prima di aprire Phone o Signal.

## Workstream XP

Il launcher di subagent non è disponibile nella sessione, quindi il lavoro è stato eseguito in incrementi coordinati, senza simulare agent paralleli:

1. **Domain first**: policy, store, value object e controller con fake.
2. **Android adapter**: listener, servizio, audio, UI e conferme.
3. **Contract HTTP**: gateway JVM con server loopback e backend Mistral isolato.
4. **Delivery**: documentazione, checklist device e CI.

Definition of Done di ogni incremento: test nuovi verdi, test precedenti verdi, `assembleDebug`, `lintDebug`, diff senza segreti e commit separato.

## Test

- Unit test puri per wake word, “leggi”, sanitizzazione, store, formattazione, numeri, Signal link e demo.
- Test del controller con executor diretti e fake per input, gateway, handler e output.
- Test HTTP con `HttpServer` su `127.0.0.1` e porta effimera.
- Test backend con Mistral finto e server HTTP loopback; nessuna chiave reale o rete esterna.
- Build APK e lint Android obbligatori.
- Test manuali device separati perché microfono, Bluetooth, notification access e Signal non sono simulabili completamente sulla JVM.
