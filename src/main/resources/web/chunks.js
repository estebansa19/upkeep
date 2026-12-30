// A set of chunks: 1024 bits per region of 32x32 chunks, the same layout Upkeep uses on disk.

const SIZE = 128;
export const regionKey = (cx, cz) => `${cx >> 5},${cz >> 5}`;
const bit = (cx, cz) => (cz & 31) * 32 + (cx & 31);

export const decode = (base64) => Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
export const encode = (bytes) => btoa(String.fromCharCode(...bytes));

export class Chunks {
  regions = new Map();

  static from(masks) {
    const chunks = new Chunks();
    for (const [key, mask] of Object.entries(masks)) chunks.regions.set(key, decode(mask));
    return chunks;
  }

  static of(...points) {
    const chunks = new Chunks();
    for (const [cx, cz] of points) chunks.set(cx, cz, true);
    return chunks;
  }

  has(cx, cz) {
    const region = this.regions.get(regionKey(cx, cz)), i = bit(cx, cz);
    return region !== undefined && (region[i >> 3] >> (i & 7) & 1) === 1;
  }

  set(cx, cz, on) {
    const key = regionKey(cx, cz), i = bit(cx, cz);
    let region = this.regions.get(key);
    if (!region) this.regions.set(key, region = new Uint8Array(SIZE));
    if (on) region[i >> 3] |= 1 << (i & 7);
    else region[i >> 3] &= ~(1 << (i & 7));
  }

  get size() {
    let n = 0;
    for (const region of this.regions.values()) for (let b of region) for (; b; b &= b - 1) n++;
    return n;
  }

  /** How many chunks are in both sets. */
  shared(other) {
    let n = 0;
    for (const [key, region] of this.regions) {
      const theirs = other.regions.get(key);
      if (theirs) for (let i = 0; i < SIZE; i++) for (let b = region[i] & theirs[i]; b; b &= b - 1) n++;
    }
    return n;
  }

  equals(other) {
    const within = (a, b) => [...a.regions].every(([key, region]) => b.regions.has(key) ? region.every((v, i) => v === b.regions.get(key)[i]) : !region.some(Boolean));
    return within(this, other) && within(other, this);
  }

  /** {x1, z1, x2, z2} in chunks, both ends included; null when empty. */
  get bounds() {
    let box = null;
    this.forEach((cx, cz) => {
      box ??= { x1: cx, z1: cz, x2: cx, z2: cz };
      box.x1 = Math.min(box.x1, cx);
      box.x2 = Math.max(box.x2, cx);
      box.z1 = Math.min(box.z1, cz);
      box.z2 = Math.max(box.z2, cz);
    });
    return box;
  }

  forEach(visit) {
    for (const [key, region] of this.regions) {
      const [rx, rz] = key.split(',').map(Number);
      for (let i = 0; i < 1024; i++) if (region[i >> 3] >> (i & 7) & 1) visit(rx * 32 + (i & 31), rz * 32 + (i >> 5));
    }
  }
}

/** The outline of a region's part of a set as line segments [x1, z1, x2, z2], in chunks from the region's corner. */
export function outline(chunks, rx, rz) {
  const lines = [], mask = chunks.regions.get(`${rx},${rz}`);
  if (!mask?.some(Boolean)) return lines; // each edge belongs to the region with the kept chunk
  const inside = (x, z) => (x >= 0 && z >= 0 && x < 32 && z < 32 ? (mask[(z * 32 + x) >> 3] >> (x & 7) & 1) === 1 : chunks.has(rx * 32 + x, rz * 32 + z));
  for (let a = 0; a < 32; a++) {
    // straight runs become one line
    let runs = [null, null, null, null];
    for (let b = 0; b <= 32; b++) {
      const edge = b === 32 ? [false, false, false, false] : [
        inside(b, a) && !inside(b, a - 1), inside(b, a) && !inside(b, a + 1), inside(a, b) && !inside(a - 1, b), inside(a, b) && !inside(a + 1, b),
      ];
      runs = runs.map((start, side) => {
        if (edge[side]) return start ?? b;
        if (start !== null) lines.push(side < 2 ? [start, a + side, b, a + side] : [a + side - 2, start, a + side - 2, b]);
        return null;
      });
    }
  }
  return lines;
}
