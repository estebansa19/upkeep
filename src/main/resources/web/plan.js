// What to keep of one dimension, with undo.
import { Chunks, encode } from './chunks.js';

const EMPTY = new Uint8Array(128);

export class Plan {
  exists = new Chunks();
  keep = new Chunks();
  places = [];
  regenerate = true;
  margin = 1;
  #undo = [];
  #redo = [];
  #suggested = new Chunks();
  #before = null; // the masks a change in progress started from
  #onChange;

  /** Whether this is exactly what is suggested. Then new builds are kept too, without asking. */
  automatic = true;

  /** Goes up with every change somebody makes. */
  changes = 0;

  /** onChange gets the keys of the regions that changed. */
  constructor(onChange) { this.#onChange = onChange; }

  /** Takes over what the program answered. With `undoable`, what was kept until now can be brought back. */
  load({ keep, places, regenerate, margin }, { undoable = false } = {}) {
    const before = this.keep, known = new Map(this.places.map((p) => [p.id, p])); // whoever shows a place can go on when it is the same
    this.keep = Chunks.from(keep);
    this.places = places.map((p) => {
      const id = JSON.stringify(p);
      return known.get(id) ?? { ...p, id, core: Chunks.from(p.core), area: Chunks.from(p.area) };
    });
    Object.assign(this, { regenerate, margin });
    this.#suggested = new Chunks();
    for (const place of this.places) place.area.forEach((cx, cz) => this.#suggested.set(cx, cz, true));
    this.automatic = this.keep.equals(this.#suggested);
    this.#redo = [];
    if (!undoable) this.#undo = [];
    else if (!before.equals(this.keep)) {
      const keys = [...new Set([...before.regions.keys(), ...this.keep.regions.keys()])];
      this.#undo.push({ before: masks(before, keys), after: masks(this.keep, keys) });
    }
  }

  /** Changes chunks inside `edit`; everything it does is one step to undo. */
  change(edit) {
    this.begin();
    edit();
    this.end();
  }

  /** Whether somebody is painting right now. */
  get changing() { return this.#before !== null; }

  begin() { this.#before = new Map(); }

  /** Keeps or gives up one chunk. Land that was never generated can't be kept. */
  paint(cx, cz, on) {
    if (this.keep.has(cx, cz) === on || (on && !this.exists.has(cx, cz))) return;
    const key = `${cx >> 5},${cz >> 5}`;
    if (!this.#before.has(key)) this.#before.set(key, (this.keep.regions.get(key) ?? EMPTY).slice());
    this.keep.set(cx, cz, on);
  }

  paintAll(chunks, on) { chunks.forEach((cx, cz) => this.paint(cx, cz, on)); }

  /** Keeps or gives up a place. Land it shares with another kept place stays. */
  toggle(place, on) {
    const others = on ? [] : this.places.filter((p) => p !== place && this.stateOf(p) !== 'lost');
    this.change(() => place.area.forEach((cx, cz) => { if (!others.some((p) => p.area.has(cx, cz))) this.paint(cx, cz, on); }));
  }

  /** Regions touched since begin(). */
  get touched() { return [...(this.#before?.keys() ?? [])]; }

  end() {
    const before = this.#before;
    this.#before = null;
    if (!before?.size) return;
    this.#undo.push({ before, after: masks(this.keep, [...before.keys()]) });
    this.#redo = [];
    this.#changed(before.keys());
  }

  get canUndo() { return this.#undo.length > 0; }
  get canRedo() { return this.#redo.length > 0; }
  undo() { this.#step(this.#undo, this.#redo, 'before'); }
  redo() { this.#step(this.#redo, this.#undo, 'after'); }

  #step(from, to, side) {
    const step = from.pop();
    if (!step) return;
    to.push(step);
    for (const [key, mask] of step[side]) this.keep.regions.set(key, mask.slice());
    this.#changed(step[side].keys());
  }

  #changed(keys) {
    this.changes++;
    this.automatic = this.keep.equals(this.#suggested);
    this.#onChange([...keys]);
  }

  /** Regions as the program wants them: {"rx,rz": base64}. */
  encoded(keys) { return Object.fromEntries([...keys].map((key) => [key, encode(this.keep.regions.get(key) ?? EMPTY)])); }

  /** "kept", "partly" or "lost": judged by the chunks with something in them, not by the extra land around. */
  stateOf(place) {
    const kept = place.core.shared(this.keep);
    return kept === 0 ? 'lost' : kept === place.core.size ? 'kept' : 'partly';
  }
}

const masks = (chunks, keys) => new Map(keys.map((key) => [key, (chunks.regions.get(key) ?? EMPTY).slice()]));
