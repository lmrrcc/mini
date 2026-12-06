import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile
import time


def main():
    root = Path(__file__).resolve().parent.parent
    env = dict(os.environ)
    env.update(MINI_SLACK_ENV="test", MINI_SLACK_BIND="127.0.0.1", MINI_SLACK_PORT="0",
               MINI_SLACK_TEST_API="true", MINI_SLACK_TEST_SECRET=secrets.token_hex(32))
    with tempfile.TemporaryDirectory(prefix="mini-slack-") as temporary:
        endpoint = Path(temporary) / "endpoint.json"
        env["MINI_SLACK_ENDPOINT_FILE"] = str(endpoint)
        runtime_jar = Path(temporary) / "mini-slack.jar"
        shutil.copyfile(root / "target/mini-slack.jar", runtime_jar)
        process = subprocess.Popen(["java", "-jar", str(runtime_jar)], cwd=root, env=env)
        try:
            deadline = time.monotonic() + 10
            while not endpoint.exists():
                if process.poll() is not None:
                    raise RuntimeError("Mini-Slack exited before publishing its endpoint")
                if time.monotonic() >= deadline:
                    raise TimeoutError("Mini-Slack startup exceeded 10 seconds")
                time.sleep(0.05)
            env.update(json.loads(endpoint.read_text()))
            env["MINI_SLACK_CONTAINER_URL"] = env["CHERRY_TEST_MINI_SLACK_SLACK_URL"]
            subprocess.run(["./mvnw", "-o", "-B", "-ntp", "-Pcontainer", "verify"], cwd=root, env=env, check=True)
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == "__main__":
    main()
