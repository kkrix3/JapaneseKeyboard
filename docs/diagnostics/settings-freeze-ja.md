# 設定画面フリーズの計測

基点はフォークの dev `117296b67cc923810a013020840e2a6ee0d6d0cb`（1.7.165）。Full Standard の Debug と専用鍵で署名する Feature が対象。通常の Release にはフックを適用しない。

## 実機で2回比較する

1. Sumire Feature を有効にして入力方法に選ぶ。各試行の前に、Androidの「アプリ情報 → Sumire Feature → 強制停止」を押す。必要ならシステムの入力方法選択から選び直す。
2. **A（入力が先）** は設定を開かずに普段どおり入力し、IMEのショートカットから初めて設定を開く。「共通」をスクロールするか、別のタブを押す。
3. **B（設定が先）** は新しいプロセスでまずアプリ一覧から Sumire Feature の設定を開き、数秒待つ。入力に戻ってAと同じ程度使い、同じショートカットから設定を開き直して操作する。
4. 各試行後にホーム画面の **Sumire Feature アイコンを長押し → 診断ログ**。「今回の記録（最新）」か「直前の記録」を選んで **ファイルに保存** または **共有** を押す。フリーズ時は Android のアプリ情報から強制停止したあとも同じ手順で取得できる。記録を開く画面は独立したプロセスで動き、設定やIMEを起動せず、履歴を繰り上げない。

ファイル名の例は `sumire-freeze-20300102-150405-current.txt`。日時は元のログの最終書き込み時刻（端末の現地時刻、秒単位）。末尾は最新が `current`、直前が `previous`。画面を開いた時点のコピーを保存・共有する。以後の追記を含める場合は長押しから開き直す。共有先に渡るのは選択した1ファイルのみ。Issueには該当ファイルとA/Bの区別、操作が回復したかを添える。

PCから取得する場合は次のコマンドも使用できる。

~~~sh
adb pull /sdcard/Android/data/com.kazumaproject.markdownhelperkeyboard.feature/files/sumire-freeze.txt A.txt
~~~

Bは保存名を `B.txt` にする。ファイル出力は別スレッドなので、直後の強制終了では末尾が欠けることがある。USBをつなげる場合は各試行の開始前から次のコマンドも実行し、終了時に Ctrl+C。専用タグの本文だけを保存する。Issueには該当試行の診断行と「操作できた／何秒後に戻った／強制終了した」を添える。

~~~sh
adb logcat -b main -v raw -T 1 SumireFreeze:I '*:S' > A-live.txt
~~~

## 読み方

各行は同じプロセスの累計。各カウンタは個別に読み取るため、同時実行中の列同士にはわずかな採取時刻の差がある。固定のイベント・数値のみを記録し、アプリの文字列、例外、スタックを出力しない。

| 項目 | 計測点と解釈 |
| --- | --- |
| `tMs` / `state` | プロセス開始からの経過msと、EmojiCompatによる最後のロード状態書込み。−1＝書込み未観測、3＝DEFAULT、0＝LOADING、1＝SUCCEEDED、2＝FAILED。API呼び出しによる初期化は行わない。 |
| `ime_settings_request` / `first_settings_create` | IMEが設定起動を要求する直前、最初のActivity生成の入口。初回IME表示は `first_ime_shown`。再表示は `settings_create` または `settings_new_intent`。タスクを前面に戻すだけの場合はIME側の要求を目印にする。 |
| `registered` / `configRegistered` | インスタンスへの登録呼出し累計と、初期化前のConfigへの登録呼出し累計。実際の2引数オーバーロードを各1回数える。初期化後に直ちに通知する登録も含む。 |
| `pending` / `batch` | AndroidXの待機集合を変更した直後の実サイズと、完了処理が集合から取り出す際の実サイズ。登録解除を反映する。取り出し後は、通知がまだメインスレッドに残っていても `pending=0` になる。 |
| `candidate`, `reading`, `label`, `zeroQuery`, `keyPopup`, `otherFilter`, `watcher` | AndroidXが実際に登録を呼ぶ箇所の累計。順に候補本文・読み・種別・ゼロクエリの各View、テンキーポップアップ用ID、残りのEmojiInputFilter、EmojiTextWatcher。前5件は既知のView IDで分類。ほかの呼出し元は `registered` とこれらの合計との差に現れる。表示更新や異なるViewの個数は計測しない。 |
| `nonemptyMs` / `batchNonemptyMs` | 待機集合が連続して空でない時間。後者は取り出し時の値。個々の登録の平均待ち時間は計測しない。 |
| `oldestPendingMs` / `batchOldestMs` | 現在／取り出し時に、最古の要素が集合にいた時間。途中で要素が削除され最古の要素を特定できない場合と、集合が空の場合は−1。 |
| `loadMs`, `metadataMs`, `detachMs`, `dispatchEndMs` | LOADINGへの遷移、メタデータ成功／失敗処理の入口、待機集合の取り出し、通知ループから戻った時刻。未観測は−1。いずれもプロセス開始を原点とする。 |
| `mainPosted` / `postRejected` | AndroidX既定のメインHandlerが `post` で受理／拒否した件数。アプリ指定Executorや、通知先のViewが個別に行う再投稿は対象外。 |
| `mainCallbackStarts` | 初期化コールバック本体をメインLooper上で呼び出す直前の実数。カスタムExecutorでメイン実行したものを含むため、`mainPosted` との差をキュー長とは見なせない。 |
| `pulseLateMs` | 設定を開く際に置く、同時に1件の通常のメインHandlerメッセージの期限超過ms。独立したスレッドから最大120秒まで観測する。`main_pulse` はメインが実際にこのメッセージを処理した時点。タッチ・描画の回復は実機で確認する。−1は観測対象外。`watch` は観測区間番号。 |

Aでは `ime_settings_request` の時点でどれだけ待っていたか、Bでは入力開始前にロード済みだったかをまず比較する。`metadata_success` または `metadata_failed` → `dispatch_begin` → `dispatch_end` の間に、投稿と実行は並行して進み得る。`settings_sample` により、メインが応答しない間も各段階の進み方が読める。経過時間はスリープを含み、メインメッセージの遅れはスリープを除く。

## 実装と検証

Full Standard の実行時依存は `androidx.emoji2:emoji2:1.5.0`、`emoji2-views-helper:1.5.0`、AppCompat 1.7.1。1.5.0のEmojiCompatInitializerは最初のプロセスLifecycleのresume後にフォントのロードを予約する。EmojiInputFilterは未ロード時に同じコールバックを再利用するが、EmojiCompatは登録ごとに新しいInitWithExecutorを待機集合に入れる。完了時は元のロック下で集合をコピー・クリアしてから、ロックの外で各Executorに通知する。

AGPのクラス計測で配布済みAndroidXのこの経路を観測する。登録の抑制、メタデータのロード要求、入力内容の採取は行わない。待機中の日常入力ではカウンタを更新し、毎回のログやディスク書込みを避ける。設定起動前の定期記録は最多毎分1回で、件数が前回の概ね2倍以上のとき。端末ファイルは今回と直前の2プロセス分。詳細なメイン応答計測は各プロセスの最初の3回の設定要求・Activity入口まで。

検証用refでは既存の **Sumire Full Feature CI** を `verify/diagnose-settings-freeze` で手動実行する。実機用は `sign=true` で検証後に `feature-signing` を承認し、成果物 `sumire-feature-full-signed` 内のAPKを使用する。
