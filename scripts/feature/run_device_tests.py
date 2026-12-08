#!/usr/bin/env python3
"""Run this feature's actual IME tests on a disposable isolated emulator package."""
import argparse
import json
import re
import subprocess
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--assemble-only', action='store_true')
args = parser.parse_args()

classes = json.loads(Path('feature-build.json').read_text()).get('deviceTestClasses', [])
assert classes and all(re.fullmatch(r'[A-Za-z_][A-Za-z0-9_.]+', name) for name in classes)
tasks = [':app:connectedFullStandardDebugAndroidTest']
if args.assemble_only:
    tasks = [':app:assembleFullStandardDebug', ':app:assembleFullStandardDebugAndroidTest']

subprocess.run([
    'bash', './gradlew', *tasks,
    '-PfeatureDeviceTest=true',
    '-Pandroid.testInstrumentationRunnerArguments.class=' + ','.join(classes),
    '--no-daemon', '--console=plain', '--max-workers=2',
], check=True)
