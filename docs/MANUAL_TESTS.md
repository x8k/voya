# Checklist manuale Android

Le prove seguenti richiedono un dispositivo o emulatore; non sono state eseguite nella sandbox senza device.

## Prerequisiti

- Android 17, app debug installata.
- Accesso notifiche concesso a Brezza.
- Microfono e notifiche app concessi.
- Servizio recognition Android disponibile per la prova vocale.
- Ruolo **Digital assistant app** concesso a Brezza e permesso `BLUETOOTH_CONNECT` per il badge.
- Per Mistral reale: backend avviato e `adb reverse tcp:8080 tcp:8080` attivo.

## Notifiche

- [ ] Con combadge attivo, una nuova notifica produce due beep e nessun parlato.
- [ ] “leggi” senza wake word legge soltanto l'ultima notifica non letta.
- [ ] Una seconda notifica sostituisce la precedente.
- [ ] Le notifiche dell'app Brezza e i group summary sono ignorati.
- [ ] Con combadge fermo non partono alert; aprendo l'app resta visibile l'ultima notifica ricevuta.
- [ ] Una notifica messaging reale espone titolo/testo attesi oppure viene annotata come limite del mapper.

## Comandi e chiamate

- [ ] “Compute chiama +39 333 123 4567” produce una richiesta di conferma.
- [ ] Confermando Phone si apre `ACTION_DIAL` con il numero corretto; nessuna chiamata parte da sola.
- [ ] Annullando la conferma non si apre alcuna app.
- [ ] Il comando Signal apre una chat `signal.me`; la chiamata viene avviata manualmente dall'utente.
- [ ] Numeri corti, lettere e numeri oltre 15 cifre sono rifiutati.
- [ ] Senza wake word, un comando normale produce il prompt “Compute”.
- [ ] Con backend spento, l'errore parlato è generico e non contiene dettagli della richiesta.

## Digital assistant app e badge

- [ ] Il pulsante **Imposta come Digital assistant app** mostra la richiesta di sistema e, dopo il consenso, il ruolo risulta attivo.
- [ ] Senza ruolo concesso, un intent di attivazione non avvia il microfono.
- [ ] `adb shell am start -n it.x8k.brezza/.AssistantActivity -a android.intent.action.ASSIST` apre la sessione.
- [ ] `adb shell am start -n it.x8k.brezza/.AssistantActivity -a android.intent.action.VOICE_COMMAND` apre la sessione.
- [ ] Con un badge HFP/BVRA, il pulsante attiva Brezza entro il timeout di sistema di circa 5 secondi.
- [ ] `startVoiceRecognition(device)` conferma la sessione e il microfono del badge viene usato; **Interrompi** chiama `stopVoiceRecognition` e rilascia il routing audio.
- [ ] Il fallback **Usa microfono del telefono** funziona senza badge.
- [ ] Con schermo bloccato, l'attivazione mostra l'activity e non espone notifiche senza il comando esplicito “leggi”.
- [ ] Su iOS non si presume la sostituzione di Siri: l'eventuale integration SiriKit/Shortcuts è un progetto separato.

## Audio e background

- [ ] Avvio combadge dalla UI visibile riuscito su Android 17.
- [ ] TTS e beep usano l'output Bluetooth conectado, senza disconnettere altre sorgenti audio.
- [ ] Il pulsante **Parla** della notifica persistente avvia il riconoscimento.
- [ ] Stop dalla notifica termina servizio e ascolto.
- [ ] Non si richiede avvio del microfono dal receiver di boot o dal listener in background.

## Combadge reale — non eseguito

- [ ] Identificare modello, profili Bluetooth e verificare se il pulsante invia realmente `AT+BVRA=1`.
- [ ] Se non usa BVRA, mappare il suo evento proprietario a `CombadgeController.onCombadgePressed()` tramite un adapter dedicato.
- [ ] Verificare latenza, riconnessione, batteria e comportamento con schermo spento.
- [ ] Verificare che il routing audio non interagisca con le chiamate Phone/Signal in corso.
