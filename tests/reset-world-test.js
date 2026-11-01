// Tests reset-world.bat in a throwaway directory only; the real world is never touched.
const { spawn } = require('child_process');
const fs = require('fs'), path = require('path'), net = require('net');
const dir = path.resolve(process.argv[2]);
const bat = path.join(dir, 'reset-world.bat');
const world = path.join(dir, 'world');
const PORT = 25599;

fs.rmSync(dir, { recursive: true, force: true });
fs.mkdirSync(dir, { recursive: true });
let src = fs.readFileSync(path.join(__dirname, '..', 'reset-world.bat'), 'latin1');
fs.writeFileSync(bat, src, 'latin1');
fs.writeFileSync(path.join(dir, 'server.properties'), `level-name=world\r\nserver-port=${PORT}\r\n`);
const mkWorld = () => { fs.mkdirSync(path.join(world, 'datapacks', 'x'), { recursive: true }); fs.writeFileSync(path.join(world, 'level.dat'), 'x'); };

const run = input => new Promise(res => {
  const p = spawn('cmd.exe', ['/c', bat], { cwd: dir });
  let out = '';
  p.stdout.on('data', d => out += d); p.stderr.on('data', d => out += d);
  p.stdin.write(input + '\r\n\r\n'); p.stdin.end();
  p.on('exit', code => res({ code, out }));
});
let fails = 0;
const check = (n, ok, r) => { if (!ok) fails++; console.log(`${ok ? 'PASS' : 'FAIL'}  ${n}` + (ok ? '' : `\n${r && r.out}`)); };

(async () => {
  mkWorld();
  let r = await run('no');
  check('wrong answer keeps world', fs.existsSync(world) && /Cancelled/.test(r.out) && r.code === 0, r);
  r = await run('reset');
  check('lowercase answer keeps world', fs.existsSync(world), r);
  r = await run('');
  check('empty answer keeps world', fs.existsSync(world), r);

  const s = net.createServer().listen(PORT, '0.0.0.0');
  await new Promise(x => s.once('listening', x));
  r = await run('RESET');
  check('refuses while server is running', fs.existsSync(world) && /running on port/.test(r.out) && r.code === 1, r);
  await new Promise(x => s.close(x));

  r = await run('RESET');
  check('RESET deletes world', !fs.existsSync(world) && /World deleted/.test(r.out) && r.code === 0, r);
  check('other files kept', fs.existsSync(path.join(dir, 'server.properties')), r);
  r = await run('RESET');
  check('no world: nothing to do', /Nothing to delete/.test(r.out) && r.code === 0, r);
  process.exit(fails ? 1 : 0);
})();
