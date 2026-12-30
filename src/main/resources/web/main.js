// Connects the parts: the program's state, the map, the side panel and the dialogs.
import { get, listen, post, postOnExit, url } from './api.js';
import { hideCard, moveCard, setUpCard, showChunkCard, showPlaceCard } from './card.js';
import { Chunks, decode } from './chunks.js';
import { CreateDialog } from './create.js';
import { $, element, fill, toast } from './dom.js';
import { duration, number, parsePosition, title } from './format.js';
import { minutesOf, TIME_FROM, TIME_TO, timeColor } from './land.js';
import { WorldMap } from './map.js';
import { Panel } from './panel.js';
import { Plan } from './plan.js';
import { Saver } from './saver.js';
import { setUpStart, showWorlds } from './start.js';
import { Tiles } from './tiles.js';

/**
 * What every part looks at. dimensions: key -> { key, label, regions, plan, time (region key -> a value per chunk),
 * loaded (regions so far), round (of the scan), ready }. checked: the rounds that the report is about.
 */
const app = { world: null, dimensions: new Map(), current: null, versions: [], version: '', report: null, checked: '', reading: 0, state: {} };

const tiles = new Tiles((name) => {
  const [dimension, level, region] = name.split('/'), [rx, rz] = region.split(',');
  return url('tile', { world: app.world.id, dimension, level, rx, rz, round: app.dimensions.get(dimension).round }); // the browser reuses what has the same address
}, () => map.draw());

const map = new WorldMap($('map'), tiles, {
  onPointer: showSpot,
  onView: () => { moveCard(map); showScale(); },
  onPaint: afterChange,
  onPointAt: pointAt,
  onPlace: openPlace,
  onChunk: openChunk,
});

const panel = new Panel(app, tiles, {
  switchTo, togglePlace, keepIssues, pointAt, create: () => dialog.open(), setMargin: follow,
  showPlace: (place) => { map.moved = true; map.fit(place.area.bounds, { closest: 3 }); },
  showIssue: async (issue) => { await switchTo(app.dimensions.get(issue.dimension)); map.goTo(issue.x, issue.z); },
  setRegenerate: async (on) => {
    app.current.plan.regenerate = on;
    await post('regenerate', { dimension: app.current.key, on });
    showCurrent();
    check();
  },
});

const dialog = new CreateDialog(app, {
  changeVersion: (version) => { app.version = version; check(); }, keepIssues, saved: () => saver.flush(),
});

const saver = new Saver((dimension, keys) => app.dimensions.get(dimension).plan.encoded(keys),
  (dimension, regions) => post('edit', { dimension, regions }), (e) => toast(`Could not save: ${e.message}`));

// ---- worlds

async function openWorld(path) {
  await post('open', { path });
  await loadWorld();
}

let loadingWorld = null;

function loadWorld() { return loadingWorld ??= readWorld().finally(() => { loadingWorld = null; }); }

async function readWorld() {
  await saver.flush();
  const world = await get('world');
  if (!world.id) {
    app.world = null;
    showScreen('start');
    return showWorlds(openWorld);
  }
  const versions = await get('versions');
  checks++; // an answer about the old world doesn't count any more
  app.dimensions.forEach((d) => tiles.forget(d.key)); // from here on without waiting: the map must not ask for the old world's images again
  Object.assign(app, { world, versions, version: versions[0], report: null, checked: '', reading: 0 });
  app.dimensions = new Map(world.dimensions.map(({ key, label, regions }) => [key, {
    key, label, regions, time: new Map(), loaded: 0, round: 0, ready: false,
    plan: new Plan((keys) => { map.changed(keys, { fade: true }); saver.add(key, keys); }),
  }]));
  document.title = `${world.name} – Upkeep`;
  panel.showWorld();
  panel.showSummary();
  showScreen('app');
  await switchTo([...app.dimensions.values()][0]);
  if (app.state.world === world.id) onState(app.state);
}

function showScreen(name) { for (const screen of ['start', 'app']) $(screen).hidden = screen !== name; }

/** Before anything is read, only the outer size of the world is known. */
function fitRegions(regions) {
  if (!regions.length) return;
  const xs = regions.map((r) => r[0]), zs = regions.map((r) => r[1]);
  map.fit({ x1: Math.min(...xs) * 32, z1: Math.min(...zs) * 32, x2: Math.max(...xs) * 32 + 31, z2: Math.max(...zs) * 32 + 31 }, { animate: false });
}

