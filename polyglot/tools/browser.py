import base64
import json
import os
import shutil
import subprocess
from pathlib import Path

from build import IMAGES


def browser_tests(run):
    from adapter import wait_http, free_port
    api_command = run.builder.build("rust", api=True)
    mounts = [f"{run.builder.mount}:{run.builder.mount}"]
    configuration = json.loads(run.compose_file.read_text())
    services = configuration["services"]
    private = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"], stdout=subprocess.PIPE, stderr=run.log, check=True).stdout
    modulus = subprocess.run(["openssl", "rsa", "-modulus", "-noout"], input=private, stdout=subprocess.PIPE, stderr=run.log, check=True).stdout.decode().strip().split("=", 1)[1]
    public = base64.urlsafe_b64encode(bytes.fromhex(modulus)).rstrip(b"=").decode()
    services["upstream"]["environment"] = {"TEST_RSA_MODULUS": public}
    run.compose_file.write_text(json.dumps(configuration, indent=2))
    run.compose("up", "-d", "--wait", "upstream")
    api_environment = {"DATABASE_URL": "postgresql://mini:${POLYGLOT_DATABASE_PASSWORD}@db:5432/mini", "MCAP_URL": "http://prices:3001", "BLOCKCHAIN_API_BASE": "http://upstream:8080", "OKTA_ISSUER": "http://upstream:8080", "OKTA_AUDIENCE": "mini-rs-api", "RUST_LOG": "warn", "LLVM_PROFILE_FILE": str(run.output / "api-%p.profraw")}
    browser_environment = {"CHERRY_TEST_PHASE": run.request["phase"], "MINI_BROWSER_REPORT": str(run.output / "browser.json"), "MINI_BROWSER_OUTPUT": str(run.output / "browser-artifacts"), "MINI_SNAPSHOT_DIR": str(run.root / "polyglot/browser/snapshots"), "CHERRY_TEST_UPDATE_SNAPSHOTS": os.environ.get("CHERRY_TEST_UPDATE_SNAPSHOTS", "0")}
    if run.request["execution"] == "container":
        services["api"] = {"image": IMAGES["rust"], "command": api_command, "volumes": mounts, "environment": api_environment, "ports": ["127.0.0.1::3000"], "healthcheck": {"test": ["CMD", "curl", "-fsS", "http://127.0.0.1:3000/health"], "interval": "2s", "timeout": "3s", "retries": 60}}
        for framework in ("react", "vue"):
            services[framework] = {"image": "cherry-test-browser:1.64.0", "working_dir": f"/opt/mini/mini-ts-web-{framework}", "command": ["node", "node_modules/vite/bin/vite.js", "--host", "0.0.0.0", "--port", "4173"], "environment": {"MINI_API_URL": "http://api:3000"}, "healthcheck": {"test": ["CMD", "curl", "-fsS", "http://127.0.0.1:4173"], "interval": "2s", "timeout": "3s", "retries": 30}}
            browser_environment[f"MINI_{framework.upper()}_URL"] = f"http://{framework}:4173/"
        services["browser"] = {"image": "cherry-test-browser:1.64.0", "init": True, "working_dir": "/opt/mini/polyglot/browser", "volumes": mounts, "environment": browser_environment, "command": ["node", "node_modules/@playwright/test/cli.js", "test"], "shm_size": "1gb"}
        run.compose_file.write_text(json.dumps(configuration, indent=2))
        run.compose("up", "-d", "--wait", "api", "react", "vue")
        try:
            run.compose("run", "--rm", "-T", "--no-deps", "browser")
        except subprocess.CalledProcessError as error:
            if not (run.output / "browser.json").is_file():
                raise
            run.diagnostics.append(f"Playwright exited with status {error.returncode}")
    else:
        api_port = free_port()
        api_environment.update(DATABASE_URL=run.endpoint("db", 5432).replace("http://", f"postgresql://mini:{run.environment['POLYGLOT_DATABASE_PASSWORD']}@") + "/mini", MCAP_URL=run.url, BLOCKCHAIN_API_BASE=run.endpoint("upstream", 8080), OKTA_ISSUER=run.endpoint("upstream", 8080), MINI_RUST_ADDR=f"127.0.0.1:{api_port}")
        run.processes.append(subprocess.Popen(api_command, env=dict(os.environ, **api_environment), stdout=run.log, stderr=run.log))
        wait_http(f"http://127.0.0.1:{api_port}/health")
        for framework in ("react", "vue"):
            port = free_port()
            run.processes.append(subprocess.Popen(["node", "node_modules/vite/bin/vite.js", "--host", "0.0.0.0", "--port", str(port)], cwd=run.root / f"mini-ts-web-{framework}", env=dict(os.environ, MINI_API_URL=f"http://127.0.0.1:{api_port}"), stdout=run.log, stderr=run.log))
            browser_environment[f"MINI_{framework.upper()}_URL"] = f"http://127.0.0.1:{port}/"
            wait_http(f"http://127.0.0.1:{port}/")
        command = ["docker", "run", "--rm", "--init", "--add-host", "host.docker.internal:host-gateway", "--shm-size", "1gb", "-v", mounts[0], "-w", "/opt/mini/polyglot/browser"]
        for key, value in browser_environment.items():
            command += ["-e", f"{key}={value.replace('127.0.0.1:', 'host.docker.internal:')}"]
        command += ["cherry-test-browser:1.64.0", "node", "node_modules/@playwright/test/cli.js", "test"]
        result = subprocess.run(command, stdout=run.log, stderr=run.log, timeout=300)
        if result.returncode:
            run.diagnostics.append(f"Playwright exited with status {result.returncode}")

    report = json.loads((run.output / "browser.json").read_text())
    def suites(suite):
        for spec in suite.get("specs", []):
            for test in spec["tests"]:
                results = test.get("results", [])
                attachments = []
                for result in results:
                    for attachment in result.get("attachments", []):
                        if "path" in attachment:
                            path = Path(attachment["path"]).resolve()
                            path.relative_to(run.root.resolve())
                            if run.output.resolve() not in path.parents:
                                imported = run.output / "browser-artifacts/imported"
                                imported.mkdir(parents=True, exist_ok=True)
                                destination = imported / f"{len(run.tests)}-{len(attachments)}-{path.name}"
                                shutil.copyfile(path, destination)
                                path = destination
                            attachments.append({"name": attachment["name"], "path": str(path), "media_type": attachment["contentType"]})
                passed = test.get("status") == "expected" and results and all(result["status"] == "passed" for result in results)
                run.tests.append({"name": spec["title"], "status": "passed" if passed else "failed", "duration_ms": sum(result.get("duration", 0) for result in results), "message": "\n".join(error.get("message", "") for result in results for error in result.get("errors", [])), "attachments": attachments})
        for child in suite.get("suites", []):
            suites(child)
    suites(report)
    for error in report.get("errors", []):
        run.diagnostics.append(error.get("message", str(error)))
