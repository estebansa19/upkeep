// Map images, loaded a few at a time, the ones in view first.

const AT_ONCE = [4, 24]; // per level; the browser hands over what arrived once per frame, so a few small ones at a time would take many frames
const KEPT = 150; // a large image takes a megabyte

/** An image never changes: when a region does, it gets another version, and with it another name. */
export const tileName = (world, dimension, level, region) => [world, dimension.key, level, region, dimension.land.get(region).version].join('/');

const levelOf = (name) => name.split('/')[2];

export class Tiles {
  #address;
  #onLoad;
  #images = new Map(); // name -> image, or null when there is none; the last ones used are at the end
  #loading = new Set();
  #inView = [];
  #others = [];
  #waiting = new Map(); // name -> functions to call with the image

  /** address(name) gives the URL of an image, see tileName. */
  constructor(address, onLoad) {
    this.#address = address;
    this.#onLoad = onLoad;
  }

  /** The image, or undefined while it isn't there. */
  image(name) { return this.#images.get(name) ?? undefined; }

  /** What the map shows right now, most important first. Replaces what it asked for before. */
  show(names) {
    for (const name of names) {
      const image = this.#images.get(name);
      if (image === undefined) continue;
      this.#images.delete(name);
      this.#images.set(name, image);
    }
    this.#inView = names.filter((name) => !this.#images.has(name));
    for (const name of this.#images.keys()) {
      if (this.#images.size <= Math.max(KEPT, 2 * names.length)) break;
      this.#images.delete(name);
    }
    this.#next();
  }

  load(name) {
    if (this.#images.has(name)) return Promise.resolve(this.image(name));
    return new Promise((resolve) => {
      this.#waiting.set(name, [...(this.#waiting.get(name) ?? []), resolve]);
      this.#others.push(name);
      this.#next();
    });
  }

  #next() {
    while (true) {
      const from = this.#inView.length ? this.#inView : this.#others, [name] = from;
      if (name === undefined || this.#loading.size >= AT_ONCE[levelOf(name)]) return;
      from.shift();
      if (!this.#images.has(name) && !this.#loading.has(name)) this.#fetch(name);
    }
  }

  #fetch(name) {
    this.#loading.add(name);
    const image = new Image();
    const done = (result) => {
      this.#loading.delete(name);
      this.#images.set(name, result);
      this.#waiting.get(name)?.forEach((resolve) => resolve(result ?? undefined));
      this.#waiting.delete(name);
      this.#onLoad();
      this.#next();
    };
    image.onload = () => image.decode().then(() => done(image), () => done(null));
    image.onerror = () => done(null);
    image.src = this.#address(name);
  }
}

const REGION = 512; // blocks

/** Smallest image that is still sharp at this many pixels per block. The last one, SMALLEST, came with the land itself. */
export const SMALLEST = 2;
export const levelFor = (scale) => (scale > 0.25 ? 0 : scale > 0.0625 ? 1 : SMALLEST);

/** Draws a square piece of the map around x, z (blocks) on a small canvas. */
export async function drawThumbnail(canvas, tiles, world, dimension, { x, z, blocks }) {
  const context = canvas.getContext('2d'), scale = canvas.width / blocks, level = levelFor(scale);
  const first = [Math.floor((x - blocks / 2) / REGION), Math.floor((z - blocks / 2) / REGION)], last = [Math.floor((x + blocks / 2) / REGION), Math.floor((z + blocks / 2) / REGION)];
  for (let rx = first[0]; rx <= last[0]; rx++)
    for (let rz = first[1]; rz <= last[1]; rz++) {
      const key = `${rx},${rz}`, land = dimension.land.get(key);
      if (!land) continue;
      const image = level === SMALLEST ? land.picture : await tiles.load(tileName(world, dimension, level, key));
      if (image) context.drawImage(image, (rx * REGION - x + blocks / 2) * scale, (rz * REGION - z + blocks / 2) * scale, REGION * scale, REGION * scale);
    }
}
