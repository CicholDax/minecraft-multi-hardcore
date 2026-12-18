// E2E test: real Fabric 26.3 server (our mod + datapack) + real clients. Usage: node e2e.js <serverDir>
const { spawn } = require('child_process');
const path = require('path');
const mc = require('minecraft-protocol');
const fs = require('fs');
const serverDir = path.resolve(process.argv[2]);
const marker = path.join(serverDir, 'next-world.requested');
const history = path.join(serverDir, 'plugins', 'MultiHardcoreDeathInfo', 'history.yml');
const stateFile = path.join(serverDir, 'plugins', 'MultiHardcoreDeathInfo', 'state.yml');
const yaml = file => [...fs.readFileSync(file, 'utf8').matchAll(/^ {2}'?(\d+)'?:[\s\S]*?days: (\d+)[\s\S]*?seconds: (\d+)/gm)].map(m => ({ number: +m[1], days: +m[2], seconds: +m[3] }));
// The test server port comes from its server.properties (setup.js uses 25567)
const port = Number(fs.readFileSync(path.join(serverDir, 'server.properties'), 'latin1').match(/^server-port=(\d+)/m)?.[1] || 25567);
// Errors logged by the server thread or our own threads (other mods' worker warnings are ignored)
const modErrors = s => /\[(Server thread|MultiHardcore-[a-z]+)\/ERROR\]|Exception in server tick loop/.test(s);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const results = [];
const check = (name, ok, extra = '') => { results.push(ok); console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} ${extra}`); };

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
  return log.slice(start);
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
    const b = { quit: () => c.end(), respawn: () => c.write('client_command', { actionId: 0 }), run: command => c.write('chat_command', { command }), game: {} };
    for (const n of ['system_chat','set_title_text','set_title_subtitle','action_bar','sound_effect','show_dialog','kick_disconnect']) c.on(n, p => msgs.push(n + ' ' + username + ' ' + JSON.stringify(p)));
    c.on('position', p => c.write('teleport_confirm', { teleportId: p.teleportId }));
    // Fabric API pings the client during configuration; without the answer the server drops the bot
    c.on('ping', p => c.write('pong', { id: p.id }));
    c.once('login', p => { clearTimeout(timer); b.game.hardcore = p.isHardcore; b.game.reducedDebugInfo = p.reducedDebugInfo; setTimeout(() => resolve(b), 1000); });
    c.once('error', reject); c.once('kicked', r => reject(new Error('kicked ' + r)));
    c.on('end', r => console.log('    [' + username + ' disconnected] ' + r));
  });
}
const spectators = async () => {
  const out = await cmd('execute as @a[gamemode=spectator] run say IS_SPECTATOR');
  return [...out.matchAll(/\[(\w+)\] IS_SPECTATOR/g)].map(m => m[1]).sort().join(',');
};

(async () => {
  await startServer();
  check('function/parse errors absent', !/(Failed to load function|Couldn't load|Failed to parse|Unknown or incomplete)/i.test(log));
  const dp = await cmd('datapack list enabled');
  check('datapack enabled', /multi_hardcore/.test(dp), dp.trim());
  check('#over initial 0', /has 0 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));

  // 無人の間は半分の速度、誰かが入ったら通常の速度
  const tickRate = async () => Number((await cmd('tick query')).match(/Target tick rate: ([\d.]+)/)?.[1]);
  const gameTime = async () => Number((await cmd('time query gametime')).match(/game time is (\d+)/)?.[1]);
  check('half speed while empty', (await tickRate()) === 10);
  const t0 = Date.now(), g0 = await gameTime(); await sleep(10000);
  const g1 = await gameTime(), perSecond = (g1 - g0) / ((Date.now() - t0) / 1000);
  check('time advances at about half speed while empty', perSecond > 7 && perSecond < 12, perSecond.toFixed(1) + ' ticks/s');
  await cmd('tick rate 30');
  check('a manual tick rate is kept while empty', (await tickRate()) === 30);
  await cmd('tick rate 20');
  check('half speed again after the manual rate', (await tickRate()) === 10);

  const a = await join('BotA');
  check('normal speed with a player online', (await tickRate()) === 20);
  await sleep(4500); const b = await join('BotB'); await sleep(5000);
  check('server is hardcore', a.game.hardcore === true, `hardcore=${a.game.hardcore}`);
  check('client may show F3 coordinates', a.game.reducedDebugInfo === false, `reducedDebugInfo=${a.game.reducedDebugInfo}`);
  check('one sleeper is enough', /players_sleeping_percentage is currently set to .*1/.test(await cmd('gamerule players_sleeping_percentage')));
  check('reduced debug info rule off', /reduced_debug_info is currently set to .*false/.test(await cmd('gamerule reduced_debug_info')));
  check('locator bar rule on', /locator_bar is currently set to .*true/.test(await cmd('gamerule locator_bar')));
  check('nobody spectator before a death', (await spectators()) === '');

  check('no actionbar before a death', !msgs.some(m => m.startsWith('action_bar')));
  a.run('nextworld'); await sleep(1500);
  check('/nextworld refused while world is alive', msgs.some(m => /system_chat BotA .*まだ続いています/.test(m)) && !fs.existsSync(marker));
  check('nobody kicked by refused /nextworld', !msgs.some(m => m.startsWith('kick_disconnect')));
  a.run('records'); await sleep(800);
  check('/records works with no records', msgs.some(m => /system_chat BotA .*まだ記録はありません/.test(m)));
  await cmd('time add 72000');
  const killed = await cmd('damage BotA 1000 minecraft:fall', 2500);
  console.log('   ', killed.trim().split('\n').join('\n    '));
  check('#over flips to 1', /has 1 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  const got = msgs.join('\n'); console.log(msgs.filter(m=>/ BotB /.test(m)&&!/joined|left/.test(m)).slice(0,6).map(m=>'    '+m.slice(0,300)).join('\n'));
  check('survivor receives announce naming the dead player', /system_chat BotB .*BotA.*このワールドは終了です/.test(got));
  check('survivor receives GAME OVER title', /set_title_text BotB .*GAME OVER/.test(got));
  check('survivor receives subtitle', /set_title_subtitle BotB .*BotA/.test(got));
  const bar = msgs.filter(m => m.startsWith('action_bar BotB')); console.log('    ' + (bar[0] || 'NO ACTIONBAR').slice(0, 500));
  check('actionbar has player and cause', msgs.some(m => m.startsWith('action_bar BotB') && /death\.(attack\.fall|fell)/.test(m) && /BotA/.test(m)));
  check('survivor hears sound', /sound_effect BotB /.test(got));
  let s = await spectators();
  check('survivor forced to spectator immediately', s.includes('BotB'), `spectators=[${s}]`);

  check('no dialog during GAME OVER title', !msgs.some(m => m.startsWith('show_dialog')));
  await sleep(8000);
  const dlg = msgs.find(m => m.startsWith('show_dialog BotB')); console.log('    ' + (dlg || 'NO DIALOG').slice(0, 700));
  check('survivor gets dialog with next-world button', !!dlg && /次の世界へ/.test(dlg) && /nextworld/.test(dlg));
  console.log('    ' + fs.readFileSync(history, 'utf8').slice(0, 200).replace(/\n/g, ' | '));
  check('dialog shows this world record', !!dlg && /今回: /.test(dlg) && /第1世界 \d+日生存/.test(dlg));
  check('in-game days recorded', /第1世界 [3-9]日生存/.test(dlg || ''));
  check('no new-record banner for the first world', !!dlg && !/新記録/.test(dlg));
  b.run('records'); await sleep(800);
  check('/records lists the record', msgs.some(m => /system_chat BotB .*第1世界/.test(m)));
  check('play time counted', yaml(history).some(r => r.seconds > 0), JSON.stringify(yaml(history)));
  check('dead player gets no dialog before respawn', !msgs.some(m => m.startsWith('show_dialog BotA')));
  a.respawn(); await sleep(1500);
  s = await spectators();
  check('dead player spectator after respawn', s === 'BotA,BotB', `spectators=[${s}]`);

  await sleep(4500); const c = await join('BotC'); await sleep(1000);
  s = await spectators();
  check('late joiner forced to spectator', s.includes('BotC'), `spectators=[${s}]`);

  await cmd('op BotB'); await cmd('gamemode survival BotB', 500);
  s = await spectators();
  check('manual gamemode change reverted', s.includes('BotB'), `spectators=[${s}]`);

  [a, b, c].forEach(x => x.quit()); await sleep(1000);
  check('half speed after everyone left', (await tickRate()) === 10);
  await stopServer(); await sleep(1500);

  await startServer();
  check('#over persists across restart', /has 1 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  check('restart does not duplicate the record', yaml(history).length === 1);
  check('mod loaded', /Multi Hardcore: world/.test(log));
  check('no mod errors', !modErrors(log));
  const d = await join('BotD'); await sleep(5000);
  check('joiner after restart gets dialog', msgs.some(m => m.startsWith('show_dialog BotD')));
  check('after restart new player sees original death', msgs.some(m => m.startsWith('action_bar BotD') && /death\.(attack\.fall|fell)/.test(m) && /BotA/.test(m)));
  s = await spectators();
  check('new player after restart is spectator', s.includes('BotD'), `spectators=[${s}]`);

  // 次の世界へ: 実際に古いワールドが消えて新しいワールドで自動再起動するか
  const seedBefore = (await cmd('seed')).replace(/\x1b\[[0-9;]*m/g, '').match(/Seed: \[(-?\d+)\]/)?.[1];
  const offset = log.length;
  d.run('nextworld');
  for (let i = 0; i < 90 && !/Done \([\d.,]+s\)! For help/.test(log.slice(offset)); i++) await sleep(1000);
  check('server restarted by itself', /Done \([\d.,]+s\)! For help/.test(log.slice(offset)));
  check('player was kicked with instructions', msgs.some(m => /kick_disconnect BotD .*繋ぎ直して/.test(m)));
  check('marker removed', !fs.existsSync(marker));
  check('no mod errors in new run', !modErrors(log.slice(offset)));
  const seedAfter = (await cmd('seed')).replace(/\x1b\[[0-9;]*m/g, '').match(/Seed: \[(-?\d+)\]/)?.[1];
  check('new world has a different seed', seedBefore && seedAfter && seedBefore !== seedAfter, `${seedBefore} -> ${seedAfter}`);
  check('#over reset to 0', /has 0 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  await sleep(4500);
  const e = await join('BotE'); await sleep(3000);
  s = await spectators();
  check('player in new world is not spectator', !s.includes('BotE'), `spectators=[${s}]`);
  check('no ended-world message in new world', !msgs.some(m => /(action_bar|show_dialog) BotE /.test(m)));
  check('hardcore still on in new world', e.game.hardcore === true);
  const isNotice = (name, m) => new RegExp('^(show_dialog|system_chat) ' + name + ' ').test(m) && /前のワールド/.test(m);
  await sleep(4500);
  const a2 = await join('BotA'); await sleep(5000);
  const noticeA = msgs.filter(m => isNotice('BotA', m));
  console.log('    ' + (noticeA[0] || 'NO NOTICE').slice(0, 300));
  check('offline player gets dialog notice', noticeA.some(m => m.startsWith('show_dialog')));
  check('offline player gets chat notice', noticeA.some(m => m.startsWith('system_chat')));
  check('notice names who died and how', noticeA.some(m => /BotA/.test(m) && /death\.(attack\.fall|fell)/.test(m)));
  a2.quit(); await sleep(4500);
  const before = msgs.length;
  const a3 = await join('BotA'); await sleep(5000);
  check('notice is shown only once', !msgs.slice(before).some(m => isNotice('BotA', m)));
  check('player online at reset gets no later notice', !msgs.some(m => isNotice('BotD', m)));
  check('new player gets no notice', !msgs.some(m => isNotice('BotE', m)));
  a3.quit(); await sleep(4500);
  check('rule still works in new world', /Applied|hit the ground/.test(await cmd('damage BotE 1000 minecraft:fall', 2000)) && /has 1 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  e.quit(); await sleep(500);
  await stopServer(); await sleep(1500);

  // ボタンを使わず world フォルダだけ消した場合 (reset-world.bat 相当) も通知されるか
  fs.rmSync(path.join(serverDir, 'world'), { recursive: true, force: true });
  await startServer();
  const e2 = await join('BotE'); await sleep(5000);
  check('history survives world deletion', yaml(history).length === 2);
  e2.quit(); await sleep(500);
  await stopServer(); await sleep(1500);
  const saved = Number(fs.readFileSync(stateFile, 'utf8').match(/active-seconds: (\d+)/)?.[1]);
  check('play time saved on shutdown', saved >= 3, 'active-seconds=' + saved);
  await startServer();
  const e3 = await join('BotE'); await sleep(5000);
  check('notice survives until shown: not shown twice', msgs.filter(m => /^show_dialog BotE /.test(m) && /前のワールド/.test(m)).length === 1);
  check('notice also after manual world delete', msgs.some(m => /^show_dialog BotE /.test(m) && /前のワールド/.test(m) && /death\.(attack\.fall|fell)/.test(m)));

  // 本番と同じ状態: データパックは終了済みだが、プラグインに死因の記録がない
  await cmd('scoreboard players set #over hc.state 1', 3000);
  const third = yaml(history);
  check('datapack-only end is recorded once', third.length === 3 && third[2].seconds >= saved, JSON.stringify(third.map(r => r.seconds)));
  const legacy = msgs.filter(m => m.startsWith('show_dialog BotE') && /次の世界へ/.test(m));
  check('ended world without recorded death still offers button', legacy.length === 1 && /死因は記録されていません/.test(legacy[0]));
  check('actionbar shown in that state', msgs.some(m => m.startsWith('action_bar BotE') && /死因は記録されていません/.test(m)));
  const off2 = log.length;
  e3.run('nextworld');
  for (let i = 0; i < 90 && !/Done \([\d.,]+s\)! For help/.test(log.slice(off2)); i++) await sleep(1000);
  check('/nextworld works in that state', /Done \([\d.,]+s\)! For help/.test(log.slice(off2)) && !fs.existsSync(marker));
  check('#over reset after that', /has 0 \[hc\.state\]/.test(await cmd('scoreboard players get #over hc.state')));
  await sleep(500);
  await stopServer();

  console.log(`\n${results.filter(Boolean).length}/${results.length} passed`);
  process.exit(results.every(Boolean) ? 0 : 1);
})().catch(e => {
  console.error('ERROR', e); console.error(log.slice(-3000));
  // Ask the server to stop so no Java process is left behind holding the port
  try { srv.stdin.write('stop\n'); } catch {}
  setTimeout(() => { try { srv.kill(); } catch {} process.exit(2); }, 20000);
});
