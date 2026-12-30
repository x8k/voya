# Checklist manuale Android

Le prove seguenti richiedono un dispositivo o emulatore. Non risultano eseguite durante questa modifica. Per le prove Mistral reali usare una chiave personale senza copiarla in log, screenshot o repository.

I test JVM e Robolectric automatici non sostituiscono questa checklist. Il loro esito deve essere verificato nella CI del commit; scriverli non dimostra che siano compilati o verdi.

## Prerequisiti

- Android 17 per il collaudo con target SDK 37; l'app dichiara minSdk 26.
- Connessione di rete e chiave API Mistral valida per le prove live.
- Servizio di riconoscimento vocale Android disponibile.
- Per il badge: ruolo **Digital assistant app**, permesso `BLUETOOTH_CONNECT` e profilo HFP/BVRA verificato.

## Configurazione Mistral e permessi

- [ ] La home apre tre pagine distinte: **Configurazione Mistral**, **Permessi** e **Informazioni app**.
- [ ] **Informazioni app** mostra Voya, versione `0.7.0`, build version nel formato `AAAAMMGG-<sha5>`, version code `7`, tipo `debug` e un file nel formato `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-debug.apk` sulla build debug corrente.
- [ ] La pagina Mistral contiene endpoint, token, ID agent, menu a discesa dei modelli, **Aggiorna modelli dall'endpoint**, salvataggio, rimozione chiave, **Testa API e token** e **Testa agent di ricerca**, senza modalità demo.
- [ ] L'ID agent richiesto è l'ID REST mostrato da Mistral Studio, non il nome `voya-assistant`; lascialo vuoto se non vuoi configurare le ricerche.
- [ ] Con ID agent vuoto, il salvataggio e la chat ordinaria funzionano; **Testa agent di ricerca** mostra soltanto l'errore locale che richiede l'ID, senza stato di caricamento o richiesta HTTP.
- [ ] Con endpoint, token e ID agent appena inseriti ma non salvati, **Testa agent di ricerca** usa proprio quei valori, esegue una sola `POST /v1/conversations` con input fisso locale, `stream:false` e `store:false`, e non salva alcuna impostazione.
- [ ] Il test agent non chiama `GET /v1/models`, Chat Completions o endpoint di gestione agent; mostra successo soltanto con testo in `outputs[]` con tipo `message.output` e ruolo `assistant`, non con sole tracce tool/reference, ruolo errato o una risposta malformata.
- [ ] Una risposta 3xx non viene seguita: la destinazione del redirect non riceve token, ID agent o body.
- [ ] ID errato, token errato, errore HTTP e risposta vuota/malformata mostrano un errore senza rivelare il token e riabilitano i controlli.
- [ ] Il prompt di test è fisso e non contiene notifiche, contatti o cronologia. Il test esplicito può richiamare gli strumenti web dell'agent e consumare utilizzo API; `store:false` nel payload non dimostra da solo retention, logging o costo lato server, da verificare sul proprio account.
- [ ] Cambiando endpoint senza reinserire il token, salvataggio e test rifiutano l'operazione invece di inviare la credenziale salvata a un endpoint diverso; con lo stesso endpoint il token salvato può essere riutilizzato.
- [ ] Il menu mostra `ministral-3b-latest`, `mistral-5-nano` e `mistral-5-flash` con ID e prezzi input/output; un modello custom o remoto senza listino mostra **Costo non disponibile**.
- [ ] L'endpoint predefinito è `https://api.mistral.ai/v1/chat/completions` e il modello `ministral-3b-latest`.
- [ ] **Aggiorna modelli dall'endpoint** carica i modelli compatibili, conserva la selezione anche se assente dal catalogo remoto e non la applica finché non viene premuto **Salva configurazione**.
- [ ] Con token valido, **Testa API e token** esegue `GET /v1/models` e una POST Chat Completions sul modello selezionato; mostra esito affermativo solo se entrambe riescono, senza sostituire l'elenco o la selezione.
- [ ] Subito dopo aver cambiato il menu, senza attendere altri tocchi, salvataggio e test usano il nuovo ID e non il modello precedente.
- [ ] Con un modello reasoning, una risposta valida che consuma i token nel reasoning non viene scambiata per un modello irraggiungibile; un comando successivo con tool verifica separatamente la compatibilità function calling.
- [ ] Con `mistral-5-nano` e `mistral-5-flash`, sia **Testa API e token** sia un comando live terminano senza errore HTTP 400 legato a `temperature`; le richieste usano il default del modello.
- [ ] Con token errato, il test mostra l'errore di autenticazione senza rivelare il token.
- [ ] Con token valido ma modello inesistente o non consentito, il test fallisce e identifica il modello senza rivelare il token.
- [ ] Il test chat può usare il token appena inserito oppure quello salvato sullo stesso endpoint; invia soltanto richieste di connettività e non contenuto delle notifiche. Su un endpoint modificato richiede il token esplicito.
- [ ] La chiave è mascherata, esclusa da autofill e non viene mostrata dopo salvataggio o riapertura.
- [ ] Una rotazione cancella il token non salvato dal campo e annulla la richiesta HTTP obsoleta; le operazioni in coda si fermano prima di ogni scrittura e nessun callback aggiorna la vecchia activity. Un'operazione già iniziata può terminare, senza aggiornare la vecchia UI.
- [ ] Dopo un salvataggio interrotto o una discrepanza endpoint/credenziale, le richieste falliscono chiuso e il token deve essere reinserito; una credenziale legacy senza associazione non viene decifrata finché il token non viene reinserito per l'endpoint effettivo.
- [ ] Lasciando il campo vuoto, il salvataggio mantiene la credenziale precedente.
- [ ] **Rimuovi chiave salvata** elimina la credenziale; il comando live successivo richiede una nuova configurazione.
- [ ] Endpoint HTTP non loopback, URL con credenziali, query o fragment vengono rifiutati. HTTP loopback è ammesso soltanto per i test JVM: su device `usesCleartextTraffic=false` e le prove live usano HTTPS.
- [ ] La pagina **Permessi** concede microfono, Bluetooth e notifiche runtime, apre Notification Listener Settings e richiede il ruolo assistente.
- [ ] Su StrongBox lo stato indica StrongBox; altrimenti indica Android Keystore e il salvataggio funziona comunque.

