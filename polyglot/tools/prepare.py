import argparse
import subprocess
from pathlib import Path

parser = argparse.ArgumentParser(description="Build the pinned cherry-test sample toolchains")
parser.add_argument("--browser-only", action="store_true")
options = parser.parse_args()
root = Path(__file__).resolve().parents[2]
images = [("native", "cherry-test-native:bookworm"), ("rust", "cherry-test-rust:1.96.0"), ("browser", "cherry-test-browser:1.64.0")]
for name, image in images:
    if options.browser_only and name != "browser":
        continue
    subprocess.run(["docker", "build", "-f", str(root / "polyglot/tools" / f"{name}.Dockerfile"), "-t", image, str(root)], check=True)
