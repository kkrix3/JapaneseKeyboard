# Sumire development fork

Preview tracks upstream release v1.7.183 (code 942). Its Full APK includes the bundled
Nazuna model, the Zenz runtime for external models, and the compressed system dictionary.
The Preview application ID, version-code sequence and signing environment carry forward.

## Historical v1.7.133 integration

- Public release: `005a31c5902002e2f43424174fa8d234bd603c05` (1.7.133, code 826).
- Previous Preview: `6878da1b19cdfbbc3b61e27311d2c255a0dee94d`; ordinary merge
  `70f1af8685116fb4800d3c87e9af911efcd525ef`. Unreleased upstream/dev commits are excluded.
- AGP 9.4.1 / Gradle 9.6 / SDK 37 use the upstream-pinned JBR 25 daemon with a
  Java 17 launcher. Install `platforms;android-37.0`, Build Tools 36.0.0,
  NDK 29.0.14206865 and CMake 3.22.1.
- Preserve both cursor synchronization and small-tsu ownership, including queued
  DOWN/text/cancel events and committed-input haptic context. Attach waveform settings
  after upstream's asynchronous preferences finish loading.
- Device tests use `-PpreviewDeviceTest=true` and the disposable `.preview.testbench`
  identity. Reuse upstream emulator readiness checks to remove emulated hardware keys.
