// Builds an isolated test server for e2e.js from this repo. Usage: node setup.js <emptyDir>
const fs = require('fs');
const path = require('path');

const root = path.resolve(__dirname, '..');
const dir = path.resolve(process.argv[2]);
const VIA_PLUGINS = ['ViaVersion', 'ViaBackwards'];

async function download(name, dest) {
  const api = `https://hangar.papermc.io/api/v1/projects/${name}`;
  const version = await (await fetch(`${api}/latestrelease`)).text();
  const res = await fetch(`${api}/versions/${version}/PAPER/download`);
  if (!res.ok) throw new Error(`${name} download failed: ${res.status}`);
  fs.writeFileSync(dest, Buffer.from(await res.arrayBuffer()));
  console.log(`${name} ${version}`);
}

(async () => {
  if (fs.existsSync(dir) && fs.readdirSync(dir).length > 0) throw new Error(`${dir} is not empty`);
  fs.mkdirSync(path.join(dir, 'plugins'), { recursive: true });

  for (const file of ['paper.jar', 'eula.txt', 'start.bat']) fs.copyFileSync(path.join(root, file), path.join(dir, file));
  for (const sub of ['libraries', 'cache', 'versions', 'datapack']) fs.cpSync(path.join(root, sub), path.join(dir, sub), { recursive: true });
  fs.copyFileSync(path.join(root, 'plugin', 'build', 'MultiHardcoreDeathInfo.jar'), path.join(dir, 'plugins', 'MultiHardcoreDeathInfo.jar'));

  const properties = fs.readFileSync(path.join(root, 'server.properties.example'), 'latin1')
    .replace(/^online-mode=.*$/m, 'online-mode=false')
    .replace(/^enforce-secure-profile=.*$/m, 'enforce-secure-profile=false')
    .replace(/^server-port=.*$/m, 'server-port=25567')
    .replace(/^query\.port=.*$/m, 'query.port=25567')
    .replace(/^level-type=.*$/m, 'level-type=minecraft\\:flat');
  fs.writeFileSync(path.join(dir, 'server.properties'), properties, 'latin1');

  for (const name of VIA_PLUGINS) await download(name, path.join(dir, 'plugins', `${name}.jar`));
  console.log(`Test server ready: ${dir}`);
})().catch(e => { console.error(e); process.exit(1); });
