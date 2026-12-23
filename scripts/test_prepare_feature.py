"""Exercise selection and staging locally, with no remote or Android SDK."""
from contextlib import chdir
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import prepare_feature as feature

git = feature.git


class PrepareFeatureTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(TemporaryDirectory()))
        self.enterContext(chdir(root))
        git("init", "-q", "-b", "fixture")
        git("config", "user.name", "Test")
        git("config", "user.email", "test@example.invalid")
        git("config", "commit.gpgSign", "false")
        self.dev = self.commit("app/build.gradle", "upstream")
        self.preview = self.commit("preview-only", "integration")
        self.profiles = []
        for base, ref in [(self.preview, "build/standard"), (self.dev, "build/standard-dev")]:
            git("switch", "-q", "--detach", base)
            pin = self.commit("app/build.gradle", ref)
            self.publish(ref, pin)
            self.profiles.append((base, ref, pin))
        self.enterContext(patch.object(feature, "BUILDS", self.profiles))
        git("switch", "-q", "--detach", self.preview)
        self.source = self.commit("input", "feature")
        self.publish("feature/input", self.source)

    def commit(self, name, contents):
        path = Path(name)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents)
        git("add", name)
        git("commit", "-qm", name)
        return git("rev-parse", "HEAD")

    def publish(self, ref, sha):
        git("update-ref", "refs/remotes/origin/" + ref, sha)

    def plan(self):
        return feature.manifest("feature/input", ["*InputTest", "*CursorTest"], ["ime.InputTest"])

    def test_preview_wins_over_dev_and_keeps_tests(self):
        before = git("show-ref")
        plan = self.plan()
        self.assertEqual(plan, dict(
            baseSha=self.preview, featureRef="feature/input", featureSha=self.source,
            infrastructureRef="build/standard", infrastructureSha=self.profiles[0][2],
            appTestFilters=["*InputTest", "*CursorTest"], deviceTestClasses=["ime.InputTest"]))
        self.assertEqual(before, git("show-ref"))
        self.assertEqual("", git("status", "--porcelain"))

    def test_dev_worktree_stages_only_the_requested_merge(self):
        git("switch", "-q", "--detach", self.dev)
        source = self.commit("input", "independent")
        self.publish("feature/input", source)
        plan = self.plan()
        self.assertEqual(plan["infrastructureRef"], "build/standard-dev")
        self.assertEqual(plan["baseSha"], self.dev)
        directory = Path("verification")
        feature.stage(plan, directory)
        self.assertFalse((directory / "preview-only").exists())
        self.assertEqual(json.loads((directory / "feature-build.json").read_text()), plan)
        self.assertEqual(source, git("rev-parse", "HEAD", cwd=directory))
        self.assertEqual(plan["infrastructureSha"], git("rev-parse", "MERGE_HEAD", cwd=directory))
        self.assertEqual("app/build.gradle\nfeature-build.json",
                         git("diff", "--cached", "--name-only", cwd=directory))
        self.assertEqual(source, git("rev-parse", "HEAD"))

    def test_no_fallback_after_pin_drift(self):
        self.publish("build/standard", self.preview)
        with self.assertRaisesRegex(ValueError, "pinned commit"):
            self.plan()

    def test_reject_build_changes_even_from_subdirectory(self):
        self.publish("feature/input", self.commit("app/build.gradle", "new release"))
        with chdir("app"), self.assertRaisesRegex(ValueError, "app/build.gradle"):
            self.plan()

    def test_refuse_existing_remote_or_directory(self):
        plan = self.plan()
        with self.assertRaisesRegex(ValueError, "directory"):
            feature.stage(plan, Path("app"))
        self.publish("verify/input", self.source)
        with self.assertRaisesRegex(ValueError, "already exists"):
            feature.stage(plan, Path("second"))
        self.assertFalse(Path("second").exists())

    def test_invalid_inputs(self):
        for args in [("feature/name/extra", ["*Test"], ["ime.Test"]),
                     ("feature/input", [], ["ime.Test"]),
                     ("feature/input", ["*Test"], ["--skip"])]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                feature.manifest(*args)
