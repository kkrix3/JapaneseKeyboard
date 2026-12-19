"""Offline tests for SDK staging, integrity checks, key inputs and backoff."""
from contextlib import chdir
from hashlib import sha512
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

import pr_checks
import robolectric_cache as cache


def response(url, timeout):
    body = url.removesuffix(".sha512").encode()
    if url.endswith(".sha512"):
        body = sha512(body).hexdigest().encode()
    stream = BytesIO(body)
    stream.headers = {"Content-Length": str(len(body))}
    stream.status = 200
    return stream


def error(code, after=""):
    return HTTPError("https://example.invalid", code, "error", {"Retry-After": after}, None)


class CacheTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch("builtins.print"))
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "android-all-instrumented"
        self.file = self.root.parent / "test.jar"
        self.get = self.enterContext(patch("urllib.request.urlopen", side_effect=response))
        self.sleep = self.enterContext(patch("time.sleep"))

    def test_cold_warm_and_new_sdk(self):
        cache.prepare(self.root, ["a"])
        self.assertEqual(self.get.call_count, 4)
        cache.prepare(self.root, ["a"])
        self.assertEqual(self.get.call_count, 4)
        cache.prepare(self.root, ["a", "b"])
        self.assertEqual(self.get.call_count, 8)

    def test_corrupt_restore(self):
        cache.prepare(self.root, ["a"])
        next(self.root.rglob("*.jar")).write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "SHA-512"):
            cache.prepare(self.root, ["a"])

    def test_bad_download_never_committed(self):
        self.get.side_effect = lambda url, timeout: response("wrong", timeout)
        with self.assertRaisesRegex(ValueError, "SHA-512"):
            cache.prepare(self.root, ["a"])
        self.assertEqual(list(self.root.iterdir()), [])

    def test_transient_retry_and_limit(self):
        self.get.side_effect = [error(429, "42"), TimeoutError(), error(503)]
        with self.assertRaises(HTTPError):
            cache.download(self.file)
        self.assertEqual([c.args[0] for c in self.sleep.call_args_list], [42, 30])
        self.assertEqual(self.get.call_count, 3)

    def test_retry_success(self):
        self.get.side_effect = [error(502), response("ok", 60)]
        cache.download(self.file)
        self.assertEqual(self.file.read_bytes(), b"ok")
        self.sleep.assert_called_once_with(15)

    def test_permanent_or_long_retry_after(self):
        for failure in (error(404), error(429, "240")):
            self.get.side_effect = failure
            with self.assertRaises(HTTPError):
                cache.download(self.file)
        self.sleep.assert_not_called()
        with patch("time.time", return_value=0):
            self.assertEqual(cache.retry_after("Thu, 01 Jan 1970 00:01:00 GMT"), 60)

    def test_key_inputs(self):
        with chdir(self.root.parent):
            Path("app/src/test").mkdir(parents=True)
            gradle = Path("app/build.gradle")
            test = Path("app/src/test/Test.kt")
            gradle.write_text("'org.robolectric:robolectric:4.17'")
            test.write_text("@Config(sdk = [35])")
            before = cache.settings()
            test.write_text("@Config(sdk = [35]) fun renamed() {}")
            self.assertEqual(cache.settings(), before)
            test.write_text("@Config(sdk = [34, 35])")
            self.assertNotEqual(cache.settings(), before)
            gradle.write_text("'org.robolectric:robolectric:4.18'")
            self.assertEqual(cache.settings()[0], {"4.18"})

    def test_ci_change_selects_full_checks(self):
        checks = pr_checks.select_checks(["scripts/preview/robolectric_cache.py"], set())
        for name in ("apk", "device_input", "emoji_rendering"):
            self.assertEqual(checks[name], "true")
