# マルチハードコアサーバー

誰か1人でも死んだらワールドが終了するマルチ用ハードコアサーバーです。Fabric（Minecraft 26.3）と自作の MOD で動きます。[ViaFabric](https://modrinth.com/mod/viafabric) で 26.4.1 など新しい Java 版クライアントでも入れます（ワールドは 26.3 なので、新しい版で増えたブロックやアイテムは使えません）。死んだ瞬間のリプレイを [ServerReplay](https://modrinth.com/mod/server-replay) で残します。

## 動作

- 誰かが死ぬと全員に GAME OVER と死因を表示し、全員をスペクテイターにします。
- 終了後は「次の世界へ」ボタンの画面を出します。押すか `/nextworld` を実行すると、全員が切断され、ワールドを削除して新しいワールドで自動的に再起動します。
- 前のワールドで遊んでいて、切り替え時にオフラインだった人には、次のログイン時に死因を1回だけ知らせます。
- 終わったワールドの記録（生存日数、プレイ時間、死因、日付）を残し、終了画面と `/records` で見られます。順位はプレイ時間順で、記録は `plugins/MultiHardcoreDeathInfo/history.yml` に保存します。
- エンダーチェストの中身だけは、ワールドが作り直されても各プレイヤーに引き継ぎます。中身は `plugins/MultiHardcoreDeathInfo/enderchests.yml` に保存し（退出時、1分ごと、切り替え直前、停止時）、新しいワールドに初めて入ったときに戻し、「新しい世界のはじまりには、スポーン地点の近くにエンダーチェストがひとつ置かれています。中身は前の世界から引き継がれます。」とチャットで知らせます。普通のインベントリは引き継ぎません。
- 新しいワールドでは、初期スポーン地点の東の小さな廃墟（崩れた石の床）の真ん中に、エンダーチェストを1つ置きます。床の下に隠した焚き火の煙が、遠くからの目印になります。スポーン保護（`spawn-protection`）の範囲内だと OP 以外は開けないため、廃墟ごとその外側で、平らで木や水の少ない場所を選びます（既定の 16 なら東へ 19〜27 ブロック、南北 8 ブロック以内）。
- 1人でもベッドで寝れば夜が明けます（`players_sleeping_percentage` を起動時に 1 に設定）。
- 誰もログインしていない間も、ゲーム内の時間は普段と同じ速度で進みます（`pause-when-empty-seconds=-1`。Docker では起動のたびに強制します）。
- 誰も近くにいない場所は読み込まれず止まってしまうので、無人でも畑やかまど・動物の成長が進むよう、次の場所を2時間読み込んだままにします（`KeepChunksLoaded.KEEP_MILLIS` で変更）。ログアウトした人の、ログアウト地点の周り 3×3 チャンクは、その人がログインしたら外します。初期スポーン地点の周り 5×5 チャンクは、誰かがログアウトするたびに期限を延ばします。記録は `plugins/MultiHardcoreDeathInfo/loaded-chunks.yml` にあり、再起動しても期限まで続き、ワールドが変わったら捨てます。専用のチケットを使うので `/forceload` の一覧には出ず、管理者の `/forceload` にも触りません。敵の湧きは近くにプレイヤーが要るので、湧きトラップは動きません。
- F3 画面の座標と、他のプレイヤーの方向を示すロケーターバーは使えます（起動時に `reduced_debug_info` を false、`locator_bar` を true に設定）。
- ランキング用に、プレイ時間・ダイヤ採掘数（深層岩を含む）・死亡回数をプレイヤーごとに `plugins/MultiHardcoreDeathInfo/stats.yml` へ写しておき（退出時、1分ごと、切り替え直前、停止時）、違うワールドで起動したら前のワールドの分を累計に足します。

データの置き場所（`plugins/MultiHardcoreDeathInfo/`）とファイルの形式は Paper 版と同じです。Paper 版から切り替えても、記録・統計・エンダーチェスト・Discord のチャンネルはそのまま引き継がれます。

## 死亡リプレイ

- ServerReplay が、ログインしている全員の視点を Flashback 形式で自動的に記録しています（設定は `config/server-replay.json`）。
- 誰かが死ぬと、5秒待ってから、死んだ人と 64 ブロック以内にいた人の記録を保存し、`recordings/deaths/<ワールドID>/` に移します。
- 一覧は `recordings/deaths/death-clips.json` に追記します（プレイヤー、死因、死亡時刻、ファイル、記録の開始から死亡までの秒数）。`#お知らせ` に「〇〇が死亡、リプレイあり」と流します。
- 容量が増え続けないよう、死亡リプレイは7日で消し、合計が約5GBを超えたら古い順に消します。死亡以外の記録は7日で消え（ServerReplay の設定）、`/nextworld` でワールドを作り直すときにも消します。
- 見るときは、`recordings/deaths/` の zip をクライアントの Flashback の replay フォルダ（`.minecraft/flashback/replays`）にコピーして開きます（`poc/fabric-replay/README.md` のクライアントの準備を参照）。

### 動画にして Discord に自動投稿する（手元の Windows PC）

`renderer/` は、手元の PC で常駐し、死亡リプレイを動画にして Discord の `#ワールド破壊者アーカイブ` にウェブフックで投稿します。サーバーでは動画を作れない（画面の描画が要る）ので、PC 側で作ります。

1. 5 分ごとに、本番サーバーの `recordings/deaths/death-clips.json` を SSH で読みます（読み取りだけ）。
2. まだ投稿していない死亡があれば、死んだ本人の録画を取ってきます。
3. Minecraft（Fabric + Flashback + `renderer/mod` の MOD）を、普段の `.minecraft` とは別のフォルダ・オフラインで起動します。MOD がリプレイを開き、死んだ人の 1 人称視点（体力・空腹・ホットバー付き、暗視あり）で、死ぬ 30 秒前から 5 秒後までを 1280x720 30fps の mp4 に書き出します。続けて、死んだ人のリス地点（ベッドなど。なければ初期スポーン）のまわりを大きく回りながら斜め上から見下ろして上空へ昇り、そのまま拠点を通り抜けて地下へ潜り、拠点を見上げながら奈落まで落ちる 14 秒のカット（上空・奈落とも描画距離の限界近くまで。地形の端は霧に消す）を付けて 1 本にし、ゲームを閉じます（1 本 1〜2 分、その間ゲームの窓が出ます）。昇天カットの町は、その録画の中で最後にリス地点の近く（32 ブロック以内）にいた頃のものです（録画に町のチャンクが入っているのはその時だけのため）。一度も近くにいなかった録画では付きません。
4. 動画を、死因・世界の番号・生存日数を添えて投稿します。10MB に収まるようにビットレートを決め、超えたら下げて作り直します。

- Minecraft がすでに動いているとき（遊んでいるとき）は作らず、次の確認でやり直します。PC が止まっていた間の分は、次に起動したときにまとめて作ります。
- 同じクリップは二度投稿しません（`state.json`）。失敗したクリップは 3 回で諦めます。手元の録画と動画は 7 日で消します。
- 設定・ログ・作業ファイルは `%USERPROFILE%\.deathclip-renderer\` にあります（ログは `watcher.log`、Minecraft のログは `work\minecraft-last.log`）。ウェブフックの URL と SSH の鍵の写しはここにだけ置き、リポジトリには入れません。

入れ方（必要なもの: Node.js、Java 25（Eclipse Adoptium）、公式ランチャーで一度起動した Fabric 26.3、`.minecraft\mods` の Flashback と Fabric API、本番サーバーの SSH の鍵）:

```powershell
powershell -ExecutionPolicy Bypass -File renderer\install.ps1
```

ウェブフックの URL を聞かれるので、Discord のチャンネルの設定 → 連携サービス → ウェブフック → URLをコピー で取った URL を貼ります。ログオン時に自動で起動するよう、タスクスケジューラに `DeathClipRenderer` を登録します。外すときは `renderer\uninstall.ps1`（設定や動画も消すときは `-Purge`）です。

試すとき:

```powershell
node $env:USERPROFILE\.deathclip-renderer\deathclip.js --render <録画.zip> <プレイヤーのUUID> <記録の開始から死亡までの秒数>
```

Flashback は再配布が禁じられているので、`renderer/mod` はコンパイルにだけ使い、jar には入れません（`install.ps1` が手元の `.minecraft\mods` から使います）。

## Discord 連携

自作の MOD が Bot として直接 Discord につなぎます（[JDA](https://github.com/discord-jda/JDA) を MOD の中に入れています）。トークンが無ければ Discord 連携なしで動きます。

- Bot が入っている Discord サーバーに、初回起動時に「EXHC」カテゴリと次のチャンネルを作ります（保存済みの ID か、同じ名前があればそれを使います）。
  - `#お知らせ`: ワールドの開始と終了（死因、生存日数、プレイ時間）、死亡リプレイ。書き込みは Bot のみ
  - `#マイクラチャット`: ゲーム内チャットとの双方向同期、参加・退出・死亡・進捗
  - `#ランキング`: 今のワールドと累計のランキング。1つのメッセージを5分ごとに書き換えます。書き込みは Bot のみ
  - `#コンソール`: サーバーのログ。管理者（Discord の「管理者」権限を持つ人）が書いた文はコマンドとして実行します。管理者だけが見られます
- Discord で `/ranking` を実行すると、本人にだけランキングを表示します。
- チャンネル ID は `plugins/MultiHardcoreDeathInfo/discord.yml` に保存します。

### 準備

1. [Discord Developer Portal](https://discord.com/developers/applications) で Bot を作り、「Message Content Intent」を ON にします。
2. 「OAuth2 → URL Generator」で `bot` と `applications.commands`、権限は「チャンネルの管理」「メッセージを送信」「メッセージ履歴を読む」「埋め込みリンク」を選び、Discord サーバーに招待します。Bot は1つの Discord サーバーにだけ入れてください。
3. トークンを環境変数 `DISCORDSRV_TOKEN`（Docker では `.env`）で渡すか、`plugins/DiscordSRV/.token` に保存します（名前は Paper 版の DiscordSRV のときのままです）。リポジトリには入りません。

```powershell
New-Item -ItemType Directory -Force plugins\DiscordSRV | Out-Null; Read-Host "トークン" | Set-Content -NoNewline -Encoding ascii plugins\DiscordSRV\.token
```

## 統合版（Bedrock）からの参加

[Geyser](https://geysermc.org/) と [Floodgate](https://modrinth.com/mod/floodgate)（どちらも Fabric 版、`mods.lock` で固定）で、統合版のプレイヤーも同じワールドに入れます。統合版の人は Java 版のアカウントが要りません（Xbox / Microsoft アカウントで入ります）。

- 統合版の接続先は Java 版と同じアドレスで、ポートは **19132** です。Geyser は NetherNet 方式で動くので、最初の接続（シグナリング）に TCP、ゲームの通信に UDP を使います。TCP と UDP の両方を開けてください。「サーバー」タブ → 「サーバーを追加」で入れます。
- 入れるのはスマホ（iOS / Android）と Windows 版です。Switch・PlayStation・Xbox は外部サーバーを直接追加できないので、別の工夫（DNS の書き換えや中継アプリ）が要ります。
- 統合版の人の名前には頭に `.` が付きます（例: `.Steve`。Java 版の人と名前が被らないようにするため）。空白は `_` になります。ランキング・エンダーチェスト・統計は UUID で管理しているので、名前の印はそのまま表示されるだけです。ホワイトリストを使うときは、統合版の人は `/fwhitelist add <名前>`（Floodgate のコマンド）で足します。
- 統合版の人は署名付きチャットを使えないので、`enforce-secure-profile=false` にしています（`true` だと入れてもチャットできません）。Docker では起動のたびに `false` にします。
- Geyser と Floodgate の設定は初回起動時に `data/config/Geyser-Fabric/` と `data/config/floodgate/` に作られます（既定のままで動きます）。`data/config/floodgate/key.pem` は Geyser と Floodgate が使う鍵なので消さないでください（消えても次の起動で作り直されます）。
- 終了画面の「次の世界へ」ボタン（ダイアログ）が統合版で出ないときは、チャットで `/nextworld` を実行します。
- 死亡リプレイは統合版の人も記録されます（サーバー側で Java 版としてふるまうため）。
- Java 版の新しいバージョンに Geyser が追いつくまで数日〜数週間かかることがあります。Minecraft を更新するときは、Geyser と Floodgate が新しいバージョンに対応していることを Modrinth で確かめてから `mods.lock` を更新してください。

### ポートを開ける（Oracle Cloud）

統合版は 19132 番を TCP と UDP の両方で使うので、Java 版の 25565（TCP）に加えて開けます。TCP を開け忘れると、サーバー一覧には出ても参加時に「Terracotta」（InitialConnection）エラーで入れません。

1. Oracle Cloud のコンソールで、インスタンスのサブネットのセキュリティ・リスト（または NSG）に、イングレス・ルールを足します: ソース CIDR `0.0.0.0/0`、宛先ポート範囲 `19132` のルールを、IP プロトコル **TCP** と **UDP** の2つ。
2. サーバーの OS のファイアウォールは、`sudo sh /opt/multi-hardcore/deploy/setup-host.sh` をもう一度実行すると開きます（何度実行しても大丈夫です。SSH のルールの直後に 19132 の TCP と UDP を許可するルールを足し、`/etc/iptables/rules.v4` にも書きます）。

3. デプロイ（`deploy.sh`）すると、コンテナが 19132 の TCP と UDP を公開して起動し直します。`sudo docker compose logs mc | grep -i geyser` で Geyser が起動したことを確かめます。

## 構成

| パス | 役割 |
|---|---|
| `datapack/multi_hardcore` | 死亡の検知と全員のスペクテイター化、ゲームルール。`start.bat` が起動のたびに `world/datapacks` へコピーする |
| `mod/` | 自作の Fabric MOD（Gradle）。死因の表示、ボタン、前のワールドの通知（`plugins/MultiHardcoreDeathInfo/state.yml` に状態を保存）、エンダーチェストの引き継ぎ、統計、Discord、死亡リプレイ |
| `mods.lock` | サーバーに入れる Fabric のファイル（Fabric サーバー、Fabric API、Fabric Language Kotlin、ServerReplay、Lithium、FerriteCore、Geyser、Floodgate）のバージョンと SHA-512 |
| `config/server-replay.json` | ServerReplay の設定（全員を自動で記録、`recordings/` に保存、7日で削除） |
| `build.bat` | `mods.lock` のファイルをダウンロードし、MOD をビルドして `mods` に入れる |
| `start.bat` | 起動。`next-world.requested` があればワールドと死亡以外の記録を消して再起動する |
| `reset-world.bat` | サーバーを止めた状態で手動リセット |
| `server.properties.example` | サーバー設定（`hardcore=true`, `difficulty=hard`, ポート 25566） |
| `tests` | ボットによる動作テスト |

## 復元手順

Java 25 以降（JDK）が必要です。Gradle は初回に自動でダウンロードされます。

1. このリポジトリをクローンします。
2. `server.properties.example` を `server.properties` にコピーします。**これを忘れると、ハードコアが無効の既定設定で起動します。**
3. `eula.txt` に `eula=true` と書きます（[Minecraft EULA](https://aka.ms/MinecraftEULA) への同意）。
4. `build.bat` を実行します（Fabric サーバーと MOD をダウンロードし、自作の MOD をビルドします）。
5. `start.bat` で起動します。接続先は `localhost:25566` です。

Minecraft を更新したときは、`mod/gradle.properties`（Minecraft、Fabric Loader、Fabric API のバージョン）、`mod/src/main/resources/fabric.mod.json` の `minecraft`、`mods.lock`（URL と SHA-512）、`datapack/multi_hardcore/pack.mcmeta` の `min_format` と `max_format` を合わせて更新してください。

## Docker でのサーバー運用（Linux）

`compose.yaml` と `docker/` で、Fabric、自作の MOD、ServerReplay、Lithium、Geyser、Floodgate、データパックを1つのイメージにまとめます。x86_64 と arm64（Oracle Cloud の A1 など）の両方で動きます。MOD はイメージを作るときに Gradle でビルドし、ほかのファイルは `mods.lock` の SHA-512 を確かめてから入れます。

- ワールドやプレイヤー一覧、MOD のデータ、リプレイは `compose.yaml` の隣の `data/` に置きます。移行は `data/` と `.env` を運ぶだけです。
- ポートは 25565（Java 版、TCP）と 19132（統合版、TCP と UDP）で、公開するのはゲームのポートだけです。RCON はコンテナの中だけで使います（バックアップとヘルスチェック用）。
- `/nextworld` のワールド削除と再起動はコンテナの中で行います。クラッシュやホストの再起動の後も自動で起動します。
- 初回起動時に `docker/server.properties`（ハードコア、最大5人、ホワイトリストなし）を `data/server.properties` にコピーします。以降は `data/server.properties` を編集します。
- `data/mods` と `data/config/server-replay/config.json` は起動のたびにイメージの内容で置き換えます。
- 初回起動時に Fabric が Minecraft 本体とライブラリを `data/` にダウンロードします（`libraries/`, `versions/`, `server.jar`。バックアップには含めません）。
- メモリは `.env` の `MEMORY`（既定 4G）、Discord の Bot トークンは `.env` の `DISCORDSRV_TOKEN` で渡します。`.env` はリポジトリに入れません。
- バックアップ（6時間ごと）にはリプレイ（`data/recordings`）を含めません。

サーバーの `/opt/multi-hardcore` はこのリポジトリの main のクローンです。`data/` と `.env` は Git の管理外なので、pull しても消えません。サーバーにはこのリポジトリを読むだけの Deploy key（`~/.ssh/github-deploy`）を置いています。

### デプロイ

変更は必ず main にプッシュしてから、サーバーで次を実行します。main を pull してイメージをビルドし、イメージが変わったときだけ再起動します（プレイヤーがいれば30秒前にゲーム内で予告します）。

```
sh /opt/multi-hardcore/deploy/deploy.sh
```

PC からなら `ssh -i <秘密鍵> ubuntu@<サーバー> sh /opt/multi-hardcore/deploy/deploy.sh` です。サーバー上でファイルを直接編集すると、デプロイは止まります（リポジトリ側で直してください）。

### Paper 版からの切り替え

`data/` の中身（ワールド、`plugins/MultiHardcoreDeathInfo/` の記録・統計・エンダーチェスト・Discord のチャンネル ID）はそのまま使えます。ワールドの ID は Paper が残した UID を引き継ぐので、切り替えただけでは「新しいワールド」扱いになりません。

Paper はワールド全体の設定（シード・ゲームルール・天気・予定）を `world/dimensions/minecraft/overworld/data/minecraft/` に置きますが、Fabric（バニラ）は `world/data/minecraft/` から読みます。MOD は起動時、ワールドを読む前に、`world_gen_settings.dat`・`game_rules.dat`・`weather.dat`・`scheduled_events.dat` が `world/data/minecraft/` に無ければ Paper の場所から写します（ログに `Copied Paper's ...` と出ます）。元のファイルは消さないので、シードはそのまま引き継がれ、Paper に戻すこともできます。

1. 切り替え前にバックアップを取ります: `sudo systemctl start mc-backup.service`
2. いまのイメージに印を付けておきます（戻すとき用）: `sudo docker tag multi-hardcore:latest multi-hardcore:paper`
3. Fabric 版を main にマージしてから、いつも通り `deploy.sh` を実行します。初回は Minecraft 本体のダウンロードと MOD の読み込みで、起動に数分かかります。
4. `sudo docker compose logs mc | grep "Multi Hardcore: world"` で、ワールドの ID が Paper 版の `plugins/MultiHardcoreDeathInfo/state.yml` の `world` と同じことを確かめます。
5. `sudo docker compose logs mc | grep "Copied Paper"` で 4 つのファイルが写されたこと、`/seed` が切り替え前と同じことを確かめます。

Paper 版に戻すとき:

1. main を Paper 版のコミットに戻します（`git revert` で Fabric 版のマージを取り消して main にプッシュ）。
2. `sudo docker compose down && sudo docker tag multi-hardcore:paper multi-hardcore:latest && sudo docker compose up -d --no-build`（すぐ戻すとき）、または `deploy.sh`（Paper 版をビルドし直す）。
3. Fabric 版で書いた `plugins/MultiHardcoreDeathInfo/*.yml` は Paper 版でもそのまま読めます。Fabric 版が作った `data/mods`, `data/recordings`, `data/.fabric` は Paper 版では使われません（消してもかまいません）。
4. Paper 版はワールド全体の設定を切り替え前に残したファイル（`world/dimensions/minecraft/overworld/data/minecraft/`）から読むので、Fabric 版の間に変わった天気・予定・ゲームルールは切り替え前の状態に戻ります（シード、ブロックとプレイヤーのデータはそのままです。ゲームルールはデータパックが起動時にかけ直します）。

### 新しいサーバーの準備（Ubuntu 24.04）

1. サーバーで鍵を作り（`ssh-keygen -t ed25519 -f ~/.ssh/github-deploy -N ""`）、公開鍵を GitHub のリポジトリの Settings → Deploy keys に読み取り専用で登録します。
2. クローンして初期設定をします。Docker、ファイアウォール（25565/tcp と 19132/tcp・udp を開ける）、SSH の鍵認証のみ化、自動セキュリティ更新（必要なら 05:00 に再起動）、スワップ、6時間ごとのバックアップ（`/var/backups/multi-hardcore`、7日保存、合計20GBまで）を設定します。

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

実際のサーバーをボットで動かして確かめます。本番とは別のフォルダを作り、ポート 25567 で動かすので、本番には影響しません（25567 が使用中なら、`setup.js` の前に `$env:MC_TEST_PORT = "25568"` とします）。ボットを接続できるよう、ViaFabric・ViaVersion・ViaBackwards をテスト用サーバーにだけ入れます（`tests/test-mods.lock`）。

```
cd tests
npm ci
node setup.js <空のテスト用フォルダ>
node e2e.js <テスト用フォルダ>
node setup.js <別の空のテスト用フォルダ>
node enderchest-test.js <そのフォルダ>
node setup.js <別の空のテスト用フォルダ>
node keep-chunks-test.js <そのフォルダ>
node respawn-test.js <別の空フォルダで作ったもの>
node reset-world-test.js <空の一時フォルダ>
```

先に復元手順の 3 と 4 を済ませておいてください。実際のゲーム画面でのボタン操作と、リプレイの見た目は、ボットでは確認できません。