## Protezione delle credenziali

- [ ] Screenshot e registrazioni della pagina Mistral sono oscurati da `FLAG_SECURE` e non mostrano il token.
- [ ] La pagina non compare nei recent tasks e un password manager non compila il campo.
- [ ] Le SharedPreferences contengono il token soltanto nel payload cifrato, mai in chiaro; endpoint e metadati di protezione sono dati di configurazione, non credenziali.
- [ ] Cloud backup e trasferimento dispositivo escludono credenziali e impostazioni; `allowBackup` è falso.
- [ ] La rimozione elimina payload, associazione endpoint e alias Keystore; una nuova chiave può essere salvata dopo la rimozione.

## Flusso dalla notifica al Combadge

- [ ] Con Combadge attivo, una nuova notifica produce due beep e nessun parlato immediato; un update della stessa chiave non produce un secondo alert o un altro slot.
- [ ] **PTT + “leggimi le notifiche attive”** legge al massimo tre riepiloghi più recenti con etichetta app e titolo, in sequenza, senza marcare nulla come letto e senza alcuna richiesta Mistral.
- [ ] Con quattro o più notifiche attive soltanto le tre più recenti vengono riepilogate; update, rimozione e riconnessione del listener aggiornano l'elenco senza duplicati.
- [ ] **PTT + “leggimi la notifica della e-mail”**, con una sola corrispondenza, legge titolo e contenuto completo a chunk senza troncare il testo; al termine naturale dell'ultimo chunk la notifica risulta letta.
- [ ] **Interrompi lettura** durante un chunk ferma l'audio e non segna la notifica come letta; una nuova PTT funziona senza callback della lettura precedente.
- [ ] Un update o una rimozione durante la lettura impedisce il marking del contenuto precedente; una nuova notifica che rende ambigua la query invalida altrettanto il marking.
- [ ] Un update, una rimozione o una nuova corrispondenza durante la preparazione invalida lo snapshot originale: non viene pubblicato il contenuto precedente e non si segna nulla come letto; interrupt e nuova PTT restano reattivi anche con il gateway Mistral occupato.
- [ ] Due notifiche compatibili con la stessa query producono lo stesso messaggio generico di una query senza risultati, senza rivelare contenuto o numero di match e senza aprire il microfono di barge-in.
- [ ] Dopo il feedback terminale serve una nuova PTT; una PTT durante il feedback avvia una sessione nuova senza essere chiusa dal callback precedente.
- [ ] Il `DONE` naturale del feedback terminale rilascia il routing audio e, in AssistantActivity, ferma la sessione BVRA una sola volta.
- [ ] Dopo il feedback terminale anche l'input testuale non riapre la sessione né aggira l'obbligo di una nuova PTT; non cancella inoltre il watchdog o il cleanup del feedback ancora attivo.
- [ ] Una frase malformata o negata sulle notifiche resta locale e non produce una richiesta Mistral.
- [ ] Le notifiche dell'app Voya e i group summary sono ignorati; un update che svuota titolo e testo rimuove il contenuto precedente.
- [ ] Con Combadge fermo non partono alert; aprendo l'app sono visibili le entry attive e le rimozioni aggiornano il riepilogo.
- [ ] Durante un comando generale live, il payload Mistral non contiene flag, titolo, testo o etichetta delle notifiche.
- [ ] Una notifica messaging reale espone titolo e testo completi attesi, inclusi contenuti oltre 4.000 caratteri; eventuali limiti del mapper vengono annotati.

