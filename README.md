# ColorKeys

A Shizuku app for ColorOS that remaps hardware buttons and the navigation
bar: nav bar long/double press, power (single/double/triple/long press),
action button (Snap Key), camera control (Quick Button, including slide
and half press), volume keys, and key chords can each be assigned actions
such as Circle to Search, Gemini, camera, flashlight, screen recording,
Wi-Fi/Bluetooth toggles, shell commands, and more. Assignments can also
change per app and per context (landscape / screen off / time range /
Bluetooth / Wi-Fi / charging), and macros can run up to 3 actions in
sequence.
The UI is available in Japanese and English (Settings → Language).

> **Note:** This is a pre-release and may contain many bugs.
> Tested on the OPPO Find X9 Ultra; it may not work on other devices.
> Camera-control features (slide, half press, exclusive grab) may not
> fully work. Shizuku is required; allowing auto-start and exempting the
> app from battery optimization in ColorOS settings is recommended.

ColorOS向けのShizukuアプリ。ナビバー長押し・2回押し、電源（1回/2回/3回/長押し）、
アクションボタン（Snap Key、1回/2回/3回/長押し）、
カメラコントロール（Quick Button、1回/2回/長押し・スライド上下・半押し）、
音量（長押し・2回押し）、同時押し（アクションボタン＋音量、音量＋カメラコントロール）に、
かこって検索やGemini、カメラ、ライトなどのアクションを割り当てる。
各トリガーで何を開くかはアプリ内で選択できる。
「指定アプリを開く」はトリガーごとに検索付き一覧（アイコン・
パッケージ名表示）から選べる。メディアは再生／一時停止・次の曲・
前の曲・停止・10秒送り／戻しに対応し、送る対象アプリも指定できる。
トリガーごとの有効／無効、アクションのテスト、
振動の長さ、発動トースト、誤爆防止クールダウン、設定の書き出し／読み込み
（クリップボードJSON）、初期化、ColorOS自動起動設定への誘導も入っている。
クイック設定タイルは稼働→一時停止（サービス維持・トリガーだけ抑止）→停止の
3状態サイクル。

## v0.4.0で追加

- カメラコントロールのスライド上（725、既定：音量を上げる）／
  スライド下（726、既定：音量を下げる）／半押し（720、既定：なし）。
  727（指検知）と728はトリガーにしない。725/726の上下方向は
  Spruceコード名からの推定で、実機未確認（診断ログにコードと
  トリガー名が出るので、逆なら割り当てを入れ替えてほしい）。
  画面OFF中は排他取得を解放するため、スライド／半押しは発火しても
  元動作も止められない。
- 電源・アクションボタンの3回押し。3回押しを割り当てたときだけ、
  2回押しの確定が「2回目の離し＋間隔待ち」まで遅れる
  （未割り当て時は従来通り即発動）。電源3回押しでも
  システムジェスチャ抑止とウォレット見張りが働く。
- 同時押し4種（既定：なし）。2つ目のキーが下りた時点で発火し、
  構成キーの単／2回／長押し判定はその場で抑止する。ただし
  先に押したキーが既に発火済み（例：単押し即発動）の場合は
  取り消せない。音量キー自体の音量変化も観測のみのため止められない。
- アプリ別・状況別（横向き／画面OFF／充電中）の割り当て上書き。
  優先順位は アプリ別 ＞ 画面OFF ＞ 横向き ＞ 充電中 ＞ 既定。
  「なし」を選ぶとそのアプリ／状況では発火しない。
  アプリ別上書きは除外アプリより優先される。
  画面OFF上書きを設定したトリガーは、「画面消灯中も物理キーを有効化」が
  OFFでもその上書きで発火する（ナビバーは画面OFF中タッチ判定しないため対象外）。
  指定アプリ・URL・シェル等のパラメータはトリガー側の設定を共用する。