- [Draft PR #9](https://github.com/kkrix3/JapaneseKeyboard/pull/9) records exact tested
  commits, test reports, APK artifacts, fixture repairs and remaining device checks.
  This integration branch does not publish a signed APK or merge itself into Preview.

## Historical v1.7.128 integration checks

- Release/dev baseline: `be9cccd7e6fef176667a12eb66fa6fe64380c9db` (1.7.128, code 821).
- Previous Preview: `6f1ba3be2c301dc0e74a65e73916600339eea8c8`; ordinary merge,
  with no rebase or force push. Unrelated feature branches remain unchanged.
- Resolve IME lifecycle and selection conflicts by retaining both upstream popup/cursor
  handling and small-tsu invalidation. Use upstream mode-switch synchronization while
  retaining the committed-input haptic acknowledgement contract (including new Cut).
- Observe raw pointer events before independent routing: single-finger small-tsu still
  works; a second finger, cancellation or hold invalidates its candidate. TenKey's
  independent long-press timer must invalidate it just like the legacy timer.
- Regression tests cover both multi-touch settings, release order, one haptic dispatch
  per committed input, resumption of single-finger pairs, and long-press invalidation.
- API 35 instrumentation covers generated Sumire layouts at both sizes/window positions
  and QWERTY. Initialize UiAutomation before window launch and wait for accessibility
  idle; focus alone can precede Android's ActivityRecordInputSink transition.
- Direct local model download is blocked by the cloud network (Hugging Face HTTP 403).
  Local Full validation uses the model bundled in the official v1.7.128 APK, after
  verifying GitHub's release APK SHA-256. The model SHA-256 is
  `00c64b3d318045a708d0cad5434faccab10f5481a49e6362864551fd0995fa58`.
  Full CI independently downloads the pinned model; Lite success is not Full evidence.
- Physical vibration feel, OEM behavior, signed update/data retention, and actual-device
  IME use remain separate checks; emulator View tests do not establish these outcomes.

## Repositories and branches

- origin: https://github.com/kkrix3/JapaneseKeyboard.git (formal public fork)
- upstream: https://github.com/KazumaProject/JapaneseKeyboard.git
- PoC, read only: https://github.com/kkrix3/sumire-haptics
- Current stable upstream baseline: `f176a62a2294f211069155b51250b8f16fd94460` (1.7.183, code 942).
- PoC source: `fde1890dbd0c17322cf8f063e2557cd4ef7c68de`, feature/custom-haptics.

| Branch | Role |
| --- | --- |
| dev | Upstream release commit selected for the fork |
| feature/custom-haptics | Raw waveform haptics and directly relevant tests only |
| preview | Selective integration plus package/name/version/build/CI changes |

New independent features start at dev, not preview. Future branches can be named
feature/double-tap-small-tsu, feature/custom-key-commit, feature/haptic-per-stroke.
They are not created as empty placeholders. Check current upstream behavior first.

Preview is a descendant of the haptics feature, representing its initial fast-forward
integration. Subsequent features are integrated with explicit merge commits. Avoid
squashing feature commits into preview, which makes subsequent integration harder.

The preferred routine update is a fast-forward of dev followed by an ordinary merge
of dev into shared feature branches. This preserves published history and preview
ancestry. Feature-to-upstream diffs still exclude unchanged upstream files. Rebase is
reserved for an unpublished branch, or a separate proposal branch prepared deliberately
before PR submission. Never rebase dev/preview or force-push them as a routine update.

```bash
git fetch upstream
git switch dev
git merge --ff-only v1.7.183  # Use the tag for the selected stable release.
git push origin dev
git switch feature/custom-haptics
git merge dev
# Review changed input boundaries; run tests before integration.
git push origin feature/custom-haptics
git switch preview
git merge --no-ff feature/custom-haptics
git push origin preview
```

With multiple features, first merge dev into each feature and test; integrate the
selected feature heads into preview. Conflicts affecting more than one feature should
be resolved on preview unless the fix intrinsically belongs to a feature. Record why.

## Build variants

| Purpose | Task | Application ID | Artifact |
| --- | --- | --- | --- |
| Release validation | :app:assembleFullStandardDebug | com.kazumaproject.markdownhelperkeyboard | sumire-upstream-full-debug |
| Daily Preview input | :app:assembleFullStandardPreview -PpreviewVersionCode=N | com.kazumaproject.markdownhelperkeyboard.preview | sumire-preview-full-unsigned |
| Daily installable APK | isolated apksigner job after tests | same Preview ID | sumire-preview-full-signed |

The unsigned artifact cannot be installed. The feature Debug APK uses the official
package ID and is for build inspection/test devices, not installation over official
Sumire. Daily use starts with the signed Full Preview APK. It is named Sumire Preview
in the launcher, settings and IME chooser. Full retains HAS_ZENZ/HAS_GEMMA and upstream
native dependencies; no Lite substitution is made. ABI splitting is disabled for Preview.

Preview inherits releaseUnsigned/release optimization and uses release library variants.
Gradle signingConfig is explicitly null. Only the isolated Actions job handles the key.

## CI

| Sumire Full Preview CI | JVM tests | Emulator tests | APKs |
| --- | --- | --- | --- |
| PR targeting `preview` | core, custom_keyboard, selected app regressions, changed library suites and matching app tests | API 35 for input changes, API 24/34 for emoji/font changes. Shared build or CI changes select both. | Inspected unsigned Preview for packaging changes |
| Manual, `sign=false` (default) | Preview suites | API 35 and API 24/34 | Inspected unsigned Preview |
| Manual, `compare_upstream=true` | Also run pinned upstream v1.7.183 suites | Same | Also build Full Standard Debug |
| Owner on `preview`, manual, `sign=true` | Preview and pinned upstream suites | API 35 and API 24/34 | Sign this run's inspected Preview after all checks and Environment approval |

To verify a PR's APK before merging, run **Sumire Full Preview CI** on that branch with
`sign=false`. For a daily installable build select `preview`, set `sign=true`, and follow
[SIGNING.md](SIGNING.md). A push to `preview` does not repeat the PR or manual build.
The pinned comparison uses `f176a62a2294f211069155b51250b8f16fd94460`; Preview tests the
event SHA (the merge commit for PRs). PR path selection is in `scripts/preview/pr_checks.py`.

For standalone Feature APKs, use the [Feature preparation guide](../feature/README.md).
Run `scripts/prepare_feature.py` from this branch to select the pinned build for a
dev-based or Preview-based feature. The two builds use the same cache and provenance
checks. Keep the Feature build changes on the verification branch.

For a manual run, dispatch **Sumire Full Feature CI** on its prepared
`verify/**` branch. Leave `sign` off for verification or select it for an installable APK
after the usual checks and `feature-signing` approval. The workflow at the selected ref
controls its triggers. Existing verification branches keep their own workflow version.
Feature provenance checks require the workflow to match the recorded infrastructure SHA,
so adopt trigger changes in the build infrastructure before preparing a new verification ref.

## Version codes

CI assigns UTC seconds since 2020-01-01 after the serialized workflow starts. Bounds are
checked (1..2,100,000,000); the scheme remains within Android's limit until 2086. Preview
runs share a concurrency group, including time awaiting environment approval, so normal
new runs allocate later codes. PRs use separate groups and never produce signed APKs.
Local unsigned builds default to code 1; provide an explicit code for local experiments.
A signing-job-only retry reuses the same APK/code. To get a new update, start a new whole
workflow run. Preserve this epoch, package name and signer for the lifetime of Preview.
Before installation, verify_update_pair.py checks the actual pair of APKs; never force
a downgrade or uninstall to bypass a failed compatibility check.

## Historical verification and remaining work

[CI run 35032069860](https://github.com/kkrix3/JapaneseKeyboard/actions/runs/35032069860)
succeeded on Preview commit `211feb89953a5f103b8757c8de744e93d388c5ab` and feature commit
`d0acb1ef3002c59adbe513548b9224b357eb65be`. Both jobs passed custom_keyboard tests and the
selected Full app regression/backup tests. Full Debug and unsigned release-style Full
Preview builds succeeded. Preview package, versionCode 211675206, label, non-debuggable
flag, alignment, unsigned state, ARM64 libraries and bundled Zenz model passed inspection.
Test reports and both APK artifacts are available in that run for 14 days.

The initial run 35031841016 failed workflow validation before allocating jobs. Moving
runner context usage from job env into a runner step resolved it. Local Gradle fetching
was network-blocked; the Android results above are from GitHub-hosted runners.

A post-build commit updates documentation and corrects the signing-only ZIP filename
exclusion regex. Its six forbidden and three allowed filename checks passed locally;
no application or APK-producing build code changed after the successful run. Signing
was skipped by design. User-managed Environment setup, signed A -> B installation,
data retention, actual official Full backup restoration and hardware haptics/full-feature
behavior still require verification. No persistent signing secret was handled by Work.
