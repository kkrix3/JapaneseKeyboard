"""Prepare frequently used Robolectric SDKs, never run or retry tests."""
import email.utils
import hashlib
import http.client
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import time
import urllib.error
import urllib.request

CENTRAL = "https://repo.maven.apache.org/maven2"
GROUP = "org/robolectric/android-all-instrumented"
# DefaultSdkProvider in robolectric-4.17. Restrict prefetch to common suites.
# Other SDKs are resolved by Robolectric and included in the same successful save.
HOT = ("15-robolectric-13954326-i7", "14-robolectric-10818077-i7", "9-robolectric-4913185-2-i7")


def settings():
    versions, sdks = set(), set()
    for path in Path().glob("*/build.gradle*"):
        source = path.read_text()
        versions.update(re.findall(r"""org\.robolectric:robolectric:([^'"]+)""", source))
        sdks.update(re.findall(r"(?:target|compile)Sdk(?:Version)?\s*=?\s*(\d+)", source))
    for path in Path().glob("*/src/test/**/*"):
        if path.name == "robolectric.properties":
            sdks.add(path.read_text())
        elif path.suffix in (".kt", ".java"):
            sdks.update(re.findall(r"\b(?:sdk|minSdk|maxSdk)\s*=\s*(\[[^]]+]|{[^}]+}|[\w.]+)", path.read_text()))
    return versions, sdks


def retry_after(value):
    if not value:
        return 0
    if value.isdecimal():
        return int(value)
    try:
        return max(0, email.utils.parsedate_to_datetime(value).timestamp() - time.time())
    except (ValueError, TypeError, OverflowError):
        return 0


def download(path):
    url = f"{CENTRAL}/{GROUP}/{path.parent.name}/{path.name}"
    for attempt in range(3):
        delay = 15 * 2**attempt
        try:
            with urllib.request.urlopen(url, timeout=60) as response, path.open("wb") as out:
                if response.status != 200:
                    raise ValueError(f"Unexpected HTTP {response.status}")
                shutil.copyfileobj(response, out, 1024 * 1024)
                if "Content-Length" in response.headers and out.tell() != int(response.headers["Content-Length"]):
                    raise http.client.IncompleteRead(b"")
            return
        except urllib.error.HTTPError as error:
            error.close()
            if error.code not in (408, 429, 500, 502, 503, 504):
                raise
            delay = max(delay, retry_after(error.headers.get("Retry-After")))
            if attempt == 2 or delay > 120:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError, http.client.IncompleteRead) as error:
            if isinstance(error, urllib.error.URLError) and not isinstance(error.reason, (TimeoutError, ConnectionError)):
                raise
            if attempt == 2:
                raise
        print(f"Transient download failure for {path.name}, waiting {delay:.1f}s", flush=True)
        time.sleep(delay)


def verify(directory):
    for ext in ("jar", "pom"):
        path = directory / f"android-all-instrumented-{directory.name}.{ext}"
        expected = Path(f"{path}.sha512").read_text().strip().lower()
        with path.open("rb") as src:
            if not path.stat().st_size or hashlib.file_digest(src, "sha512").hexdigest() != expected:
                raise ValueError(f"SHA-512 mismatch: {path.name}")


def prepare(root, hot):
    root.mkdir(parents=True, exist_ok=True)
    for directory in sorted(root.iterdir()):
        if directory.is_symlink() or not directory.is_dir():
            raise ValueError("Unexpected entry in SDK cache")
        verify(directory)
        print(f"Verified local SDK {directory.name}")
    for version in hot:
        if (root / version).exists():
            continue
        print(f"Fetching SDK {version}", flush=True)
        with tempfile.TemporaryDirectory(dir=root.parent) as tmp:
            stage = Path(tmp) / version
            stage.mkdir()
            for ext in ("pom.sha512", "pom", "jar.sha512", "jar"):
                download(stage / f"android-all-instrumented-{version}.{ext}")
            verify(stage)
            stage.rename(root / version)


if __name__ == "__main__":
    command, = sys.argv[1:]
    repo = Path.home() / ".m2/repository"
    if command == "key":
        versions, sdks = settings()
        digest = hashlib.sha256(Path(__file__).read_bytes())
        digest.update(repr((sorted(versions), sorted(sdks))).encode())
        print(digest.hexdigest())
    elif command == "prepare":
        versions, _ = settings()
        prepare(repo / GROUP, HOT if versions == {"4.17"} else ())
        # Test JVMs are separate from the Gradle launcher. Pin the local path
        # even when a runner supplies custom Maven settings.
        options = os.getenv("JAVA_TOOL_OPTIONS", "")
        with open(os.environ["GITHUB_ENV"], "a") as env:
            print(f"JAVA_TOOL_OPTIONS={options} -Dmaven.repo.local={repo} -Drobolectric.dependency.repo.url={CENTRAL}", file=env)
    elif command == "verify":
        prepare(repo / GROUP, ())
    else:
        raise SystemExit("expected key, prepare or verify")
