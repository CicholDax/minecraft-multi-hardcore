// 死亡リプレイの自動書き出し・自動投稿（この PC で常駐する）。
// 5 分ごとにサーバーの death-clips.json を SSH で読み、まだ投稿していない死亡クリップがあれば、
// 録画を取ってきて Minecraft（Flashback + deathclip-renderer MOD）で動画にし、Discord のウェブフックに投稿する。
// サーバーには読み取り（sudo cat）しかしない。
//
// 使い方: node deathclip.js            常駐（5 分ごと）
//         node deathclip.js --once     1 回だけ確認して終わる
//         node deathclip.js --render <録画.zip> <プレイヤーUUID> <死亡までの秒数> [出力.mp4] [--ascent x,y,z,秒]
//             投稿せずに書き出しだけ試す（--ascent: リス地点 x,y,z と、録画の何秒目の町を映すかを指定して昇天カットも付ける）
//         node deathclip.js --test-post <動画.mp4>   テストとしてウェブフックに投稿する
'use strict';
const fs = require('fs');
const path = require('path');
const os = require('os');
const { spawn, execFileSync } = require('child_process');

// 設定・状態・ログ・作業ファイルの置き場所（リポジトリの外。ウェブフックの URL もここにだけ置く）。
// AppData の下にしないのは、ストア版のアプリから入れると AppData への書き込みが別の場所に振り替えられ、
// タスクスケジューラから起動したときに見えなくなるため
const HOME = process.env.DEATHCLIP_HOME || path.join(os.homedir(), '.deathclip-renderer');
const CONFIG_FILE = path.join(HOME, 'config.json');
const STATE_FILE = path.join(HOME, 'state.json');
const LOG_FILE = path.join(HOME, 'watcher.log');
const LOCK_FILE = path.join(HOME, 'watcher.lock');
const WORK_DIR = path.join(HOME, 'work');
const GAME_DIR = path.join(HOME, 'game');

// 書き出しの設定：死ぬ 30 秒前から 5 秒後まで、1280x720 30fps
const BEFORE_SECONDS = 30;
const AFTER_SECONDS = 5;
// 続けて付ける昇天→潜行カット（リス地点のまわりを回りながら上空へ昇り、そのまま地下を抜けて奈落まで潜る）の長さ
const ASCENT_SECONDS = 14;
// 書き出すときの描画距離（チャンク）。録画に入っている地形はサーバーの view-distance（10）の範囲だけなので、
// 横には広がらないが、上下の見える距離（霧の位置）が伸びる
const RENDER_DISTANCE = 20;
// Discord（ブーストなし）に添付できる大きさ。少し余裕を持たせる
const MAX_BYTES = 9.5 * 1024 * 1024;
// 音声（AAC）の分としてビットレートから引く量
const AUDIO_BITS = 160000;
// 1 本の書き出しで Minecraft を待つ最長時間
const RENDER_TIMEOUT_MS = 25 * 60 * 1000;
// 失敗したクリップを諦めるまでの回数
const MAX_ATTEMPTS = 3;
// 手元の録画・動画を残す日数
const KEEP_DAYS = 7;

const DEFAULTS = {
  // 本番サーバー（読み取りのみ）
  sshHost: 'ubuntu@129.225.155.97',
  sshKey: 'C:\\work\\oci-ssh\\mc-server.key',
  remoteRecordings: '/opt/multi-hardcore/data/recordings',
  remoteHistory: '/opt/multi-hardcore/data/plugins/MultiHardcoreDeathInfo/history.yml',
  // 公式ランチャーのフォルダ（Minecraft 本体・ライブラリ・アセット・Flashback をここから使う）
  minecraftDir: path.join(process.env.APPDATA || '', '.minecraft'),
  version: 'fabric-loader-0.20.1-26.3',
  javaPath: 'C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.4.7-hotspot\\bin\\javaw.exe',
  memory: '4G',
  intervalMinutes: 5,
  webhookUrl: '',
};

function loadConfig() {
  // PowerShell が付ける BOM は取り除いて読む
  const saved = fs.existsSync(CONFIG_FILE) ? JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8').replace(/^﻿/, '')) : {};
  return { ...DEFAULTS, ...saved };
}

