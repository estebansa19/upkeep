// The land as the map shows it: what stays is in color, what is generated again is gray. Each region is drawn once and kept.
import { calm } from './camera.js';
import { outline } from './chunks.js';

const FADE = 240; // milliseconds
const PAINTING = 8; // milliseconds in one frame, so the map keeps moving; what is left comes in the next one
const FADED = { dark: 0.5, light: 0.22 }; // how much of the background gray land takes on
const KEPT_REGIONS = 400, TIME_ALPHA = 0.85;

/** Time spent, in one color from "ten minutes" to "a hundred hours". The program sends 16 steps per doubling. */
export const TIME_FROM = 55, TIME_TO = 200;
const TIME_COLORS = { dark: [[30, 62, 96], [146, 208, 255]], light: [[178, 206, 236], [8, 56, 122]] };

export function timeColor(value, light) {
  const t = Math.min(1, Math.max(0, (value - TIME_FROM) / (TIME_TO - TIME_FROM))), [from, to] = TIME_COLORS[light ? 'light' : 'dark'];
  return from.map((c, i) => Math.round(c + (to[i] - c) * t));
}

export const minutesOf = (value) => 2 ** (value / 16) - 1;

/**
 * What the program answers about regions: { round, regions: [{ key, rx, rz, version, exists (a bit per chunk), time (a value per
 * chunk), pixels (the map with one pixel per chunk), picture (the same as an image) }] }.
 */
export function readLand(buffer) {
  const view = new DataView(buffer), regions = [];
  for (let at = 8; at < buffer.byteLength; ) {
    const rx = view.getInt32(at), rz = view.getInt32(at + 4), version = view.getInt32(at + 8), next = (length) => new Uint8ClampedArray(buffer, (at += length) - length, length);
    next(12);
    regions.push(new Region(rx, rz, version, new Uint8Array(next(128)), next(1024), next(4096)));
  }
  return { round: view.getInt32(0), regions };
}

class Region {
  #picture = null;

  constructor(rx, rz, version, exists, time, pixels) { Object.assign(this, { key: `${rx},${rz}`, rx, rz, version, exists, time, pixels }); }

  get picture() { return this.#picture ??= imageOf(32, this.pixels); }
}

function imageOf(side, pixels) {
  const canvas = new OffscreenCanvas(side, side);
  canvas.getContext('2d').putImageData(new ImageData(pixels, side), 0, 0);
  return canvas;
}

/** Zoomed far out, the regions are drawn in blocks of this many by this many: hundreds of images would take too long. */
export const BLOCK = 8;
const blockOf = (rx, rz) => `block ${Math.floor(rx / BLOCK)},${Math.floor(rz / BLOCK)}`;

export class Land {
  #images = new Map(); // key of a region or block -> { image, tile, before, since, stale, fade }
  #outlines = new Map(); // key -> Path2D, measured in chunks
  #paintUntil = 0;

