# Sumire Feature APK

Feature APK の検証を準備するときは、既定ブランチ `preview` の
[手順](docs/feature/README.md) と [基盤の選択](scripts/prepare_feature.py) を参照する。
`verify/<name>` には機能の基点に対応するキャッシュ付き基盤を使い、`feature-build.json` に
出所とテスト対象を固定する。機能ブランチには配布基盤をマージしない。