// ---------- ログ（ウェブフックの URL は書かない） ----------
function log(...args) {
  const line = `[${new Date().toISOString()}] ${args.join(' ')}`;
  console.log(line);
  try {
    fs.mkdirSync(HOME, { recursive: true });
    // 大きくなりすぎたら古いログを 1 つだけ残す
    if (fs.existsSync(LOG_FILE) && fs.statSync(LOG_FILE).size > 5 * 1024 * 1024) fs.renameSync(LOG_FILE, LOG_FILE + '.old');
    fs.appendFileSync(LOG_FILE, line + '\n');
  } catch {}
}

// ---------- 状態（どのクリップを処理したか） ----------
function loadState() {
  try { return JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')); } catch { return { clips: {} }; }
}
function saveState(state) {
  fs.mkdirSync(HOME, { recursive: true });
  fs.writeFileSync(STATE_FILE + '.tmp', JSON.stringify(state, null, 2));
  fs.renameSync(STATE_FILE + '.tmp', STATE_FILE);
}

// ---------- サーバーからの読み取り ----------
function sshArgs(config) {
  return ['-i', config.sshKey, '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=15', '-o', 'StrictHostKeyChecking=accept-new', config.sshHost];
}
// サーバー上のファイルを sudo cat で読む（data/ は root のものなので sudo が要る）
function remoteRead(config, remotePath) {
  if (!/^[\w\-./]+$/.test(remotePath)) throw new Error('unexpected remote path ' + remotePath);
  return execFileSync('ssh', [...sshArgs(config), `sudo cat '${remotePath}'`], { maxBuffer: 1024 * 1024 * 1024, windowsHide: true });
}
// サーバー上のファイルを手元に保存する（途中で切れたら消す）
function remoteDownload(config, remotePath, localPath) {
  if (!/^[\w\-./]+$/.test(remotePath)) throw new Error('unexpected remote path ' + remotePath);
  return new Promise((resolve, reject) => {
    fs.mkdirSync(path.dirname(localPath), { recursive: true });
    const tmp = localPath + '.part';
    const out = fs.createWriteStream(tmp);
    const p = spawn('ssh', [...sshArgs(config), `sudo cat '${remotePath}'`], { windowsHide: true });
    let err = '';
    p.stdout.pipe(out);
    p.stderr.on('data', d => { err += d; });
    p.on('error', reject);
    p.on('close', code => out.close(() => {
      if (code === 0) { fs.renameSync(tmp, localPath); resolve(); } else { fs.rmSync(tmp, { force: true }); reject(new Error(`ssh exited ${code}: ${err.trim()}`)); }
    }));
  });
}

// ---------- Minecraft が動いているか ----------
// ユーザーが遊んでいる（または別の書き出しが動いている）ときは起動しない
function minecraftRunning() {
  try {
    const out = execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
      "Get-CimInstance Win32_Process -Filter \"Name='javaw.exe' OR Name='java.exe' OR Name='Minecraft.exe' OR Name='MinecraftLauncher.exe'\" | ForEach-Object { $_.Name + ' ' + $_.CommandLine }"],
      { encoding: 'utf8', windowsHide: true });
    return out.split(/\r?\n/).some(l => /minecraft|knot|fabric/i.test(l) && !/fabric-server|server\.jar|nogui/i.test(l));
  } catch { return false; }
}