  /** Before the regions of a frame are drawn. */
  begin() { this.#paintUntil = performance.now() + PAINTING; }

  /** Whether there is an image of a region, maybe an old one. */
  has(key) { return this.#images.has(key); }

  /** Forgets how regions look (all of them without keys). With `fade` the change is shown as a short fade. */
  changed(keys, fade) {
    const regions = (keys ?? []).map((key) => key.split(',').map(Number));
    for (const key of keys ? new Set([...keys, ...regions.map(([rx, rz]) => blockOf(rx, rz))]) : this.#images.keys()) {
      const image = this.#images.get(key);
      if (image) Object.assign(image, { stale: true, fade: fade || (image.stale && image.fade) });
    }
    if (!keys) this.#outlines.clear();
    for (const [rx, rz] of regions) for (const [dx, dz] of [[0, 0], [1, 0], [-1, 0], [0, 1], [0, -1]]) this.#outlines.delete(`${rx + dx},${rz + dz}`);
  }

  forget() {
    this.#images.clear();
    this.#outlines.clear();
  }

  /**
   * Draws a region { key, left, top, width, height } from its image. look: { dimension, showTime, background, light }.
   * Returns whether there is more to draw in the next frame: it is still fading, or there was no time to paint it.
   */
  draw(context, r, tile, now, look) { return this.#draw(context, r.key, r, tile, now, (from) => paint(look.dimension.land.get(r.key), from, look)); }

  /** The same for a block of regions { bx, bz, left, top, width, height }, one pixel per chunk. */
  drawBlock(context, b, now, look) {
    const key = `block ${b.bx},${b.bz}`;
    return this.#draw(context, key, b, key, now, () => paintBlock(b, look));
  }

  #draw(context, key, { left, top, width, height }, tile, now, paint) {
    let known = this.#images.get(key), late = false;
    if (performance.now() > this.#paintUntil && (!known || known.stale || known.tile !== tile)) {
      if (!known) return true;
      late = true;
    }
    if (!known) this.#images.set(key, known = { image: null, tile: null, before: null, since: -FADE, stale: true, fade: false });
    if (tile.width < known.tile?.width) tile = known.tile; // while a new image loads, the old one stays
    if (!late && (known.stale || known.tile !== tile)) {
      const image = paint(tile);
      if (known.image && known.fade) Object.assign(known, { before: known.image, since: now });
      Object.assign(known, { image, tile, stale: false, fade: false });
    }
    const t = calm() ? 1 : Math.min(1, Math.max(0, (now - known.since) / FADE));
    if (t < 1 && known.before) context.drawImage(known.before, left, top, width, height);
    context.globalAlpha = t;
    context.drawImage(known.image, left, top, width, height);
    context.globalAlpha = 1;
    if (t === 1) known.before = null;
    return t < 1 || late;
  }

  /** The line around what stays, as far as it runs through a region. */
  outline(key, rx, rz, plan) {
    if (!this.#outlines.has(key)) this.#outlines.set(key, toPath(outline(plan.keep, rx, rz)));
    return this.#outlines.get(key);
  }

  /** Lets go of regions that are out of view, once there are many. */
  tidy(visible) {
    if (this.#images.size <= KEPT_REGIONS) return;
    const keys = new Set(visible.map((r) => r.key));
    for (const key of this.#images.keys()) if (!keys.has(key)) this.#images.delete(key);
  }
}

const NONE = new Uint8Array(128);
const has = (mask, i) => (mask[i >> 3] >> (i & 7) & 1) === 1;

/** Which chunks of a region are gray: a function of their index, or null for none. */
function grayChunks({ key, exists }, { dimension: { plan, planned }, showTime }) {
  if (showTime) return (i) => has(exists, i);
  if (!planned || !plan.regenerate) return null;
  const keep = plan.keep.regions.get(key) ?? NONE;
  return (i) => has(exists, i) && !has(keep, i);
}

const timeAt = ({ exists, time }, i, light) => has(exists, i) && time[i] >= TIME_FROM && timeColor(time[i], light);

function paint(region, tile, look) {
  const canvas = new OffscreenCanvas(tile.width, tile.height), c = canvas.getContext('2d'), { background, light } = look, gray = grayChunks(region, look);
  c.imageSmoothingEnabled = false;
  c.drawImage(tile, 0, 0);
  if (gray) {
    const mask = chunkImage((i) => gray(i) && background);
    c.globalCompositeOperation = 'saturation';
    c.drawImage(mask, 0, 0, tile.width, tile.height);
    c.globalCompositeOperation = 'source-over';
    c.globalAlpha = FADED[light ? 'light' : 'dark'];
    c.drawImage(mask, 0, 0, tile.width, tile.height);
    c.globalAlpha = 1;
  }
  if (look.showTime) {
    c.globalAlpha = TIME_ALPHA;
    c.drawImage(chunkImage((i) => timeAt(region, i, light)), 0, 0, tile.width, tile.height);
    c.globalAlpha = 1;
  }
  c.globalCompositeOperation = 'destination-out'; // no land here: the background shows
  c.drawImage(chunkImage((i) => !has(region.exists, i) && [0, 0, 0]), 0, 0, tile.width, tile.height);
  return canvas;
}

/** A picture with one pixel per chunk; color(index) gives [r, g, b] or nothing. */
function chunkImage(color) {
  const pixels = new Uint8ClampedArray(4096);
  for (let i = 0; i < 1024; i++) {
    const rgb = color(i);
    if (rgb) pixels.set([...rgb, 255], i * 4);
  }
  return imageOf(32, pixels);
}

/** What paint() does with an image, done with the one pixel of each chunk, for all regions of a block at once. */
function paintBlock({ bx, bz }, look) {
  const side = BLOCK * 32, pixels = new Uint8ClampedArray(side * side * 4), { background, light } = look, faded = FADED[light ? 'light' : 'dark'];
  for (let i = 0; i < BLOCK * BLOCK; i++) {
    const region = look.dimension.land.get(`${bx * BLOCK + i % BLOCK},${bz * BLOCK + Math.floor(i / BLOCK)}`);
    if (!region) continue;
    const start = Math.floor(i / BLOCK) * 32 * side + i % BLOCK * 32, gray = grayChunks(region, look);
    for (let z = 0; z < 32; z++) pixels.set(region.pixels.subarray(z * 128, z * 128 + 128), (start + z * side) * 4);
    for (let n = 0; n < 1024; n++) {
      const at = (start + (n >> 5) * side + (n & 31)) * 4;
      if (gray?.(n)) {
        const bright = 0.3 * pixels[at] + 0.59 * pixels[at + 1] + 0.11 * pixels[at + 2];
        for (let c = 0; c < 3; c++) pixels[at + c] = bright + (background[c] - bright) * faded;
      }
      const spent = look.showTime && timeAt(region, n, light);
      if (spent) for (let c = 0; c < 3; c++) pixels[at + c] += (spent[c] - pixels[at + c]) * TIME_ALPHA;
    }
  }
  return imageOf(side, pixels);
}

/** Around the chunks of `area` in one region, as a path measured in chunks. */
export const outlineOf = (area, rx, rz) => toPath(outline(area, rx, rz));

function toPath(lines) {
  const path = new Path2D();
  for (const [x1, z1, x2, z2] of lines) {
    path.moveTo(x1, z1);
    path.lineTo(x2, z2);
  }
  return path;
}
