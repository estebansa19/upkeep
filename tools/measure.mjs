// Measures every wait in the real app, in a real browser, on made-up worlds:
//
//   java build.java, then node tools/measure.mjs [--runs 3] [--sizes 9k,60k,230k] [--worlds folder] [--save file.json] [old.jar] [new.jar]
//
// With several jars they take turns, so a noisy machine is equally unfair to all of them, and the table says how much faster the last one is
// than the first. The worlds are made once and kept in the --worlds folder (about 2.2 GB for all three). Needs Linux, for the peak memory.
//
// Nothing is left out but the script's own pauses. The browser asks for no motion, so fades don't count as waits. The browser itself is
// running already when the program starts, as on most people's computers.
import { execFileSync, spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { chmod, cp, mkdir, mkdtemp, readdir, readFile, rm, symlink, writeFile } from 'node:fs/promises';
import { existsSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, delimiter, join, resolve } from 'node:path';
import { deflateSync, inflateSync } from 'node:zlib';
import { Page, sleep, until } from '../src/test/page/browser.mjs';

const LANDS = { '9k': 1, '60k': 7, '230k': 27 }; // lands of about 9,000 chunks
const OTHER_WORLDS = 30; // small ones, to fill the list
const CHANGED_FILES = 3;

const root = resolve(import.meta.dirname, '..'), build = join(root, 'build');
const options = { runs: '3', sizes: '9k,60k,230k', worlds: join(tmpdir(), 'upkeep-measure-worlds'), save: '' }, jars = [];
for (let i = 2; i < process.argv.length; i++) {
  if (process.argv[i].startsWith('--')) options[process.argv[i].slice(2)] = process.argv[++i];
  else jars.push(resolve(process.argv[i]));
}
if (!jars.length) jars.push(join(build, (await readdir(build)).find((f) => /^upkeep-.*\.jar$/.test(f))));
const env = { ...process.env };
for (const name of ['JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS']) delete env[name]; // they would change how Java starts

const clock = () => performance.timeOrigin + performance.now(); // the page's clock is the same one
const times = new Map(); // "size / step" -> jar -> [milliseconds]
const note = (size, step, jar, value) => {
  const key = `${size}\t${step}`, of = times.get(key) ?? times.set(key, new Map()).get(key);
  of.set(jar, [...(of.get(jar) ?? []), value]);
};

// ---- the worlds

async function makeWorld(size) {
  const folder = join(options.worlds, `World ${size}`);
  if (existsSync(join(folder, 'icon.png'))) return folder;
  console.log(`making a world of ${size} chunks…`);
  await rm(folder, { recursive: true, force: true });
  execFileSync('java', ['-cp', [join(build, 'classes'), join(build, 'test-classes')].join(delimiter), 'io.github.estebansa19.upkeep.SceneryWorld', folder, `World ${size}`, '6', String(LANDS[size])], { env });
  return folder;
}

/** A home folder whose launcher lists the worlds to measure and many small ones. */
async function makeHome(home) {
  await mkdir(join(home, '.minecraft'), { recursive: true });
  await symlink(options.worlds, join(home, '.minecraft/saves'));
  const [any] = await readdir(options.worlds);
  for (let i = 0; i < OTHER_WORLDS; i++) {
    const world = join(home, '.local/share/PrismLauncher/instances', `Pack ${i % 6}`, 'minecraft/saves', `Small ${i}`);
    await mkdir(join(world, 'region'), { recursive: true });
    for (const file of ['level.dat', 'icon.png']) await cp(join(options.worlds, any, file), join(world, file));
  }
}

/** What playing leaves behind: in a few files, a quarter of the chunks were saved again, because players spent time near them. */
async function playABit(world) {
  const folder = join(world, 'dimensions/minecraft/overworld/region');
  const files = (await readdir(folder)).map((name) => join(folder, name)).sort((a, b) => statSync(b).size - statSync(a).size);
  for (const path of files.slice(0, CHANGED_FILES)) {
    const file = await readFile(path);
    for (let i = 0; i < 1024; i++) {
      if ((i >> 5) > 15 || (i & 31) > 15) continue;
      const at = (file.readUInt32BE(i * 4) >>> 8) * 4096, room = file[i * 4 + 3] * 4096;
      if (!at) continue;
      const chunk = inflateSync(file.subarray(at + 5, at + 4 + file.readUInt32BE(at))), time = chunk.indexOf('InhabitedTime') + 13;
      chunk.writeBigInt64BE(chunk.readBigInt64BE(time) + 20n, time);
      const packed = deflateSync(chunk, { level: 9 });
      if (packed.length + 5 > room) continue;
      file.writeUInt32BE(packed.length + 1, at);
      packed.copy(file, at + 5);
      file.writeUInt32BE(Math.floor(Date.now() / 1000), 4096 + i * 4);
    }
    await writeFile(path, file);
  }
}

// ---- the program and its page

/** Runs in the page from its first moment: notes when each thing was there for the first time since the last click or reset(). */
function watch() {
  const small = new OffscreenCanvas(64, 40).getContext('2d', { willReadFrequently: true });
  const shows = (selector) => Boolean(document.querySelector(selector)?.checkVisibility());
  const signals = {
    worlds: () => shows('#start .world-row'),
    places: () => shows('.place'),
    answer: () => !shows('.start') && /stays|lost|Nothing to/.test(document.querySelector('#checkSummary')?.textContent ?? ''),
    lost: () => /lost/.test(document.querySelector('#checkSummary')?.textContent ?? ''),
    copied: () => shows('#regenerateDimension') && !document.querySelector('#regenerateDimension').disabled,
    created: () => /is ready|not right|could not/.test(document.querySelector('#createTitle')?.textContent ?? ''),
  };
  const now = () => performance.timeOrigin + performance.now();
  window.measure = { off: false, seen: {}, pictures: [], last: '', looked: 0, from: now(), reset() { this.seen = {}; this.pictures = []; this.last = ''; this.looked = 0; this.from = now(); } };
  addEventListener('click', (e) => { if (e.isTrusted) { window.measure.reset(); window.measure.from = performance.timeOrigin + e.timeStamp; } }, true);
  const look = () => {
    requestAnimationFrame(look);
    const m = window.measure;
    if (m.off || !document.body) return;
    for (const [name, there] of Object.entries(signals)) if (!m.seen[name] && there()) m.seen[name] = now();
    if (!shows('#map')) return;
    const map = document.querySelector('#map');
    if (!map.width || now() - m.looked < (now() - m.from) / 50) return; // to 2% exactly: looking takes time that the program needs
    m.looked = now();
    small.drawImage(map, 0, 0, 64, 40);
    const { data } = small.getImageData(0, 0, 64, 40), picture = data.join();
    if (picture !== m.last) m.pictures.push({ time: now(), data: Array.from(data) });
    m.last = picture;
  };
  requestAnimationFrame(look);
}

const difference = (a, b) => a.reduce((sum, v, i) => sum + Math.abs(v - b[i]), 0) / a.length;
const land = (data) => { let n = 0; for (let i = 0; i < data.length; i += 4) if (Math.abs(data[i] - 18) + Math.abs(data[i + 1] - 18) + Math.abs(data[i + 2] - 17) > 12) n++; return n; };

class Session {
  static async start(jar, home, data, { fast = false } = {}) {
    const s = new Session();
    s.jar = jar;
    s.page = await Page.open('about:blank', { flags: ['--disable-background-networking', ...(fast ? ['--disable-frame-rate-limit', '--disable-gpu-vsync'] : [])] });
    if (!fast) await s.page.send('Page.addScriptToEvaluateOnNewDocument', { source: `(${watch})()` });
    s.browser = createServer((request, response) => { // stands in for the browser the program opens its window with
      response.end();
      s.page.send('Page.navigate', { url: decodeURIComponent(request.url.slice(2)) });
    });
    await new Promise((done) => s.browser.listen(0, '127.0.0.1', done));
    const path = join(home, 'bin');
    await mkdir(path, { recursive: true });
    await writeFile(join(path, 'google-chrome'), `#!/bin/bash\nexec 3<>/dev/tcp/127.0.0.1/${s.browser.address().port}\nprintf 'GET /?%s HTTP/1.0\\r\\n\\r\\n' "\${1#--app=}" >&3\ncat <&3 >/dev/null\n`);
    await chmod(join(path, 'google-chrome'), 0o755);
    s.from = clock();
    s.process = spawn('java', [`-Duser.home=${home}`, '-jar', jar, '--port', '18765', '--data-dir', data], { env: { ...env, APPDATA: home, PATH: path + delimiter + env.PATH }, stdio: ['ignore', 'ignore', 'inherit'] });
    return s;
  }

  /** Milliseconds from the last click (or the start of the program) until each of these was there. */
  async waited(...names) {
    const seen = await until(names.join(), async () => {
      const { seen, from } = await this.page.run(() => ({ seen: window.measure?.seen ?? {}, from: window.measure?.from })).catch(() => ({ seen: {} }));
      return names.every((n) => seen[n]) && names.map((n) => seen[n] - (this.from ?? from));
    }, 600);
    this.from = null;
    return seen;
  }

  /** The same for the map: until there was any land, until all of it was there (if not yet sharp), and until nothing changed any more. */
  async map() {
    await sleep(700);
    const { pictures, from } = await this.page.run(() => window.measure), last = pictures.at(-1);
    let done = last.time;
    for (const p of pictures.toReversed()) { if (difference(p.data, last.data) > 1.5) break; done = p.time; }
    return [pictures.find((p) => land(p.data) > 25)?.time - from, done - from, last.time - from];
  }

  async peakMemory() { return Number(/VmHWM:\s+(\d+)/.exec(await readFile(`/proc/${this.process.pid}/status`, 'utf8'))[1]) / 1024; }

  async stop() {
    const gone = new Promise((done) => this.process.on('exit', done));
    this.process.kill();
    await gone;
    this.browser.close();
    await this.page.close();
  }
}

// ---- the steps

async function openWorld(s, size, step) {
  await s.page.click('.world-row', `World ${size}`);
  const [places, answer] = await s.waited('places', 'answer'), [map, wholeMap, finished] = await s.map();
  note(size, `${step}: some of the map`, s.jar, map);
  note(size, `${step}: the whole map`, s.jar, wholeMap);
  note(size, `${step}: the map is finished`, s.jar, finished);
  note(size, `${step}: first places`, s.jar, places);
  note(size, `${step}: final answer`, s.jar, answer);
}

async function start(size, jar, home, data, step) {
  const s = await Session.start(jar, home, data);
  note(size, step, jar, (await s.waited('worlds'))[0]);
  await sleep(300);
  return s;
}

async function create(s, size, step) {
  await s.page.click('#createButton');
  await until('the check', () => s.page.run(() => !document.querySelector('#createNow').disabled), 60);
  await s.page.click('#createNow');
  note(size, step, s.jar, (await s.waited('created'))[0]);
  const title = await s.page.text('#createTitle');
  if (!/is ready/.test(title)) throw new Error(title);
  await s.page.click('#createDialog button', 'Done');
  for (const name of await readdir(options.worlds)) if (/\(regenerated/.test(name)) await rm(join(options.worlds, name), { recursive: true });
  execFileSync('sync');
}

async function measureWaits(size, world, jar, home, data) {
  let s = await start(size, jar, home, data, 'start the program');
  await openWorld(s, size, 'first open');
  await s.page.click('.tabs button', 'Nether');
  note(size, 'switch dimension: ready', jar, (await s.waited('copied'))[0]);
  note(size, 'switch dimension: the map is finished', jar, (await s.map())[2]);
  await s.page.click('.tabs button', 'Overworld');
  await sleep(500);
  await s.page.click('.place input');
  note(size, 'untick a place', jar, (await s.waited('lost'))[0]);
  await s.page.click('.toast button', 'Undo');
  await until('the undo', async () => /stays/.test(await s.page.text('#checkSummary')), 60);
  await create(s, size, 'create, little kept');
  await s.page.click('#moreButton');
  await s.page.click('#keepAll');
  await s.waited('answer');
  await create(s, size, 'create, everything kept');
  await s.page.click('#undo');
  await sleep(1000);
  note(size, 'peak memory (MB)', jar, await s.peakMemory());
  await s.page.click('#otherWorld');
  note(size, 'list the worlds', jar, (await s.waited('worlds'))[0]);
  await s.stop();

  s = await start(size, jar, home, data, 'start the program again');
  await openWorld(s, size, 'open again');
  await s.stop();
  await playABit(world);
  s = await start(size, jar, home, data, 'start the program again');
  await openWorld(s, size, `open after ${CHANGED_FILES} files changed`);
  await s.stop();
}

/** Time per frame with a browser that draws as fast as it can, while the mouse moves a little in every frame. */
async function measureFrames(size, jar, home, data) {
  const s = await Session.start(jar, home, data, { fast: true });
  await until('the worlds', () => s.page.shows('.world-row').catch(() => false), 60);
  await s.page.click('.world-row', `World ${size}`);
  await s.page.untilText('#checkSummary', /stays/, 600);
  await sleep(1500);
  const { x, y, w, h } = await s.page.run(() => { const b = document.querySelector('#map').getBoundingClientRect(); return { x: b.x, y: b.y, w: b.width, h: b.height }; });
  const middle = [x + w / 2, y + h / 2], mouse = (type, [px, py]) => s.page.send('Input.dispatchMouseEvent', { type, x: px, y: py, button: 'left', buttons: 1, clickCount: 1 });
  const frames = (kind) => s.page.run(async (kind, cx, cy) => {
    const map = document.querySelector('#map'), out = [], frame = () => new Promise(requestAnimationFrame);
    let last = await frame();
    for (let i = 0; i < 120; i++) {
      const at = { bubbles: true, clientX: cx + 220 * Math.sin(i / 9), clientY: cy + 160 * Math.cos(i / 7), buttons: 1, pointerId: 1 };
      map.dispatchEvent(kind === 'zoom' ? new WheelEvent('wheel', { ...at, deltaY: i % 60 < 30 ? -40 : 40, cancelable: true }) : new PointerEvent('pointermove', at));
      const time = await frame();
      out.push(time - last);
      last = time;
    }
    return out.slice(1);
  }, kind, ...middle);
  const noteFrames = (step, all) => { for (const ms of all) note(size, step, jar, ms); };
  noteFrames('frame: zoom', await frames('zoom'));
  await mouse('mousePressed', middle);
  noteFrames('frame: drag', await frames('drag'));
  await mouse('mouseReleased', middle);
  await s.page.click('[data-mode=keep]');
  await s.page.click('[data-brush="15"]');
  await mouse('mousePressed', middle);
  noteFrames('frame: paint', await frames('paint'));
  await mouse('mouseReleased', middle);
  await s.stop();
}

// ---- the table

const median = (all) => all.toSorted((a, b) => a - b)[all.length >> 1];
const shown = (v) => (v < 10 ? v.toFixed(1) : Math.round(v).toLocaleString('en'));

function table() {
  const lines = [['chunks', 'step', ...jars.flatMap((j) => [`${basename(j, '.jar')}: median`, 'slowest']), ...(jars.length > 1 ? ['times faster'] : [])]];
  for (const [key, of] of times) {
    const all = jars.map((j) => of.get(j) ?? [NaN]);
    lines.push([...key.split('\t'), ...all.flatMap((t) => [shown(median(t)), shown(Math.max(...t))]), ...(jars.length > 1 ? [(median(all[0]) / median(all.at(-1))).toFixed(1)] : [])]);
  }
  const rows = lines.map((l) => `| ${l.join(' | ')} |`);
  rows.splice(1, 0, `|${lines[0].map((_, i) => (i < 2 ? '---' : '---:')).join('|')}|`);
  return rows.join('\n');
}

const home = await mkdtemp(join(tmpdir(), 'upkeep-measure-'));
await mkdir(options.worlds, { recursive: true });
try {
  const worlds = [];
  for (const size of options.sizes.split(',')) worlds.push([size, await makeWorld(size)]);
  await makeHome(home);
  for (const [size, world] of worlds)
    for (let run = 0; run < Number(options.runs); run++)
      for (const jar of run % 2 ? jars.toReversed() : jars) {
        const data = join(home, 'data');
        await measureWaits(size, world, jar, home, data);
        await measureFrames(size, jar, home, data);
        await rm(data, { recursive: true });
        console.log(`${size}, run ${run + 1}, ${basename(jar)}`);
      }
} finally {
  if (options.save) await writeFile(options.save, JSON.stringify([...times].map(([k, of]) => [k, [...of]])));
  console.log(`\nmilliseconds, unless it says otherwise\n${times.size ? table() : ''}`);
  await rm(home, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
}