- アクション追加：音量上げ下げ、明るさ上げ下げ（自動明るさOFF時のみ有効）、
  ズームイン／アウト（キー送信）、10秒送り／戻し、画面録画 開始/停止
  （`screenrecord`、保存先 `/sdcard/Movies/ColorKeys/`、最大3分、音声なし）、
  Wi-Fi／Bluetooth オン・オフ、任意のシェルコマンド（3秒で打ち切り）、
  Intent URI、アプリのショートカット（「パッケージ名/ショートカットID」形式。
  起動にはホームアプリ権限が必要なため、環境によっては開けない）。
- メディア操作の対象アプリ指定。指定時はshell側で
  IMediaSessionManagerから対象アプリのセッションを探し、
  そのセッションへ直接メディアキーを送る
  （`cmd media_session dispatch` はキー名しか受け取らず
  対象アプリを指定できないため）。セッションが無い／失敗したら
  `cmd media_session dispatch <キー名>`、それも失敗したら従来の
  メディアキー送信にフォールバックする
  （どの経路で送ったか診断ログに出る）。
- ロック中はセキュアカメラ起動（`STILL_IMAGE_CAMERA_SECURE`）で
  ロック画面の上にカメラを開く。ウォレット見張りの再前面化も同じ経路。
- ナビバー2回押し間隔（200〜800ms、既定350ms）を個別設定可能に。
  横向きのナビ判定は従来通り回転に追随する（診断に rotation 表示）。
- 発動トースト（既定OFF）。ON時は「トリガー名 → アクション名」を表示。
  shell側で処理するカメラ／かこって検索／Geminiでも表示される。

## 仕組み・制約

- 入力は基本観測のみ（オーバーレイで遮らない）。
  ナビバーの通常タップ・スワイプはそのままColorOSに通る。
  例外：カメラコントロール割り当て中は、元動作（カメラ起動／
  シャッター／ズーム）と干渉しないよう、そのボタンの入力デバイスを
  EVIOCGRABで排他取得し、Spruceコード720〜728（軽押し／強押し／
  短押し／長押し／2回押し／スワイプ／指検知／カメラ起動）を遮断する。
  実機では電源／音量／ホーム／Snap Key（735〜738）と同一デバイス
  なので、他キーはシステムの `uinput` コマンドで作る仮想デバイス
  （元デバイスと同じ名前・ID＝同じキー配置）へ転送してそのまま
  使えるようにする。キーが押されている間は取得／解放しない。
  仮想デバイスを作れない場合は取得せず、カメラアプリ側で
  クイックボタンをOFFにする案内を出す。画面OFF中は解放する。
  長押し（723）と2回押し（724）はドライバが別コードで送るので、
  それぞれカメラコントロールの長押し／2回押しとして扱う。
- 電源2回押しはシステムジェスチャ（カメラ／ウォレット）を
  secure設定で無効化し、2回目の押下時点で即発動する（3回押し割り当て時は
  上記の通り確定が遅れる）。ColorOS独自の
  クイックサービス経路でウォレットが出る場合に備えて約1.5秒見張り、
  前面に出たウォレット（またはこの押下で起動したウォレット）だけを
  force-stopしてカメラを前に戻す。
- カメラは押下時に即起動する（2回押し／3回押し／長押しを割り当てていない
  トリガーは押した瞬間に発動）。起動先は一度だけ解決してキャッシュし、
  `am start` を経由せず直接起動する。
- かこって検索は voiceinteraction サービス経由（MiCTSの公開方式）。
- UIは OriginOS-MEMC（自作）の4タブ＋浮遊ガラスピルを移植。
- ビルドは `./build.sh`（手動ビルド）。
- v0.4.1: 競合・リーク対策と軽量化の修正集（ウォレット見張りの世代管理、
  同時押し判定の同期、shellプロセスの後始末、Wi-Fi/Bluetooth切替の
  失敗表示、アプリ一覧キャッシュの同期、スライダーの保存タイミング等）。
  機能・既定動作の変更なし。
