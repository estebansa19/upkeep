// Map images, loaded a few at a time, the ones in view first.

const AT_ONCE = 4; // the browser allows six connections, and one is always busy with the events

export class Tiles {
  #address;
  #onLoad;
  #images = new Map();
  #loading = new Set();
  #inView = [];
  #others = [];
  #waiting = new Map(); // name -> functions to call with the image

  /** address(name) gives the URL of an image; names look like "overworld/0/-1,2" (dimension, level, region). */
  constructor(address, onLoad) {
    this.#address = address;
    this.#onLoad = onLoad;
  }

  /** The image, or undefined while it isn't there. */
  image(name) { return this.#images.get(name) ?? undefined; }

  /** What the map shows right now, most important first. Replaces what it asked for before. */
  show(names) {
    this.#inView = names;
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

  forget(dimension) { for (const name of [...this.#images.keys()]) if (name.startsWith(dimension + '/')) this.#images.delete(name); }

  #next() {
    while (this.#loading.size < AT_ONCE) {
      const name = this.#inView.shift() ?? this.#others.shift();
      if (name === undefined) return;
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

/** Smallest image that is still sharp at this many pixels per block. */
export const levelFor = (scale) => (scale > 0.25 ? 0 : scale > 0.0625 ? 1 : 2);

/** Draws a square piece of the map around x, z (blocks) on a small canvas. */
export async function drawThumbnail(canvas, tiles, dimension, regions, { x, z, blocks }) {
  const context = canvas.getContext('2d'), scale = canvas.width / blocks, level = levelFor(scale);
  const first = [Math.floor((x - blocks / 2) / REGION), Math.floor((z - blocks / 2) / REGION)], last = [Math.floor((x + blocks / 2) / REGION), Math.floor((z + blocks / 2) / REGION)];
  for (let rx = first[0]; rx <= last[0]; rx++)
    for (let rz = first[1]; rz <= last[1]; rz++) {
      if (!regions.has(`${rx},${rz}`)) continue;
      const image = await tiles.load(`${dimension}/${level}/${rx},${rz}`);
      if (image) context.drawImage(image, (rx * REGION - x + blocks / 2) * scale, (rz * REGION - z + blocks / 2) * scale, REGION * scale, REGION * scale);
    }
}
