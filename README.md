# マルチハードコアサーバー

誰か1人でも死んだらワールドが終了するマルチ用ハードコアサーバーです。Paper 26.3 で動作確認しています。

## 動作

- 誰かが死ぬと全員に GAME OVER と死因を表示し、全員をスペクテイターにします。
- 終了後は「次の世界へ」ボタンの画面を出します。押すか `/nextworld` を実行すると、全員が切断され、ワールドを削除して新しいワールドで自動的に再起動します。
- 前のワールドで遊んでいて、切り替え時にオフラインだった人には、次のログイン時に死因を1回だけ知らせます。
- 終わったワールドの記録（生存日数、プレイ時間、死因、日付）を残し、終了画面と `/records` で見られます。順位はプレイ時間順で、記録は `plugins/MultiHardcoreDeathInfo/history.yml` に保存します。
- エンダーチェストの中身だけは、ワールドが作り直されても各プレイヤーに引き継ぎます。中身は `plugins/MultiHardcoreDeathInfo/enderchests.yml` に保存し（退出時、1分ごと、切り替え直前、停止時）、新しいワールドに初めて入ったときに戻し、「新しい世界のはじまりには、スポーン地点の近くにエンダーチェストがひとつ置かれています。中身は前の世界から引き継がれます。」とチャットで知らせます。普通のインベントリは引き継ぎません。
- 新しいワールドでは、初期スポーン地点の東にエンダーチェストを1つ置きます。スポーン保護（`spawn-protection`）の範囲内だと OP 以外は開けないため、その1ブロック外側（既定の 16 なら東へ 17 ブロック）に置きます。
- 1人でもベッドで寝れば夜が明けます（`players_sleeping_percentage` を起動時に 1 に設定）。
- F3 画面の座標などを隠します（`reduced_debug_info`）。クライアント側の Mod までは防げません。
- 他のプレイヤーの方向を示すロケーターバーを無効にします（`locator_bar`）。

## 構成

| パス | 役割 |
|---|---|
| `datapack/multi_hardcore` | 死亡の検知と全員のスペクテイター化。`start.bat` が起動のたびに `world/datapacks` へコピーする |
| `plugin/src` | 死因の表示、ボタン、前のワールドの通知（`plugins/MultiHardcoreDeathInfo/state.yml` に状態を保存）、エンダーチェストの引き継ぎ（`EnderChestCarryOver.java`） |
| `start.bat` | 起動。`next-world.requested` があればワールドを消して再起動する |
| `reset-world.bat` | サーバーを止めた状態で手動リセット |
| `build.bat` | プラグインをビルドして `plugins` に入れる |
| `server.properties.example` | サーバー設定（`hardcore=true`, `difficulty=hard`, ポート 25566） |
| `tests` | ボットによる動作テスト |

## 復元手順

Java 25 以降（JDK）が必要です。

1. このリポジトリをクローンします。
2. [Paper](https://papermc.io/downloads/paper) の 26.3 を `paper.jar` という名前で置きます。
3. `server.properties.example` を `server.properties` にコピーします。**これを忘れると、ハードコアが無効の既定設定で起動します。**
4. `eula.txt` に `eula=true` と書きます（[Minecraft EULA](https://aka.ms/MinecraftEULA) への同意）。
5. `start.bat` を1回起動して、起動したらコンソールで `stop` を実行します（`libraries` が展開されます）。
6. `build.bat` を実行します。
7. `start.bat` で起動します。接続先は `localhost:25566` です。

Paper を更新したときは、`build.bat` 冒頭のバージョン（Paper API、Adventure、Guava）、`plugin/src/plugin.yml` の `api-version`、`datapack/multi_hardcore/pack.mcmeta` の `min_format` と `max_format` も合わせて更新してください。

## テスト

実際のサーバーをボットで動かして確かめます。本番とは別のフォルダを作り、ポート 25567 で動かすので、本番には影響しません。ViaVersion と ViaBackwards をテスト用サーバーにだけ入れて、ボットを接続できるようにしています。

```
cd tests
npm ci
node setup.js <空のテスト用フォルダ>
node e2e.js <テスト用フォルダ>
node setup.js <別の空のテスト用フォルダ>
node enderchest-test.js <そのフォルダ>
node reset-world-test.js <空の一時フォルダ>
```

先に復元手順の 5 と 6 を済ませておいてください。実際のゲーム画面でのボタン操作は、ボットでは確認できません。
