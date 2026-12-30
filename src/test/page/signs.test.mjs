import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Chunks } from '../../main/resources/web/chunks.js';

globalThis.Path2D = class {};
const { drawSigns } = await import('../../main/resources/web/signs.js');

const context = new Proxy({}, { get: (_, name) => (name === 'measureText' ? (text) => ({ width: text.length * 7 }) : () => {}), set: () => true });
const place = (kind, cx, cz, size = 1) => {
  const area = new Chunks();
  for (let x = 0; x < size; x++) for (let z = 0; z < size; z++) area.set(cx + x, cz + z, true);
  return { kind, x: (cx + size / 2) * 16, z: (cz + size / 2) * 16, area };
};
const draw = (places, options = {}) => drawSigns(context, places, { toPixel: (x, z) => ({ x, y: z }), width: 1000, height: 800, colors: {}, pointedAt: null, isLost: () => false, ...options });
const overlap = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

test('a sign stands above the land of its place, so the build stays visible', () => {
  const [sign] = draw([place('HOME', 10, 10, 6)]);
  assert.equal(sign.label, 'Home');
  assert.ok(sign.y + sign.h < 160);
});

test('without room the most important place keeps its name, and nothing covers it', () => {
  const signs = draw([place('HOME', 20, 20), place('BUILD', 22, 20), place('PORTAL', 20, 21), place('FARM', 21, 20)]);
  const home = signs.find((s) => s.place.kind === 'HOME');
  assert.equal(home.label, 'Home');
  assert.equal(signs.length, 4, 'every place can still be clicked');
  for (const s of signs) assert.ok(s === home || s.dot || !overlap(s, home), s.place.kind);
});

test('the place under the mouse shows its name, on top of the others', () => {
  const places = [place('HOME', 20, 20), place('PORTAL', 21, 20)], signs = draw(places, { pointedAt: places[1] });
  assert.equal(signs.at(-1).place, places[1]);
  assert.equal(signs.at(-1).label, 'Portal');
});

test('places out of view have no sign', () => {
  assert.equal(draw([place('HOME', 500, 20), place('BUILD', 20, -40)]).length, 0);
});
