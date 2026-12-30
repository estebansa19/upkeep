// The map: draws a dimension, and turns the mouse into moves, clicks and paint.
import { Camera } from './camera.js';
import { BLOCK, Land, outlineOf } from './land.js';
import { drawSigns } from './signs.js';
import { levelFor, SMALLEST, tileName } from './tiles.js';

const REGION = 512, CHUNK = 16, CLICK_SLOP = 4;
const light = matchMedia('(prefers-color-scheme: light)');

export class WorldMap {
  mode = 'move'; // or 'keep', 'regenerate'
  brush = 3; // chunks, or 'box' to drag a rectangle
  showTime = false;
  moved = false; // whether somebody moved the map, so it shouldn't move by itself

  #canvas;
  #context;
  #tiles;
  #events;
  #colors;
  #world = null; // its id
  #dimension = null; // { key, plan, land, ready, planned }, see main.js
  #camera = new Camera(() => ({ w: this.#canvas.clientWidth, h: this.#canvas.clientHeight }));
  #land = new Land();
  #pointedAt = null; // the place under the mouse, here or in the list
  #marked = null; // the chunks the open card is about
  #signs = [];
  #pointer = null; // { x, y } in pixels
  #drag = null;
  #spaceDown = false;
  #scheduled = false;

  /** events: onChunk(cx, cz, x, z), onPlace(place), onPointAt(place or null), onPaint(), onPointer(x, z or null), onView() */
  constructor(canvas, tiles, events) {
    this.#canvas = canvas;
    this.#context = canvas.getContext('2d');
    this.#tiles = tiles;
    this.#events = events;
    this.#readColors();
    light.addEventListener('change', () => { this.#readColors(); this.changed(); });
    this.#listen();
    new ResizeObserver(() => this.#resize()).observe(canvas);
  }

  // ---- what to show

  show(world, dimension) {
    this.#world = world;
    this.#dimension = dimension;
    this.#pointedAt = this.#marked = null;
    this.#land.forget();
    this.draw();
  }

  /** Redraws regions whose kept chunks (or all, without keys) changed; `fade` makes the change easy to see. */
  changed(keys, { fade = false } = {}) {
    this.#land.changed(keys, fade);
    this.draw();
  }

  pointAt(place) {
    if (this.#pointedAt === place) return;
    this.#pointedAt = place;
    this.draw();
  }

  /** Draws a line around chunks; null for none. */
  mark(chunks) {
    this.#marked = chunks;
    this.draw();
  }

  draw() {
    if (this.#scheduled) return;
    this.#scheduled = true;
    requestAnimationFrame(() => {
      this.#scheduled = false;
      const now = performance.now();
      if (this.#camera.step(now)) this.#events.onView();
      if (this.#paint(now) || this.#camera.moving) this.draw();
    });
  }

  #readColors() {
    const style = getComputedStyle(document.documentElement), color = (name) => style.getPropertyValue(`--${name}`).trim();
    this.#colors = { map: color('map'), panel: color('panel'), ink: color('ink'), keep: color('keep'), onKeep: color('on-keep'), danger: color('danger'), edge: '#111110' };
    this.#colors.background = [1, 3, 5].map((i) => parseInt(this.#colors.map.slice(i, i + 2), 16));
  }

  #resize() {
    const { clientWidth: w, clientHeight: h } = this.#canvas;
    this.#canvas.width = w * devicePixelRatio;
    this.#canvas.height = h * devicePixelRatio;
    this.draw();
    this.#events.onView();
  }

  // ---- where to look

  get scale() { return this.#camera.scale; }
  toPixel(x, z) { return this.#camera.toPixel(x, z); }

  /** Shows a box of chunks {x1, z1, x2, z2}, at most at `closest` pixels per block. */
  fit(box, { closest = 2, animate = true } = {}) {
    if (!box) return;
    const width = (box.x2 - box.x1 + 1) * CHUNK, height = (box.z2 - box.z1 + 1) * CHUNK, { clientWidth: w, clientHeight: h } = this.#canvas;
    const scale = Math.min(closest, Math.max(1, w - 120) / width, Math.max(1, h - 120) / height);
    this.#camera.flyTo({ x: box.x1 * CHUNK + width / 2, z: box.z1 * CHUNK + height / 2, scale }, { animate });
    this.#viewChanged();
  }

  goTo(x, z) {
    this.moved = true;
    this.#camera.flyTo({ x, z, scale: Math.max(1, this.scale) });
    this.#viewChanged();
  }

  zoom(factor, pixel = { x: this.#canvas.clientWidth / 2, y: this.#canvas.clientHeight / 2 }) {
    this.moved = true;
    this.#camera.zoom(factor, pixel);
    this.#viewChanged();
  }

  pan(dx, dy) {
    this.moved = true;
    this.#camera.nudge(dx, dy);
    this.#viewChanged();
  }

  #viewChanged() {
    this.#events.onView();
    this.draw();
  }

  // ---- drawing

  /** Returns whether something is still fading in. */
  #paint(now) {
    const c = this.#context, { clientWidth: w, clientHeight: h } = this.#canvas;
    c.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
    c.fillStyle = this.#colors.map;
    c.fillRect(0, 0, w, h);
    if (!this.#dimension) return false;
    if (!this.#dimension.plan.places.includes(this.#pointedAt)) this.#pointedAt = null; // there are other places now
    const regions = this.#visibleRegions(w, h), { plan, planned } = this.#dimension, fading = this.#drawLand(regions, now);
    if (plan.regenerate && planned) this.#strokeRegions(regions, (r) => this.#land.outline(r.key, r.rx, r.rz, plan), this.#colors.keep, 2);
    for (const area of new Set([this.#marked, this.#pointedAt?.area])) if (area) this.#strokeRegions(regions, (r) => outlineOf(area, r.rx, r.rz), '#ffffff', 3);
    if (this.mode !== 'move') this.#drawGrid(w, h);
    this.#drawBrush();
    this.#signs = !plan.regenerate ? [] : drawSigns(c, plan.places, {
      toPixel: (x, z) => this.toPixel(x, z), width: w, height: h, colors: this.#colors, pointedAt: this.#pointedAt, isLost: (place) => plan.stateOf(place) === 'lost',
    });
    return fading;
  }

  #visibleRegions(w, h) {
    const side = REGION * this.scale, out = [];
    for (const { key, rx, rz } of this.#dimension.land.values()) {
      const at = this.toPixel(rx * REGION, rz * REGION);
      if (at.x + side >= 0 && at.y + side >= 0 && at.x <= w && at.y <= h) out.push({ key, rx, rz, px: at.x, py: at.y, ...onWholePixels(at.x, at.y, side) });
    }
    const fromMiddle = (r) => (r.px + side / 2 - w / 2) ** 2 + (r.py + side / 2 - h / 2) ** 2;
    return out.sort((a, b) => fromMiddle(a) - fromMiddle(b));
  }

  #drawLand(regions, now) {
    const wanted = levelFor(this.scale * devicePixelRatio), name = (level, r) => tileName(this.#world, this.#dimension, level, r.key);
    const look = { dimension: this.#dimension, showTime: this.showTime, background: this.#colors.background, light: light.matches };
    let fading = false;
    this.#context.imageSmoothingEnabled = this.scale * devicePixelRatio < 1;
    if (wanted === SMALLEST) {
      this.#land.begin();
      for (const block of this.#blocks(regions)) if (this.#land.drawBlock(this.#context, block, now, look)) fading = true;
      return fading;
    }
    this.#land.begin();
    if (!regions.every((r) => this.#land.has(r.key))) for (const block of this.#blocks(regions)) this.#land.drawBlock(this.#context, block, now, look); // until they are painted
    for (const r of regions) {
      const image = [wanted, 0, 1].map((level) => this.#tiles.image(name(level, r))).find(Boolean); // a wrong size is better than a blurred one
      const tile = image || this.#dimension.land.get(r.key).picture;
      if (this.#land.draw(this.#context, r, tile, now, look)) fading = true;
    }
    this.#tiles.show(regions.map((r) => name(wanted, r)));
    this.#land.tidy(regions);
    return fading;
  }

  #blocks(regions) {
    const side = REGION * BLOCK * this.scale, blocks = new Map();
    for (const { rx, rz } of regions) {
      const bx = Math.floor(rx / BLOCK), bz = Math.floor(rz / BLOCK), key = `${bx},${bz}`;
      if (blocks.has(key)) continue;
      const { x, y } = this.toPixel(bx * BLOCK * REGION, bz * BLOCK * REGION);
      blocks.set(key, { bx, bz, ...onWholePixels(x, y, side) });
    }
    return blocks.values();
  }

  /** Lines with a dark edge, so they stand out from sand and snow as well as from forest. */
  #strokeRegions(regions, pathOf, color, width) {
    const c = this.#context, scale = CHUNK * this.scale, paths = regions.map((r) => [r, pathOf(r)]);
    c.lineCap = 'square';
    for (const [style, thick] of [[this.#colors.edge, width + 2], [color, width]])
      for (const [r, path] of paths) {
        c.save();
        c.translate(r.px, r.py);
        c.scale(scale, scale);
        c.strokeStyle = style;
        c.lineWidth = thick / scale;
        c.stroke(path);
        c.restore();
      }
  }

  #drawGrid(w, h) {
    const side = CHUNK * this.scale;
    if (side < 9) return;
    const first = this.#camera.toBlock({ x: 0, y: 0 }), start = this.toPixel(Math.floor(first.x / CHUNK) * CHUNK, Math.floor(first.z / CHUNK) * CHUNK), c = this.#context;
    c.beginPath();
    for (let x = start.x; x < w; x += side) { c.moveTo(Math.round(x) + 0.5, 0); c.lineTo(Math.round(x) + 0.5, h); }
    for (let y = start.y; y < h; y += side) { c.moveTo(0, Math.round(y) + 0.5); c.lineTo(w, Math.round(y) + 0.5); }
    c.strokeStyle = light.matches ? 'rgb(0 0 0 / .14)' : 'rgb(255 255 255 / .14)';
    c.lineWidth = 1;
    c.stroke();
  }

  #drawBrush() {
    if (this.mode === 'move' || !this.#pointer) return;
    const box = this.#drag?.box ? this.#rectangle() : this.#brushBox(this.#chunkAt(this.#pointer)), c = this.#context;
    const from = this.toPixel(box.x1 * CHUNK, box.z1 * CHUNK), to = this.toPixel((box.x2 + 1) * CHUNK, (box.z2 + 1) * CHUNK);
    for (const [color, width] of [[this.#colors.edge, 4], [this.mode === 'keep' ? this.#colors.keep : '#ffffff', 2]]) {
      c.strokeStyle = color;
      c.lineWidth = width;
      c.strokeRect(from.x, from.y, to.x - from.x, to.y - from.y);
    }
  }

  // ---- mouse

  #listen() {
    const canvas = this.#canvas, at = (e) => ({ x: e.offsetX, y: e.offsetY });
    canvas.addEventListener('pointerdown', (e) => {
      canvas.focus();
      canvas.setPointerCapture(e.pointerId);
      this.#press(at(e), e.button !== 0 || this.#spaceDown, e.shiftKey);
    });
    canvas.addEventListener('pointermove', (e) => this.#move(at(e)));
    canvas.addEventListener('pointerup', (e) => this.#release(at(e)));
    canvas.addEventListener('pointercancel', () => this.#release(null));
    canvas.addEventListener('pointerleave', () => {
      this.#pointer = null;
      this.#events.onPointAt(null);
      this.#events.onPointer(null);
      this.draw();
    });
    canvas.addEventListener('contextmenu', (e) => e.preventDefault());
    canvas.addEventListener('wheel', (e) => {
      e.preventDefault();
      const speed = e.deltaMode ? 0.05 : e.ctrlKey ? 0.01 : 0.0018; // lines, a pinch on a touchpad, pixels
      this.zoom(Math.exp(-e.deltaY * speed), at(e));
    }, { passive: false });
    addEventListener('keydown', (e) => { if (e.code === 'Space' && document.activeElement === canvas) { this.#spaceDown = true; e.preventDefault(); } });
    addEventListener('keyup', (e) => { if (e.code === 'Space') this.#spaceDown = false; });
  }

  #chunkAt(pixel) {
    const { x, z } = this.#camera.toBlock(pixel);
    return { cx: Math.floor(x / CHUNK), cz: Math.floor(z / CHUNK) };
  }

  #press(pixel, otherButton, shift) {
    const painting = this.mode !== 'move' && !otherButton && this.#dimension?.ready && this.#dimension.plan.regenerate, box = painting && (shift || this.brush === 'box');
    this.#drag = { start: pixel, last: pixel, painting, box, moved: false, trail: [] };
    this.#camera.stop();
    if (!painting) return;
    this.#dimension.plan.begin();
    if (!box) this.#stroke(pixel, pixel);
  }

  #move(pixel) {
    this.#pointer = pixel;
    const drag = this.#drag;
    if (drag) {
      drag.moved ||= Math.hypot(pixel.x - drag.start.x, pixel.y - drag.start.y) > CLICK_SLOP;
      if (drag.painting && !drag.box) this.#stroke(drag.last, pixel);
      else if (!drag.painting && drag.moved) this.#pull(drag, pixel);
      if (drag.painting || drag.moved) drag.last = pixel;
    } else if (this.mode === 'move') {
      const place = this.#signAt(pixel)?.place ?? null;
      this.#canvas.style.cursor = place ? 'pointer' : '';
      this.#events.onPointAt(place);
    }
    const { x, z } = this.#camera.toBlock(pixel);
    this.#events.onPointer({ x: Math.floor(x), z: Math.floor(z) });
    if (this.mode !== 'move') this.draw();
  }

  #pull(drag, pixel) {
    this.moved = true;
    this.#camera.drag(pixel.x - drag.last.x, pixel.y - drag.last.y);
    drag.trail = [...drag.trail.filter((p) => performance.now() - p.time < 80), { ...pixel, time: performance.now() }];
    this.#viewChanged();
  }

  #release(pixel) {
    const drag = this.#drag;
    this.#drag = null;
    if (!drag) return;
    if (drag.painting) {
      if (drag.box && pixel) this.#paintBox(this.#rectangle(drag));
      this.#dimension.plan.end();
      this.#events.onPaint();
    } else if (pixel && drag.moved) {
      this.#letGo(drag.trail);
    } else if (pixel && this.mode === 'move' && this.#dimension) {
      const sign = this.#signAt(pixel), { cx, cz } = this.#chunkAt(pixel), { x, z } = this.#camera.toBlock(pixel);
      if (sign) this.#events.onPlace(sign.place);
      else this.#events.onChunk(cx, cz, x, z);
    }
    this.draw();
  }

  /** The map slides on with the speed of the last moments of a drag. */
  #letGo(trail) {
    const first = trail[0], last = trail.at(-1), time = last ? last.time - first.time : 0;
    if (time > 15 && performance.now() - last.time < 40) this.#camera.slide((last.x - first.x) / time, (last.y - first.y) / time);
  }

  #signAt({ x, y }) { return this.#signs.findLast((s) => x >= s.x - 2 && x <= s.x + s.w + 2 && y >= s.y - 2 && y <= s.y + s.h + 8); }

  #brushBox({ cx, cz }) {
    const reach = this.brush === 'box' ? 0 : (this.brush - 1) / 2;
    return { x1: cx - reach, z1: cz - reach, x2: cx + reach, z2: cz + reach };
  }

  #rectangle(drag = this.#drag) {
    const a = this.#chunkAt(drag.start), b = this.#chunkAt(drag.last);
    return { x1: Math.min(a.cx, b.cx), z1: Math.min(a.cz, b.cz), x2: Math.max(a.cx, b.cx), z2: Math.max(a.cz, b.cz) };
  }

  /** Paints along the line between two pixels, so fast strokes have no gaps. */
  #stroke(from, to) {
    const a = this.#chunkAt(from), b = this.#chunkAt(to), steps = Math.max(1, Math.abs(b.cx - a.cx), Math.abs(b.cz - a.cz));
    for (let i = 0; i <= steps; i++) this.#paintBox(this.#brushBox({ cx: Math.round(a.cx + (b.cx - a.cx) * i / steps), cz: Math.round(a.cz + (b.cz - a.cz) * i / steps) }));
    this.changed(this.#dimension.plan.touched);
  }

  #paintBox({ x1, z1, x2, z2 }) {
    const { plan } = this.#dimension, on = this.mode === 'keep';
    for (let rx = x1 >> 5; rx <= x2 >> 5; rx++)
      for (let rz = z1 >> 5; rz <= z2 >> 5; rz++) {
        if (!plan.exists.regions.has(`${rx},${rz}`)) continue; // a box over a huge map covers mostly nothing
        for (let cx = Math.max(x1, rx * 32); cx <= Math.min(x2, rx * 32 + 31); cx++)
          for (let cz = Math.max(z1, rz * 32); cz <= Math.min(z2, rz * 32 + 31); cz++) plan.paint(cx, cz, on);
      }
  }
}

/** The same square on whole pixels, so neighbours touch without a seam. */
function onWholePixels(x, y, side) {
  const whole = (v) => Math.round(v * devicePixelRatio) / devicePixelRatio, left = whole(x), top = whole(y);
  return { left, top, width: whole(x + side) - left, height: whole(y + side) - top };
}
