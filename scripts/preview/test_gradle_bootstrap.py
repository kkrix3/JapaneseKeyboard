import unittest
from subprocess import CompletedProcess
from unittest.mock import call, patch

from gradle_bootstrap import resolve


class BootstrapTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch("builtins.print"))

    def test_plugin_resolution_then_success(self):
        plugin = "Plugin [id: 'com.google.dagger.hilt.android', version: '2.59.2', apply: false] was not found in any of the following sources:"
        with patch("subprocess.run", side_effect=[CompletedProcess([], 1, plugin), CompletedProcess([], 0, "OK")]) as run, patch("time.sleep") as sleep:
            self.assertEqual(resolve(), 0)
            sleep.assert_called_once_with(30)
            for args, _ in run.call_args_list:
                self.assertEqual(args[0][:3], ["bash", "./gradlew", "help"])

    def test_bounded(self):
        with patch("subprocess.run", return_value=CompletedProcess([], 1, "Received status code 429")) as run, patch("time.sleep") as sleep:
            self.assertEqual(resolve(), 1)
            self.assertEqual(run.call_count, 3)
            self.assertEqual(sleep.call_args_list, [call(30), call(60)])

    def test_other_failure(self):
        with patch("subprocess.run", return_value=CompletedProcess([], 1, "Could not compile build file")) as run:
            self.assertEqual(resolve(), 1)
            self.assertEqual(run.call_count, 1)
