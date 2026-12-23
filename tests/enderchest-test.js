// エンダーチェストの引き継ぎのテスト。setup.js で作ったテスト用サーバーで動かす。Usage: node enderchest-test.js <serverDir>
const { spawn } = require('child_process');
const path = require('path');
const fs = require('fs');
const mc = require('minecraft-protocol');
const serverDir = path.resolve(process.argv[2]);
const saveFile = path.join(serverDir, 'plugins', 'MultiHardcoreDeathInfo', 'enderchests.yml');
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
const placed = () => plain(log).match(/Placed an ender chest at (-?\d+) (-?\d+) (-?\d+)/)?.slice(1).map(Number);
const enderItems = async name => (await cmd(`data get entity ${name} EnderItems`)).split('\n').find(l => /has the following entity data/.test(l)) || '';
const isChest = async pos => /CHEST_OK/.test(await cmd(`execute if block ${pos.join(' ')} minecraft:ender_chest run say CHEST_OK`, 3000));
const nextWorld = async bot => {
  const offset = log.length;
  bot.run('nextworld');
  for (let i = 0; i < 90 && !/Done \([\d.,]+s\)! For help/.test(log.slice(offset)); i++) await sleep(1000);
  return /Done \([\d.,]+s\)! For help/.test(log.slice(offset));
};

