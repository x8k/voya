# Checklist manuale Android

Le prove seguenti richiedono un dispositivo o emulatore; non sono state eseguite nella sandbox senza device. Per le prove Mistral reali usare una chiave personale senza copiarla in log, screenshot o repository.

## Prerequisiti

- Android 17, app debug installata.
- Connessione di rete e chiave API Mistral valida per le prove live.
- Servizio recognition Android disponibile per la prova vocale.
- Per il badge: ruolo **Digital assistant app** concesso dalla pagina Configurazione e permesso `BLUETOOTH_CONNECT`.

## Configurazione unica e Mistral

- [ ] La home mostra il pulsante Configurazione e il riepilogo, ma nessun campo chiave, endpoint, modello, demo, accesso notifiche o ruolo assistente.
- [ ] Nella pagina Configurazione l'endpoint predefinito è `https://api.mistral.ai/v1/chat/completions`.
- [ ] Il modello predefinito è `ministral-3b-latest`; nello spinner sono presenti Mistral 5 Nano e Mistral 5 Flash.
- [ ] La chiave è mascherata, non è disponibile ad autofill e non viene mostrata di nuovo dopo salvataggio o riapertura della pagina.
- [ ] Una rotazione dello schermo cancella la chiave non salvata dal campo e non la conserva nello stato dell'activity.
- [ ] Lasciando il campo chiave vuoto e salvando, la credenziale precedente continua a funzionare.
- [ ] Dopo riavvio del processo/app, la chiave salvata viene ancora utilizzata senza essere visualizzata.
- [ ] Su un dispositivo StrongBox lo stato indica StrongBox; su uno senza StrongBox indica Android Keystore e il salvataggio funziona comunque.
- [ ] **Rimuovi chiave salvata** elimina la credenziale; un comando live successivo richiede la configurazione invece di chiamare Mistral.
- [ ] Una chiave errata produce un errore parlato/visivo generico e nessuna parte della chiave compare in log o messaggi.
- [ ] Un comando live con chiave valida raggiunge il modello selezionato e produce la direttiva attesa.
- [ ] **Aggiorna modelli dall'endpoint** usa `GET /v1/models` e mostra solo modelli con chat e function calling; il modello va salvato dopo la scelta.
- [ ] Endpoint HTTP non loopback, URL con credenziali/query/fragment e endpoint non validi sono rifiutati.
- [ ] La modalità demo funziona senza chiave e non effettua richieste di rete; è configurabile soltanto nella pagina Configurazione.
- [ ] Accesso notifiche e Digital assistant app sono configurabili soltanto dalla stessa pagina.

## Protezione delle credenziali

- [ ] Un screenshot o una registrazione della pagina Configurazione mostra una schermata oscurata/`FLAG_SECURE` e non la chiave.
- [ ] La pagina non compare nei recent tasks e il campo non viene compilato da un password manager.
- [ ] Le SharedPreferences contengono soltanto il payload cifrato, mai la chiave API in chiaro; non condividere il file durante la verifica.
- [ ] Cloud backup e trasferimento dispositivo escludono `brezza_credentials.xml` e `brezza_settings.xml`; `allowBackup` risulta falso.
- [ ] La rimozione della chiave elimina payload e alias Keystore; una nuova chiave può essere salvata dopo la rimozione.
- [ ] Su dispositivo locked, rooted o con Keystore non disponibile, l'errore non espone dettagli crittografici o segreti.

## Notifiche

- [ ] Con combadge attivo, una nuova notifica produce due beep e nessun parlato.
- [ ] “leggi” senza wake word legge soltanto l'ultima notifica non letta.
- [ ] Una seconda notifica sostituisce la precedente.
- [ ] Le notifiche dell'app Brezza e i group summary sono ignorati.
- [ ] Con combadge fermo non partono alert; aprendo l'app resta visibile l'ultima notifica ricevuta.
- [ ] Una notifica messaging reale espone titolo/testo attesi oppure viene annotata come limite del mapper.
- [ ] Durante una richiesta live, a Mistral arriva `has_pending_notification` ma non il titolo o il testo della notifica.

## Comandi e chiamate

- [ ] “Compute chiama +39 333 123 4567” produce una richiesta di conferma.
- [ ] Confermando Phone si apre `ACTION_DIAL` con il numero corretto; nessuna chiamata parte da sola.
- [ ] Annullando la conferma non si apre alcuna app.
- [ ] Il comando Signal apre una chat `signal.me`; la chiamata viene avviata manualmente dall'utente.
- [ ] Numeri corti, lettere e numeri oltre 15 cifre sono rifiutati.
- [ ] Senza wake word, un comando normale produce il prompt “Compute”.
- [ ] Con rete assente o endpoint non raggiungibile, l'errore parlato è generico e non contiene chiave o dettagli della richiesta.

## Digital assistant app e badge

- [ ] Il pulsante in Configurazione mostra la richiesta di sistema e, dopo il consenso, il ruolo risulta attivo.
- [ ] Senza ruolo concesso, un intent di attivazione non avvia il microfono.
- [ ] `adb shell am start -n it.x8k.brezza/.AssistantActivity -a android.intent.action.ASSIST` apre la sessione.
- [ ] `adb shell am start -n it.x8k.brezza/.AssistantActivity -a android.intent.action.VOICE_COMMAND` apre la sessione.
- [ ] Con un badge HFP/BVRA, il pulsante attiva Brezza entro il timeout di sistema di circa 5 secondi.
- [ ] `startVoiceRecognition(device)` conferma la sessione e il microfono del badge viene usato; **Interrompi** chiama `stopVoiceRecognition` e rilascia il routing audio.
- [ ] Il fallback **Usa microfono del telefono** funziona senza badge.
- [ ] Con schermo bloccato, l'attivazione mostra l'activity e non espone notifiche senza il comando esplicito “leggi”.
- [ ] Su iOS non si presume la sostituzione di Siri: l'eventuale integrazione SiriKit/Shortcuts è un progetto separato.

## Audio e background

- [ ] Avvio combadge dalla UI visibile riuscito su Android 17.
- [ ] TTS e beep usano l'output Bluetooth connesso, senza disconnettere altre sorgenti audio.
- [ ] Il pulsante **Parla** della notifica persistente avvia il riconoscimento.
- [ ] Stop dalla notifica termina servizio e ascolto.
- [ ] Non si richiede avvio del microfono dal receiver di boot o dal listener in background.

## Combadge reale — non eseguito

- [ ] Identificare modello, profili Bluetooth e verificare se il pulsante invia realmente `AT+BVRA=1`.
- [ ] Se non usa BVRA, mappare il suo evento proprietario a `CombadgeController.onCombadgePressed()` tramite un adapter dedicato.
- [ ] Verificare latenza, riconnessione, batteria e comportamento con schermo spento.
- [ ] Verificare che il routing audio non interagisca con le chiamate Phone/Signal in corso.
