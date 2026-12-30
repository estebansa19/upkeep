// The map: draws a dimension, and turns the mouse into moves, clicks and paint.
import { outline } from './chunks.js';
import { PLACE_ICONS } from './dom.js';
import { levelFor } from './tiles.js';

const REGION = 512, CHUNK = 16, CLICK_SLOP = 4, PIN = 13;
const KEEP = '#34d399', LOST = '#fbb315', DARK = '#0d1017';
const icons = Object.fromEntries(Object.entries(PLACE_ICONS).map(([kind, path]) => [kind, new Path2D(path)]));

/** Hours in one color, from "a few minutes" to "a hundred hours": [r, g, b, a] for the 16-steps-per-doubling value of the program. */
export function timeColor(value) {
  if (value < 48) return [13, 16, 23, 150]; // less than 7 minutes
  const t = Math.min(1, (value - 48) / 152);
  return [90 + 165 * t, 40 + 180 * t, 10 + 160 * t * t, 190];
}

export class WorldMap {
  mode = 'move'; // or 'keep', 'regenerate'
  brush = 3;
  showTime = false;
  highlight = null; // a place
  moved = false; // whether somebody moved the map, so it shouldn't move by itself

  #canvas;
  #context;
  #tiles;
  #events;
  #dimension = null; // { key, plan, time }
  #camera = { x: 0, z: 0, scale: 0.5 };
  #shades = new Map(); // region key -> canvas with a pixel per chunk
  #outlines = new Map(); // region key -> Path2D in chunks
  #pins = [];
  #pointer = null; // { x, y } in pixels
  #drag = null;
  #spaceDown = false;
  #scheduled = false;
  #flight = null;

  /** events: onChunk(cx, cz, pixel), onPlace(place, pixel), onPaint(), onPointer(x, z or null), onView() */
  constructor(canvas, tiles, events) {
    this.#canvas = canvas;
    this.#context = canvas.getContext('2d');
    this.#tiles = tiles;
    this.#events = events;
    this.#listen();
    new ResizeObserver(() => this.#resize()).observe(canvas);
  }

  // ---- what to show

  show(dimension) {
    this.#dimension = dimension;
    this.highlight = null;
    this.changed();
  }

  /** Redraws regions whose kept chunks (or all, without keys) changed. */
  changed(keys) {
    if (!keys) {
      this.#shades.clear();
      this.#outlines.clear();
    } else {
      for (const key of keys) {
        const [rx, rz] = key.split(',').map(Number);
        this.#shades.delete(key);
        for (const [dx, dz] of [[0, 0], [1, 0], [-1, 0], [0, 1], [0, -1]]) this.#outlines.delete(`${rx + dx},${rz + dz}`);
      }
    }
    this.draw();
  }

  draw() {
    if (this.#scheduled) return;
    this.#scheduled = true;
    requestAnimationFrame(() => {
      this.#scheduled = false;
      this.#paint();
    });
  }

  get #size() { return { w: this.#canvas.clientWidth, h: this.#canvas.clientHeight }; }

  #resize() {
    const ratio = devicePixelRatio, { w, h } = this.#size;
    this.#canvas.width = w * ratio;
    this.#canvas.height = h * ratio;
    this.draw();
  }

  // ---- camera

  toBlock(pixel) {
    const { w, h } = this.#size, { x, z, scale } = this.#camera;
    return { x: x + (pixel.x - w / 2) / scale, z: z + (pixel.y - h / 2) / scale };
  }

  toPixel(x, z) {
    const { w, h } = this.#size, c = this.#camera;
    return { x: (x - c.x) * c.scale + w / 2, y: (z - c.z) * c.scale + h / 2 };
  }

  /** Shows a box of chunks {x1, z1, x2, z2}, at most at `sharpest` pixels per block. */
  fit(box, { sharpest = 2, animate = true } = {}) {
    if (!box) return;
    const { w, h } = this.#size, width = (box.x2 - box.x1 + 1) * CHUNK, height = (box.z2 - box.z1 + 1) * CHUNK;
    const scale = Math.min(sharpest, (w - 120) / width, (h - 160) / height);
    this.#flyTo({ x: box.x1 * CHUNK + width / 2, z: box.z1 * CHUNK + height / 2, scale: this.#limit(scale) }, animate);
  }

  goTo(x, z) {
    this.moved = true;
    this.#flyTo({ x, z, scale: Math.max(1, this.#camera.scale) }, true);
  }

  zoom(factor, pixel) {
    const { w, h } = this.#size, at = pixel ?? { x: w / 2, y: h / 2 }, under = this.toBlock(at), scale = this.#limit(this.#camera.scale * factor);
    this.moved = true;
    this.#flight = null;
    this.#camera = { x: under.x - (at.x - w / 2) / scale, z: under.z - (at.y - h / 2) / scale, scale };
    this.#viewChanged();
  }

  pan(dx, dy) {
    this.moved = true;
    this.#flight = null;
    this.#camera.x -= dx / this.#camera.scale;
    this.#camera.z -= dy / this.#camera.scale;
    this.#viewChanged();
  }

  #limit(scale) { return Math.min(8, Math.max(0.004, scale)); }

  #viewChanged() {
    this.#events.onView();
    this.draw();
  }

