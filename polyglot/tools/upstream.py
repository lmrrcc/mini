import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit


class Upstream(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urlsplit(self.path)
        status = 200
        body = {"status": "ok"}
        if url.path == "/api/v3/klines":
            query = parse_qs(url.query)
            closes = {"BTCUSDT": ("40000000", "68124.19"), "ETHUSDT": ("400000000", "3406.21")}.get(query.get("symbol", [""])[0])
            if closes is None or len(query["symbol"]) != 1 or query.get("interval") != ["1d"] or query.get("limit") != ["1"]:
                status, body = 400, {"error": "incorrect upstream request"}
            else:
                timestamp = int(query["startTime"][0]) // 1000
                if timestamp == 1700000001:
                    status, body = 503, {"error": "test upstream unavailable"}
                elif timestamp == 1700000002:
                    body = []
                elif timestamp == 1700000003:
                    body = [[0, "0", "0", "0", "0"]]
                elif timestamp == 1700000004:
                    body = [[0, "0", "0", "0", closes[0]]]
                else:
                    body = [[0, "0", "0", "0", closes[1]]]
        elif url.path == "/v1/keys":
            body = {"keys": [{"kty": "RSA", "alg": "RS256", "n": os.environ["TEST_RSA_MODULUS"], "e": "AQAB"}]}
        elif url.path.startswith("/address/"):
            body = {"chain_stats": {"funded_txo_sum": 100000000, "spent_txo_sum": 0}}
        elif url.path != "/health":
            status, body = 404, {"error": "unknown test upstream path"}
        encoded = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)

    def log_message(self, format, *args):
        return


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), Upstream).serve_forever()