/** After the plan of the dimension on the map changed as a whole. */
function showCurrent() {
  if (!canEdit()) setMode('move');
  hideCard();
  map.changed(null, { fade: true });
  panel.showDimension();
  showLegend();
}

async function switchTo(dimension) {
  if (app.current === dimension) return;
  app.current = dimension;
  if (!canEdit()) setMode('move');
  hideCard();
  map.show(dimension);
  panel.showDimension();
  panel.showSummary();
  showLegend();
  map.moved = false;
  if (dimension.ready) fitPlaces();
  else fitRegions(dimension.regions);
  await readDimension(dimension);
}

// ---- reading a dimension, while the program scans it

async function readDimension(d) {
  if (d.busy) return d.busy;
  d.busy = readNewRegions(d).finally(() => { d.busy = null; });
  return d.busy;
}

async function readNewRegions(d) {
  while (true) {
    const { round, regions } = await get('land', { dimension: d.key, from: d.loaded });
    if (round !== d.round) { // the world changed on disk, so everything is read again
      if (d.round) tiles.forget(d.key);
      const again = d.round > 0;
      Object.assign(d, { round, loaded: 0, ready: false });
      if (again) continue;
    }
    for (const r of regions) {
      d.plan.exists.regions.set(`${r.rx},${r.rz}`, decode(r.exists));
      d.time.set(`${r.rx},${r.rz}`, decode(r.time));
    }
    d.loaded += regions.length;
    if (d === app.current) map.changed(regions.map((r) => `${r.rx},${r.rz}`));
    if (regions.length) continue;
    const scan = app.state.world === app.world.id ? app.state.scan[d.key] : null; // the state may still be about the world before
    if (d.ready || !scan?.ready || scan.round !== round) return;
    if (d.loaded < scan.done) continue;
    d.plan.load(await get('plan', { dimension: d.key }));
    d.ready = true;
    if (d === app.current) {
      showCurrent();
      if (!map.moved) fitPlaces();
    }
  }
}

function onState(state) {
  app.state = state;
  dialog.onState(state);
  if (state.world !== (app.world?.id ?? 0)) { loadWorld(); return; }
  if (!state.scan) return;
  const scans = Object.entries(state.scan), done = scans.reduce((n, [, s]) => n + s.done, 0), total = scans.reduce((n, [, s]) => n + s.total, 0);
  const allRead = scans.every(([, s]) => s.ready), round = scans.map(([, s]) => s.round).join();
  app.reading = allRead ? 1 : done / Math.max(1, total);
  const now = state.scan[app.current?.key];
  if (now && (now.done > app.current.loaded || now.round !== app.current.round || (now.ready && !app.current.ready))) readDimension(app.current);
  $('locked').hidden = !state.locked;
  if (!allRead) panel.showSummary();
  else if (app.checked !== round) {
    app.checked = round;
    check();
  }
}

// ---- changes

/** Asks the program what creating the world would do now. Only the last answer counts. */
let checks = 0;

async function check() {
  const mine = ++checks;
  await saver.flush();
  if (mine !== checks || app.reading < 1) return;
  try {
    const [report] = await Promise.all([get('check', { version: app.version }), readDimension(app.current)]); // the answer appears together with the places
    if (mine !== checks) return;
    app.report = report;
    panel.showSummary();
    dialog.update();
  } catch (e) {
    if (mine === checks) toast(e.message);
  }
}

function afterChange() {
  hideCard();
  panel.updatePlaces();
  check();
}

function togglePlace(place, keep) {
  app.current.plan.toggle(place, keep);
  afterChange();
  if (!keep) toast(`${title(place)} will be generated again`, undo);
}

async function keepIssues(issues) {
  for (const issue of issues) {
    const d = app.dimensions.get(issue.dimension);
    await readDimension(d);
    d.plan.change(() => d.plan.paintAll(Chunks.from(issue.fix), true));
  }
  afterChange();
}

/** Takes over a selection the program answered. What was kept until now is one undo away. */
async function replacePlan(route, body, said) {
  const d = app.current;
  await saver.flush();
  d.plan.load(await post(route, { dimension: d.key, ...body }), { undoable: true });
  showCurrent();
  check();
  toast(said, d.plan.canUndo ? undo : null);
}

