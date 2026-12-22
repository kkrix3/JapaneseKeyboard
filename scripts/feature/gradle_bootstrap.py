"""Resolve plugins once on a cold run without invoking any build or test task."""
import re
import subprocess
import sys
import time

# Gradle can suppress the HTTP cause when a plugin marker is unavailable.
# Only retry this particular resolution failure or explicit network errors.
TRANSIENT = re.compile(
    r"Plugin \[id: '[^']+', version: '[^']+'(?:, apply: false)?\] was not found in any of the following sources:"
    r"|(?:status code |HTTP (?:response code: )?)(?:408|429|500|502|503|504)\b"
    r"|(?:Read|Connect(?:ion)?) timed out|Connection reset|SocketTimeoutException",
    re.IGNORECASE,
)


def resolve():
    for delay in (30, 60, None):
        result = subprocess.run(
            ["bash", "./gradlew", "help", "--no-daemon", "--no-configuration-cache",
             "--console=plain", "--max-workers=2"],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        )
        print(result.stdout, flush=True)
        if result.returncode == 0 or not delay or not TRANSIENT.search(result.stdout):
            return result.returncode
        print(f"Gradle dependency resolution failed, waiting {delay}s", flush=True)
        time.sleep(delay)


if __name__ == "__main__":
    sys.exit(resolve())
