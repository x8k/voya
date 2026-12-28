import json
import os
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DEFAULT_MODEL = "mistral-small-latest"
DEFAULT_MISTRAL_URL = "https://api.mistral.ai/v1/chat/completions"
MAX_REQUEST_BYTES = 16_384
SYSTEM_PROMPT = (
    "Sei Compute, l'assistente vocale Brezza. Rispondi in italiano e usa gli strumenti "
    "quando pertinenti. Non inventare numeri di telefono. Per leggere una notifica usa "
    "read_latest_notification solo se has_pending_notification è true. Per Signal usa "
    "open_signal_chat: aprirà una chat, non avvierà automaticamente una chiamata. "
    "Per tutto ciò che non puoi fare, spiega brevemente il limite con una risposta parlata."
)
TOOLS = [
    {
        "type": "function",
        "function": {
            "name": "read_latest_notification",
            "description": "Legge ad alta voce l'ultima notifica non letta.",
            "parameters": {"type": "object", "properties": {}, "required": []},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "dial_phone",
            "description": "Prepara l'apertura del dialer Phone con conferma utente.",
            "parameters": {
                "type": "object",
                "properties": {
                    "number": {
                        "type": "string",
                        "description": "Numero locale o internazionale E.164.",
                    }
                },
                "required": ["number"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "open_signal_chat",
            "description": "Prepara l'apertura della chat Signal con conferma utente.",
            "parameters": {
                "type": "object",
                "properties": {
                    "number": {
                        "type": "string",
                        "description": "Numero Signal locale o internazionale E.164.",
                    }
                },
                "required": ["number"],
            },
        },
    },
]


def normalize_phone(raw):
    if not isinstance(raw, str):
        return None
    trimmed = raw.strip()
    if not trimmed or trimmed.find("+") > 0 or trimmed.count("+") > 1:
        return None
    if any(char not in "0123456789" and char not in " +()-." for char in trimmed):
        return None
    international = trimmed.startswith("+")
    digits = "".join(char for char in trimmed if char in "0123456789")
    if not 8 <= len(digits) <= 15:
        return None
    if international and digits.startswith("0"):
        return None
    return ("+" if international else "") + digits


def directive_from_mistral_response(response):
    choices = response.get("choices") or []
    if not choices:
        raise ValueError("Missing choices")
    message = choices[0].get("message") or {}
    tool_calls = message.get("tool_calls") or []
    if not tool_calls:
        text = (message.get("content") or "Non ho capito il comando.").strip()
        return {"type": "speak", "text": text}
    function = tool_calls[0].get("function") or {}
    name = function.get("name")
    raw_arguments = function.get("arguments") or "{}"
    arguments = json.loads(raw_arguments) if isinstance(raw_arguments, str) else raw_arguments
    if name == "read_latest_notification":
        return {"type": "read_latest_notification"}
    if name in ("dial_phone", "open_signal_chat"):
        number = normalize_phone(arguments.get("number"))
        if number is None:
            return {"type": "speak", "text": "Il numero di telefono non è valido."}
        directive_type = "dial_phone" if name == "dial_phone" else "open_signal_chat"
        return {"type": directive_type, "number": number}
    raise ValueError("Unsupported tool")


class MistralAssistant:
    def __init__(self, api_key, model=DEFAULT_MODEL, endpoint=DEFAULT_MISTRAL_URL, opener=None, timeout=30):
        if not api_key:
            raise ValueError("Missing Mistral credential")
        self._api_key = api_key
        self._model = model
        self._endpoint = endpoint
        self._opener = opener or urllib.request.urlopen
        self._timeout = timeout

    def interpret(self, command, has_pending_notification):
        payload = {
            "model": self._model,
            "temperature": 0,
            "tool_choice": "auto",
            "parallel_tool_calls": False,
            "messages": [
                {"role": "system", "content": SYSTEM_PROMPT},
                {
                    "role": "user",
                    "content": json.dumps(
                        {
                            "command": command,
                            "has_pending_notification": has_pending_notification,
                            "locale": "it-IT",
                        },
                        ensure_ascii=False,
                    ),
                },
            ],
            "tools": TOOLS,
        }
        request = urllib.request.Request(
            self._endpoint,
            data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={
                "Authorization": f"Bearer {self._api_key}",
                "Content-Type": "application/json",
                "Accept": "application/json",
            },
            method="POST",
        )
        response = self._opener(request, timeout=self._timeout)
        try:
            result = json.loads(response.read().decode("utf-8"))
        finally:
            response.close()
        return directive_from_mistral_response(result)


class BrezzaRequestHandler(BaseHTTPRequestHandler):
    server_version = "Brezza/0.1"

    def do_GET(self):
        if self.path == "/health":
            self._send_json(200, {"status": "ok"})
        else:
            self._send_json(404, {"error": "not_found"})

    def do_POST(self):
        if self.path != "/v1/assistant/interpret":
            self._send_json(404, {"error": "not_found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > MAX_REQUEST_BYTES:
                self._send_json(413, {"error": "invalid_length"})
                return
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            command = payload["command"]
            context = payload.get("context") or {}
            has_pending = context.get("has_pending_notification", False)
            if not isinstance(command, str) or not command.strip() or len(command) > 4_000:
                raise ValueError("Invalid command")
            if not isinstance(has_pending, bool):
                raise ValueError("Invalid context")
            directive = self.server.assistant.interpret(command.strip(), has_pending)
            self._send_json(200, directive)
        except (KeyError, TypeError, ValueError, json.JSONDecodeError, UnicodeDecodeError):
            self._send_json(400, {"error": "invalid_request"})
        except Exception:
            self._send_json(502, {"error": "assistant_unavailable"})

    def _send_json(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass


class BrezzaHttpServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, assistant):
        self.assistant = assistant
        super().__init__(address, BrezzaRequestHandler)


def create_server(host, port, assistant):
    return BrezzaHttpServer((host, port), assistant)


def main():
    api_key = os.environ.get("MISTRAL_API_KEY")
    if not api_key:
        raise SystemExit("MISTRAL_API_KEY is required")
    host = os.environ.get("BREZZA_HOST", "127.0.0.1")
    if host not in ("127.0.0.1", "localhost", "::1"):
        raise SystemExit("BREZZA_HOST must be loopback")
    port = int(os.environ.get("BREZZA_PORT", "8080"))
    assistant = MistralAssistant(
        api_key=api_key,
        model=os.environ.get("MISTRAL_MODEL", DEFAULT_MODEL),
        endpoint=os.environ.get("MISTRAL_API_URL", DEFAULT_MISTRAL_URL),
    )
    server = create_server(host, port, assistant)
    print(f"Brezza backend listening on http://{host}:{port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