- v0.4.2: 設定タブにGitHub Issue（バグ報告・要望）とスターへのリンクを追加。
  英語対応（設定タブの言語設定：システムに従う／日本語／English、
  既定はシステムに従う。システムが日本語以外なら英語表示）。
- v0.4.3: メディア対象指定の修正。従来の
  `cmd media_session dispatch <pkg> <keycode>` は構文自体が誤りで
  効いていなかったため、shell側で対象アプリのメディアセッションへ
  直接送る経路に変更（失敗時はキー名指定のcmd dispatch→従来送信の
  順にフォールバック、経路は診断ログに出る）。
- v0.4.4: 要望対応＋機能追加。
  - Googleウォレットを開くアクション（ロック中はshell起動を試みる。
    中身の表示にはロック解除が必要な場合がある）。
  - カメラ起動の計測：診断ログに
    `camera timing ... pressToLaunch/judgement/queue/preLaunch/launchCall/total` を出す。
    単押しのみ割り当て時は従来通り押下即発動、起動先コンポーネントは
    キャッシュ済み、ウォレット見張りは別スレッドで起動を遅らせない。
  - マクロ：トリガーごとに最大3アクション＋間の遅延（0/300/1000ms）。
    指定アプリ・URL・シェル等のパラメータはトリガー側設定を共用。
    既存の単一アクション設定はそのまま使える。
  - 状況別割り当てに「時刻帯（開始–終了、日跨ぎ可、開始=終了は終日）」
    「Bluetooth接続中」「Wi-Fi接続中」を追加。優先順位は
    アプリ別 ＞ 画面OFF ＞ 横向き ＞ 時刻帯 ＞ Bluetooth接続中 ＞
    Wi-Fi接続中 ＞ 充電中 ＞ 既定。SSID指定は未対応（接続有無のみ）。
    Bluetooth接続判定は実機未検証。
  - 指定アプリを分割画面／フローティング（freeform）で開くアクション
    （`am start --windowing-mode`、失敗時は通常起動にフォールバック＋
    診断ログ）。ColorOSで効くかは実機未検証。
  - 画面常時点灯切替（screen_off_timeoutを最大化／元の値へ復元、
    状態はトーストと設定タブに表示）、NFCオン/オフ、
    テザリングオン/オフ（cmd系、失敗時トースト＋診断。実機未検証）。
  - カメラを動画モード／自撮り（前面）で開く、Googleレンズ／QRスキャナ。
    前面指定extraが効くかはカメラアプリ次第で実機未検証。
  - クリップボード貼り付け（KEYCODE_PASTE送信。前面にテキスト欄の
    フォーカスが必要。日本語・長文も前面アプリが挿入するので壊れない）。
  - 懐中電灯の明るさ切替（torch strength対応端末のみ、段階切替。
    非対応端末はトースト表示）。

## クレジット / ライセンス

できるものはOSSから拾い、ライセンスを確認して使っている。

| もの | 出所 | ライセンス | 使い方 |
|---|---|---|---|
| Shizuku API/Provider | RikkaApps/Shizuku | Apache-2.0 | ライブラリ同梱 |
| AndroidLiquidGlassView | QmDeve（Donny Yang） | MIT | ライブラリ同梱（ガラスピル） |
| かこって検索の呼び出し方式 | parallelcc/MiCTS | GPL-3.0 | 公開情報（方式・パラメータ）の参照のみ。コードは含まない |
| Snap Keyのログ検知（KEYCODE_ACTION_BUTTON_CLICK / scan 735） | Damien-llado/snapkey-mapper | MIT | 公開情報の参照のみ |
| UI | OriginOS-MEMC（自作） | — | 移植 |

SolCubeはソースアベイラブル（オープンソースではない）ため、
コードの参照・コピーは一切していない。

本アプリ自体は Apache License 2.0（LICENSE参照）。