  #flyTo(target, animate) {
    const from = { ...this.#camera }, start = performance.now(), flight = this.#flight = {};
    const time = animate && !matchMedia('(prefers-reduced-motion: reduce)').matches ? 350 : 0;
    const step = (now) => {
      if (this.#flight !== flight) return;
      const t = time ? Math.min(1, (now - start) / time) : 1, eased = 1 - (1 - t) ** 3;
      this.#camera = { x: from.x + (target.x - from.x) * eased, z: from.z + (target.z - from.z) * eased, scale: from.scale * (target.scale / from.scale) ** eased };
      this.#viewChanged();
      if (t < 1) requestAnimationFrame(step);
    };
    step(start);
  }

  // ---- drawing

  #paint() {
    const c = this.#context, ratio = devicePixelRatio, { w, h } = this.#size;
    c.setTransform(ratio, 0, 0, ratio, 0, 0);
    c.fillStyle = DARK;
    c.fillRect(0, 0, w, h);
    if (!this.#dimension) return;
    const regions = this.#visibleRegions(), { plan, ready } = this.#dimension;
    this.#drawTiles(regions);
    c.imageSmoothingEnabled = false;
    if (this.showTime || (plan.regenerate && ready)) for (const r of regions) c.drawImage(this.#shade(r), r.left, r.top, r.width, r.height);
    if (plan.regenerate) this.#strokeRegions(regions, (r) => this.#outline(r), KEEP, 1.5);
    if (this.highlight) this.#strokeRegions(regions, (r) => toPath(outline(this.highlight.area, r.rx, r.rz)), '#ffffff', 2.5);
    if (this.mode !== 'move') this.#drawGrid(w, h);
    this.#drawBrush();
    this.#drawPins(w, h);
  }

  #visibleRegions() {
    const { w, h } = this.#size, side = REGION * this.#camera.scale, out = [];
    for (const key of this.#dimension.plan.exists.regions.keys()) {
      const [rx, rz] = key.split(',').map(Number), at = this.toPixel(rx * REGION, rz * REGION);
      if (at.x + side >= 0 && at.y + side >= 0 && at.x <= w && at.y <= h) out.push({ key, rx, rz, px: at.x, py: at.y, side, ...snapped(at.x, at.y, side) });
    }
    const middle = (r) => (r.px + side / 2 - w / 2) ** 2 + (r.py + side / 2 - h / 2) ** 2;
    return out.sort((a, b) => middle(a) - middle(b));
  }

  #drawTiles(regions) {
    const wanted = levelFor(this.#camera.scale * devicePixelRatio), missing = [], c = this.#context;
    c.imageSmoothingEnabled = this.#camera.scale * devicePixelRatio < 1;
    for (const r of regions) {
      const name = (level) => `${this.#dimension.key}/${level}/${r.key}`;
      const image = [wanted, 0, 1, 2].map((level) => this.#tiles.image(name(level))).find(Boolean); // a wrong size is better than nothing
      if (image) c.drawImage(image, r.left, r.top, r.width, r.height);
      missing.push(name(wanted));
    }
    this.#tiles.show(missing.filter((name) => !this.#tiles.image(name)));
  }

  #shade({ key, rx, rz }) {
    let shade = this.#shades.get(key);
    if (shade) return shade;
    shade = new OffscreenCanvas(32, 32);
    const { plan, time } = this.#dimension, pixels = new ImageData(32, 32), minutes = time.get(key);
    for (let i = 0; i < 1024; i++) {
      const cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
      if (!plan.exists.has(cx, cz)) continue;
      if (this.showTime) pixels.data.set(timeColor(minutes[i]), i * 4);
      else if (!plan.keep.has(cx, cz)) pixels.data.set([13, 16, 23, 178], i * 4);
    }
    shade.getContext('2d').putImageData(pixels, 0, 0);
    this.#shades.set(key, shade);
    return shade;
  }

  #outline({ key, rx, rz }) {
    if (!this.#outlines.has(key)) this.#outlines.set(key, toPath(outline(this.#dimension.plan.keep, rx, rz)));
    return this.#outlines.get(key);
  }

  #strokeRegions(regions, path, color, width) {
    const c = this.#context, scale = CHUNK * this.#camera.scale;
    c.strokeStyle = color;
    c.lineCap = 'square';
    for (const r of regions) {
      c.save();
      c.translate(r.px, r.py);
      c.scale(scale, scale);
      c.lineWidth = width / scale;
      c.stroke(path(r));
      c.restore();
    }
  }

