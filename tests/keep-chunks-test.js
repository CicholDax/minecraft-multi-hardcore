// ログアウト地点とスポーン地点を読み込んだままにする機能のテスト。setup.js で作ったテスト用サーバーで動かす。Usage: node keep-chunks-test.js <serverDir>
const { spawn } = require('child_process');
const path = require('path');
const fs = require('fs');
const mc = require('minecraft-protocol');
const serverDir = path.resolve(process.argv[2]);
const saveFile = path.join(serverDir, 'plugins', 'MultiHardcoreDeathInfo', 'loaded-chunks.yml');
// The test server port comes from its server.properties (setup.js uses 25567)
const port = Number(fs.readFileSync(path.join(serverDir, 'server.properties'), 'latin1').match(/^server-port=(\d+)/m)?.[1] || 25567);
// Errors logged by the server thread or our own threads (other mods' worker warnings are ignored)
const modErrors = s => /\[(Server thread|MultiHardcore-[a-z]+)\/ERROR\]|Exception in server tick loop|Could not (read|save)/.test(s);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const results = [];
const check = (name, ok, extra = '') => { results.push(ok); console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} ${extra}`); };
const plain = s => s.replace(/\x1b\[[0-9;]*m/g, '');

let srv, log = ''; const msgs = [];
function startServer() {
  return new Promise((resolve, reject) => {
    log = '';
    srv = spawn('cmd.exe', ['/c', path.join(serverDir, 'start.bat')], { cwd: serverDir });
    const onData = d => {
      const s = d.toString(); log += s;
      if (/Press any key/.test(s)) srv.stdin.write('\n');
      // The mod sets itself up right after "Done" (Fabric SERVER_STARTED): wait for it too
      if (/Done \([\d.,]+s\)! For help/.test(log) && /Multi Hardcore: world/.test(log)) resolve();
    };
    srv.stdout.on('data', onData); srv.stderr.on('data', onData);
    srv.on('exit', c => reject(new Error('server exited ' + c)));
  });
}
const stopServer = () => new Promise(r => { srv.removeAllListeners('exit'); srv.on('exit', r); srv.stdin.write('stop\n'); });
async function cmd(c, wait = 800) {
  const start = log.length; srv.stdin.write(c + '\n'); await sleep(wait);
  return plain(log.slice(start));
}
// Fabric sometimes leaves the very first connection after a start hanging: retry a stuck login
async function join(username) {
  for (let i = 0; ; i++) {
    try { return await joinOnce(username); } catch (e) {
      if (i >= 2 || !/login timeout/.test(e.message)) throw e;
      console.log("    [" + username + " retry] " + e.message); await sleep(2000);
    }
  }
}
function joinOnce(username) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => { c.end(); reject(new Error("login timeout")); }, 20000);
    const c = mc.createClient({ host: '127.0.0.1', port, username, version: '1.21.11', auth: 'offline' });
    const b = { quit: () => c.end(), run: command => c.write('chat_command', { command }), respawn: () => c.write('client_command', { actionId: 0 }), client: c };
    for (const n of ['system_chat', 'open_window', 'kick_disconnect']) c.on(n, p => msgs.push(n + ' ' + username + ' ' + JSON.stringify(p)));
    c.on('position', p => c.write('teleport_confirm', { teleportId: p.teleportId }));
    // Fabric API pings the client during configuration; without the answer the server drops the bot
    c.on('ping', p => c.write('pong', { id: p.id }));
    // player_loaded を送らないと、サーバーはブロックの操作を受け付けない
    c.once('login', () => { clearTimeout(timer); c.write('player_loaded', {}); setTimeout(() => resolve(b), 1000); });
    c.once('error', reject); c.once('kicked', r => reject(new Error('kicked ' + r)));
  });
}
// ブロックの判定（/execute if ...）は成功すると "Test passed" を返す
const isLoaded = async (x, z) => /Test passed/.test(await cmd(`execute if loaded ${x} -60 ${z}`, 1000));
const keeping = () => [...plain(log).matchAll(/Keeping (\d+) chunks loaded for (\d+) places/g)].map(m => [+m[1], +m[2]]).pop();
const saved = () => fs.existsSync(saveFile) ? fs.readFileSync(saveFile, 'utf8') : '';
// 平らなワールドの地面（草ブロック）は y=-61。小麦を植えて、すぐ育つようにランダムティックを速くする
const X = 2000, Z = 2000;
async function plantWheat() {
  await cmd(`setblock ${X + 1} -61 ${Z} minecraft:water`);
  await cmd(`setblock ${X} -61 ${Z} minecraft:farmland[moisture=7]`);
  await cmd(`setblock ${X} -60 ${Z} minecraft:wheat[age=0]`);
}
const grown = async () => /Test passed/.test(await cmd(`execute if block ${X} -60 ${Z} minecraft:wheat[age=7]`, 1000));

(async () => {
  await startServer();
  check('nothing kept loaded before anyone leaves', keeping() === undefined || keeping()[0] === 0, JSON.stringify(keeping()));
  await cmd('gamerule random_tick_speed 1000');

  // 遠くでログアウトする
  const a = await join('KeepA'); await sleep(2000);
  await cmd(`tp KeepA ${X} -60 ${Z + 3}`, 4000);
  a.quit(); await sleep(3000);
  check('logout spot and spawn kept loaded', JSON.stringify(keeping()) === '[34,2]', JSON.stringify(keeping()));
  check('saved with the player and spawn', /spawn:/.test(saved()) && /[0-9a-f-]{36}:/.test(saved()) && /until: \d+/.test(saved()));
  check('/forceload list is untouched', /No force loaded chunks/i.test(await cmd('forceload query')));
  await sleep(15000);
  check('logout spot is loaded with nobody online', await isLoaded(X, Z));
  check('spawn is loaded with nobody online', await isLoaded(0, 0));
  check('a place 5 chunks away is not loaded', !(await isLoaded(X + 80, Z)));
  await plantWheat(); await sleep(15000);
  check('wheat grows at the logout spot with nobody online', await grown());

  // 再起動しても続く
  await stopServer(); await sleep(1500);
  await startServer(); await sleep(3000);
  check('kept loaded again after a restart', JSON.stringify(keeping()) === '[34,2]', JSON.stringify(keeping()));
  check('logout spot loaded after a restart', await isLoaded(X, Z));
  await plantWheat(); await sleep(15000);
  check('wheat grows after a restart', await grown());

  // 本人がログインしたら、その人の分だけ外す
  const a2 = await join('KeepA'); await sleep(3000);
  check('own spot released on login, spawn kept', JSON.stringify(keeping()) === '[25,1]', JSON.stringify(keeping()));
  check('save file has only spawn', /spawn:/.test(saved()) && !/[0-9a-f-]{36}:/.test(saved()));
  a2.quit(); await sleep(2000);
  await stopServer(); await sleep(1500);

  // 期限が切れたら外す（期限を過去に書き換えて起動する）
  fs.writeFileSync(saveFile, saved().replace(/until: \d+/g, 'until: 1000'));
  await startServer(); await sleep(3000);
  check('expired places are dropped', !/spots:\s*\n\s+\S/.test(saved()) && !/until/.test(saved()), JSON.stringify(saved()));
  await sleep(10000);
  check('expired logout spot is no longer loaded', !(await isLoaded(X, Z)));

  // 前のワールドの記録は使わない
  await stopServer(); await sleep(1500);
  fs.writeFileSync(saveFile, `world: other-world\nspots:\n  spawn:\n    dimension: minecraft:overworld\n    x: 0\n    z: 0\n    radius: 2\n    until: ${Date.now() + 3600000}\n`);
  await startServer(); await sleep(3000);
  check('a record of another world is dropped', !/until/.test(saved()), JSON.stringify(saved()));
  check('no mod errors', !modErrors(log));
  await stopServer();

  console.log(`\n${results.filter(Boolean).length}/${results.length} passed`);
  process.exit(results.every(Boolean) ? 0 : 1);
})().catch(e => {
  console.error('ERROR', e); console.error(log.slice(-3000));
  try { srv.stdin.write('stop\n'); } catch {}
  setTimeout(() => { try { srv.kill(); } catch {} process.exit(2); }, 20000);
});
