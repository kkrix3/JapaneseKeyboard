"""Offline tests for SDK staging, integrity checks, key inputs and backoff."""
from contextlib import chdir, redirect_stdout
from hashlib import sha512
from io import BytesIO, StringIO
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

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
        self.enterContext(redirect_stdout(StringIO()))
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
        self.assertEqual(self.get.call_count, 4)

    def test_reject_unexpected_files_and_links(self):
        cache.prepare(self.root, ["a"])
        extra = self.root / "a/extra"
        extra.write_bytes(b"unexpected")
        with self.assertRaises(ValueError):
            cache.verify_cache(self.root)
        extra.unlink()
        jar = next(self.root.rglob("*.jar"))
        jar.rename(self.file)
        jar.symlink_to(self.file)
        with self.assertRaises(ValueError):
            cache.verify_cache(self.root)
        with self.assertRaises(ValueError):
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

    def test_short_response_retried_without_append(self):
        short = response("incomplete", 60)
        short.headers["Content-Length"] = "100"
        self.get.side_effect = [short, response("ok", 60)]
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
            before = cache.cache_key()
            test.write_text("@Config(sdk = [35]) fun renamed() {}")
            self.assertEqual(cache.cache_key(), before)
            test.write_text("@Config(sdk = [34, 35])")
            changed = cache.cache_key()
            self.assertNotEqual(changed, before)
            gradle.write_text("'org.robolectric:robolectric:4.18'")
            self.assertNotEqual(cache.cache_key(), changed)

    def test_feature_sdks_cold_warm_and_before_save(self):
        home = self.root.parent
        output = home / "output"
        repo = home / ".m2/repository"
        env = {"GITHUB_OUTPUT": str(output), "JAVA_TOOL_OPTIONS": "-Dexisting=yes"}
        with patch.object(Path, "home", return_value=home), patch.dict(os.environ, env), \
                patch.object(cache, "settings", return_value=({"4.17"}, set())):
            cache.main("prepare")
            self.assertEqual(self.get.call_count, 16)
            self.assertEqual({p.name for p in (repo / cache.GROUP).iterdir()}, {
                "15-robolectric-13954326-i7", "14-robolectric-10818077-i7",
                "9-robolectric-4913185-2-i7", "7.0.0_r1-robolectric-r1-i7",
            })
            self.assertEqual(output.read_text().strip(),
                             f"java_options=-Dexisting=yes -Dmaven.repo.local={repo} "
                             f"-Drobolectric.dependency.repo.url={cache.CENTRAL}")
            self.get.reset_mock()
            cache.main("prepare")
            cache.main("verify")
            next(repo.rglob("*.pom")).write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "SHA-512"):
                cache.main("verify")
            self.get.assert_not_called()

    def test_do_not_pin_sdks_for_unknown_or_mixed_versions(self):
        home = self.root.parent
        with patch.object(Path, "home", return_value=home), \
                patch.dict(os.environ, {"GITHUB_OUTPUT": str(home / "output")}):
            for versions in (set(), {"4.18"}, {"4.17", "4.18"}):
                with patch.object(cache, "settings", return_value=(versions, set())):
                    cache.main("prepare")
            self.get.assert_not_called()
