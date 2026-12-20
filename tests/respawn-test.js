// 死亡リプレイに書くリス地点（動画の昇天カットの出発点）のテスト。setup.js で作ったテスト用サーバーで動かす。Usage: node respawn-test.js <serverDir>
const { spawn } = require('child_process');
const path = require('path');
const fs = require('fs');
const mc = require('minecraft-protocol');
const serverDir = path.resolve(process.argv[2]);
const clipsFile = path.join(serverDir, 'recordings', 'deaths', 'death-clips.json');
const port = Number(fs.readFileSync(path.join(serverDir, 'server.properties'), 'latin1').match(/^server-port=(\d+)/m)?.[1] || 25567);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const results = [];
const check = (name, ok, extra = '') => { results.push(ok); console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} ${extra}`); };
const plain = s => s.replace(/\x1b\[[0-9;]*m/g, '');

let srv, log = '';
async function until(what, test, ms = 120000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(100)) { const r = test(); if (r) return r; }
  throw new Error('timeout: ' + what);
}
// 起動ごとに「Done」と MOD の準備の両方を待つ
const ready = from => until('server start', () => /Done \([\d.,]+s\)! For help/.test(log.slice(from)) && /Multi Hardcore: world \S+ is ready/.test(plain(log.slice(from))), 300000);
async function cmd(c, wait = 800) {
  const start = log.length; srv.stdin.write(c + '\n'); await sleep(wait);
  return plain(log.slice(start));
}
async function join(username) {
  for (let i = 0; ; i++) {
    try { return await joinOnce(username); } catch (e) {
      if (i >= 2 || !/login timeout/.test(e.message)) throw e;
      await sleep(2000);
    }
  }
}
function joinOnce(username) {
  return new Promise((resolve, reject) => {
    const c = mc.createClient({ host: '127.0.0.1', port, username, version: '1.21.11', auth: 'offline' });
    const timer = setTimeout(() => { c.end(); reject(new Error('login timeout')); }, 20000);
    c.on('position', p => c.write('teleport_confirm', { teleportId: p.teleportId }));
    c.on('ping', p => c.write('pong', { id: p.id }));
    // player_loaded を送らないと、サーバーはブロックの操作を受け付けない
    c.once('login', () => { clearTimeout(timer); c.write('player_loaded', {}); setTimeout(() => resolve(c), 1000); });
    c.once('error', reject); c.once('kicked', r => reject(new Error('kicked ' + JSON.stringify(r))));
  });
}
// 初期スポーンから 100 ブロック離れたところ（「近く」の 32 ブロックの外）にベッドを置いて使う
async function useBed(bot, bed) {
  const [x, y, z] = bed;
  await cmd(`tp BotA ${x + 0.5} ${y} ${z + 1.5} 180 60`, 3000);
  await cmd(`fill ${x - 2} ${y - 1} ${z - 3} ${x + 2} ${y - 1} ${z + 3} minecraft:stone`);
  await cmd(`setblock ${x} ${y} ${z} minecraft:white_bed[part=foot,facing=north]`, 200);
  await cmd(`setblock ${x} ${y} ${z - 1} minecraft:white_bed[part=head,facing=north]`, 500);
  bot.write('position_look', { x: x + 0.5, y, z: z + 1.5, yaw: 180, pitch: 60, flags: { onGround: true, hasHorizontalCollision: false } });
  await sleep(300);
  bot.write('block_place', { hand: 0, location: { x, y, z }, direction: 1, cursorX: 0.5, cursorY: 0.5, cursorZ: 0.5, insideBlock: false, worldBorderHit: false, sequence: 1 });
  await sleep(1500);
  return cmd('data get entity BotA respawn');
}
const breakBed = ([x, y, z]) => cmd(`fill ${x} ${y} ${z - 1} ${x} ${y} ${z} minecraft:air`, 1500);
const clips = () => { try { return JSON.parse(fs.readFileSync(clipsFile, 'utf8')); } catch { return []; } };
async function die() {
  const before = clips().length;
  await cmd('kill BotA', 100);
  return until('death clip', () => clips().length > before && clips().at(-1));
}
async function nextWorld(bot) {
  bot.write('client_command', { actionId: 0 }); await sleep(1500);
  const from = log.length;
  bot.write('chat_command', { command: 'nextworld' });
  await ready(from); await sleep(6000);
}
const at = (entry, pos) => !!entry.respawn && ['x', 'y', 'z'].every((k, i) => entry.respawn[k] === pos[i]);

(async () => {
  srv = spawn('cmd.exe', ['/c', path.join(serverDir, 'start.bat')], { cwd: serverDir });
  const onData = d => { const s = d.toString(); log += s; if (/Press any key/.test(s)) srv.stdin.write('\n'); };
  srv.stdout.on('data', onData); srv.stderr.on('data', onData);
  await ready(0); await sleep(6000);

  const bed = [100, -60, 100], head = [100, -60, 99];
  let bot = await join('BotA');
  await sleep(3000);
  let respawn = await useBed(bot, bed);
  check('the bed sets the respawn point', /100, -60, 99/.test(respawn), respawn.trim().slice(-200));
  let entry = await die();
  check('bed still there: the bed', at(entry, head) && Number.isFinite(entry.secondsFromStartToRespawnVisit), JSON.stringify(entry));
  await nextWorld(bot);

  bot = await join('BotA');
  await sleep(3000);
  await useBed(bot, bed); await breakBed(bed); await sleep(3000);
  entry = await die();
  check('bed picked up: the world spawn', !at(entry, head) && Math.hypot(entry.respawn.x, entry.respawn.z) < 32, JSON.stringify(entry.respawn));
  check('bed picked up: the time near the world spawn', entry.secondsFromStartToRespawnVisit <= entry.secondsFromStartToDeath - 5, `${entry.secondsFromStartToRespawnVisit} of ${entry.secondsFromStartToDeath}`);
  await nextWorld(bot);

  // 録画の途中でベッドの近くに入り直すと、新しい録画に初期スポーンは映っていない
  bot = await join('BotA');
  await sleep(3000);
  await useBed(bot, bed); bot.end(); await sleep(3000);
  bot = await join('BotA');
  await breakBed(bed); await sleep(2000);
  entry = await die();
  check('world spawn not recorded: the old bed spot', at(entry, head) && Number.isFinite(entry.secondsFromStartToRespawnVisit), JSON.stringify(entry.respawn));
  check('no mod errors', !/\[(Server thread|MultiHardcore-[a-z]+)\/ERROR\]|Could not (read|save)/.test(plain(log)));
  bot.end(); await sleep(500);
  srv.stdin.write('stop\n');
  await new Promise(r => srv.on('exit', r));
  console.log(`${results.filter(Boolean).length}/${results.length} passed`);
  process.exit(results.every(Boolean) ? 0 : 1);
})().catch(e => { console.error(e, plain(log).slice(-3000)); srv?.stdin.write('stop\n'); setTimeout(() => process.exit(1), 10000); });
