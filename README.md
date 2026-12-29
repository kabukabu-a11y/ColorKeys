# ColorKeys

A Shizuku app for ColorOS that remaps hardware buttons and the navigation
bar: nav bar long/double press, power (double/triple/long press),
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

v0.6.2: "Don't launch Circle to Search in fullscreen" (renamed
setting, on by default; fullscreen detection now also checks the
HIDE_NAVIGATION flag and transparent/hidden nav-bar states, while
an edge-swipe temporary bar show still allows it); HyperOS
survival (auto-revive after task removal / system kill, manual
stop stays stopped); connection stability (per-window nav-bar
visibility, status-bar color timing, broader shell-failure
detection, restart after connection-mode switch / pairing,
wireless daemon cleanup). Not yet verified on a real device.

v0.6.1: landscape nav-bar fix (the detection band was on the
status-bar edge in landscape, so the real nav bar never reacted;
both landscape directions fixed), Circle to Search visibility check
now scans every NavigationBar window, status/nav bar colors match
the page background, nav-hold vibration delay (default 180 ms, no
vibration on brief taps), and the manual build now bundles
androidx.dynamicanimation and its transitive deps (the glass pill
could die with NoClassDefFoundError). Includes everything from the
unreleased v0.6.0 line below. Not yet verified on a real device.

