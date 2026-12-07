# 死亡リプレイ PoC（Fabric + ServerReplay + Flashback）

本番とは別のテスト鯖を手元PCに作り、「記録 → 死亡 → Flashbackで開く → 30秒の動画を書き出す」が通るか、容量と書き出し時間がどれくらいかを確かめます。本番サーバーには何もしません。

## 準備

- Java 25 以降（本番と同じ Temurin 25 で可）
- クライアント: 公式ランチャーでバニラ 26.3 を一度起動してから、次を実行する（Fabric Loader 26.3 のプロファイルを作り、Fabric API と [Flashback](https://modrinth.com/mod/flashback) を `mods` に入れる）

```powershell
powershell -ExecutionPolicy Bypass -File poc\fabric-replay\client-setup.ps1
```

## テスト鯖を作る

```powershell
powershell -ExecutionPolicy Bypass -File poc\fabric-replay\setup.ps1
poc\fabric-replay\server\start.bat
```

Fabric サーバーと Fabric API / Fabric Language Kotlin / ServerReplay の 26.3 対応の最新版を取ってきて（SHA-512 を確認）、ポート 25567 で起動します。ServerReplay はログインした全員を Flashback 形式で自動記録します（`server-replay-config.json`）。`server/` は Git に入りません。

## 試すこと

1. `localhost:25567` に入り、数分遊んでから死ぬ（ハードコアなのでスペクテイターになる）
2. 5秒ほど待ってから、サーバーのコンソールで `replay stop players <自分の名前>` を実行して保存する
3. `server/recordings/players/<名前>/` にできたファイルを、クライアントの Flashback の replay フォルダ（`.minecraft/flashback/replays`）にコピーして開く
4. 死亡の30秒前〜5秒後を、720p・30fps で書き出す

## 測って教えてほしいこと

- 記録ファイルの大きさと、遊んだ時間
- 35秒の書き出しにかかった時間と、mp4 の大きさ（Discord の上限 10MB に収まるか）
- 見た目の問題（自分のキャラが映るか、死亡の瞬間・スペクテイター化がどう見えるか）
