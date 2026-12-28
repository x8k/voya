# Brezza

MVP Android per un assistente vocale in stile combadge. **Compute** interpreta i comandi tramite Mistral; Android esegue solo azioni consentite e con conferma utente.

## Cosa fa questa versione

- Riceve nuove notifiche con `NotificationListenerService` e riproduce un doppio segnale sonoro, senza leggerne il contenuto.
- Su comando **“leggi”**, con una notifica non letta in attesa, legge il testo tramite TTS.
- Può essere impostata come **Digital assistant app**: gestisce `ACTION_ASSIST` e `ACTION_VOICE_COMMAND`, con ack `startVoiceRecognition`/`stopVoiceRecognition` e routing audio Bluetooth per il pulsante HFP/BVRA.
- Riconosce **“Compute”** dopo la pressione del pulsante simulato o l'attivazione da assistente di sistema e interpreta comandi come:
  - `Compute chiama +39 333 123 4567`;
  - `Compute chiama su Signal +39 333 123 4567`.
- Per Phone apre il dialer dopo conferma; per Signal apre la chat ufficiale `signal.me`, dalla quale l'utente avvia la chiamata.
- Include modalità demo, input testuale, notifica demo e pulsante combadge simulato nella UI e nella notifica persistente.

## Limiti deliberati dell'MVP

- Il pulsante demo è **simulato**. L'attivazione reale usa il ruolo Digital assistant app e gli intent di sistema, ma deve essere verificata sul badge: se non invia BVRA servirà comunque il suo protocollo specifico.
- L'ascolto è push-to-talk, non una hotword sempre attiva. L'attivazione da badge apre la `AssistantActivity` visibile, anche sulla lockscreen, per rispettare le limitazioni Android su microfono e audio in background.
- La compatibilità del badge con Siri non permette a Brezza di sostituire Siri su iOS: eventualmente servirà un'integrazione SiriKit/Shortcuts separata.
- Phone non effettua chiamate silenziose: usa `ACTION_DIAL` e non richiede `CALL_PHONE`.
- Signal non espone un'API pubblica per chiamate arbitrarie: nessuna automazione tramite accessibilità.
- Le notifiche sono in memoria e vanno perse alla morte del processo. Vengono letti titolo e testo standard; formati messaging personalizzati possono richiedere mapper aggiuntivi.
- La sessione HFP usa `BluetoothHeadset` e `AudioManager`; la verifica con il combadge reale resta da fare.
- Proton è escluso da questo incremento.

## Requisiti

- JDK 17.
- Android SDK Platform **37.0** e Build Tools **36.0.0**.
- Python 3 solo per il backend opzionale; nessuna libreria Python esterna.

## Compilazione e test automatici

```bash
./gradlew --no-daemon testDebugUnitTest assembleDebug lintDebug
python3 -m unittest discover -s backend -p 'test_*.py' -v
```

APK debug: `app/build/outputs/apk/debug/app-debug.apk`.

Installazione:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Prova in modalità demo

1. Installa e apri Brezza.
2. In **Abilita accesso notifiche**, concedi l'accesso a Brezza.
3. Lascia attiva **Demo locale senza Mistral**.
4. Tocca **Attiva combadge** e concedi microfono/notifiche.
5. Tocca **Simula notifica Signal**: deve partire il doppio beep, senza lettura.
6. Tocca **Simula pulsante combadge** e di' **“leggi”**, oppure inserisci `leggi` nel campo di test: deve essere letto il messaggio.
7. Invia `Compute chiama +39 333 123 4567`: apri la notifica di conferma e verifica il dialer.
8. Invia `Compute chiama su Signal +39 333 123 4567`: conferma e verifica l'apertura della chat Signal.

Senza servizio combadge attivo, la UI permette comunque di testare comandi e lettura; il segnale sulle nuove notifiche richiede il servizio attivo.

## Attivazione dal badge

1. Apri Brezza e tocca **Imposta come Digital assistant app**, quindi concedi il ruolo di assistente predefinito.
2. Collega il badge in HFP e premi il pulsante: se invia BVRA, Android avvia `ACTION_VOICE_COMMAND`.
3. Brezza chiama `startVoiceRecognition(device)`, apre la sessione audio e avvia l'ascolto. Di' **“Compute”** seguito dal comando, oppure **“leggi”** con una notifica in attesa.
4. **Interrompi** oppure il timeout di 60 secondi rilascia riconoscimento vocale e routing audio.

Senza ruolo assistente concesso, `AssistantActivity` non attiva il microfono. Il pulsante **Usa microfono del telefono** permette di collaudare gli intent senza badge. Su iOS la compatibilità Siri del badge non è sufficiente: non esiste un equivalente del ruolo Android che sostituisca Siri.

Riferimenti: [ruolo assistente Android](https://developer.android.com/reference/androidx/core/role/RoleManagerCompat), [flusso AOSP HFP](https://android.googlesource.com/platform/packages/apps/Bluetooth/+/main/src/com/android/bluetooth/hfp/HeadsetSystemInterface.java) e [BluetoothHeadset](https://developer.android.com/reference/android/bluetooth/BluetoothHeadset).

## Uso reale di Mistral

Il backend mantiene la chiave fuori dall'APK:

```bash
export MISTRAL_API_KEY='inserisci-qui-la-tua-chiave'
python3 backend/brezza_backend.py
adb reverse tcp:8080 tcp:8080
```

Nell'app disattiva **Demo locale senza Mistral** e imposta:

```text
http://127.0.0.1:8080
```

Dettagli in [`backend/README.md`](backend/README.md). Su dispositivo reale serve HTTPS; l'app rifiuta HTTP non loopback. Il backend accetta solo bind loopback e non va esposto direttamente su reti pubbliche.

## Privacy

- Il contenuto delle notifiche non viene inviato a Mistral: viaggia solo il booleano `has_pending_notification`.
- La lettura avviene localmente con Android TTS dopo il comando utente.
- Nessuna credenziale viene salvata nel repository o nelle `SharedPreferences`.
- Le richieste HTTP usano `Cache-Control: no-store`; il backend non logga comandi o notifiche.

## Architettura e collaudo

Vedi [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) e [`docs/MANUAL_TESTS.md`](docs/MANUAL_TESTS.md). La CI in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) ripete build, lint e test a ogni push e pull request.
