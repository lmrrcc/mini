import os
import subprocess
from pathlib import Path

IMAGES = {
    "rust": "cherry-test-rust:1.96.0",
    "java": "maven:3.9.11-eclipse-temurin-21",
    "kotlin-spring": "gradle:9.3.1-jdk21",
    "kotlin-ktor": "gradle:9.3.1-jdk21",
    "c": "cherry-test-native:bookworm",
    "cpp": "cherry-test-native:bookworm",
}
PACKAGES = {
    "rust": "mini-rs-lib-mcap",
    "java": "mini-java-spring-mcap",
    "kotlin-spring": "mini-kotlin-spring-mcap",
    "kotlin-ktor": "mini-kotlin-ktor-mcap",
    "c": "mini-c-mcap",
    "cpp": "mini-cpp-mcap",
}


class Builder:
    def __init__(self, root, execution, log):
        self.root = Path(root).resolve()
        self.mount = self.root.parent.parent
        self.execution = execution
        self.log = log
        self.cache = self.root / "target/polyglot" / execution
        self.cache.mkdir(parents=True, exist_ok=True)

    def run(self, backend, args, cwd=None, env=None, stdout=None):
        cwd = Path(cwd or self.root)
        environment = dict(os.environ, **(env or {}))
        if self.execution == "container":
            command = ["docker", "run", "--rm", "--init", "--label", "cherry-test.polyglot=toolchain", "-v", f"{self.mount}:{self.mount}", "-w", str(cwd)]
            if backend == "java":
                command += ["-v", "cherry-test-polyglot-maven:/root/.m2"]
            if backend.startswith("kotlin"):
                command += ["-v", "cherry-test-polyglot-gradle:/home/gradle/.gradle"]
            if backend == "rust":
                command += ["-v", "cherry-test-polyglot-cargo:/usr/local/cargo/registry"]
            for key, value in (env or {}).items():
                command += ["-e", f"{key}={value}"]
            command += [IMAGES[backend], *map(str, args)]
        else:
            command = list(map(str, args))
        subprocess.run(command, cwd=cwd, env=environment, stdout=stdout or self.log, stderr=self.log, check=True, timeout=1800)

    def directory(self, backend):
        capture = os.environ.get("CHERRY_TEST_PROVENANCE_DIR")
        if backend == "java" and self.execution == "local" and capture:
            return Path(capture).parent / "server-build" / backend
        return self.cache / backend

    def build(self, backend, api=False):
        directory = self.directory(backend)
        package = self.root / PACKAGES[backend]
        directory.mkdir(parents=True, exist_ok=True)
        if backend == "rust":
            args = ["cargo", "build", "--locked", "--manifest-path", self.root / "Cargo.toml", "--package", "mini-rs-api" if api else PACKAGES[backend]]
            self.run(backend, args, env={"CARGO_TARGET_DIR": str(directory), "RUSTFLAGS": "-Cinstrument-coverage", "LLVM_PROFILE_FILE": str(directory / "build-%p.profraw")})
            return [str(directory / "debug" / ("mini-rs-api" if api else PACKAGES[backend]))]
        if backend == "java":
            self.run(backend, ["mvn", "-B", "-ntp", "package", "-DskipTests", "-DskipUnitTests=true", f"-Dtestit.buildDirectory={directory}"], package)
            self.tools(backend, directory)
            return ["java", "-jar", str(directory / f"{PACKAGES[backend]}-0.1.0.jar")]
        if backend.startswith("kotlin"):
            task = "bootJar" if backend == "kotlin-spring" else "installDist"
            self.run(backend, ["gradle", "--no-daemon", "--console=plain", task, f"-PtestItBuildDir={directory}"], package)
            self.tools(backend, directory)
            if backend == "kotlin-spring":
                jars = list((directory / "libs").glob("*.jar"))
                jars = [jar for jar in jars if not jar.name.endswith("-plain.jar")]
                if len(jars) != 1:
                    raise RuntimeError("expected one Spring Boot executable jar")
                return ["java", "-jar", str(jars[0])]
            return ["java", "-cp", str(directory / "install" / PACKAGES[backend] / "lib/*"), "mini.prices.ApplicationKt"]
        self.run(backend, ["cmake", "-S", package, "-B", directory, "-DCHERRY_TEST_COVERAGE=ON", "-DCMAKE_C_COMPILER=clang", "-DCMAKE_CXX_COMPILER=clang++"])
        self.run(backend, ["cmake", "--build", directory, "--parallel", "2"])
        return [str(directory / "prices")]

    def tools(self, backend, directory):
        for artifact, classifier, output in [("org.jacoco.agent", "runtime", "agent.jar"), ("org.jacoco.cli", "nodeps", "jacoco.jar")]:
            dest = directory / output
            if not dest.exists():
                url = f"https://repo.maven.apache.org/maven2/org/jacoco/{artifact}/0.8.14/{artifact}-0.8.14-{classifier}.jar"
                self.run(backend, ["curl", "-fsSL", "--retry", "3", url, "-o", dest])

if __name__ == "__main__":
    import argparse
    import sys
    parser = argparse.ArgumentParser()
    parser.add_argument("backend", choices=PACKAGES)
    parser.add_argument("--execution", choices=["local", "container"], default="container")
    parser.add_argument("--api", action="store_true")
    options = parser.parse_args()
    builder = Builder(Path(__file__).resolve().parents[2], options.execution, sys.stderr)
    print(builder.build(options.backend, options.api))