## Comandi e chiamate

- [ ] “chiama +39 333 123 4567” funziona senza wake word e produce una richiesta di conferma con `+393331234567`, anche se il modello restituisce il numero senza `+`.
- [ ] “Computer chiama +39 333 123 4567” produce lo stesso risultato, senza duplicare il prefisso nel comando; prefissi diversi non vengono trattati come wake word.
- [ ] Confermando Phone si apre `ACTION_DIAL` con il numero corretto; nessuna chiamata parte da sola.
- [ ] Annullando la conferma non si apre alcuna app e il token viene invalidato.
- [ ] Una conferma scaduta, sostituita o già consumata non apre il dialer/Signal, nemmeno da un'activity già aperta.
- [ ] Un token valido non può essere abbinato a un canale o numero diverso; formattazioni equivalenti dello stesso numero restano valide dopo la normalizzazione.
- [ ] Il comando Signal con numero E.164 apre una chat `signal.me/#p/+...`; la chiamata viene avviata manualmente in Signal.
- [ ] Un numero locale per Signal non apre alcuna chat e Voya spiega che serve il prefisso internazionale.
- [ ] “Che tempo fa a Milano” produce una risposta testuale/parlata e non apre alcuna conferma Phone o Signal.
- [ ] “chiama” senza numero non inventa un numero e non apre il dialer; Voya richiede il numero oppure restituisce una risposta testuale.
- [ ] Un tool Phone/Signal non coerente o con argomenti malformati attiva il fallback senza tool; nemmeno un secondo tool call viene eseguito.
- [ ] Un errore HTTP durante il fallback mostra l'errore originale senza una terza richiesta; un tool legacy di lettura viene rifiutato senza fallback.
- [ ] Una domanda generica produce una risposta parlata tramite Mistral.
- [ ] Il comando testuale non richiede il permesso microfono; senza microfono resta disponibile **Interrompi lettura** e l'eventuale errore del riconoscimento non blocca il TTS.
- [ ] Numeri corti, lettere e numeri oltre 15 cifre sono rifiutati.
- [ ] Con rete assente o endpoint non raggiungibile, l'errore parlato è generico e non contiene token o dettagli della richiesta.

## Ricerca web runtime