// ---------- Minecraft の起動（公式ランチャーと同じ材料を使い、オフラインで起動する） ----------
// リプレイを見るだけなのでログインは要らない
function readVersion(mcDir, id) {
  const v = JSON.parse(fs.readFileSync(path.join(mcDir, 'versions', id, id + '.json'), 'utf8'));
  if (!v.inheritsFrom) return v;
  const parent = readVersion(mcDir, v.inheritsFrom);
  return {
    ...parent, ...v,
    // 子（Fabric）のライブラリを先に置き、同じものは子を優先する
    libraries: [...v.libraries, ...parent.libraries],
    arguments: {
      game: [...(parent.arguments?.game || []), ...(v.arguments?.game || [])],
      jvm: [...(parent.arguments?.jvm || []), ...(v.arguments?.jvm || [])],
    },
    jar: parent.jar || v.inheritsFrom,
  };
}
// ライブラリなどの rules がこの PC（Windows x64）で有効か
function allowed(rules) {
  if (!rules) return true;
  let ok = false;
  for (const r of rules) {
    let match = true;
    if (r.os) {
      if (r.os.name && r.os.name !== 'windows') match = false;
      if (r.os.arch && r.os.arch !== 'x86_64' && r.os.arch !== 'x64') match = false;
    }
    if (r.features) match = false;
    if (match) ok = r.action === 'allow';
  }
  return ok;
}
function libraryPath(lib) {
  if (lib.downloads?.artifact?.path) return lib.downloads.artifact.path;
  const [group, artifact, version, classifier] = lib.name.split(':');
  return `${group.replace(/\./g, '/')}/${artifact}/${version}/${artifact}-${version}${classifier ? '-' + classifier : ''}.jar`;
}
function buildLaunch(config, jobFile) {
  const mc = config.minecraftDir;
  const v = readVersion(mc, config.version);
  const seen = new Set();
  const cp = [];
  for (const lib of v.libraries) {
    if (!allowed(lib.rules)) continue;
    const parts = lib.name.split(':');
    const key = parts[0] + ':' + parts[1] + (parts[3] ? ':' + parts[3] : '');
    if (seen.has(key)) continue;
    seen.add(key);
    const file = path.join(mc, 'libraries', libraryPath(lib));
    if (fs.existsSync(file)) cp.push(file);
  }
  cp.push(path.join(mc, 'versions', v.jar, v.jar + '.jar'));
  const natives = path.join(HOME, 'natives');
  const vars = {
    auth_player_name: 'DeathClip', version_name: config.version, game_directory: GAME_DIR,
    assets_root: path.join(mc, 'assets'), assets_index_name: v.assetIndex?.id || v.assets,
    auth_uuid: '00000000000000000000000000000000', auth_access_token: '0', clientid: '0', auth_xuid: '0',
    version_type: 'release', user_type: 'msa', natives_directory: natives,
    launcher_name: 'deathclip-renderer', launcher_version: '1.0', classpath: cp.join(';'),
    library_directory: path.join(mc, 'libraries'), classpath_separator: ';',
  };
  const expand = list => {
    const out = [];
    for (const a of list) {
      if (typeof a === 'string') { out.push(a); continue; }
      if (!allowed(a.rules)) continue;
      out.push(...(Array.isArray(a.value) ? a.value : [a.value]));
    }
    return out.map(s => s.replace(/\$\{(\w+)\}/g, (m, k) => (k in vars ? vars[k] : m)));
  };
  const jvm = [`-Xmx${config.memory}`, `-Ddeathclip.job=${jobFile}`, ...expand(v.arguments.jvm)];
  const game = [...expand(v.arguments.game), '--width', '854', '--height', '480'];
  return { java: config.javaPath, args: [...jvm, v.mainClass, ...game] };
}
// 書き出し用のゲームフォルダ（普段遊ぶ .minecraft とは分ける）を整える
function prepareGameDir(config) {
  const mods = path.join(GAME_DIR, 'mods');
  fs.mkdirSync(mods, { recursive: true });
  const options = path.join(GAME_DIR, 'options.txt');
  if (!fs.existsSync(options)) {
    // 最初の案内画面を出さない・音楽なし・フォーカスが外れても止めない
    fs.writeFileSync(options, ['onboardAccessibility:false', 'pauseOnLostFocus:false', 'soundCategory_music:0.0',
      `renderDistance:${RENDER_DISTANCE}`, 'simulationDistance:12', 'fullscreen:false', 'tutorialStep:none', 'joinedFirstServer:true',
      'skipMultiplayerWarning:true', 'lang:ja_jp'].join('\n') + '\n');
  } else {
    // 描画距離は毎回そろえる（昇天→潜行カットの高さ・深さはこれで決まる）
    const text = fs.readFileSync(options, 'utf8');
    const fixed = /^renderDistance:/m.test(text) ? text.replace(/^renderDistance:.*$/m, `renderDistance:${RENDER_DISTANCE}`) : text + `renderDistance:${RENDER_DISTANCE}\n`;
    if (fixed !== text) fs.writeFileSync(options, fixed);
  }
  if (!fs.readdirSync(mods).some(f => /^deathclip-renderer/.test(f))) throw new Error('deathclip-renderer の MOD が ' + mods + ' にありません（install.ps1 を実行してください）');
  if (!fs.readdirSync(mods).some(f => /^Flashback-/i.test(f))) throw new Error('Flashback が ' + mods + ' にありません（install.ps1 を実行してください）');
}

