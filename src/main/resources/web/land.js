// The land as the map shows it: what stays is in color, what is generated again is gray. Each region is drawn once and kept.
import { calm } from './camera.js';
import { outline } from './chunks.js';

const FADE = 240; // milliseconds
const FADED = { dark: 0.5, light: 0.22 }; // how much of the background gray land takes on
const KEPT_REGIONS = 400;

/** Time spent, in one color from "ten minutes" to "a hundred hours". The program sends 16 steps per doubling. */
export const TIME_FROM = 55, TIME_TO = 200;
const TIME_COLORS = { dark: [[30, 62, 96], [146, 208, 255]], light: [[178, 206, 236], [8, 56, 122]] };

export function timeColor(value, light) {
  const t = Math.min(1, Math.max(0, (value - TIME_FROM) / (TIME_TO - TIME_FROM))), [from, to] = TIME_COLORS[light ? 'light' : 'dark'];
  return from.map((c, i) => Math.round(c + (to[i] - c) * t));
}

export const minutesOf = (value) => 2 ** (value / 16) - 1;

/**
 * What the program answers about regions: { round, regions: [{ key, version, exists (a bit per chunk), time (a value per chunk),
 * picture (the map with one pixel per chunk) }] }.
 */
export function readLand(buffer) {
  const view = new DataView(buffer), regions = [];
  for (let at = 8; at < buffer.byteLength; ) {
    const key = `${view.getInt32(at)},${view.getInt32(at + 4)}`, version = view.getInt32(at + 8), picture = new OffscreenCanvas(32, 32);
    const next = (length) => new Uint8ClampedArray(buffer, (at += length) - length, length);
    next(12);
    const exists = new Uint8Array(next(128)), time = next(1024);
    picture.getContext('2d').putImageData(new ImageData(next(4096), 32, 32), 0, 0);
    regions.push({ key, version, exists, time, picture });
  }
  return { round: view.getInt32(0), regions };
}

export class Land {
  #regions = new Map(); // key -> { image, tile, before, since, stale, fade }
  #outlines = new Map(); // key -> Path2D, measured in chunks

  /** Forgets how regions look (all of them without keys). With `fade` the change is shown as a short fade. */
  changed(keys, fade) {
    for (const key of keys ?? this.#regions.keys()) {
      const region = this.#regions.get(key);
      if (region) Object.assign(region, { stale: true, fade: fade || (region.stale && region.fade) });
    }
    if (!keys) this.#outlines.clear();
    for (const key of keys ?? []) {
      const [rx, rz] = key.split(',').map(Number);
      for (const [dx, dz] of [[0, 0], [1, 0], [-1, 0], [0, 1], [0, -1]]) this.#outlines.delete(`${rx + dx},${rz + dz}`);
    }
  }

  forget() {
    this.#regions.clear();
    this.#outlines.clear();
  }

  /**
   * Draws a region { key, rx, rz, left, top, width, height } from its image. look: { dimension, showTime, background, light }.
   * Returns whether it is still fading.
   */
  draw(context, r, tile, now, look) {
    let region = this.#regions.get(r.key);
    tile ??= region?.tile; // while a new image loads, the old one stays
    if (!tile) return false;
    if (!region) this.#regions.set(r.key, region = { image: null, tile: null, before: null, since: -FADE, stale: true, fade: false });
    if (region.stale || region.tile !== tile) {
      const image = paint(r, tile, look);
      if (region.image && region.fade) Object.assign(region, { before: region.image, since: now });
      Object.assign(region, { image, tile, stale: false, fade: false });
    }
    const t = calm() ? 1 : Math.min(1, Math.max(0, (now - region.since) / FADE));
    if (t < 1 && region.before) context.drawImage(region.before, r.left, r.top, r.width, r.height);
    context.globalAlpha = t;
    context.drawImage(region.image, r.left, r.top, r.width, r.height);
    context.globalAlpha = 1;
    if (t === 1) region.before = null;
    return t < 1;
  }

  /** The line around what stays, as far as it runs through a region. */
  outline(key, rx, rz, plan) {
    if (!this.#outlines.has(key)) this.#outlines.set(key, toPath(outline(plan.keep, rx, rz)));
    return this.#outlines.get(key);
  }

  /** Lets go of regions that are out of view, once there are many. */
  tidy(visible) {
    if (this.#regions.size <= KEPT_REGIONS) return;
    const keys = new Set(visible.map((r) => r.key));
    for (const key of this.#regions.keys()) if (!keys.has(key)) this.#regions.delete(key);
  }
}

function paint({ key, rx, rz }, tile, { dimension: { plan, land, planned }, showTime, background, light }) {
  const canvas = new OffscreenCanvas(tile.width, tile.height), c = canvas.getContext('2d'), minutes = land.get(key).time;
  const all = (cx, cz) => plan.exists.has(cx, cz), lost = (cx, cz) => all(cx, cz) && !plan.keep.has(cx, cz);
  c.imageSmoothingEnabled = false;
  c.drawImage(tile, 0, 0);
  const gray = showTime ? all : planned && plan.regenerate ? lost : null;
  if (gray) {
    const mask = chunkImage(rx, rz, (cx, cz) => gray(cx, cz) && background);
    c.globalCompositeOperation = 'saturation';
    c.drawImage(mask, 0, 0, tile.width, tile.height);
    c.globalCompositeOperation = 'source-over';
    c.globalAlpha = FADED[light ? 'light' : 'dark'];
    c.drawImage(mask, 0, 0, tile.width, tile.height);
    c.globalAlpha = 1;
  }
  if (showTime) {
    c.globalAlpha = 0.85;
    c.drawImage(chunkImage(rx, rz, (cx, cz, i) => all(cx, cz) && minutes[i] >= TIME_FROM && timeColor(minutes[i], light)), 0, 0, tile.width, tile.height);
    c.globalAlpha = 1;
  }
  c.globalCompositeOperation = 'destination-out'; // no land here: the background shows
  c.drawImage(chunkImage(rx, rz, (cx, cz) => !all(cx, cz) && [0, 0, 0]), 0, 0, tile.width, tile.height);
  return canvas;
}

/** A picture with one pixel per chunk; color(cx, cz, index) gives [r, g, b] or nothing. */
function chunkImage(rx, rz, color) {
  const canvas = new OffscreenCanvas(32, 32), pixels = new ImageData(32, 32);
  for (let i = 0; i < 1024; i++) {
    const rgb = color(rx * 32 + (i & 31), rz * 32 + (i >> 5), i);
    if (rgb) pixels.data.set([...rgb, 255], i * 4);
  }
  canvas.getContext('2d').putImageData(pixels, 0, 0);
  return canvas;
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