v0.6.0: multi-OS profiles (ColorOS / OriginOS / HyperOS, auto-detected
at setup, switchable from the header badge; the CN wallet guard
covers each ROM's wallet -- ColorOS com.finshell.wallet, OriginOS
com.vivo.wallet, HyperOS com.mipay.wallet / com.xiaomi.pass --
camera-control is ColorOS-only, autostart guidance is per-OS);
connection modes beyond Shizuku -- root (libsu) and wireless
debugging self-connection (pair with this device's own adbd, no PC);
initial setup wizard; nav-bar band adjustment special UI with a
preview and an optional on-screen overlay of the real detection
band; liquid glass widened (AndroidLiquidGlassView 1.0.5, full
refraction/dispersion treatment on Android 17+, translucent fallback
below API 33). Trigger-fire feedback also gets an optional
Dynamic-Island-style pill at the top of the screen (about a
second, needs overlay permission). OriginOS/HyperOS autostart
screens, the per-OS wallet candidates and the wireless mode are
not yet verified on a real device. Settings also gains an OriginOS-only "Background / task kill" section (command specs from cameleonnbss/originos-toolkit, MIT; re-implemented, no code copied): cached-process limit 64 (`device_config`, needs reboot, OFF deletes it) and app-standby toggles with live current-value readout, plus confirm-dialog one-shots `am kill-all` and `dumpsys deviceidle force-idle` (experimental). They run through the existing Shizuku / root / wireless shell route and do nothing while disconnected; not yet verified on a real device.

v0.5.1: power-menu reliability fix. Firing waits until the physical
Power/Volume keys are released (up to 900 ms, then 100 ms settle)
so the synthetic event does not collide with a held chord, and
re-entry while a power-menu attempt is running is skipped. The
route order now reads `power_button_long_press`: when power
long-press is not the menu (e.g. routed to an assistant),
`input keycombination 26 24` (Power+Volume Up global-actions
chord) is tried before `input keyevent --longpress 26`. The same
logic applies to macro steps / test execution.

v0.5.0: power single-press trigger removed; Power+Volume Up chord
now defaults to the power menu; action picker lists "None" first;
camera-control long press is judged from 721/727 hold time (723
never arrives on the target device); adjustable nav-bar detection
band (depth/width/offset, defaults match the old fixed band);
realtime key-event viewer in the diagnostics tab; ON/OFF haptic +
toast feedback for toggle actions; haptic crescendo while holding
for Circle to Search; Circle to Search from the nav bar only fires
while the nav bar is visible by default (fullscreen suppression,
can be turned off in Settings; unknown visibility allows it).

ColorOS向けのShizukuアプリ。ナビバー長押し・2回押し、電源（2回/3回/長押し）、
アクションボタン（Snap Key、1回/2回/3回/長押し）、
カメラコントロール（Quick Button、1回/2回/長押し・スライド上下・半押し）、
音量（長押し・2回押し）、同時押し（アクションボタン＋音量、音量＋カメラコントロール、
電源＋音量＋）に、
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
- 同時押し5種（既定：なし）。2つ目のキーが下りた時点で発火し、
  構成キーの単／2回／長押し判定はその場で抑止する。ただし
  先に押したキーが既に発火済み（例：単押し即発動）の場合は
  取り消せない。音量キー自体の音量変化も観測のみのため止められない。
  電源＋音量＋も同様で、電源キーのシステム動作（画面オン／オフ）は
  止められない。おすすめは電源＋音量＋に「電源メニューを表示」
  （電源キー長押し相当のkeyevent送出でグローバルアクションを出す。
  電源長押しが小布等に取られている端末向け）を割り当てる組み合わせ。
  既定はなし（既存ユーザーの挙動を変えないため）。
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
- カメラ起動は、ロック解除中はカメラアプリのランチャー
  コンポーネント（MAIN/LAUNCHER、指定アプリ起動と同じ形）を開く。
  ロック中はセキュアカメラ起動（`STILL_IMAGE_CAMERA_SECURE`）で
  ロック画面の上にカメラを開く（ランチャー起動だとロック画面の
  裏に開くため）。ウォレット見張りの再前面化も同じ経路。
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
  クイックサービス経路でウォレットが出る場合に備えて、電源2回押し／
  3回押しの発火と同時に中華ウォレット（OS別候補：ColorOS
  com.finshell.wallet／OriginOS com.vivo.wallet／HyperOS
  com.mipay.wallet・com.xiaomi.pass。vivo／Xiaomi分は公開情報
  ベースで実機未検証。NFC/eSEサービス自体は対象外）を
  別スレッドで即force-stopし（前面化を待たない。起動先の起動は
  遅らせない）、その後約2.5秒見張って、再起動して前面に出たら
  またforce-stopして意図した起動先（カメラ／指定アプリ。
  分割・フローティング指定も維持。マクロは最後のカメラ／アプリ
  ステップ）を前に戻す。前面に戻す対象がないアクションは
  force-stopのみ。Googleウォレットを開くアクションやウォレット系
  アプリを指定した割り当て（マクロ内含む）は除去しない。
  1回目の押下では何も止めないので、通常の1回押し（画面オフ）は
  そのまま。ウォレットアプリ側の「双击电源键打开刷卡」はONのまま
  使うこと（OFFにすると2回目の押下で画面オフになる）。
  設定タブの任意トグル「中華ウォレットを完全に無効化」（既定OFF）を
  ONにすると `pm disable-user --user 0 <候補パッケージ>` で
  OS別候補パッケージ自体を無効化する（存在しない候補は失敗を
  無視。OSプロファイル切替時は旧プロファイル分を自動で戻す）。ウォレットアプリ自体が使えなくなり
  NFC決済等に影響する可能性がある。サービス停止では戻らず、
  トグルOFF（`pm enable`）でいつでも戻せる。ONの間はウォレットを
  開く割り当てでも開けない。サービス開始時にONなら再適用する。
- カメラは押下時に即起動する（2回押し／3回押し／長押しを割り当てていない
  トリガーは押した瞬間に発動）。起動先（静止画Activityと、その
  パッケージのランチャーActivity）は事前に解決してキャッシュし、
  `am start` を経由せず直接起動する。ロック解除中はランチャー
  コンポーネント、ロック中はセキュア静止画intent。ランチャーが
  解決できない／起動失敗時は静止画intentへフォールバックし、
  どの経路で起動したか（launcher/secure/still-image）は診断ログの
  `camera timing ... route=` と `camera launch:` 行に出る。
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
- v0.4.5: 電源2回押し／3回押しのウォレット見張りを全アクションへ拡張。
  従来はカメラ（とカメラを含むマクロ）だけ見張っていたため、アプリ起動
  等を割り当てるとColorOSウォレットが上に開いてしまっていた。発火したら
  アクション種別を問わず約1.5秒見張り、前面に出たウォレットを
  force-stopして意図した起動先（カメラ／指定アプリ、分割・フローティング
  指定維持、マクロは最後のカメラ／アプリステップ）を前に戻す。
  対象がないアクションはforce-stopのみ。Googleウォレットを開く
  アクション・ウォレット系アプリ指定・マクロ内のそれらは見張らない。
  検知強化として1回目の電源押下時点でウォレットの稼働／前面状態を
  記録し、既存プロセスとこの押下で起動したものを区別する。
  注意：ウォレットアプリ側の「双击电源键打开刷卡」はONのまま使うこと。
  OFFにすると2回目の押下で画面オフになる。実機未検証。
- v0.4.6: カメラ起動方式の変更＋選択ダイアログのUI改善。
  - 「カメラを開く」はロック解除中、カメラアプリのランチャー
    コンポーネント（MAIN/LAUNCHER＋0x10200000、指定アプリ起動と
    同じ形）で開くようにした。指定アプリでカメラを選んだ方が
    速いという実機報告への対応。ロック中は従来通り
    `STILL_IMAGE_CAMERA_SECURE`（ロック画面の上に開く）。
    ランチャーが解決できない／起動失敗時は静止画intentへ
    フォールバック。`am start` フォールバック時もランチャー指定を
    優先する。ウォレット見張りの再前面化、テスト実行、マクロ内の
    カメラステップも同じ経路。動画／自撮りは従来通りintent方式。
    経路は診断ログ `camera timing ... route=launcher/secure/still-image`
    （`-am` 付きは am start 経由）で確認できる。実機未検証。
  - アクション選択ダイアログ（トリガー割り当て／マクロのステップ／
    アプリ別・状況別上書き共通）に検索ボックスを追加し、
    「指定アプリを開く」を一番上（上書き時は「既定に従う」の次、
    その次が「なし」）へ移動。カード・角丸の行表示にし、現在の
    選択は強調＋チェックで表示、開いた時点で選択位置までスクロール。
  - アプリ選択ダイアログ（指定アプリ／対象アプリ／除外アプリ）も
    同じデザインに統一。読み込み中表示はトーストをやめて
    ダイアログ内表示にし、一覧が出たら消える。現在の選択アプリは
    強調＋チェック表示。検索（アプリ名・パッケージ名）は従来通り。

- v0.4.7: 電源2回押し／3回押し時の中華ウォレット除去を強化。
  従来は前面に出てからforce-stopする反応型だったのを、発火と同時に
  別スレッドで盲目force-stopする先手型にし、見張りを約1.5秒から
  約2.5秒へ延長。再起動して前面に出たら再force-stop＋起動先を
  前に戻し（再前面化は最大3回）、プロセスだけ再出現した場合も
  再force-stopする。バックグラウンドで待機中のウォレットも
  割り当て済み電源2回押し／3回押しのたびに終了する。
  ウォレットを開く割り当て（マクロ内含む）は従来通り除去しない。
  1回目の押下では止めないので通常の画面オフは壊れない。
  設定タブに任意トグル「中華ウォレットを完全に無効化」（既定OFF）を
  追加。ONで `pm disable-user --user 0 com.finshell.wallet`、
  OFFで `pm enable com.finshell.wallet`。ウォレットアプリ自体が
  使えなくなりNFC決済等に影響する可能性がある。サービス停止では
  戻さず、トグルOFFでいつでも戻せる。ONの間はウォレットを開く
  割り当てでも開けない。サービス開始時にONなら再適用し、
  実行結果は診断ログに残る。設定の書き出し／読み込みにも対応
  （旧書き出しを読み込む／初期化するとOFFとして同期し、
  無効化されていたウォレットは戻る）。実機未検証。
  あわせて同時押しトリガー「電源＋音量＋」とアクション
  「電源メニューを表示」を追加。電源メニューはshell側で
  `input keyevent --longpress 26`（失敗時はKEYCODE_POWER表記、
  `cmd input` 経由の順にフォールバック、結果は診断ログ）。
  マクロ内・テスト実行でも同じ経路。既定の割り当てはなしで、
  電源＋音量＋への割り当てを推奨としてUI／READMEで案内。
  構成キーの単／2回／長押し判定は抑止するが、電源キーの
  画面オン／オフと音量変化自体は止められない。実機未検証。

- v0.5.0:
  - 電源1回押し（power_single）トリガーを削除（単押しは画面オフに
    なるため）。旧設定に残っていても無視される（上書き設定・
    インポートでも破棄）。
  - 同時押し「電源＋音量＋」の既定割り当てを「電源メニューを表示」
    に変更（既定値のみ。保存済みの割り当ては上書きしない）。
    アクション選択ダイアログは「なし」が一番上（上書き時は
    「既定に従う」の次、「指定アプリを開く」はその次）。
  - カメラコントロール長押しの修正。723（長押しコード）は実機で
    来ず、722は短いパルスなので、721（強押し）／727（指検知）の
    保持時間（長押し判定ms）で camera_long を判定する。保持中は
    単押し／2回押しの確定を遅らせ、長押しが発火したら単押しは
    出ない（保持を早く離せば単押し／2回押しとして解決）。
    727だけ（指を置いただけ）では発火しない。723が来る端末では
    従来通りドライバコードでも発火する。判定経路は診断ログに出る。
  - ナビバー検知位置の調整（設定タブ「ナビバー検知位置」）：
    検知帯の奥行き（50〜250%、既定100%）・幅（20〜100%、既定60%）・
    位置ずれ（−30〜+30%、既定0%）。既定は従来の固定帯と同一で、
    横向きでも回転に追随する。設定の書き出し／読み込み対応。
  - 診断タブにリアルタイムイベントビューア：押されたキーコード・
    デバイス名・判定結果、ナビバーのタッチ位置／判定、トリガー
    発火をその場で表示（最新40件、コピー可）。未対応端末や新機種の
    コード調査・バグ報告用。
  - トグル系アクション（マナーモード／おやすみ／ライト／回転ロック／
    画面録画／Wi-Fi／Bluetooth／常時点灯／NFC／テザリング／
    懐中電灯の明るさ）のフィードバック強化：結果のトーストに加え、
    ONは上昇ダブルパルス、OFFは低いシングルパルスで触覚でも
    区別できる（振動設定OFF時は振動しない。失敗時は状態を断定
    せず従来の失敗トーストのみ）。ライト切替にもトースト追加。
    トグル時は汎用の発動振動／発動トーストと二重にならない。
  - かこって検索の長押し演出：ナビバー長押し（および長押し
    トリガーに割り当てた場合）の保持中、振動がだんだん強くなる
    （独自実装。発火／キャンセル／移動で止まる。振動設定OFF時は
    演出なし）。
  - かこって検索は全画面時オフ（既定ONの設定「かこって検索は
    ナビバー表示中だけ」）：ナビバー長押し／2回押しからかこって
    検索（マクロ内含む）を発火するとき、ナビバー非表示
    （全画面）なら抑止する。判定は `dumpsys window windows` の
    NavigationBarウィンドウの可視状態で、判定できない端末では
    従来通り発火して診断ログにフォールバックを残す。
    電源2回押し等ナビバー以外からの発火は対象外。
    実機未検証（全画面判定・保持判定・演出の体感）。

- v0.5.1:
  - 電源メニューの安定化。発火前に物理キー（電源／音量上下）が
    離れるまで最大900ms待ってから100ms置いて送るので、同時押し
    保持中の合成イベント衝突を避ける。実行中の再入はスキップ
    （二重トグル防止）。
  - 経路順の変更: `power_button_long_press` を読み、電源長押しが
    メニューでない場合（アシスタント直結等）は
    `input keycombination 26 24`（電源＋音量上のグローバル
    アクション同時押し）を先に試し、失敗時に
    `input keyevent --longpress 26` 等へフォールバックする。
    マクロ内・テスト実行（app側）も同じ経路。実機未検証。

- v0.6.2:
  - 「全画面ではかこって検索を起動しない」（改名・既定ON）。
    全画面判定にHIDE_NAVIGATIONフラグとバーの透明化・非表示
    状態を追加。端スワイプでバーを一時表示した直後は止めない。
  - HyperOS対策：タスク削除／システム終了後に自動復活
    （手動停止は復活しない）。
  - 接続まわり安定化：ナビバー可視判定、ステータスバー色の
    適用タイミング、シェル失敗判定、接続方式切替・ペアリング
    後の再接続、ワイヤレスデーモンの後始末。実機未確認。

- v0.6.1:
  - 横画面ナビバー修正：検知帯が横画面でステータスバー側の長辺に
    あり、本物のナビバーが反応しなかった問題を修正（両方向）。
  - かこって検索の表示判定：NavigationBarウィンドウを全走査。
  - ステータスバー／ナビバー色をページ背景に追随。
  - ナビバー長押しの振動猶予（既定180ms、短いタッチでは振動しない）。
  - 手組みビルドにandroidx.dynamicanimationと推移依存を同梱。
  - 未公開だったv0.6.0一式を含む。実機未確認。

- v0.6.0:
  - マルチOS対応：ColorOS / OriginOS / HyperOS のOSプロファイル。
    初期セットアップでメーカー／ROMプロパティから自動判定し、
    左上のバッジから手動切替も可。中華ウォレット見張り・
    無効化トグルはOS別候補（ColorOS com.finshell.wallet／
    OriginOS com.vivo.wallet／HyperOS com.mipay.wallet・
    com.xiaomi.pass。vivo／Xiaomi分は実機未検証）、
    カメラコントロール排他取得はColorOSのみ。OriginOS/HyperOSでは
    カメラ／Snap系トリガーを非表示にし、端末固有キーは学習で
    コードを記録する受け口を用意（アクションキーのコードは実機確認）。
    自動起動誘導はOS別候補画面（vivo: BgStartUpManagerActivity等、
    Xiaomi: AutoStartManagementActivity等。いずれも実機未検証、
    開けなければアプリ情報へフォールバック。状態の読み取り・
    プログラムON化はどのROMでも不可）。
  - 接続方式の追加：Shizukuに加え root（libsu RootService、
    再起動後もShizuku不要）とワイヤレスデバッグ自己接続
    （libadb-androidで端末自身のadbdへペアリング→shellデーモン
    起動、PC不要）。実機未検証。
  - 初期セットアップ画面（初回起動時。OS判定結果の確認、接続方式
    選択、権限・自動起動案内。設定からやり直し可）。
  - 島表示：トリガー発動時に画面上部へ小さな島型ポップアップ
    （アクション名、約1.1秒で自動消去。設定でON/OFF、既定ON。
    オーバーレイ許可がない場合は出ないだけ）。
  - バー位置調整の特別UI：検知帯をプレビューに重ねて表示しながら
    スライダー調整。オーバーレイ許可時は実画面の下端にも重ねられる。
  - 設定に「バックグラウンド／タスクキル（OriginOS）」節を追加
    （OriginOS専用表示。コマンド仕様は cameleonnbss/originos-toolkit、
    MIT License 由来で、コードはコピーせず再実装）。キャッシュ
    プロセス上限64（`device_config put activity_manager
    max_cached_processes 64`、要再起動、OFFでdeleteして既定へ）と
    アプリスタンバイ有効化（`settings put global
    app_standby_enabled 1`、OFFで0）のトグル（既定OFF、現在値を
    shellで読んで表示・実値へ同期）、確認ダイアログ付き一回限り
    ボタン `am kill-all`（不可逆・警告あり）と
    `dumpsys deviceidle force-idle`（実験的）。実行は既存の
    Shizuku / root / ワイヤレス自己接続のshell経路のみで、
    未接続時は実行しない。新規権限・新規依存なし。これらの設定は
    書き出し／読み込みJSONに含めない（読み込みで発火しないため）。
    実機未検証。
  - ガラス適応拡大：AndroidLiquidGlassView 1.0.5へ更新。
    Android 17以降は屈折・色散を強めた正式対応、API 33未満は
    半透明サーフェスへフォールバック。カードは半透明ガラス調、
    ナビピル／ダイアログ／セットアップ／バー調整は実ガラス。

## クレジット / ライセンス

できるものはOSSから拾い、ライセンスを確認して使っている。

| もの | 出所 | ライセンス | 使い方 |
|---|---|---|---|
| Shizuku API/Provider | RikkaApps/Shizuku | Apache-2.0 | ライブラリ同梱 |
| AndroidLiquidGlassView 1.0.5 | QmDeve（Donny Yang） | MIT | ライブラリ同梱（ガラスUI） |
| libsu 5.2.2 | topjohnwu | Apache-2.0 | ライブラリ同梱（rootモード） |
| libadb-android 3.1.1 / spake2-android | MuntashirAkon | Apache-2.0（デュアルライセンスのApache側） | ライブラリ同梱（ワイヤレス接続） |
| Bouncy Castle | Legion of the Bouncy Castle | MIT-style | ライブラリ同梱（ペアリング暗号） |
| かこって検索の呼び出し方式 | parallelcc/MiCTS | GPL-3.0 | 公開情報（方式・パラメータ）の参照のみ。コードは含まない |
| Snap Keyのログ検知（KEYCODE_ACTION_BUTTON_CLICK / scan 735） | Damien-llado/snapkey-mapper | MIT | 公開情報の参照のみ |
| originos-toolkit（バックグラウンド／タスクキル節のコマンド仕様） | cameleonnbss/originos-toolkit | MIT（Copyright (c) 2026 cameleonnbss） | 公開情報（コマンド仕様）の参照のみ。コードは含まない |
| UI | OriginOS-MEMC（自作） | — | 移植 |

SolCubeはソースアベイラブル（オープンソースではない）ため、
コードの参照・コピーは一切していない。

本アプリ自体は Apache License 2.0（LICENSE参照）。
