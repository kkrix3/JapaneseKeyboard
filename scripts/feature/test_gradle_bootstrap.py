import unittest
from subprocess import CompletedProcess
from unittest.mock import call, patch

from gradle_bootstrap import resolve


class BootstrapTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch("builtins.print"))

    def test_plugin_resolution_then_success(self):
        for marker in (
            "id: 'org.gradle.toolchains.foojay-resolver-convention', version: '1.0.0'",
            "id: 'com.google.dagger.hilt.android', version: '2.59.2', apply: false",
        ):
            failure = f"Plugin [{marker}] was not found in any of the following sources:"
            results = [CompletedProcess([], 1, failure), CompletedProcess([], 0, "OK")]
            with self.subTest(marker=marker), patch("subprocess.run", side_effect=results) as run, patch("time.sleep") as sleep:
                self.assertEqual(resolve(), 0)
                sleep.assert_called_once_with(30)
                self.assertEqual(run.call_count, 2)
                for args, _ in run.call_args_list:
                    self.assertEqual(args[0], [
                        "bash", "./gradlew", "help", "--no-daemon", "--no-configuration-cache",
                        "--console=plain", "--max-workers=2",
                    ])

    def test_bounded(self):
        with patch("subprocess.run", return_value=CompletedProcess([], 1, "Received status code 429")) as run, patch("time.sleep") as sleep:
            self.assertEqual(resolve(), 1)
            self.assertEqual(run.call_count, 3)
            self.assertEqual(sleep.call_args_list, [call(30), call(60)])

    def test_other_failure(self):
        for error in (
            "Could not compile build file", "Received status code 404",
            "> Task :app:connectedFullStandardDebugAndroidTest FAILED\n> There were failing tests.",
        ):
            with self.subTest(error=error), patch("subprocess.run", return_value=CompletedProcess([], 1, error)) as run, patch("time.sleep") as sleep:
                self.assertEqual(resolve(), 1)
                self.assertEqual(run.call_count, 1)
                sleep.assert_not_called()

    def test_success_does_not_retry_even_with_network_warnings(self):
        with patch("subprocess.run", return_value=CompletedProcess([], 0, "Connection reset")) as run, patch("time.sleep") as sleep:
            self.assertEqual(resolve(), 0)
            self.assertEqual(run.call_count, 1)
            sleep.assert_not_called()
