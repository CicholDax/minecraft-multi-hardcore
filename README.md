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
- F3 画面の座標と、他のプレイヤーの方向を示すロケーターバーは使えます（起動時に `reduced_debug_info` を false、`locator_bar` を true に設定）。
- ランキング用に、プレイ時間・ダイヤ採掘数（深層岩を含む）・死亡回数をプレイヤーごとに `plugins/MultiHardcoreDeathInfo/stats.yml` へ写しておき（退出時、1分ごと、切り替え直前、停止時）、違うワールドで起動したら前のワールドの分を累計に足します。

## Discord 連携

[DiscordSRV](https://modrinth.com/plugin/discordsrv) と自作プラグインで、Discord サーバーとつなぎます。DiscordSRV が無ければ自作プラグインは Discord 連携なしで動きます。

- Bot が入っている Discord サーバーに、初回起動時に「EXHC」カテゴリと次のチャンネルを作ります（同じ名前があればそれを使います）。
  - `#お知らせ`: ワールドの開始と終了（死因、生存日数、プレイ時間）。書き込みは Bot のみ
  - `#マイクラチャット`: ゲーム内チャットとの双方向同期、参加・退出・死亡・進捗（DiscordSRV）
  - `#ランキング`: 今のワールドと累計のランキング。1つのメッセージを5分ごとに書き換えます。書き込みは Bot のみ
  - `#コンソール`: サーバーのログとコマンド（DiscordSRV）。管理者だけが見られます。初回は作成後の再起動から有効になります
- Discord で `/ranking` を実行すると、本人にだけランキングを表示します。
- チャンネル ID は `plugins/MultiHardcoreDeathInfo/discord.yml` に保存し、チャット同期とコンソールの ID を DiscordSRV の `config.yml` に書き込みます。

### 準備

1. [Discord Developer Portal](https://discord.com/developers/applications) で Bot を作り、「Message Content Intent」と「Server Members Intent」を ON にします。
2. 「OAuth2 → URL Generator」で `bot` と `applications.commands`、権限は「チャンネルの管理」「メッセージを送信」「メッセージ履歴を読む」「埋め込みリンク」「Webhookの管理」を選び、Discord サーバーに招待します。Bot は1つの Discord サーバーにだけ入れてください。
3. トークンを `plugins/DiscordSRV/.token` に保存します。リポジトリには入りません。Docker などでは環境変数 `DISCORDSRV_TOKEN` でも渡せます。

```powershell
New-Item -ItemType Directory -Force plugins\DiscordSRV | Out-Null; Read-Host "トークン" | Set-Content -NoNewline -Encoding ascii plugins\DiscordSRV\.token
```

`build.bat` が DiscordSRV を `plugins` にダウンロードします（コンパイルにも使います）。

## 構成

| パス | 役割 |
|---|---|
| `datapack/multi_hardcore` | 死亡の検知と全員のスペクテイター化。`start.bat` が起動のたびに `world/datapacks` へコピーする |
| `plugin/src` | 死因の表示、ボタン、前のワールドの通知（`plugins/MultiHardcoreDeathInfo/state.yml` に状態を保存）、エンダーチェストの引き継ぎ（`EnderChestCarryOver.java`） |
| `start.bat` | 起動。`next-world.requested` があればワールドを消して再起動する |
| `reset-world.bat` | サーバーを止めた状態で手動リセット |
| `plugin/src/multihardcore/PlayerStats.java`, `DiscordBridge.java` | ランキング用の統計の保存と、Discord への通知・ランキング |
| `build.bat` | プラグインをビルドして `plugins` に入れる（DiscordSRV が無ければダウンロードする） |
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

Paper を更新したときは、`build.bat` 冒頭のバージョン（Paper API、Adventure、Guava）、`plugin/src/plugin.yml` の `api-version`、`datapack/multi_hardcore/pack.mcmeta` の `min_format` と `max_format` も合わせて更新してください。Docker 版は `docker/Dockerfile` の `PAPER_BUILD` と `PAPER_SHA256`（DiscordSRV を更新したときは `DISCORDSRV_*`）を更新します。

## Docker でのサーバー運用（Linux）

`compose.yaml` と `docker/` で、Paper、自作プラグイン、DiscordSRV、データパックを1つのイメージにまとめます。x86_64 と arm64（Oracle Cloud の A1 など）の両方で動きます。

- ワールドやプレイヤー一覧、プラグインのデータは `compose.yaml` の隣の `data/` に置きます。移行は `data/` と `.env` を運ぶだけです。
- ポートは 25565 で、公開するのはゲームのポートだけです。RCON はコンテナの中だけで使います（バックアップとヘルスチェック用）。
- `/nextworld` のワールド削除と再起動はコンテナの中で行います。クラッシュやホストの再起動の後も自動で起動します。
- 初回起動時に `docker/server.properties`（ハードコア、最大5人、ホワイトリストなし）を `data/server.properties` にコピーします。以降は `data/server.properties` を編集します。
- メモリは `.env` の `MEMORY`（既定 4G）、Discord の Bot トークンは `.env` の `DISCORDSRV_TOKEN` で渡します。`.env` はリポジトリに入れません。

サーバーの `/opt/multi-hardcore` はこのリポジトリの main のクローンです。`data/` と `.env` は Git の管理外なので、pull しても消えません。サーバーにはこのリポジトリを読むだけの Deploy key（`~/.ssh/github-deploy`）を置いています。

### デプロイ

変更は必ず main にプッシュしてから、サーバーで次を実行します。main を pull してイメージをビルドし、イメージが変わったときだけ再起動します（プレイヤーがいれば30秒前にゲーム内で予告します）。

```
sh /opt/multi-hardcore/deploy/deploy.sh
```

PC からなら `ssh -i <秘密鍵> ubuntu@<サーバー> sh /opt/multi-hardcore/deploy/deploy.sh` です。サーバー上でファイルを直接編集すると、デプロイは止まります（リポジトリ側で直してください）。

### 新しいサーバーの準備（Ubuntu 24.04）

1. サーバーで鍵を作り（`ssh-keygen -t ed25519 -f ~/.ssh/github-deploy -N ""`）、公開鍵を GitHub のリポジトリの Settings → Deploy keys に読み取り専用で登録します。
2. クローンして初期設定をします。Docker、ファイアウォール（25565 を開ける）、SSH の鍵認証のみ化、自動セキュリティ更新（必要なら 05:00 に再起動）、スワップ、6時間ごとのバックアップ（`/var/backups/multi-hardcore`、7日保存、合計20GBまで）を設定します。

```
sudo install -d -o ubuntu -g ubuntu /opt/multi-hardcore
GIT_SSH_COMMAND="ssh -i ~/.ssh/github-deploy" git clone git@github.com:CicholDax/minecraft-multi-hardcore.git /opt/multi-hardcore
git -C /opt/multi-hardcore config core.sshCommand "ssh -i ~/.ssh/github-deploy"
sudo sh /opt/multi-hardcore/deploy/setup-host.sh
sh /opt/multi-hardcore/deploy/deploy.sh
```

よく使う操作:

```
sudo docker compose logs -f mc                                   # ログ
sudo docker compose exec mc /opt/mc/rcon.sh "whitelist add Steve" # コマンド実行
sudo docker attach mc                                            # コンソール（Ctrl-P Ctrl-Q で抜ける）
sudo systemctl start mc-backup.service                           # 今すぐバックアップ
```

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
