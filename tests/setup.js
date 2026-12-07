// Builds an isolated Fabric test server for e2e.js from this repo. Usage: node setup.js <emptyDir>
// Run build.bat (or mod\gradlew -p mod build) first so mod/build/libs has the mod jar.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const root = path.resolve(__dirname, '..');
const dir = path.resolve(process.argv[2]);
// Downloads are cached here so several test servers do not fetch them again
const cache = path.join(__dirname, '.cache');
// Test server port (MC_TEST_PORT=25568 when 25567 is taken, e.g. by another test server)
const port = Number(process.env.MC_TEST_PORT || 25567);

function readLock(file) {
  return fs.readFileSync(file, 'utf8').split(/\r?\n/)
    .filter(line => line.trim() && !line.trim().startsWith('#'))
    .map(line => { const [name, sha512, url] = line.trim().split(/\s+/); return { name, sha512, url }; });
}

async function fetchVerified({ name, sha512, url }, dest) {
  const cached = path.join(cache, sha512);
  if (!fs.existsSync(cached)) {
    const res = await fetch(url, { headers: { 'User-Agent': 'multi-hardcore-tests' } });
    if (!res.ok) throw new Error(`${name} download failed: ${res.status}`);
    const data = Buffer.from(await res.arrayBuffer());
    const got = crypto.createHash('sha512').update(data).digest('hex');
    if (got !== sha512) throw new Error(`checksum mismatch: ${name}`);
    fs.mkdirSync(cache, { recursive: true });
    fs.writeFileSync(cached, data);
  }
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.copyFileSync(cached, dest);
  console.log(name);
}

(async () => {
  if (fs.existsSync(dir) && fs.readdirSync(dir).length > 0) throw new Error(`${dir} is not empty`);
  fs.mkdirSync(path.join(dir, 'mods'), { recursive: true });

  for (const entry of [...readLock(path.join(root, 'mods.lock')), ...readLock(path.join(__dirname, 'test-mods.lock'))]) {
    await fetchVerified(entry, path.join(dir, entry.name));
  }
  const libs = path.join(root, 'mod', 'build', 'libs');
  const jar = fs.existsSync(libs) && fs.readdirSync(libs).find(f => /^multi-hardcore-.*\.jar$/.test(f) && !/-slim\.jar$/.test(f));
  if (!jar) throw new Error('mod jar not found in mod/build/libs: run build.bat first');
  fs.copyFileSync(path.join(libs, jar), path.join(dir, 'mods', jar));

  // A test server needs far less memory than the real one
  const startBat = fs.readFileSync(path.join(root, 'start.bat'), 'latin1').replace(/^set MEMORY=.*$/m, 'set MEMORY=2G');
  fs.writeFileSync(path.join(dir, 'start.bat'), startBat, 'latin1');
  fs.cpSync(path.join(root, 'datapack'), path.join(dir, 'datapack'), { recursive: true });
  fs.mkdirSync(path.join(dir, 'config', 'server-replay'), { recursive: true });
  fs.copyFileSync(path.join(root, 'config', 'server-replay.json'), path.join(dir, 'config', 'server-replay', 'config.json'));
  // The Minecraft EULA must already be accepted in the repository folder (restore step 4 in the README)
  const eula = path.join(root, 'eula.txt');
  if (!fs.existsSync(eula) || !/eula=true/.test(fs.readFileSync(eula, 'utf8'))) throw new Error(`accept the EULA first: ${eula}`);
  fs.copyFileSync(eula, path.join(dir, 'eula.txt'));

  const properties = fs.readFileSync(path.join(root, 'server.properties.example'), 'latin1')
    .replace(/^online-mode=.*$/m, 'online-mode=false')
    .replace(/^enforce-secure-profile=.*$/m, 'enforce-secure-profile=false')
    .replace(/^server-port=.*$/m, `server-port=${port}`)
    .replace(/^query\.port=.*$/m, `query.port=${port}`)
    .replace(/^level-type=.*$/m, 'level-type=minecraft\\:flat');
  fs.writeFileSync(path.join(dir, 'server.properties'), properties, 'latin1');
  console.log(`Test server ready: ${dir}`);
})().catch(e => { console.error(e); process.exit(1); });
