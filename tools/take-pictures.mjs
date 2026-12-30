// Takes the pictures in docs/img and draws the Windows icon, from made-up worlds: java build.java, then node tools/take-pictures.mjs [java]
import { execFile, spawn } from 'node:child_process';
import { mkdir, mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { promisify } from 'node:util';
import { Page, until } from '../src/test/page/browser.mjs';

const java = process.argv[2] ?? 'java', root = resolve(import.meta.dirname, '..'), build = join(root, 'build');
const jar = join(build, (await readdir(build)).find((f) => /^upkeep-.*\.jar$/.test(f)));
const home = await mkdtemp(join(tmpdir(), 'upkeep-pictures-'));

const launcher = join(home, '.minecraft/saves'), prism = (name) => join(home, 'PrismLauncher/instances', name, 'minecraft/saves');
const worlds = [['Riverside', prism('Fabric 26.3'), '6'], ['Factory island', prism('Create together'), '1', 'small'], ['Testing', prism('Create together'), '2', 'small'], ['First world', launcher, '12', 'small'], ['Hardcore 3', launcher, '7', 'small']];
await Promise.all(worlds.map(async ([name, saves, ...seed]) => {
  await mkdir(saves, { recursive: true });
  await promisify(execFile)(java, ['-cp', [join(build, 'classes'), join(build, 'test-classes')].join(delimiter), 'io.github.estebansa19.upkeep.SceneryWorld', join(saves, name), name, ...seed]);
}));

const upkeep = spawn(java, [`-Duser.home=${home}`, '-jar', jar, '--no-window', '--port', '0', '--data-dir', join(home, 'data')], { stdio: ['ignore', 'pipe', 'inherit'], env: { ...process.env, APPDATA: home } });
const address = await new Promise((resolve) => upkeep.stdout.on('data', (d) => { const m = /http:\S+/.exec(d); if (m) resolve(m[0]); }));
let page = null;
try {
  page = await Page.open(address, { width: 1280, height: 800 });
  await until('the worlds', () => page.run(() => document.querySelectorAll('.world-row').length === 5));
  await page.run(() => Promise.all([...document.images].map((i) => i.decode())).then(() => true));
  await take('start');
  await writeFile(join(root, 'packaging/upkeep.ico'), icon(await page.run(drawIcon, [16, 24, 32, 48, 64, 128, 256])));

  await page.click('.world-row', 'Riverside');
  await page.untilText('#checkSummary', /stays/, 60);
  await take('plan');
  await page.click('.place input');
  await page.untilText('#checkSummary', /lost/);
  await take('lost');
  await page.click('.toast button');
  await page.click('[data-mode=keep]');
  await page.click('[data-brush="7"]');
  await page.drag([[860, 260], [900, 300], [980, 340]]);
  await take('paint');
  await page.click('#undo');
  await page.click('[data-mode=move]');
  await page.click('#timeView');
  await take('time');
  await page.click('#timeView');
  await page.click('#createButton');
  await page.untilText('#createSummary', /stay/);
  await take('create');
  await page.close();

  page = await Page.open(address, { width: 1280, height: 800, dark: false });
  await page.untilText('#checkSummary', /stays/, 60);
  await take('plan-light');
} finally {
  await page?.close();
  upkeep.kill();
  await rm(home, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
}

async function take(name) {
  await new Promise((done) => setTimeout(done, 900)); // until everything has faded in
  await writeFile(join(root, 'docs/img', `${name}.png`), await page.screenshot());
  console.log(name);
}

/** Runs in the page: the app's icon as PNG files, one for each size. */
async function drawIcon(sizes) {
  const image = new Image();
  image.src = document.querySelector('link[rel=icon]').href;
  await image.decode();
  return sizes.map((size) => {
    const canvas = Object.assign(document.createElement('canvas'), { width: size, height: size });
    canvas.getContext('2d').drawImage(image, 0, 0, size, size);
    return { size, png: canvas.toDataURL().split(',')[1] };
  });
}

/** An .ico file: a list of sizes and places, then the PNG files. */
function icon(images) {
  const files = images.map(({ png }) => Buffer.from(png, 'base64')), head = Buffer.alloc(6 + 16 * files.length);
  head.writeUInt16LE(1, 2);
  head.writeUInt16LE(files.length, 4);
  let at = head.length;
  files.forEach((file, i) => {
    const entry = 6 + 16 * i;
    head.writeUInt8(images[i].size % 256, entry); // 0 stands for 256
    head.writeUInt8(images[i].size % 256, entry + 1);
    head.writeUInt16LE(1, entry + 4);
    head.writeUInt16LE(32, entry + 6);
    head.writeUInt32LE(file.length, entry + 8);
    head.writeUInt32LE(at, entry + 12);
    at += file.length;
  });
  return Buffer.concat([head, ...files]);
}