  #drawGrid(w, h) {
    const side = CHUNK * this.#camera.scale;
    if (side < 9) return;
    const first = this.toBlock({ x: 0, y: 0 }), c = this.#context, start = this.toPixel(Math.floor(first.x / CHUNK) * CHUNK, Math.floor(first.z / CHUNK) * CHUNK);
    c.beginPath();
    for (let x = start.x; x < w; x += side) { c.moveTo(Math.round(x) + 0.5, 0); c.lineTo(Math.round(x) + 0.5, h); }
    for (let y = start.y; y < h; y += side) { c.moveTo(0, Math.round(y) + 0.5); c.lineTo(w, Math.round(y) + 0.5); }
    c.strokeStyle = 'rgba(255, 255, 255, .13)';
    c.lineWidth = 1;
    c.stroke();
  }

  #drawBrush() {
    if (this.mode === 'move' || !this.#pointer) return;
    const box = this.#drag?.box ? this.#rectangle() : this.#brushBox(this.#chunkAt(this.#pointer));
    const from = this.toPixel(box.x1 * CHUNK, box.z1 * CHUNK), to = this.toPixel((box.x2 + 1) * CHUNK, (box.z2 + 1) * CHUNK), c = this.#context;
    c.strokeStyle = this.mode === 'keep' ? KEEP : '#ffffff';
    c.lineWidth = 2;
    c.setLineDash(this.mode === 'keep' ? [] : [5, 4]);
    c.strokeRect(from.x, from.y, to.x - from.x, to.y - from.y);
    c.setLineDash([]);
  }

  #drawPins(w, h) {
    const c = this.#context, taken = [];
    this.#pins = [];
    for (const place of this.#dimension.plan.regenerate ? this.#dimension.plan.places : []) {
      const at = this.toPixel(place.x, place.z);
      if (at.x < -PIN || at.y < -PIN || at.x > w + PIN || at.y > h + PIN) continue;
      const lost = this.#dimension.plan.stateOf(place) === 'lost', crowded = taken.some((t) => Math.hypot(t.x - at.x, t.y - at.y) < PIN * 1.7);
      const radius = crowded ? 4 : PIN; // the first of a crowd gets the icon: places come most important first
      c.beginPath();
      c.arc(at.x, at.y, radius, 0, 2 * Math.PI);
      c.fillStyle = lost ? DARK : KEEP;
      c.fill();
      c.strokeStyle = lost ? LOST : DARK;
      c.lineWidth = lost ? 2 : 1.5;
      c.setLineDash(lost && !crowded ? [4, 3] : []);
      c.stroke();
      c.setLineDash([]);
      if (!crowded) {
        c.save();
        c.translate(at.x - 8, at.y - 8);
        c.scale(16 / 24, 16 / 24);
        c.fillStyle = lost ? LOST : DARK;
        c.fill(icons[place.kind], 'evenodd');
        c.restore();
        taken.push(at);
      }
      this.#pins.push({ ...at, radius: radius + 3, place });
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
      this.#events.onPointer(null);
      this.draw();
    });
    canvas.addEventListener('contextmenu', (e) => e.preventDefault());
    canvas.addEventListener('wheel', (e) => {
      e.preventDefault();
      this.zoom(Math.exp(-e.deltaY * (e.deltaMode ? 0.05 : 0.0016)), at(e));
    }, { passive: false });
    addEventListener('keydown', (e) => { if (e.code === 'Space' && document.activeElement === canvas) { this.#spaceDown = true; e.preventDefault(); } });
    addEventListener('keyup', (e) => { if (e.code === 'Space') this.#spaceDown = false; });
  }

  #chunkAt(pixel) {
    const { x, z } = this.toBlock(pixel);
    return { cx: Math.floor(x / CHUNK), cz: Math.floor(z / CHUNK) };
  }

  #press(pixel, otherButton, shift) {
    const painting = this.mode !== 'move' && !otherButton && this.#dimension?.plan.regenerate;
    this.#drag = { start: pixel, last: pixel, painting, box: painting && shift, moved: false };
    if (!painting) return;
    this.#dimension.plan.begin();
    if (!shift) this.#stroke(pixel, pixel);
  }

  #move(pixel) {
    this.#pointer = pixel;
    const drag = this.#drag;
    if (drag) {
      drag.moved ||= Math.hypot(pixel.x - drag.start.x, pixel.y - drag.start.y) > CLICK_SLOP;
      if (drag.painting && !drag.box) this.#stroke(drag.last, pixel);
      else if (!drag.painting && drag.moved) this.pan(pixel.x - drag.last.x, pixel.y - drag.last.y);
      if (drag.painting || drag.moved) drag.last = pixel;
    } else {
      this.#canvas.style.cursor = this.#pinAt(pixel) && this.mode === 'move' ? 'pointer' : '';
    }
    const { x, z } = this.toBlock(pixel);
    this.#events.onPointer({ x: Math.floor(x), z: Math.floor(z) });
    if (this.mode !== 'move') this.draw();
  }

  #release(pixel) {
    const drag = this.#drag;
    this.#drag = null;
    if (!drag) return;
    if (drag.painting) {
      if (drag.box && pixel) this.#paintBox(this.#rectangle(drag));
      this.#dimension.plan.end();
      this.#events.onPaint();
    } else if (pixel && !drag.moved && this.mode === 'move' && this.#dimension) {
      const pin = this.#pinAt(pixel), { cx, cz } = this.#chunkAt(pixel);
      if (pin) this.#events.onPlace(pin.place, pixel);
      else this.#events.onChunk(cx, cz, pixel);
    }
    this.draw();
  }

  #pinAt({ x, y }) { return this.#pins.findLast((p) => Math.hypot(p.x - x, p.y - y) <= p.radius); }

  #brushBox({ cx, cz }) {
    const reach = (this.brush - 1) / 2;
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
function snapped(x, y, side) {
  const ratio = devicePixelRatio, whole = (v) => Math.round(v * ratio) / ratio, left = whole(x), top = whole(y);
  return { left, top, width: whole(x + side) - left, height: whole(y + side) - top };
}

function toPath(lines) {
  const path = new Path2D();
  for (const [x1, z1, x2, z2] of lines) {
    path.moveTo(x1, z1);
    path.lineTo(x2, z2);
  }
  return path;
}
