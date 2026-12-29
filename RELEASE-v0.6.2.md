# ColorKeys v0.6.2 リリースノート案

## 日本語

### 全画面ではかこって検索を起動しない
設定スイッチを「全画面ではかこって検索を起動しない」に改名し、全画面判定を強化しました。NavigationBarウィンドウの表示状態に加え、システムUIフラグのHIDE_NAVIGATION、バーの透明化・非表示状態も見るようになったので、動画・ゲーム等の全画面でジェスチャー長押し／2回押ししてもかこって検索が誤って起動しにくくなります（既定ON、設定値は従来から引き継ぎ）。全画面で端スワイプしてバーを一時表示した直後は止めません。

### HyperOSで落とされても復活
タスク削除やシステムによる終了のあと、自動で復活するようになりました（手動で停止した場合は復活しません）。履歴からスワイプで消しても生き残る／戻ってくることを狙った対策です。

### 接続まわりの安定化
- ナビバー可視判定をウィンドウ単位で正確にしました。
- ステータスバー色の適用タイミングを修正しました。
- シェル失敗判定を拡張し、接続方式切替・ペアリング後の再接続を安定化しました。
- ワイヤレスデーモンの終了・起動まわりと、終了時の後始末を整理しました。

実機未確認の項目を含みます。テスト端末: OPPO Find X9 Ultra。Shizukuが必要です。

---

## English

### Don't launch Circle to Search in fullscreen
The setting is renamed to "Don't launch Circle to Search in fullscreen" and fullscreen detection is stronger: besides NavigationBar window visibility it now checks the HIDE_NAVIGATION system-UI flag and transparent/hidden bar states, so long-press / double-press gestures in fullscreen video or games should no longer trigger Circle to Search by accident (on by default, existing setting value is carried over). Right after an edge swipe temporarily shows the bar, it does not suppress.

### Survive being killed on HyperOS
After task removal or a system kill, the service now revives itself automatically (a manual stop stays stopped), aiming to survive swipe-away from recents.

### Connection stability
- Per-window nav-bar visibility checks.
- Fixed status-bar color application timing.
- Broader shell-failure detection and more reliable restart after switching connection mode / pairing.
- Wireless daemon shutdown/startup and on-destroy cleanup tidied up.

Includes items not yet verified on a real device. Test device: OPPO Find X9 Ultra. Shizuku is required.
