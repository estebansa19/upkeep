// Saves changes shortly after they are made, in order, and only what changed.

const DELAY = 250;

export class Saver {
  #waiting = new Map(); // dimension -> Set of region keys
  #underway = new Set(); // the same as pairs: sent, but not saved for sure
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

  /** What may not be saved when the page closes now, because the browser gives up requests that are on their way: [dimension, regions] pairs. */
  take() {
    clearTimeout(this.#timer);
    const all = new Map();
    for (const [dimension, keys] of [...this.#underway, ...this.#waiting]) all.set(dimension, new Set([...(all.get(dimension) ?? []), ...keys]));
    this.#waiting.clear();
    return [...all].map(([dimension, keys]) => [dimension, this.#masks(dimension, keys)]);
  }

  /** Resolves once everything is saved. */
  flush() {
    clearTimeout(this.#timer);
    for (const changed of this.#waiting) {
      const [dimension, keys] = changed, regions = this.#masks(dimension, keys);
      this.#underway.add(changed);
      this.#queue = this.#queue.then(() => this.#send(dimension, regions)).catch(this.#failed).finally(() => this.#underway.delete(changed));
    }
    this.#waiting.clear();
    return this.#queue;
  }
}
