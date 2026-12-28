import io
import json
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from brezza_backend import (
    MistralAssistant,
    create_server,
    directive_from_mistral_response,
    normalize_phone,
)


def tool_response(name, arguments):
    return {
        "choices": [
            {
                "message": {
                    "tool_calls": [
                        {
                            "function": {
                                "name": name,
                                "arguments": json.dumps(arguments),
                            }
                        }
                    ]
                }
            }
        ]
    }


class FakeResponse:
    def __init__(self, payload):
        self.stream = io.BytesIO(json.dumps(payload).encode("utf-8"))
        self.closed = False

    def read(self):
        return self.stream.read()

    def close(self):
        self.closed = True


class DirectiveTests(unittest.TestCase):
    def test_normalizes_phone_numbers(self):
        self.assertEqual("+393331234567", normalize_phone("+39 333 123 4567"))
        self.assertEqual("0212345678", normalize_phone("02 1234 5678"))
        self.assertEqual("+390212345678", normalize_phone("+39 02 1234 5678"))
        self.assertIsNone(normalize_phone("+0212345678"))
        self.assertIsNone(normalize_phone("123"))
        self.assertIsNone(normalize_phone("12+34567890"))
        self.assertIsNone(normalize_phone("++393331234567"))
        self.assertIsNone(normalize_phone("１２３４５６７８"))

    def test_maps_read_tool(self):
        directive = directive_from_mistral_response(tool_response("read_latest_notification", {}))
        self.assertEqual({"type": "read_latest_notification"}, directive)

    def test_maps_and_validates_call_tools(self):
        phone = directive_from_mistral_response(tool_response("dial_phone", {"number": "+39 333 123 4567"}))
        signal = directive_from_mistral_response(tool_response("open_signal_chat", {"number": "0212345678"}))
        invalid = directive_from_mistral_response(tool_response("dial_phone", {"number": "123"}))
        self.assertEqual({"type": "dial_phone", "number": "+393331234567"}, phone)
        self.assertEqual({"type": "open_signal_chat", "number": "0212345678"}, signal)
        self.assertEqual("speak", invalid["type"])

    def test_maps_plain_response_to_speech(self):
        response = {"choices": [{"message": {"content": "Come posso aiutarti?"}}]}
        self.assertEqual(
            {"type": "speak", "text": "Come posso aiutarti?"},
            directive_from_mistral_response(response),
        )


class MistralAssistantTests(unittest.TestCase):
    def test_builds_tool_request_without_notification_content(self):
        captured = {}
        response = FakeResponse(tool_response("read_latest_notification", {}))

        def opener(request, timeout):
            captured["request"] = request
            captured["timeout"] = timeout
            return response

        assistant = MistralAssistant("test-credential", opener=opener, timeout=7)
        directive = assistant.interpret("leggi", True)

        request = captured["request"]
        payload = json.loads(request.data.decode("utf-8"))
        self.assertEqual("Bearer test-credential", request.get_header("Authorization"))
        self.assertEqual(7, captured["timeout"])
        self.assertEqual("read_latest_notification", directive["type"])
        self.assertEqual(3, len(payload["tools"]))
        self.assertFalse(payload["parallel_tool_calls"])
        self.assertNotIn("notification_text", request.data.decode("utf-8"))
        self.assertTrue(response.closed)


class FakeAssistant:
    def __init__(self):
        self.calls = []

    def interpret(self, command, has_pending_notification):
        self.calls.append((command, has_pending_notification))
        return {"type": "read_latest_notification"}


class HttpServerTests(unittest.TestCase):
    def setUp(self):
        self.assistant = FakeAssistant()
        self.server = create_server("127.0.0.1", 0, self.assistant)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base_url = f"http://127.0.0.1:{self.server.server_address[1]}"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)

    def test_health(self):
        with urllib.request.urlopen(f"{self.base_url}/health", timeout=2) as response:
            self.assertEqual(200, response.status)
            self.assertEqual({"status": "ok"}, json.load(response))

    def test_interpret_endpoint(self):
        body = json.dumps(
            {
                "command": "leggi",
                "context": {"has_pending_notification": True, "locale": "it-IT"},
            }
        ).encode("utf-8")
        request = urllib.request.Request(
            f"{self.base_url}/v1/assistant/interpret",
            data=body,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(request, timeout=2) as response:
            self.assertEqual(200, response.status)
            self.assertEqual({"type": "read_latest_notification"}, json.load(response))
        self.assertEqual([("leggi", True)], self.assistant.calls)

    def test_rejects_invalid_json(self):
        request = urllib.request.Request(
            f"{self.base_url}/v1/assistant/interpret",
            data=b"not-json",
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with self.assertRaises(urllib.error.HTTPError) as raised:
            urllib.request.urlopen(request, timeout=2)
        self.assertEqual(400, raised.exception.code)


class EndToEndTests(unittest.TestCase):
    def test_app_backend_mistral_contract(self):
        captured = {}

        class MistralHandler(BaseHTTPRequestHandler):
            def do_POST(handler):
                length = int(handler.headers.get("Content-Length", "0"))
                captured["payload"] = json.loads(handler.rfile.read(length).decode("utf-8"))
                captured["authorization"] = handler.headers.get("Authorization")
                body = json.dumps(
                    tool_response("dial_phone", {"number": "+39 333 123 4567"})
                ).encode("utf-8")
                handler.send_response(200)
                handler.send_header("Content-Type", "application/json")
                handler.send_header("Content-Length", str(len(body)))
                handler.end_headers()
                handler.wfile.write(body)

            def log_message(self, format, *args):
                pass

        mistral_server = ThreadingHTTPServer(("127.0.0.1", 0), MistralHandler)
        assistant = MistralAssistant(
            "test-credential",
            endpoint=f"http://127.0.0.1:{mistral_server.server_address[1]}/v1/chat/completions",
        )
        brezza_server = create_server("127.0.0.1", 0, assistant)
        servers = [mistral_server, brezza_server]
        threads = [
            threading.Thread(target=server.serve_forever, daemon=True)
            for server in servers
        ]
        for thread in threads:
            thread.start()
        try:
            body = json.dumps(
                {
                    "command": "chiama +39 333 123 4567",
                    "context": {"has_pending_notification": False},
                }
            ).encode("utf-8")
            request = urllib.request.Request(
                f"http://127.0.0.1:{brezza_server.server_address[1]}/v1/assistant/interpret",
                data=body,
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(request, timeout=3) as response:
                directive = json.load(response)
            self.assertEqual(
                {"type": "dial_phone", "number": "+393331234567"},
                directive,
            )
            self.assertEqual("Bearer test-credential", captured["authorization"])
            self.assertEqual(3, len(captured["payload"]["tools"]))
        finally:
            for server in servers:
                server.shutdown()
                server.server_close()
            for thread in threads:
                thread.join(timeout=2)


if __name__ == "__main__":
    unittest.main()
