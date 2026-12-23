#!/usr/bin/env python3
"""Print a pinned Feature manifest or stage it in a new local verification worktree."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys

# Preview includes dev, so check the more specific ancestry first.
# (shared base, standard build branch, reviewed infrastructure commit)
BUILDS = (
    ("8ad19395eba2ddc068ca5e494b0c06dd40a9080a", "build/feature-apk-v1.7.183",
     "850a080b3cfe822480a5e88def53fbe1b9161682"),
    ("f176a62a2294f211069155b51250b8f16fd94460", "build/feature-apk-v1.7.183-dev",
     "9acb413c79f834baaca3ba9f9ac68c15e8771ef7"),
)
PROTECTED = (".github/workflows/feature-ci.yml", "scripts/feature", "app/build.gradle", "app/src/feature")


def git(*args, cwd=None):
    return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()


def origin(branch):
    return git("rev-parse", "--verify", f"refs/remotes/origin/{branch}^{{commit}}")


def manifest(feature, tests, classes):
    if not re.fullmatch(r"feature/[a-z0-9._-]{1,60}", feature):
        raise ValueError("Expected feature/<name> with one lowercase name")
    git("check-ref-format", "refs/heads/" + feature)
    if not tests or not all(re.fullmatch(r"[A-Za-z0-9.*_]+", test) for test in tests):
        raise ValueError("Supply app test filters accepted by run_tests.py")
    if not classes or not all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.]+", c) for c in classes):
        raise ValueError("Supply instrumented test classes accepted by run_device_tests.py")
    if git("rev-parse", "--is-shallow-repository") != "false":
        raise ValueError("Fetch full origin history before selecting a build")
    source = origin(feature)
    for base, branch, pin in BUILDS:
        if git("merge-base", base, source) != base:
            continue
        if origin(branch) != pin or git("merge-base", source, pin) != base:
            raise ValueError(f"Review the base and pinned commit for {branch} before continuing")
        changed = git("diff", "--name-only", base, source, "--", *PROTECTED, "feature-build.json",
                      cwd=git("rev-parse", "--show-toplevel"))
        if changed:
            raise ValueError(f"Prepare a matching Feature build for these changes first:\n{changed}")
        return dict(baseSha=base, featureRef=feature, featureSha=source,
                    infrastructureRef=branch, infrastructureSha=pin,
                    appTestFilters=tests, deviceTestClasses=classes)
    raise ValueError("No compatible Feature build for this source")


def stage(config, directory):
    branch = "verify/" + config["featureRef"].removeprefix("feature/")
    if directory.exists() or directory.is_symlink():
        raise ValueError("Choose a new worktree directory")
    if git("for-each-ref", "--format=%(refname)", f"refs/remotes/origin/{branch}"):
        raise ValueError(f"origin/{branch} already exists. Update it separately")
    # -b also refuses to replace an existing local branch.
    git("worktree", "add", "-b", branch, str(directory.absolute()), config["featureSha"])
    pin = config["infrastructureSha"]
    git("merge", "--no-ff", "--no-commit", pin, cwd=directory)
    if git("diff", "--cached", "--name-only", pin, "--", *PROTECTED, cwd=directory):
        raise ValueError("The merged build files differ from the pinned infrastructure")
    with (directory / "feature-build.json").open("x", encoding="utf-8") as output:
        output.write(json.dumps(config, indent=2) + "\n")
    git("add", "--", "feature-build.json", cwd=directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("feature", help="Published feature/<name> on origin")
    parser.add_argument("--app-test", action="append", required=True, help="Repeat for each JVM filter")
    parser.add_argument("--device-test", action="append", required=True, help="Repeat for each API 35 class")
    parser.add_argument("--worktree", type=Path, help="Stage a local merge here. No commit or push")
    args = parser.parse_args()
    try:
        config = manifest(args.feature, args.app_test, args.device_test)
        if args.worktree:
            stage(config, args.worktree)
        print(json.dumps(config, indent=2))
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Feature preparation stopped: {exc}")


if __name__ == "__main__":
    main()
