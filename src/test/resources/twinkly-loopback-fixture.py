#!/usr/bin/env python3
# Copyright (c) 2010-2026 Contributors to the openHAB project
# SPDX-License-Identifier: EPL-2.0

"""Local transport fixture for openHAB integration tests; not a hardware emulator.

Always binds only to 127.0.0.1. No external device is contacted.
Run: python3 twinkly-loopback-fixture.py --port 18765
GET /test/state reports state and non-secret API request history.
"""
import argparse
import base64
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.RLock()
STATE = {
    "light_mode": "off", "brightness": 25, "movie": 0, "effect": 0,
    "color": {"hue": 0, "saturation": 0, "value": 255},
    "music_enabled": 0, "dongle_mode": "off", "mood": 1, "music_effect": -1,
    "history": [],
}
TOKEN = "loopback-fixture-token"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, data, status=200):
        body = json.dumps(data).encode() if isinstance(data, dict) else data.encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.route("GET")

    def do_POST(self):
        self.route("POST")

    def route(self, method):
        with LOCK:
            if method == "GET" and self.path == "/test/state":
                self.reply(STATE)
                return
            if self.path.startswith("/xled/v1/"):
                api, endpoint = "xled", self.path[len("/xled/v1/"):]
            elif self.path.startswith("/xmusic/v1/"):
                api, endpoint = "xmusic", self.path[len("/xmusic/v1/"):]
            else:
                self.reply("Not found", 404)
                return
            payload = {}
            if method == "POST":
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                    if length < 0 or length > 8192:
                        raise ValueError("Invalid request size")
                    payload = json.loads(self.rfile.read(length))
                    if not isinstance(payload, dict):
                        raise ValueError("Object required")
                except (ValueError, TypeError):
                    self.reply({"code": 1104})
                    return
            record = {"method": method, "path": self.path}
            if endpoint not in ("login", "verify") and method == "POST":
                record["payload"] = payload
            STATE["history"].append(record)
            if endpoint == "login" and method == "POST":
                try:
                    assert len(base64.b64decode(payload["challenge"], validate=True)) == 32
                except (AssertionError, KeyError, ValueError, TypeError):
                    self.reply({"code": 1101})
                    return
                self.reply({"code": 1000, "authentication_token": TOKEN,
                            "authentication_token_expires_in": 3600,
                            "challenge-response": "loopback-challenge"})
                return
            if self.headers.get("X-Auth-Token") != TOKEN:
                self.reply("Invalid Token.", 401)
                return
            if endpoint == "verify" and method == "POST":
                self.reply({"code": 1000 if payload.get("challenge-response") == "loopback-challenge" else 1101})
                return
            if api == "xmusic" and endpoint == "music/mode":
                if method == "POST":
                    mode = payload.get("mode")
                    config = payload.get("config", {})
                    if mode not in ("off", "v2") or not isinstance(config, dict):
                        self.reply({"code": 1101})
                        return
                    if config and (type(config.get("mood_index")) is not int
                                   or config["mood_index"] not in range(6)
                                   or config.get("effect_index") != -1):
                        self.reply({"code": 1101})
                        return
                    STATE["dongle_mode"] = mode
                    if config:
                        STATE["mood"] = config["mood_index"]
                        STATE["music_effect"] = config["effect_index"]
                    self.reply({"code": 1000})
                else:
                    response = {"code": 1000, "mode": STATE["dongle_mode"]}
                    if STATE["dongle_mode"] == "v2":
                        response["config"] = {"mood_index": STATE["mood"], "effect_index": STATE["music_effect"]}
                    self.reply(response)
                return
            if api != "xled":
                self.reply("Not found", 404)
                return
            if endpoint == "led/mode":
                if method == "POST":
                    if payload.get("mode") not in ("off", "movie", "effect", "color", "demo", "rt", "playlist", "musicreactive"):
                        self.reply({"code": 1101})
                        return
                    STATE["light_mode"] = payload["mode"]
                self.reply({"code": 1000, "mode": STATE["light_mode"]})
            elif endpoint == "music/enabled":
                if method == "POST":
                    if type(payload.get("enabled")) is not int or payload["enabled"] not in (0, 1):
                        self.reply({"code": 1101})
                        return
                    STATE["music_enabled"] = payload["enabled"]
                active = int(STATE["music_enabled"] == 1 and STATE["dongle_mode"] == "v2" and STATE["light_mode"] != "off")
                if active:
                    STATE["light_mode"] = "musicreactive"
                self.reply({"code": 1000, "enabled": STATE["music_enabled"], "active": active})
            elif endpoint == "led/out/brightness":
                if method == "POST":
                    if type(payload.get("value")) is not int or not 0 <= payload["value"] <= 100:
                        self.reply({"code": 1101})
                        return
                    STATE["brightness"] = payload["value"]
                self.reply({"code": 1000, "mode": "enabled", "type": "A", "value": STATE["brightness"]})
            elif endpoint in ("movies/current", "led/effects/current"):
                key, field = ("movie", "id") if endpoint == "movies/current" else ("effect", "effect_id")
                if method == "POST":
                    value = payload.get(field, payload.get("preset_id"))
                    if type(value) is not int or value < 0:
                        self.reply({"code": 1101})
                        return
                    STATE[key] = value
                self.reply({"code": 1000, field: STATE[key]})
            elif endpoint == "led/color":
                if method == "POST":
                    STATE["color"] = {key: payload.get(key, 0) for key in ("hue", "saturation", "value")}
                self.reply({"code": 1000, **STATE["color"]})
            else:
                self.reply("Not found", 404)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18765)
    args = parser.parse_args()
    if not 0 <= args.port <= 65535:
        parser.error("Port must be between 0 and 65535")
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(json.dumps({"host": "127.0.0.1", "port": server.server_port, "fixture": True}), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
