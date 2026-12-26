"""Faux fournisseur compatible OpenAI : demande kafka_topology_crosscheck, puis écrit son résultat.

Usage : python3 gateway.py SOURCE_PATH SORTIE [PORT] [AUDIT_OUTPUT_DIR]. Avec AUDIT_OUTPUT_DIR, l'appel
demande aussi de verser le croisement à cet audit Argos Architect. Si l'outil n'est pas offert à la conversation,
la réponse le dit et la sortie reçoit {"error": ...} : check.py échoue sur la cause, pas sur un
fichier absent.
"""
import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

SOURCE, OUT = sys.argv[1], sys.argv[2]
PORT = int(sys.argv[3]) if len(sys.argv) > 3 else 8098
AUDIT = sys.argv[4] if len(sys.argv) > 4 else None
MODEL = "c/moyen"


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send(self, obj):
        data = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self._send({"data": [{"id": MODEL, "context_length": 200000, "supported_parameters": ["tools"]}]})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        offered = [t["function"]["name"] for t in body.get("tools", [])]
        results = [m for m in body.get("messages", []) if m.get("role") == "tool"]
        if results:
            with open(OUT, "w", encoding="utf-8") as fh:
                fh.write(results[-1]["content"])
            msg, finish = {"role": "assistant", "content": "Croisement reçu."}, "stop"
        elif "kafka_topology_crosscheck" not in offered:
            with open(OUT, "w", encoding="utf-8") as fh:
                json.dump({"error": "outil non offert", "offered": offered}, fh)
            msg, finish = {"role": "assistant", "content": "outil absent"}, "stop"
        else:
            call = {"id": "call_1", "type": "function", "function": {
                "name": "kafka_topology_crosscheck", "arguments": json.dumps({"source_path": SOURCE, **({"audit_output_dir": AUDIT} if AUDIT else {})})}}
            msg, finish = {"role": "assistant", "content": None, "tool_calls": [call]}, "tool_calls"
        if body.get("stream"):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            delta = dict(msg)
            if "tool_calls" in delta:
                delta["tool_calls"] = [{**delta["tool_calls"][0], "index": 0}]
            for choice in ({"index": 0, "delta": delta}, {"index": 0, "delta": {}, "finish_reason": finish}):
                chunk = {"id": "x", "object": "chat.completion.chunk", "created": 0, "model": MODEL, "choices": [choice]}
                self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.write(b"data: [DONE]\n\n")
            return
        self._send({"id": "x", "object": "chat.completion", "created": 0, "model": MODEL,
                    "choices": [{"index": 0, "message": msg, "finish_reason": finish}],
                    "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}})


HTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
