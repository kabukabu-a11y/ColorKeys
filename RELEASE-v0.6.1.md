# ColorKeys v0.6.1 リリースノート案

## 日本語

### 横画面でナビゲーションバーが反応しない問題を修正
横画面では検知帯がステータスバー側の長辺にあり、本物のナビゲーションバーを押しても反応しませんでした。左右どちらの横画面でも正しい側を判定するように修正しました。

### かこって検索・表示まわりの修正
- かこって検索の「ナビバー表示中のみ」判定が、横画面で隠れた縦画面用ウィンドウを拾って誤って抑止することがあった問題を修正しました（全NavigationBarウィンドウを走査）。
- ステータスバー／ナビゲーションバーの色が黒く浮く問題を修正し、ページ背景に追随するようにしました。

### バックグラウンド／タスクキル設定を追加（OriginOS）
設定に「バックグラウンド／タスクキル（OriginOS）」節を追加しました。キャッシュプロセス上限64（要再起動）とアプリスタンバイのトグル（既定OFF、OFFで元に戻ります）、確認ダイアログ付きのバックグラウンドアプリ全終了・Doze強制アイドルです。既存のshell経路（Shizuku / root / ワイヤレス自己接続）だけで動作し、新しい権限は増えていません。コマンド仕様は [cameleonnbss/originos-toolkit](https://github.com/cameleonnbss/originos-toolkit)（MIT License）を再実装したものです。

### その他
- ナビバー長押しの振動猶予を追加（既定180ms）。短いタッチやダブルタップの1回目では振動しません。
- 液体ガラスの依存（androidx.dynamicanimation等）が欠けて起動時に落ちる可能性があった問題を修正しました。
- 未公開だったv0.6.0一式（マルチOSプロファイル、root／ワイヤレス接続、初期セットアップ、島表示、バー位置調整UI、セキュリティ修正TM-001/002/005）を含みます。

実機未確認の項目を含みます。テスト端末: OPPO Find X9 Ultra。Shizukuが必要です。

---

## English

### Fixed: navigation bar not responding in landscape
In landscape the detection band sat on the status-bar edge, so pressing the real navigation bar never triggered anything. Both landscape directions now check the correct edge.

### Circle to Search / bar color fixes
- The "only while the nav bar is visible" check for Circle to Search could pick up a hidden portrait NavigationBar window in landscape and wrongly suppress it; it now scans every NavigationBar window.
- Status bar / navigation bar colors now match the page background instead of staying black.

### Background / task-kill settings (OriginOS)
Settings gains a "Background / task kill (OriginOS)" section: cached-process limit 64 (needs reboot) and app-standby toggles (off by default, turning them off reverts), plus confirm-dialog buttons to kill all background apps and force Doze idle. Everything runs through the existing shell route (Shizuku / root / wireless self-connection); no new permissions. Command specs are re-implemented from [cameleonnbss/originos-toolkit](https://github.com/cameleonnbss/originos-toolkit) (MIT License).

### Other
- Nav-bar hold vibration delay (default 180 ms): brief taps and the first tap of a double tap no longer vibrate.
- Bundled the liquid-glass transitive dependencies (androidx.dynamicanimation etc.) that could cause a NoClassDefFoundError crash.
- Includes the previously unreleased v0.6.0 line (multi-OS profiles, root / wireless connection modes, setup wizard, island feedback, bar-position adjust UI, security fixes TM-001/002/005).

Includes items not yet verified on a real device. Test device: OPPO Find X9 Ultra. Shizuku is required.