(async () => {
  await startServer();
  check('mod loaded without errors', /Multi Hardcore: world/.test(log) && !modErrors(log));
  const first = placed();
  check('ender chest placed in the new world', !!first, JSON.stringify(first));
  const [x, y, z] = first;

  // スポーン保護が効く状態 (OPがいる) でも、OPでない人が開けるか
  await cmd('op Admin');
  const a = await join('BotA'); await sleep(3000);
  // 誰もいないとチャンクが読み込まれず確かめられないので、入ってから見る
  check('the block is an ender chest', await isChest(first));
  // 目印の廃墟: 床の下に隠した、煙の高く上がる焚き火（左右どちらかの隣）
  const has = async (dx, dy, dz, block) => /RUIN_OK/.test(await cmd(`execute if block ${x + dx} ${y + dy} ${z + dz} minecraft:${block} run say RUIN_OK`));
  const smoke = 'campfire[lit=true,signal_fire=true]';
  const side = await has(1, -2, 1, smoke) ? 1 : -1;
  check('smoking campfire hidden under the floor', await has(1, -2, side, smoke) && !await has(1, -1, side, 'air'));
  check('nothing stands on the floor but the chest', await has(1, 0, side, 'air') && await has(-2, 0, -2, 'air') && await has(-2, 0, 2, 'air'));
  check('join message says ender chests carry over', msgs.filter(m => /system_chat BotA .*スポーン地点の近くにエンダーチェストがひとつ置かれています/.test(m)).length === 1);
  await cmd(`tp BotA ${x - 0.5} ${y} ${z + 0.5} -90 0`, 1500);
  a.client.write('position_look', { x: x - 0.5, y, z: z + 0.5, yaw: -90, pitch: 0, flags: { onGround: true, hasHorizontalCollision: false } });
  await sleep(500);
  a.client.write('block_place', { hand: 0, location: { x, y, z }, direction: 4, cursorX: 0, cursorY: 0.5, cursorZ: 0.5, insideBlock: false, worldBorderHit: false, sequence: 1 });
  await sleep(1500);
  check('non-op player can open the chest near spawn', msgs.some(m => m.startsWith('open_window BotA')));

  await cmd('item replace entity BotA enderchest.0 with minecraft:diamond 5');
  await cmd('item replace entity BotA enderchest.26 with minecraft:diamond_sword[minecraft:enchantments={"minecraft:sharpness":5}]');
  await cmd('item replace entity BotA inventory.0 with minecraft:gold_ingot 7');
  const b = await join('BotB'); await sleep(2000);
  await cmd('item replace entity BotB enderchest.3 with minecraft:emerald 2');
  b.quit(); await sleep(1500);
  check('saved on quit', fs.existsSync(saveFile) && /emerald|items/.test(fs.readFileSync(saveFile, 'utf8')));

  await cmd('damage BotA 1000 minecraft:fall', 2500);
  check('world ended', /has 1 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  const seedBefore = (await cmd('seed')).match(/Seed: \[(-?\d+)\]/)?.[1];
  a.respawn(); await sleep(1500);
  check('server restarted into a new world', await nextWorld(a));
  const seedAfter = (await cmd('seed')).match(/Seed: \[(-?\d+)\]/)?.[1];
  check('new seed', seedBefore !== seedAfter, `${seedBefore} -> ${seedAfter}`);
  const second = placed();

  await sleep(4000);
  let before = msgs.length;
  const a2 = await join('BotA'); await sleep(2000);
  check('ender chest placed in the next world too', !!second && await isChest(second));
  let items = await enderItems('BotA');
  check('online player: diamonds carried over', /\{Slot: 0b, id: "minecraft:diamond", count: 5\}/.test(items), items.slice(0, 300));
  check('online player: enchanted sword in slot 26', /Slot: 26b, id: "minecraft:diamond_sword".*"minecraft:sharpness": 5/.test(items));
  check('normal inventory is not carried over', !/gold_ingot/.test(await cmd('data get entity BotA Inventory')));
  check('player is told once in the new world', msgs.slice(before).filter(m => /system_chat BotA .*引き継がれます/.test(m)).length === 1);

  const b2 = await join('BotB'); await sleep(2000);
  items = await enderItems('BotB');
  check('offline player at reset: emeralds carried over', /\{Slot: 3b, id: "minecraft:emerald", count: 2\}/.test(items), items.slice(0, 200));

  // 同じワールドに入り直しても二重に戻さない
  await cmd('item replace entity BotA enderchest.0 with minecraft:dirt 1');
  a2.quit(); await sleep(1500);
  before = msgs.length;
  const a3 = await join('BotA'); await sleep(2000);
  items = await enderItems('BotA');
  check('rejoin in the same world keeps the current contents', /minecraft:dirt/.test(items) && !/minecraft:diamond"/.test(items));
  check('no message on rejoin', !msgs.slice(before).some(m => /system_chat BotA .*引き継がれます/.test(m)));

  // 再起動しても (ワールドは同じ) 戻さない・新しく置かない
  a3.quit(); b2.quit(); await sleep(1000);
  await stopServer(); await sleep(1500);
  await startServer();
  check('no extra chest on a normal restart', !placed());
  const a4 = await join('BotA'); await sleep(2000);
  items = await enderItems('BotA');
  check('contents kept across a normal restart', /minecraft:dirt/.test(items) && /diamond_sword/.test(items));
  a4.quit(); await sleep(500);
  await stopServer(); await sleep(1500);

  // world フォルダを手で消した場合 (reset-world.bat 相当) も引き継ぐ
  fs.rmSync(path.join(serverDir, 'world'), { recursive: true, force: true });
  await startServer();
  check('chest placed after manual world delete', !!placed());
  const a5 = await join('BotA'); await sleep(2000);
  items = await enderItems('BotA');
  check('carried over after manual world delete', /minecraft:dirt/.test(items) && /diamond_sword/.test(items));
  check('no mod errors', !modErrors(plain(log)));
  a5.quit(); await sleep(500);
  await stopServer();

  console.log(`\n${results.filter(Boolean).length}/${results.length} passed`);
  process.exit(results.every(Boolean) ? 0 : 1);
})().catch(e => {
  console.error('ERROR', e); console.error(log.slice(-3000));
  // Ask the server to stop so no Java process is left behind holding the port
  try { srv.stdin.write('stop\n'); } catch {}
  setTimeout(() => { try { srv.kill(); } catch {} process.exit(2); }, 20000);
});
