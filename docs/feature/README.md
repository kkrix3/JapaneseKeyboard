# Feature APK の検証

新しい `verify/<name>` には、Gradle と Robolectric のキャッシュを備えた基盤を使う。
機能の変更は `feature/<name>` に置き、配布基盤とのマージと `feature-build.json` の追加は検証ブランチで行う。

## 新しい検証ブランチを準備する

既定ブランチ `preview` の [prepare_feature.py](../../scripts/prepare_feature.py) が、
機能の履歴から基盤を選び、共通の基点・機能・基盤の SHA を固定する。
Python 3.11 以降と履歴を取得済みの Git リポジトリを使う。
以下は候補修正機能を例にしたローカル操作。機能名とテストは実際の対象に置き換える。

```bash
git fetch origin
git show origin/preview:scripts/prepare_feature.py | python3 - feature/candidate-correction \
  --app-test '*CandidateCorrectionPolicyTest' \
  --device-test com.kazumaproject.markdownhelperkeyboard.CandidateCorrectionDeviceTest \
  --worktree ../verify-candidate-correction
```

- `--worktree` を省くと設定を標準出力に表示するだけで、ブランチやファイルは変わらない。
- `--app-test` と `--device-test` は複数指定できる。core と custom_keyboard の JVM テストは全件実行する。
- `--worktree` を指定すると、取得済みの `origin/feature/<name>` から別の作業ディレクトリに
  `verify/<name>` を作り、基盤をマージして設定をステージする。元の作業ツリーは変更しない。
  競合時はその作業ディレクトリで状態を確認する。既存の検証ブランチは上書きしない。
- 新しい作業ディレクトリで `git diff --cached` と `feature-build.json` を確認する。
  コミットや push は自動で行わない。検証ブランチへの push で未署名 CI が始まる。

## 基盤の選択

| 機能の基点 | 標準の基盤 | 基盤 SHA |
| --- | --- | --- |
| Preview v1.7.183（`8ad19395` を含む） | `build/feature-apk-v1.7.183` | `850a080b` |
| dev v1.7.183（`f176a62a`） | `build/feature-apk-v1.7.183-dev` | `9acb413c` |

Preview は dev の履歴を含むため、先に Preview との共通の基点を調べる。
独立した dev 起点の機能に Preview のアプリ変更を取り込まない。
完全な SHA はスクリプトの `BUILDS` にある。末尾が `-cache` の実験ブランチは通常の検証に不要。

基盤の先端が固定 SHA と異なるときや、機能側で `app/build.gradle` など出所検査の対象を変更したときは準備を停止する。
リリース追従時は対応する基点から基盤を用意し、キャッシュ処理・出所検査・署名の分離を確認して
`BUILDS` と上表を更新する。準備ツールのテストは `preview` で
`python3 -B -m unittest discover -s scripts -p 'test_prepare_feature.py'` を実行する。

## 既存の検証ブランチと CI

既存の `verify/**` はそれぞれの設定で固定した基盤を使う。基盤を更新する場合は
対象の機能とテストを維持し、基盤コミットを通常マージして `infrastructureRef` と
`infrastructureSha` を更新する。ワークフロー、`scripts/feature`、`app/build.gradle`、
`app/src/feature` は固定した基盤と一致させる。

- `verify` と `device` は出所検査の後に Gradle を復元する。Robolectric SDK の復元・整合性検査は `verify` で行う。
- 新しいブランチでは初回取得が発生し得る。push は読み取りのみ。
  所有者が対象の `verify/**` で手動実行すると、`verify` がテストと未署名 APK の検査・アップロードを終えた後に、
  未保存のキャッシュを保存できる。署名は不要。
- [Sumire Full Feature CI](https://github.com/kkrix3/JapaneseKeyboard/actions/workflows/feature-ci.yml) の手動実行では
  対象の `verify/<name>` を選ぶ。既定は `sign=false`。ビルドの再検証には新しい Run を作る。
  署名を明示的に選ぶ場合も両ジョブの成功と `feature-signing` の承認が必要。署名ジョブはキャッシュを使わない。
