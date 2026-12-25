#!/usr/bin/env python3
"""Exercise the real Caddy route policy offline. Set CADDY_BIN or install caddy on PATH."""

import os
import socket
import ssl
import subprocess
import tempfile
import threading
import time
from http.client import HTTPSConnection
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HOST = "127.0.0.1"
ID = "11111111-2222-3333-4444-555555555555"
PUBLIC = ("/events?q=abc%20def&limit=2", "/chains?limit=2", f"/chains/{ID}", f"/events/{ID}/chains")
SPOOFED = {
    "Forwarded": "for=192.0.2.1",
    "X-Forwarded-For": "192.0.2.1",
    "X-Forwarded-Proto": "http",
    "X-Real-IP": "192.0.2.1",
}


class Origin(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(204)
        self.send_header("X-Test-Request", f"{self.command} {self.path}")
        if (self.headers.get_all("X-Forwarded-For") == [HOST]
                and self.headers.get_all("X-Forwarded-Proto") == ["https"]
                and "Forwarded" not in self.headers and "X-Real-IP" not in self.headers):
            self.send_header("X-Test-Peer", "ok")
        self.end_headers()

    do_HEAD = do_GET

    def log_message(self, *args):
        pass


def check(port, tls, method, path, expected):
    conn = HTTPSConnection(HOST, port, timeout=3, context=tls)
    try:
        conn.request(method, path, headers=SPOOFED)
        response = conn.getresponse()
        if response.status != expected:
            raise AssertionError(f"{method} {path} returned {response.status}, expected {expected}")
        if expected == 204:
            if response.getheader("X-Test-Request") != f"{method} {path}" or response.getheader("X-Test-Peer") != "ok":
                raise AssertionError(f"{method} {path} changed in transit or forwarded untrusted headers")
    finally:
        conn.close()


def main():
    with socket.socket() as probe:
        probe.bind((HOST, 0))
        port = probe.getsockname()[1]
    with HTTPServer((HOST, 0), Origin) as origin, tempfile.TemporaryDirectory() as home:
        threading.Thread(target=origin.serve_forever, daemon=True).start()
        env = {
            "HOME": home, "PATH": os.environ["PATH"],
            "CHAINNEWS_PREPROD_DOMAIN": f"https://{HOST}:{port}",
            "CHAINNEWS_PREPROD_UPSTREAM": f"{HOST}:{origin.server_port}",
            "XDG_DATA_HOME": home,
        }
        # Restrict the listener to loopback and keep the test CA out of the system trust store.
        config = Path(home) / "Caddyfile"
        source = Path(__file__).with_name("Caddyfile").read_text()
        local_options = "{\n\tdefault_bind 127.0.0.1\n\tauto_https disable_redirects\n\tskip_install_trust\n"
        config.write_text(local_options + source.removeprefix("{\n"))
        ca = Path(home) / "caddy/pki/authorities/local/root.crt"
        command = [os.getenv("CADDY_BIN", "caddy"), "run", "--config", str(config)]
        with subprocess.Popen(command, env=env) as caddy:
            try:
                for _ in range(100):
                    if caddy.poll() is not None:
                        raise RuntimeError("Caddy stopped during startup")
                    try:
                        tls = ssl.create_default_context(cafile=str(ca))
                        with socket.create_connection((HOST, port), timeout=1) as sock:
                            with tls.wrap_socket(sock, server_hostname=HOST):
                                break
                    except (ConnectionRefusedError, FileNotFoundError, ssl.SSLError):
                        time.sleep(0.05)
                else:
                    raise TimeoutError("Caddy did not start")
                for route in PUBLIC:
                    for method in ("GET", "HEAD"):
                        check(port, tls, method, "/api/v1" + route, 204)
                    for method in ("POST", "PUT", "PATCH", "DELETE", "OPTIONS"):
                        check(port, tls, method, "/api/v1" + route, 404)
                for route in ("/admin/paid-runs", "/ingestion/google-news", "/articles", f"/relations/{ID}",
                              f"/events/{ID}", f"/chains/{ID}/steps", "/events/", "/chains/internal"):
                    check(port, tls, "GET", "/api/v1" + route, 404)
                check(port, tls, "GET", "/actuator/health/readiness", 404)
            finally:
                caddy.terminate()
                origin.shutdown()
    print("Caddy HTTPS, routes, methods and client forwarding passed.")


if __name__ == "__main__":
    main()
