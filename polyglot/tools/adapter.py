import json
import os
import secrets
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

from build import Builder, IMAGES, PACKAGES


def http(url):
    try:
        response = urllib.request.urlopen(url, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        data = response.read().decode()
        content = json.loads(data) if "application/json" in response.headers.get("Content-Type", "") else data
        return response.status, content, dict(response.headers)


def wait_http(url):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            if http(url)[0] == 200:
                return
        except (OSError, ValueError):
            pass
        time.sleep(0.25)
    raise RuntimeError(f"service did not become healthy: {url}")


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


class Run:
    def __init__(self, request):
        self.request = request
        self.root = Path(request["root"])
        self.output = Path(request["output"])
        self.output.mkdir(parents=True, exist_ok=True)
        self.log = (self.output / "services.log").open("w")
        self.backend = request["options"]["backend"]
        if self.backend not in PACKAGES:
            raise ValueError("unknown sample backend")
        self.builder = Builder(self.root, request["execution"], self.log)
        self.environment = dict(os.environ, POLYGLOT_DATABASE_PASSWORD=secrets.token_hex(24))
        self.name = "cherry-test-prices-" + secrets.token_hex(6)
        self.compose_file = self.output / "compose.json"
        self.processes = []
        self.tests = []
        self.coverage = []
        self.diagnostics = []
        self.started = False
        self.service_started = False
        self.profile = self.output / "service-coverage"
        self.live = os.environ.get("CHERRY_TEST_LIVE_BINANCE") == "1"

    def compose(self, *args, capture=False):
        command = ["docker", "compose", "--project-name", self.name, "-f", str(self.compose_file), *map(str, args)]
        result = subprocess.run(command, env=self.environment, stdout=subprocess.PIPE if capture else self.log, stderr=self.log, check=True, timeout=180)
        return result.stdout.decode().strip() if capture else None

    def endpoint(self, service, port):
        value = self.compose("port", service, port, capture=True).splitlines()[0]
        return "http://127.0.0.1:" + value.rsplit(":", 1)[1]

    def launch(self):
        command = self.builder.build(self.backend)
        self.command = command
        self.profile.mkdir(exist_ok=True)
        if self.backend in ("java", "kotlin-spring", "kotlin-ktor"):
            command.insert(1, f"-javaagent:{self.builder.directory(self.backend) / 'agent.jar'}=destfile={self.profile / 'service.exec'}")
        provenance = self.builder.directory(self.backend) / "provenance.jar"
        if self.backend == "java" and self.request["execution"] == "local" and provenance.is_file():
            command.insert(2, f"-javaagent:{provenance}")
        mounts = [f"{self.builder.mount}:{self.builder.mount}"]
        services = {
            "db": {"image": "postgres:17.6-bookworm", "environment": {"POSTGRES_USER": "mini", "POSTGRES_DB": "mini", "POSTGRES_PASSWORD": "${POLYGLOT_DATABASE_PASSWORD}"}, "ports": ["127.0.0.1::5432"], "tmpfs": ["/var/lib/postgresql/data"], "healthcheck": {"test": ["CMD-SHELL", "pg_isready -U mini -d mini"], "interval": "1s", "timeout": "3s", "retries": 60}},
            "upstream": {"image": "python:3.13.7-slim-bookworm", "command": ["python3", str(self.root / "polyglot/tools/upstream.py")], "volumes": mounts, "ports": ["127.0.0.1::8080"], "healthcheck": {"test": ["CMD", "python3", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8080/health')"], "interval": "1s", "timeout": "3s", "retries": 30}},
        }
        if self.request["execution"] == "local":
            services["upstream"]["ports"] = [f"127.0.0.1:{free_port()}:8080"]
        self.compose_file.write_text(json.dumps({"services": services}, indent=2))
        self.started = True
        self.compose("up", "-d", "--wait", "db", "upstream")
        environment = {
            "DATABASE_URL": "postgresql://mini:${POLYGLOT_DATABASE_PASSWORD}@db:5432/mini",
            "BINANCE_API_BASE": "http://upstream:8080",
            "OPENAPI_PATH": str(self.root / "polyglot/contracts/openapi.json"),
            "LLVM_PROFILE_FILE": str(self.profile / "service-%p.profraw"),
            "HTTPS": "true",
            "RUST_LOG": "warn",
        }
        if self.live:
            environment["BINANCE_API_BASE"] = "https://api.binance.com"
        if self.request["execution"] == "container":
            services["prices"] = {"image": IMAGES[self.backend], "command": command, "volumes": mounts, "environment": environment, "ports": ["127.0.0.1::3001"], "stop_grace_period": "30s", "healthcheck": {"test": ["CMD", "curl", "-fsS", "http://127.0.0.1:3001/health"], "interval": "2s", "timeout": "3s", "retries": 60}}
            self.compose_file.write_text(json.dumps({"services": services}, indent=2))
            self.service_started = True
            self.compose("up", "-d", "--wait", "prices")
            self.url = self.endpoint("prices", 3001)
        else:
            port = free_port()
            environment.update(DATABASE_URL=self.endpoint("db", 5432).replace("http://", f"postgresql://mini:{self.environment['POLYGLOT_DATABASE_PASSWORD']}@") + "/mini", BINANCE_API_BASE="https://api.binance.com" if self.live else self.endpoint("upstream", 8080), PORT=str(port), MINI_RUST_LIB_MCAP_ADDR=f"127.0.0.1:{port}")
            self.processes.append(subprocess.Popen(command, env=dict(os.environ, **environment), stdout=self.log, stderr=self.log))
            self.service_started = True
            self.url = f"http://127.0.0.1:{port}"
        wait_http(self.url + "/health")

    def check(self, name, action):
        start = time.monotonic()
        result = {"name": name, "status": "passed", "duration_ms": 0, "attachments": []}
        try:
            action()
        except Exception as error:
            result.update(status="failed", message=str(error))
        result["duration_ms"] = round((time.monotonic() - start) * 1000)
        self.tests.append(result)

    def response(self, path, status, expected):
        actual_status, actual, headers = http(self.url + path)
        if (actual_status, actual) != (status, expected):
            raise AssertionError(f"{path}: expected {(status, expected)!r}, received {(actual_status, actual)!r}")
        headers = {key.lower(): value for key, value in headers.items()}
        for key, value in {"x-content-type-options": "nosniff", "x-frame-options": "DENY", "referrer-policy": "no-referrer", "content-security-policy": "default-src 'none'", "strict-transport-security": "max-age=31536000; includeSubDomains"}.items():
            if headers.get(key) != value:
                raise AssertionError(f"{path}: security header {key} differs")

    def sql(self, sql):
        return self.compose("exec", "-T", "db", "psql", "-U", "mini", "-d", "mini", "-v", "ON_ERROR_STOP=1", "-Atc", sql, capture=True)

    def contract(self):
        self.check("health", lambda: self.response("/health", 200, {"status": "ok"}))
        spec = json.loads((self.root / "polyglot/contracts/openapi.json").read_text())
        self.check("OpenAPI contract", lambda: self.response("/api-docs/openapi.json", 200, spec))
        self.pair("", "/btc/usdt", "btc_usdt", "sat_usdt", 1468)
        self.pair("eth ", "/eth/usdt", "eth_usdt", "gwei_usdt", 293581)

    def pair(self, label, path, key, unit, rate):
        invalid = "invalid " + key.replace("_", " ") + " rate"
        def body(timestamp, value):
            return {"timestamp": timestamp, key: value, "unit": unit}
        for timestamp, value in [(1577836800, rate), (2000000000, rate), (1700000000, rate), (1700000004, 3)]:
            self.check(f"{label}rate and rounding {timestamp}", lambda timestamp=timestamp, value=value: self.response(f"{path}?timestamp={timestamp}", 200, body(timestamp, value)))
        for query in ["timestamp=1577836799", "timestamp=2000000001", "timestamp=0"]:
            self.check(label + query, lambda query=query: self.response(f"{path}?{query}", 400, {"error": "invalid timestamp"}))
        for query in ["%74imestamp=1700000000", "timestamp=%2B1700000000"]:
            self.check(f"{label}encoded query {query}", lambda query=query: self.response(f"{path}?{query}", 200, body(1700000000, rate)))
        self.check(label + "sign without digits", lambda: self.response(f"{path}?timestamp=%2B", 400, "Failed to deserialize query string: timestamp: invalid digit found in string"))
        for query, message in [("", "missing field `timestamp`"), ("timestamp=", "timestamp: cannot parse integer from empty string"), ("timestamp=no", "timestamp: invalid digit found in string"), ("timestamp=-1", "timestamp: invalid digit found in string"), ("timestamp=18446744073709551616", "timestamp: number too large to fit in target type"), ("timestamp=1700000000&timestamp=1700000001", "duplicate field `timestamp`")]:
            self.check(f"{label}query {query}", lambda query=query, message=message: self.response(f"{path}?{query}", 400, "Failed to deserialize query string: " + message))
        for timestamp, status, message in [(1700000001, 502, "rate upstream unavailable"), (1700000002, 502, "rate upstream unavailable"), (1700000003, 500, invalid)]:
            self.check(f"{label}upstream failure {timestamp}", lambda timestamp=timestamp, status=status, message=message: self.response(f"{path}?timestamp={timestamp}", status, {"error": message}))
        self.check(label + "persisted upstream value", lambda: self.equal(self.sql(f"SELECT {key} FROM {key}_rate WHERE timestamp=1700000000"), str(rate)))
        self.sql(f"INSERT INTO {key}_rate VALUES (1700000005, 42) ON CONFLICT (timestamp) DO UPDATE SET {key}=42")
        self.check(label + "cached database value", lambda: self.response(f"{path}?timestamp=1700000005", 200, body(1700000005, 42)))
        self.sql(f"INSERT INTO {key}_rate VALUES (1700000006, 0) ON CONFLICT (timestamp) DO UPDATE SET {key}=0")
        self.check(label + "reject zero cached rate", lambda: self.response(f"{path}?timestamp=1700000006", 500, {"error": invalid}))
        self.sql(f"ALTER TABLE {key}_rate RENAME TO unavailable_{key}_rate")
        self.check(label + "database failure", lambda: self.response(f"{path}?timestamp=1700000007", 503, {"error": "storage unavailable"}))

    @staticmethod
    def equal(actual, expected):
        if actual != expected:
            raise AssertionError(f"expected {expected!r}, received {actual!r}")

    def live_price(self):
        timestamp = int(time.time()) // 86400 * 86400 - 86400
        status, body, _ = http(f"{self.url}/btc/usdt?timestamp={timestamp}")
        if status != 200 or body.get("timestamp") != timestamp or body.get("unit") != "sat_usdt" or not isinstance(body.get("btc_usdt"), int) or body["btc_usdt"] <= 0:
            raise AssertionError(f"live Binance lookup failed: {status}, {body!r}")
        self.equal(self.sql(f"SELECT btc_usdt FROM btc_usdt_rate WHERE timestamp={timestamp}"), str(body["btc_usdt"]))

    def stop(self):
        for process in self.processes:
            process.terminate()
            try:
                process.wait(timeout=30)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                raise RuntimeError("service required forced termination; coverage may be incomplete")
        if self.request["execution"] == "container" and self.service_started:
            self.compose("stop", "-t", "30", "prices")

    def collect(self):
        backend = self.backend
        directory = self.builder.directory(backend)
        coverage = self.output / "coverage.lcov"
        if backend in ("java", "kotlin-spring", "kotlin-ktor"):
            classes = directory / ("classes" if backend == "java" else "classes/kotlin/main")
            xml = self.output / "jacoco.xml"
            self.builder.run(backend, ["java", "-jar", directory / "jacoco.jar", "report", self.profile / "service.exec", "--classfiles", classes, "--xml", xml])
            document = ET.parse(xml)
            records = []
            source_root = self.root / PACKAGES[backend] / "src/main" / ("java" if backend == "java" else "kotlin")
            for package in document.findall("package"):
                for source in package.findall("sourcefile"):
                    source_path = source_root / package.attrib["name"] / source.attrib["name"]
                    if not source_path.is_file():
                        raise RuntimeError(f"missing coverage source {source_path}")
                    records.append("SF:" + str(source_path))
                    records += [f"DA:{line.attrib['nr']},{int(int(line.attrib['ci']) > 0)}" for line in source.findall("line")]
                    records.append("end_of_record")
            coverage.write_text("\n".join(records) + "\n")
        else:
            profiles = list(self.profile.glob("*.profraw"))
            if not profiles:
                raise RuntimeError("service did not produce LLVM coverage profiles")
            profdata, llvm_cov = "llvm-profdata", "llvm-cov"
            if backend == "rust":
                tools_file = self.output / "rust-tools.txt"
                with tools_file.open("w") as output:
                    self.builder.run(backend, ["rustc", "--print", "target-libdir"], stdout=output)
                tools = Path(tools_file.read_text().strip()).parent / "bin"
                profdata, llvm_cov = str(tools / "llvm-profdata"), str(tools / "llvm-cov")
            merged = self.profile / "coverage.profdata"
            self.builder.run(backend, [profdata, "merge", "-sparse", "-o", merged, *profiles])
            binary = directory / ("debug/mini-rs-lib-mcap" if backend == "rust" else "prices")
            with coverage.open("w") as output:
                self.builder.run(backend, [llvm_cov, "export", binary, f"-instr-profile={merged}", "-format=lcov", "-ignore-filename-regex=(_deps|/usr/|/rustc/|/tests/|/test/cherry-test)"], stdout=output)
        if not coverage.is_file() or "DA:" not in coverage.read_text():
            raise RuntimeError("service coverage is empty")
        if backend in ("java", "kotlin-spring", "kotlin-ktor"):
            (self.output / "coverage-evidence.json").write_text(json.dumps({
                "schemaVersion": 1, "provider": "jacoco", "lcov": str(coverage),
                "sourceRoots": [str(source_root)], "classDirectories": [str(classes)],
                "executionDirectory": str(self.profile)
            }))
        self.coverage.append(str(coverage))

    def run(self):
        try:
            self.launch()
            if self.request["phase"] == "integration":
                if self.live:
                    self.check("live Binance price", self.live_price)
                else:
                    self.contract()
            elif self.request["phase"] in ("functional", "visual"):
                from browser import browser_tests
                browser_tests(self)
            else:
                raise ValueError("sample adapter supports integration, functional and visual phases")
        except Exception as error:
            self.diagnostics.append(str(error))
        finally:
            try:
                self.stop()
                if self.request["coverage"] and self.service_started:
                    self.collect()
            except Exception as error:
                self.diagnostics.append(str(error))
            if self.started:
                try:
                    self.compose("logs", "--no-color")
                    self.compose("down", "--volumes", "--remove-orphans", "--timeout", "30")
                except Exception as error:
                    self.diagnostics.append(f"cleanup failed: {error}")
            self.log.close()
        return {"protocol": 1, "success": bool(self.tests) and not self.diagnostics and all(test["status"] == "passed" for test in self.tests), "tests": self.tests, "coverage": self.coverage, "diagnostics": self.diagnostics}


def interrupt(signum, frame):
    raise InterruptedError(f"test phase interrupted by signal {signum}")


if __name__ == "__main__":
    operation = sys.argv[-1]
    if operation == "describe":
        print(json.dumps({"protocol": 1, "name": "mini-prices", "phases": ["integration", "functional", "visual"], "execution": ["local", "container"]}))
    elif operation == "run":
        signal.signal(signal.SIGTERM, interrupt)
        signal.signal(signal.SIGINT, interrupt)
        print(json.dumps(Run(json.load(sys.stdin)).run()))
    else:
        raise SystemExit("unsupported operation")