// 1 本書き出す。結果（{ok, output, bytes} または {ok:false, error}）を返す
async function render(config, { replay, target, deathSeconds, output, bitrate, ascent }) {
  prepareGameDir(config);
  const deathTick = Math.round(deathSeconds * 20);
  const job = {
    replay, output, result: output + '.result.json', target,
    startTick: Math.max(0, deathTick - BEFORE_SECONDS * 20), endTick: deathTick + AFTER_SECONDS * 20, deathTick,
    width: 1280, height: 720, fps: 30, bitrate, audio: true,
  };
  if (ascent) {
    // リス地点の近くにいた時刻が、カットの真ん中に来るようにする
    job.ascent = {
      startTick: Math.max(0, Math.round(ascent.seconds * 20) - (ASCENT_SECONDS * 20) / 2), ticks: ASCENT_SECONDS * 20,
      x: ascent.x, y: ascent.y, z: ascent.z,
    };
  }
  const jobFile = output + '.job.json';
  fs.mkdirSync(path.dirname(output), { recursive: true });
  fs.rmSync(job.result, { force: true });
  fs.writeFileSync(jobFile, JSON.stringify(job, null, 2));
  const { java, args } = buildLaunch(config, jobFile);
  log(`Rendering ${path.basename(replay)} ticks ${job.startTick}-${job.endTick}${job.ascent ? ` + ascent at ${job.ascent.x},${job.ascent.y},${job.ascent.z} tick ${job.ascent.startTick}` : ''} at ${Math.round(bitrate / 1000)} kbps`);
  const gameLog = fs.openSync(path.join(WORK_DIR, 'minecraft-last.log'), 'w');
  const p = spawn(java, args, { cwd: GAME_DIR, stdio: ['ignore', gameLog, gameLog], windowsHide: false });
  const code = await new Promise(resolve => {
    const timer = setTimeout(() => { log('Minecraft took too long: stopping it'); p.kill(); }, RENDER_TIMEOUT_MS);
    p.on('exit', c => { clearTimeout(timer); resolve(c); });
    p.on('error', e => { clearTimeout(timer); log('Could not start Minecraft:', e.message); resolve(-1); });
  });
  fs.closeSync(gameLog);
  if (fs.existsSync(job.result)) return JSON.parse(fs.readFileSync(job.result, 'utf8'));
  return { ok: false, error: `Minecraft exited (${code}) without a result; see ${path.join(WORK_DIR, 'minecraft-last.log')}` };
}

// 動画の長さとサイズ上限から、収まるビットレートを決める
function bitrateFor(seconds, maxBytes) {
  return Math.max(400000, Math.min(4000000, Math.floor((maxBytes * 8 * 0.92) / seconds - AUDIO_BITS)));
}

// 昇天カットの材料（サーバーが書いたリス地点と、録画の中でリス地点の近くにいた時刻）。なければ付けない
function ascentFor(entry) {
  const r = entry.respawn;
  if (!r || !Number.isFinite(entry.secondsFromStartToRespawnVisit)) return null;
  return { x: r.x, y: r.y, z: r.z, seconds: entry.secondsFromStartToRespawnVisit };
}

