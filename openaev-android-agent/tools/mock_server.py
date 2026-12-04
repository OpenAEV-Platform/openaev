"""Tiny mock OpenAEV server for testing the Android agent without the real backend.

    python tools/mock_server.py                              # serves a `whoami` payload
    OAEV_MOCK_PAYLOAD='oaev://discovery/device' python tools/mock_server.py   # a native technique

In the app (debug build) set the server URL to http://10.0.2.2:8080 (emulator) and any token.
It returns one job right after registration, then prints the callback it receives. The payload is
whatever OAEV_MOCK_PAYLOAD holds (default `whoami`): a shell command, or an `oaev://...` marker the
agent runs as a native ATT&CK technique.
"""
import base64
import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer

PAYLOAD = os.environ.get("OAEV_MOCK_PAYLOAD", "whoami")

JOB = {
    "asset_agent_id": "job-1",
    "asset_agent_inject": "inject-1",
    "asset_agent_agent": "agent-1",
    "asset_agent_command": "ignored",
}
pending = []


class Handler(BaseHTTPRequestHandler):
    def _send(self, code=200, body=None):
        data = json.dumps(body).encode() if body is not None else b""
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        n = int(self.headers.get("Content-Length", 0))
        return self.rfile.read(n).decode() if n else ""

    def do_POST(self):
        body = self._body()
        print("POST", self.path, "auth=", self.headers.get("Authorization"), body)
        if self.path == "/api/endpoints/register":
            pending.append(JOB)
            self._send(200, {"asset_id": "asset-1"})
        elif self.path == "/api/endpoints/jobs":
            jobs, pending[:] = list(pending), []
            self._send(200, jobs)
        else:
            self._send(200, {})

    def do_DELETE(self):
        print("DELETE", self.path)
        self._send(200, {})

    def do_GET(self):
        print("GET", self.path)
        self._send(200, {"payload_type": "Command", "command_executor": "sh", "command_content": base64.b64encode(PAYLOAD.encode()).decode()})


HTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
