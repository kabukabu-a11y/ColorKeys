# ColorKeys

ColorOS向けのShizukuアプリ。ナビバー長押し・2回押し、電源（1回/2回/長押し）、
アクションボタン（Snap Key）、カメラコントロール（Quick Button）に、
かこって検索やGemini、カメラ、ライトなどのアクションを割り当てる。
各トリガーで何を開くかはアプリ内で選択できる。
「指定アプリを開く」はトリガーごとに検索付き一覧（アイコン・
パッケージ名表示）から選べる。メディアは再生／一時停止・次の曲・
前の曲・停止に対応。トリガーごとの有効／無効、アクションのテスト、
振動の長さ、誤爆防止クールダウン、設定の書き出し／読み込み
（クリップボードJSON）、初期化、ColorOS自動起動設定への誘導も入っている。

- 入力は観測のみ（EVIOCGRABなし、オーバーレイで遮らない）。
  ナビバーの通常タップ・スワイプはそのままColorOSに通る。
- かこって検索は voiceinteraction サービス経由（MiCTSの公開方式）。
- UIは OriginOS-MEMC（自作）の4タブ＋浮遊ガラスピルを移植。
- 未公開。ビルドは `./build.sh`（手動ビルド、GitHub不使用）。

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

本アプリ自体のライセンスは未定（公開時に決める）。