// ---------- 投稿文 ----------
// 死因の文を Minecraft の日本語訳で組み立てる（無理なら英語のまま）
let jaLang = null;
function loadJapanese(config) {
  if (jaLang) return jaLang;
  try {
    const v = readVersion(config.minecraftDir, config.version);
    const index = JSON.parse(fs.readFileSync(path.join(config.minecraftDir, 'assets', 'indexes', (v.assetIndex?.id || v.assets) + '.json'), 'utf8'));
    const hash = index.objects['minecraft/lang/ja_jp.json'].hash;
    jaLang = JSON.parse(fs.readFileSync(path.join(config.minecraftDir, 'assets', 'objects', hash.slice(0, 2), hash), 'utf8'));
  } catch { jaLang = {}; }
  return jaLang;
}
function componentText(c, lang) {
  if (typeof c === 'string') return c;
  if (Array.isArray(c)) return c.map(x => componentText(x, lang)).join('');
  let s = '';
  if (c.translate) {
    const args = (c.with || []).map(x => componentText(x, lang));
    let i = 0;
    const fmt = lang[c.translate] ?? c.fallback ?? c.translate;
    s = fmt.replace(/%(?:(\d+)\$)?s/g, (m, n) => (n ? args[n - 1] : args[i++]) ?? '');
  } else if (c.text !== undefined) s = String(c.text);
  if (c.extra) s += c.extra.map(x => componentText(x, lang)).join('');
  return s;
}
// history.yml から、その世界の記録（死亡メッセージ・生存日数・プレイ時間）を取り出す
function worldRecord(historyYml, worldNumber) {
  const m = historyYml.match(new RegExp(`\\n  '${worldNumber}':\\n((?:    .*\\n?|      .*\\n?)+)`));
  if (!m) return null;
  const block = m[1];
  const msg = block.match(/    message: '([\s\S]*?)'\n    \w/);
  return {
    message: msg ? msg[1].replace(/\n\s+/g, ' ').replace(/''/g, "'") : null,
    days: Number(block.match(/    days: (\d+)/)?.[1]),
    seconds: Number(block.match(/    seconds: (\d+)/)?.[1]),
  };
}
function postText(config, entry, record) {
  const lang = loadJapanese(config);
  let cause = entry.cause;
  if (record?.message) {
    try { cause = componentText(JSON.parse(record.message), lang); } catch {}
  }
  const lines = [`💀 **${entry.player}** がワールドを破壊しました`, `> ${cause}`];
  if (record && Number.isFinite(record.days)) {
    const h = Math.floor(record.seconds / 3600), m = Math.floor((record.seconds % 3600) / 60);
    lines.push(`第${entry.worldNumber}世界　${record.days}日生存（プレイ時間 ${h}時間${m}分）`);
  } else if (entry.worldNumber) {
    lines.push(`第${entry.worldNumber}世界`);
  }
  return lines.join('\n');
}