function follow(margin) { return replacePlan('follow', { margin }, 'Using the suggestions'); }

function pointAt(place) {
  map.pointAt(place);
  panel.pointAt(place);
}

function openPlace(place) {
  panel.pointAt(place, { scroll: true });
  map.mark(place.area);
  showPlaceCard(place, app.current.plan.stateOf(place), (keep) => togglePlace(place, keep));
  moveCard(map);
}

async function openChunk(cx, cz, x, z) {
  const d = app.current, chunk = d.plan.exists.has(cx, cz) ? await get('chunk', { dimension: d.key, cx, cz }) : { exists: false };
  const state = !d.plan.regenerate ? null : d.plan.keep.has(cx, cz) ? 'kept' : 'lost';
  map.mark(Chunks.of([cx, cz]));
  showChunkCard({ cx, cz, chunk, state }, { x, z }, (keep) => {
    d.plan.change(() => d.plan.paint(cx, cz, keep));
    afterChange();
  });
  moveCard(map);
}

// ---- what the bar below the map says

function showSpot(at) {
  $('position').textContent = at ? `${at.x}, ${at.z}` : '';
  $('spot').textContent = at && app.current?.ready ? describeSpot(at.x >> 4, at.z >> 4) : '';
}

function describeSpot(cx, cz) {
  const { plan, time } = app.current;
  if (!plan.exists.has(cx, cz)) return 'Not explored yet';
  const minutes = Math.round(minutesOf(time.get(`${cx >> 5},${cz >> 5}`)[(cz & 31) * 32 + (cx & 31)]));
  return `${!plan.regenerate || plan.keep.has(cx, cz) ? 'Stays' : 'Generated again'}${minutes > 0 ? `, ${duration(minutes)} spent here` : ''}`;
}

const ROUND_LENGTHS = [8, 16, 32, 64, 128, 256, 512, 1000, 2000, 5000, 10_000, 20_000];

function showScale() {
  const blocks = ROUND_LENGTHS.findLast((n) => n * map.scale <= 110) ?? ROUND_LENGTHS[0], [bar, text] = $('scale').children;
  bar.style.width = `${blocks * map.scale}px`;
  text.textContent = `${number(blocks)} blocks`;
}

const HINTS = { move: '', keep: 'The right mouse button moves the map', regenerate: 'The right mouse button moves the map' };

// ---- controls

const canEdit = () => app.current?.ready && app.current.plan.regenerate;

function setMode(mode) {
  if (mode !== 'move' && !canEdit()) return;
  map.mode = mode;
  hideCard();
  for (const b of document.querySelectorAll('[data-mode]')) b.setAttribute('aria-pressed', String(b.dataset.mode === mode));
  $('brushes').hidden = mode === 'move';
  $('hint').textContent = HINTS[mode];
  $('map').dataset.mode = mode;
  map.draw();
}

function setBrush(size) {
  map.brush = size;
  for (const b of document.querySelectorAll('[data-brush]')) b.setAttribute('aria-pressed', String(b.dataset.brush === String(size)));
  map.draw();
}

function toggleTime() {
  map.showTime = !map.showTime;
  $('timeView').setAttribute('aria-pressed', String(map.showTime));
  showLegend();
  map.changed(null, { fade: true });
}

function showLegend() {
  const swatch = (name) => element('i', { class: `swatch ${name}` });
  if (!map.showTime) {
    fill($('legend'), ...(app.current?.plan.regenerate ? [swatch('keep'), 'Stays', swatch('regenerate'), 'Generated again'] : ['All of this stays']));
    return;
  }
  const bar = element('canvas', { width: 120, height: 10 }), context = bar.getContext('2d'), light = matchMedia('(prefers-color-scheme: light)').matches;
  for (let x = 0; x < 120; x++) {
    context.fillStyle = `rgb(${timeColor(TIME_FROM + x * (TIME_TO - TIME_FROM) / 120, light).join(' ')})`;
    context.fillRect(x, 0, 1, 10);
  }
  fill($('legend'), '10 minutes', bar, '100 hours');
}

