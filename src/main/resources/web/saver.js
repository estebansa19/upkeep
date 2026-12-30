// Saves changes shortly after they are made, in order, and only what changed.

const DELAY = 250;

export class Saver {
  #waiting = new Map(); // dimension -> Set of region keys
  #timer = null;
  #queue = Promise.resolve();
  #masks;
  #send;
  #failed;

  /** masks(dimension, keys) gives the content to save; send(dimension, regions) saves it. */
  constructor(masks, send, failed) {
    this.#masks = masks;
    this.#send = send;
    this.#failed = failed;
  }

  add(dimension, keys) {
    const waiting = this.#waiting.get(dimension) ?? new Set();
    keys.forEach((key) => waiting.add(key));
    this.#waiting.set(dimension, waiting);
    clearTimeout(this.#timer);
    this.#timer = setTimeout(() => this.flush(), DELAY);
  }

  get waiting() { return this.#waiting.size > 0; }

  /** What isn't on its way yet: [dimension, regions] pairs. */
  take() {
    clearTimeout(this.#timer);
    const out = [...this.#waiting].map(([dimension, keys]) => [dimension, this.#masks(dimension, keys)]);
    this.#waiting.clear();
    return out;
  }

  /** Resolves once everything is saved. */
  flush() {
    for (const [dimension, regions] of this.take())
      this.#queue = this.#queue.then(() => this.#send(dimension, regions)).catch(this.#failed);
    return this.#queue;
  }
}