- [ ] Con ID agent vuoto, la chat ordinaria funziona ancora; **PTT + “cerca …”** mostra soltanto l'errore locale che richiede l'ID, senza richiesta HTTP.
- [ ] **PTT + “cerca meteo a Milano”** e **PTT + “search Mistral API”** usano l'ID REST salvato ed eseguono esattamente una `POST /v1/conversations` per turno, senza Chat Completions, model list, management API, redirect o secondo scambio.
- [ ] Forme come `search: Mistral API`, `search, Mistral API` e `cerca: meteo` usano Conversations; `search:` o una query vuota resta un errore locale e non passa a Chat Completions.
- [ ] Un follow-up di barge-in nella stessa sessione invia gli input precedenti seguiti dalla nuova query, senza dipendere da `conversation_id` o cronologia cloud. La history conserva la risposta grezza accettata, non la proiezione TTS troncata, entro 20 messaggi, 4.000 caratteri per messaggio e 16.000 totali. Nuova PTT, nuova sessione testuale, interrupt, stop e cleanup terminale cancellano la cronologia.
- [ ] Una risposta tardiva o una callback accodata della sessione precedente non parla e non scrive cronologia nella sessione successiva.
- [ ] Nei follow-up automatici, una trascrizione `Computer chiama …` oppure `Computer leggimi le notifiche …`, anche se derivata dal TTS dell'agent, non esegue azioni e mostra il prompt che richiede PTT. Ricerca e chat speak-only restano consentite; una nuova PTT riabilita i comandi completi.
- [ ] Echo e riverbero possono ancora causare richieste HTTP automatiche di ricerca/chat speak-only: il riconoscimento non viene considerato una barriera anti-eco.
- [ ] Un output dell'agent che contiene ordini Phone, Signal o notifiche viene soltanto pronunciato sanificato: non viene convertito direttamente in azioni e nei follow-up automatici valgono i limiti sopra.
- [ ] Markdown, URL, emoji ed emoticon non vengono letti; la risposta resta entro due frasi/280 caratteri anche quando un follow-up chiede maggiori dettagli.
- [ ] Errori di configurazione/HTTP/rete e risposte vuote dopo cleanup mostrano un feedback utilizzabile senza entry in cronologia e senza rivelare il token.
- [ ] **PTT + “leggimi le notifiche attive”** continua a usare zero provider; titolo, testo, etichetta app e package privato non vengono copiati automaticamente nella query, cronologia o payload di **PTT + “cerca notifiche …”**.
- [ ] Con un agent live, verifica separatamente qualità delle fonti, strumenti richiamati, latenza, utilizzo e costo. `store:false` nel payload non dimostra retention o logging lato server.

## Parlato e interruzione

- [ ] Una risposta Mistral con Markdown, asterischi, URL, emoji ed emoticon viene pronunciata senza leggere i marcatori; il testo resta conciso, con al massimo due frasi e 280 caratteri.
- [ ] Durante il cleanup normale, il contenuto di una notifica conserva tutto il testo su più chunk da al massimo due frasi/279 caratteri ciascuno, senza troncamento complessivo e senza una seconda sanificazione durante il dispatch.
- [ ] Caratteri supplementari validi attraversano i confini da 279 unità senza spezzare coppie surrogate né perdere testo; surrogate isolati, anche dentro markup che verrebbe rimosso, producono soltanto il feedback terminale di contenuto illeggibile, nuova PTT e nessun marking.
- [ ] Una notifica i cui campi diventano vuoti o soli separatori dopo il cleanup, anche con corrispondenza package univoca, produce soltanto il feedback terminale senza barge-in; il `DONE` finale non la segna come letta.
- [ ] Contenuto numerico Unicode come `²` e `Ⅳ` resta leggibile; la notifica viene segnata come letta soltanto dopo il `DONE` naturale finale.
- [ ] Campi come app label `A`, titolo `<` e testo `B>` non formano markup attraverso i confini: tutto il contenuto sanificato, inclusa `B>`, viene pronunciato a chunk e il marking attende il `DONE` naturale finale.
- [ ] Una notifica ostile con markup profondamente annidato o delimitatori non chiusi non causa ANR e caller, interrupt e nuova PTT restano reattivi durante la preparazione; se il cleanup esaurisce i limiti, viene pronunciato soltanto il messaggio generico di contenuto illeggibile, serve una nuova PTT, nessun chunk alterato viene letto e la notifica resta non letta.
- [ ] Durante il TTS, dicendo “Computer” il parlato si ferma sia quando il riconoscimento restituisce un parziale sia quando restituisce soltanto il risultato finale.
- [ ] Dopo l'interruzione vocale sono consentiti ricerca e chat speak-only; altri comandi richiedono PTT. Prefissi diversi da `Computer` non attivano l'interruzione.
- [ ] **Interrompi lettura** ferma TTS e riconoscimento senza chiudere il servizio; **Chiudi sessione** e **Stop servizio** restano separati.
- [ ] Callback vocali che arrivano dopo stop, timeout o cambio sessione non eseguono comandi e non pronunciano chunk obsoleti.
- [ ] Passaggi rapidi tra **Parla**, **Interrompi lettura** e **Chiudi sessione** non avviano comandi della sessione precedente né interrompono quella nuova, e non lasciano il microfono attivo dopo la chiusura.
- [ ] Un errore di avvio del riconoscimento mostra un solo errore, rilascia il recognizer e non blocca il fallback manuale; una riapertura successiva non riceve callback della sessione precedente.
- [ ] Un timeout precedente non termina una sessione più recente e un risultato Mistral accodato prima di un nuovo comando non viene dispatchato nella nuova sessione.
- [ ] Con microfono non disponibile o permesso negato, il fallback manuale resta utilizzabile e l'errore non espone dettagli sensibili.