function fitPlaces() {
  const { plan } = app.current, box = plan.regenerate && plan.places.length ? Chunks.from({}) : null;
  if (box) for (const place of plan.places) { const b = place.area.bounds; box.set(b.x1, b.z1, true); box.set(b.x2, b.z2, true); }
  map.fit((box ?? plan.exists).bounds, { animate: map.moved });
}

const undo = () => { app.current.plan.undo(); afterChange(); };
const redo = () => { app.current.plan.redo(); afterChange(); };

function everything(keep) {
  const { plan } = app.current;
  plan.change(() => plan.paintAll(keep ? plan.exists : plan.keep, keep));
  afterChange();
  toast(keep ? 'Everything stays' : 'Nothing stays', undo);
}

async function importSelection(file) {
  try {
    await replacePlan('import', { text: await file.text() }, 'Selection imported');
  } catch (e) {
    toast(e.message);
  }
}

async function exportSelection() {
  await saver.flush();
  element('a', { href: url('export', { dimension: app.current.key }), download: `${app.world.name} ${app.current.label}.csv` }).click();
}

const BRUSHES = [1, 3, 7, 15, 'box'];
const nextBrush = (step) => setBrush(BRUSHES[Math.max(0, Math.min(BRUSHES.length - 1, BRUSHES.indexOf(map.brush) + step))]);

const KEYS = {
  m: () => setMode('move'), k: () => setMode('keep'), r: () => setMode('regenerate'), f: fitPlaces, t: toggleTime,
  '[': () => nextBrush(-1), ']': () => nextBrush(1), '+': () => map.zoom(1.5), '=': () => map.zoom(1.5), '-': () => map.zoom(1 / 1.5),
  ArrowLeft: () => map.pan(80, 0), ArrowRight: () => map.pan(-80, 0), ArrowUp: () => map.pan(0, 80), ArrowDown: () => map.pan(0, -80),
  Escape: () => { hideCard(); setMode('move'); },
};

function onKey(e) {
  if ($('app').hidden || document.querySelector('dialog[open]') || e.target.matches('input:not([type=checkbox]), select')) return;
  const ctrl = e.ctrlKey || e.metaKey, key = e.key.length === 1 ? e.key.toLowerCase() : e.key;
  if (key.startsWith('Arrow') && e.target !== $('map') && e.target !== document.body) return; // the list scrolls with these
  const action = ctrl ? { z: e.shiftKey ? redo : undo, y: redo }[key] : KEYS[key];
  if (!action || e.altKey) return;
  e.preventDefault();
  action();
}

function setUpControls() {
  for (const b of document.querySelectorAll('[data-mode]')) b.addEventListener('click', () => setMode(b.dataset.mode));
  for (const b of document.querySelectorAll('[data-brush]')) b.addEventListener('click', () => setBrush(Number(b.dataset.brush) || 'box'));
  const clicks = {
    undo, redo, timeView: toggleTime, zoomIn: () => map.zoom(1.5), zoomOut: () => map.zoom(1 / 1.5), fitPlaces, keepAll: () => everything(true), keepNone: () => everything(false),
    importButton: () => $('importFile').click(), exportButton: exportSelection, followAgain: () => follow(app.current.plan.margin), helpButton: () => $('helpDialog').showModal(),
    otherWorld: () => { $('app').hidden = true; $('start').hidden = false; showWorlds(openWorld); },
  };
  for (const [id, action] of Object.entries(clicks)) $(id).addEventListener('click', action);
  $('importFile').addEventListener('change', (e) => {
    if (e.target.files[0]) importSelection(e.target.files[0]);
    e.target.value = '';
  });
  $('goTo').addEventListener('submit', (e) => {
    e.preventDefault();
    const at = parsePosition($('goToInput').value);
    if (at) map.goTo(at.x, at.z);
    else toast('Type a position like 120, -340');
  });
  addEventListener('keydown', onKey);
  addEventListener('focus', () => { if (app.world) post('refresh').catch(() => {}); }); // the world may have been played meanwhile
  addEventListener('pagehide', () => { for (const [dimension, regions] of saver.take()) postOnExit('edit', { dimension, regions }); });
}

setUpCard(() => map.mark(null));
setUpControls();
setMode('move');
setBrush(3);
setUpStart(openWorld);
await loadWorld();
listen(onState, (lost) => { $('lost').hidden = !lost; });
