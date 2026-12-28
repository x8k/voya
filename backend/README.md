# Backend Brezza

Proxy loopback minimale tra app Android e Mistral. Usa solo la libreria standard Python 3 e non salva conversazioni o contenuti delle notifiche.

## Avvio

```bash
export MISTRAL_API_KEY='inserisci-qui-la-tua-chiave'
python3 backend/brezza_backend.py
```

Variabili opzionali:

- `MISTRAL_MODEL`: default `mistral-small-latest`;
- `BREZZA_PORT`: default `8080`;
- `MISTRAL_API_URL`: endpoint Chat Completions alternativo.

Il server accetta esclusivamente bind loopback. Per collegarlo a un emulatore Android:

```bash
adb reverse tcp:8080 tcp:8080
```

Nell'app disattiva **Demo locale senza Mistral** e imposta `http://127.0.0.1:8080`. Su un dispositivo reale serve un endpoint HTTPS pubblicato fuori dalla sandbox; HTTP è accettato dall'app solo per loopback.

## Test

```bash
python3 -m unittest discover -s backend -p 'test_*.py' -v
```

I test non contattano Mistral e non richiedono una chiave reale.