## Audio Bluetooth

- [ ] Con il badge connesso, beep e TTS usano il dispositivo Bluetooth SCO/BLE, non il normale volume multimediale o cuffie cablate.
- [ ] Il TTS usa `STREAM_VOICE_CALL` e il routing resta attivo fino a `onDone` naturale, `onError`, stop o sostituzione dell'utterance.
- [ ] Il timeout di MainActivity, CombadgeService o AssistantActivity non interrompe un alert o un TTS con un altro proprietario attivo.
- [ ] Un callback terminale, uno stop owned tardivo o un timeout obsoleto non rilascia il routing audio, il recognizer, il TTS o la sessione BVRA di una nuova PTT, nemmeno con un output condiviso tra controller.
- [ ] Il rilascio dell'ultimo proprietario ripristina `MODE_NORMAL`.
- [ ] Il pulsante **Parla** della notifica persistente avvia il riconoscimento.
- [ ] **Interrompi lettura** dalla notifica ferma il TTS senza terminare il servizio; **Stop servizio** termina servizio, ascolto e batch di lettura.
- [ ] Il routing non interferisce con una chiamata Phone o Signal in corso; eventuali conflitti vengono annotati.

## Digital assistant app e badge

- [ ] Il pulsante nella pagina **Permessi** mostra la richiesta di sistema e, dopo il consenso, il ruolo risulta attivo.
- [ ] Senza ruolo concesso, un intent di attivazione non avvia il microfono.
- [ ] `adb shell am start -n it.x8k.voya/.AssistantActivity -a android.intent.action.ASSIST` apre la sessione.
- [ ] `adb shell am start -n it.x8k.voya/.AssistantActivity -a android.intent.action.VOICE_COMMAND` apre la sessione.
- [ ] Con un badge HFP/BVRA, il pulsante attiva Voya entro il timeout di sistema.
- [ ] `startVoiceRecognition(device)` conferma la sessione e il microfono del badge viene usato.
- [ ] **Interrompi lettura** ferma il TTS, chiama `stopVoiceRecognition` quando la sessione headset è attiva e rilascia il routing audio; **Chiudi sessione** termina anche l'activity.
- [ ] Il fallback **Usa microfono del telefono** funziona senza badge.
- [ ] Con schermo bloccato, l'attivazione non espone notifiche senza un comando esplicito gestito localmente.

## Icona e installazione

- [ ] Il launcher mostra la nuova icona delta colorata senza errori di rendering.
- [ ] Le notifiche persistenti e di conferma usano la variante bianca `ic_voya_notification`.
- [ ] La CI del commit termina con test, `assembleDebug`, `assembleRelease`, `lintDebug` e `lintRelease` verdi.
- [ ] L'artifact `voya-debug-apk` contiene un file `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-debug.apk` e l'APK si installa con `adb install -r`.
- [ ] La build release produce `voya_v0.7.0-<AAAAMMGG>-<sha5>-7-release.apk`; dopo un cambio di versione o build, nome del file e pagina **Informazioni app** restano allineati.

## Combadge reale: non eseguito

- [ ] Identificare modello, profili Bluetooth e verificare se il pulsante invia realmente `AT+BVRA=1`.
- [ ] Se non usa BVRA, mappare il suo evento proprietario a `CombadgeController.onCombadgePressed()` tramite un adapter dedicato.
- [ ] Verificare latenza, riconnessione, batteria e comportamento con schermo spento.
- [ ] Verificare con il badge reale riepiloghi, letture complete, feedback ambigui e interruzione durante i chunk, non soltanto con i test JVM.
