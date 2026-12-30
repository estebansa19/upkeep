// Where the map looks, and how it glides from one view to the next.

const FARTHEST = 0.004, CLOSEST = 8; // pixels per block
const FLIGHT = 380, NUDGE = 140, CATCH_UP = 65, SLIDE = 220; // milliseconds

export const calm = () => matchMedia('(prefers-reduced-motion: reduce)').matches;

const limit = (scale) => Math.min(CLOSEST, Math.max(FARTHEST, scale));

export class Camera {
  x = 0; // the block in the middle
  z = 0;
  scale = 0.5; // pixels per block
  #size;
  #goal = null; // where the glide ends: { x, z, scale }
  #move = null; // (milliseconds since the last frame, milliseconds in all) => whether it has arrived
  #started = 0;
  #last = 0;

  /** size() gives { w, h } in pixels. */
  constructor(size) { this.#size = size; }

  toBlock({ x, y }) {
    const { w, h } = this.#size();
    return { x: this.x + (x - w / 2) / this.scale, z: this.z + (y - h / 2) / this.scale };
  }

  toPixel(x, z) {
    const { w, h } = this.#size();
    return { x: (x - this.x) * this.scale + w / 2, y: (z - this.z) * this.scale + h / 2 };
  }

  get moving() { return this.#move !== null; }

  /** Moves on to `now`. Returns whether it moved. */
  step(now) {
    if (!this.#move) return false;
    const since = Math.max(0, now - this.#last), all = Math.max(0, now - this.#started);
    this.#last = Math.max(now, this.#last);
    if (this.#move(since, all)) this.stop();
    return true;
  }

  stop() { this.#move = this.#goal = null; }

  /** Glides to a view. `scale` stays as it is when left out. */
  flyTo({ x, z, scale = this.scale }, { time = FLIGHT, animate = true } = {}) {
    const from = { x: this.x, z: this.z, scale: this.scale }, goal = { x, z, scale: limit(scale) };
    if (!animate) time = 0;
    this.#glide(goal, (_, all) => {
      const t = time ? Math.min(1, all / time) : 1, eased = 1 - (1 - t) ** 3;
      this.x = from.x + (goal.x - from.x) * eased;
      this.z = from.z + (goal.z - from.z) * eased;
      this.scale = from.scale * (goal.scale / from.scale) ** eased;
      return t === 1;
    });
  }

  /** Zooms, keeping the block under `at` in its place. Several turns of the wheel add up. */
  zoom(factor, at) {
    const { w, h } = this.#size(), under = this.toBlock(at), scale = limit((this.#goal?.zooms ? this.#goal.scale : this.scale) * factor);
    const centered = (s) => ({ x: under.x - (at.x - w / 2) / s, z: under.z - (at.y - h / 2) / s });
    this.#glide({ ...centered(scale), scale, zooms: true }, (since) => {
      const left = Math.log(scale / this.scale) * Math.exp(-since / CATCH_UP), arrived = Math.abs(left) < 0.003;
      this.scale = arrived ? scale : scale / Math.exp(left);
      Object.assign(this, centered(this.scale));
      return arrived;
    });
  }

  /** Moves by pixels at once, as if somebody held the map. */
  drag(dx, dy) {
    this.stop();
    this.x -= dx / this.scale;
    this.z -= dy / this.scale;
  }

  /** The same with a glide, for the keyboard. */
  nudge(dx, dy) {
    const from = this.#goal ?? this;
    this.flyTo({ x: from.x - dx / this.scale, z: from.z - dy / this.scale, scale: from.scale }, { time: NUDGE });
  }

  /** Slides on after the map was let go at this speed (pixels per millisecond). */
  slide(vx, vy) {
    if (calm() || Math.hypot(vx, vy) < 0.15) return;
    this.#glide(null, (since, all) => {
      const speed = Math.exp(-all / SLIDE);
      this.x -= vx * speed * since / this.scale;
      this.z -= vy * speed * since / this.scale;
      return speed < 0.02;
    });
  }

  #glide(goal, move) {
    this.#goal = goal;
    this.#move = move;
    this.#started = this.#last = performance.now();
    if (!goal || !calm()) return;
    Object.assign(this, { x: goal.x, z: goal.z, scale: goal.scale });
    this.stop();
  }
}