// ---------- Discord への投稿 ----------
async function postToDiscord(config, content, videoFile) {
  if (!/^https:\/\/(discord|discordapp)\.com\/api\/webhooks\//.test(config.webhookUrl || '')) throw new Error('webhookUrl が設定されていません（install.ps1 で設定します）');
  const form = new FormData();
  form.append('payload_json', JSON.stringify({ content, allowed_mentions: { parse: [] } }));
  form.append('files[0]', new Blob([fs.readFileSync(videoFile)], { type: 'video/mp4' }), path.basename(videoFile));
  for (let i = 0; ; i++) {
    const res = await fetch(config.webhookUrl + '?wait=true', { method: 'POST', body: form });
    if (res.ok) return;
    const body = await res.text();
    // 混んでいるときは待ってやり直す
    if (res.status === 429 && i < 3) {
      const wait = (Number(JSON.parse(body || '{}').retry_after) || 5) * 1000;
      await new Promise(r => setTimeout(r, wait));
      continue;
    }
    throw new Error(`Discord returned ${res.status}: ${body.slice(0, 300)}`);
  }
}

// ---------- 1 回分の確認 ----------
async function checkOnce() {
  const config = loadConfig();
  const state = loadState();
  cleanup();
  let clips;
  try {
    clips = JSON.parse(remoteRead(config, `${config.remoteRecordings}/deaths/death-clips.json`).toString('utf8') || '[]');
  } catch (e) {
    if (/No such file/.test(String(e.stderr || e.message))) return; // まだ誰も死んでいない
    log('Could not read death-clips.json:', String(e.stderr || e.message).trim());
    return;
  }
  // 死んだ本人の録画だけを動画にする（近くにいた人の録画は使わない）
  const todo = clips.filter(c => c.recordedPlayer === c.player && !(state.clips[c.file]?.done));
  if (todo.length === 0) return;
  if (minecraftRunning()) {
    log(`${todo.length} clip(s) waiting, but Minecraft is running: trying again later`);
    return;
  }
  let history = '';
  try { history = remoteRead(config, config.remoteHistory).toString('utf8'); } catch {}
  for (const entry of todo) {
    const s = state.clips[entry.file] || (state.clips[entry.file] = { attempts: 0 });
    s.attempts++;
    saveState(state);
    try {
      const local = path.join(WORK_DIR, entry.file.replace(/[\\/]/g, '_'));
      if (!fs.existsSync(local)) {
        log(`Downloading ${entry.file} (${Math.round((entry.bytes || 0) / 1024)} KB)`);
        await remoteDownload(config, `${config.remoteRecordings}/${entry.file}`, local);
      }
      const video = local.replace(/\.zip$/, '.mp4');
      const ascent = ascentFor(entry);
      const seconds = Math.min(BEFORE_SECONDS, entry.secondsFromStartToDeath) + AFTER_SECONDS + (ascent ? ASCENT_SECONDS : 0);
      let bitrate = bitrateFor(seconds, MAX_BYTES);
      let result = await render(config, { replay: local, target: entry.uuid, deathSeconds: entry.secondsFromStartToDeath, output: video, bitrate, ascent });
      // 上限を超えたら、ビットレートを下げてもう一度
      if (result.ok && result.bytes > MAX_BYTES) {
        bitrate = Math.floor(bitrate * (MAX_BYTES / result.bytes) * 0.85);
        log(`Video is ${result.bytes} bytes: rendering again at a lower bitrate`);
        result = await render(config, { replay: local, target: entry.uuid, deathSeconds: entry.secondsFromStartToDeath, output: video, bitrate, ascent });
      }
      if (!result.ok) throw new Error(result.error);
      if (result.bytes > MAX_BYTES) throw new Error(`video is still too large (${result.bytes} bytes)`);
      await postToDiscord(config, postText(config, entry, worldRecord(history, entry.worldNumber)), video);
      s.done = true; s.posted = new Date().toISOString(); delete s.error;
      log(`Posted ${entry.player}'s death (${entry.file})`);
    } catch (e) {
      s.error = e.message;
      log(`Failed on ${entry.file} (attempt ${s.attempts}):`, e.message);
      if (s.attempts >= MAX_ATTEMPTS) { s.done = true; s.gaveUp = true; log(`Giving up on ${entry.file}`); }
    }
    saveState(state);
  }
}

// 古い録画・動画を消す
function cleanup() {
  if (!fs.existsSync(WORK_DIR)) return;
  const limit = Date.now() - KEEP_DAYS * 86400000;
  for (const f of fs.readdirSync(WORK_DIR)) {
    const p = path.join(WORK_DIR, f);
    try { if (fs.statSync(p).mtimeMs < limit) fs.rmSync(p, { recursive: true, force: true }); } catch {}
  }
}

// 二重に起動しない（前のプロセスが残っていなければロックを取り直す）
function takeLock() {
  fs.mkdirSync(HOME, { recursive: true });
  try {
    const pid = Number(fs.readFileSync(LOCK_FILE, 'utf8'));
    if (pid && pid !== process.pid) { process.kill(pid, 0); return false; }
  } catch {}
  fs.writeFileSync(LOCK_FILE, String(process.pid));
  return true;
}

async function main() {
  const [mode, ...rest] = process.argv.slice(2);
  fs.mkdirSync(WORK_DIR, { recursive: true });
  if (mode === '--render') {
    const ai = rest.indexOf('--ascent');
    let ascent = null;
    if (ai >= 0) {
      const [x, y, z, sec] = rest.splice(ai, 2)[1].split(',').map(Number);
      ascent = { x, y, z, seconds: sec };
    }
    const [replay, target, deathSeconds, output] = rest;
    const out = path.resolve(output || replay.replace(/\.zip$/, '') + '.mp4');
    const seconds = Math.min(BEFORE_SECONDS, Number(deathSeconds)) + AFTER_SECONDS + (ascent ? ASCENT_SECONDS : 0);
    const result = await render(loadConfig(), { replay: path.resolve(replay), target, deathSeconds: Number(deathSeconds), output: out, bitrate: bitrateFor(seconds, MAX_BYTES), ascent });
    console.log(JSON.stringify(result));
    process.exit(result.ok ? 0 : 1);
  }
  if (mode === '--test-post') {
    await postToDiscord(loadConfig(), '🧪 テスト投稿です（死亡リプレイの自動投稿の動作確認）', path.resolve(rest[0]));
    console.log('posted');
    return;
  }
  if (!takeLock()) { console.log('already running'); return; }
  if (mode === '--once') { await checkOnce(); return; }
  log('Watcher started');
  const loop = async () => {
    try { await checkOnce(); } catch (e) { log('Unexpected error:', e.stack || e.message); }
    let minutes = DEFAULTS.intervalMinutes;
    try { minutes = loadConfig().intervalMinutes; } catch {}
    setTimeout(loop, minutes * 60000);
  };
  loop();
}

main().catch(e => { log('Fatal:', e.stack || e.message); process.exit(1); });
