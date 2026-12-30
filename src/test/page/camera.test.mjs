import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { Camera } from '../../main/resources/web/camera.js';

let calm = false, now = 1000;
globalThis.matchMedia = () => ({ matches: calm });
performance.now = () => now;

const camera = () => new Camera(() => ({ w: 800, h: 600 }));
const run = (c, milliseconds) => { for (const end = now + milliseconds; now < end;) c.step(now += 16); };
const near = (a, b, about = 0.01) => assert.ok(Math.abs(a - b) < about, `${a} is not ${b}`);

beforeEach(() => { calm = false; });

test('zooming keeps the block under the mouse in its place, all the way', () => {
  const c = camera(), mouse = { x: 650, y: 120 }, under = c.toBlock(mouse);
  c.zoom(2, mouse);
  for (let i = 0; i < 40; i++) {
    c.step(now += 16);
    near(c.toBlock(mouse).x, under.x);
    near(c.toBlock(mouse).z, under.z);
  }
  near(c.scale, 1);
  assert.ok(!c.moving);
});

test('turns of the wheel add up while the map still glides', () => {
  const c = camera();
  for (let i = 0; i < 3; i++) { c.zoom(1.5, { x: 400, y: 300 }); run(c, 32); }
  run(c, 1000);
  near(c.scale, 0.5 * 1.5 ** 3);
});

test('a flight ends exactly where it should, and holding the map stops it', () => {
  const c = camera();
  c.flyTo({ x: 5000, z: -300, scale: 2 });
  run(c, 100);
  assert.ok(c.x > 0 && c.x < 5000, 'on its way');
  run(c, 500);
  assert.deepEqual([c.x, c.z, c.scale], [5000, -300, 2]);
  c.flyTo({ x: 0, z: 0 });
  run(c, 50);
  c.drag(0, 0);
  assert.ok(!c.moving);
});

test('a thrown map slides on and comes to rest', () => {
  const c = camera();
  c.slide(-1, 0);
  run(c, 100);
  const soon = c.x;
  run(c, 3000);
  assert.ok(soon > 0 && c.x > soon && !c.moving);
});

test('without motion everything is there at once', () => {
  calm = true;
  const c = camera();
  c.zoom(2, { x: 0, y: 0 });
  assert.equal(c.scale, 1);
  c.flyTo({ x: 7, z: 8 });
  assert.deepEqual([c.x, c.z, c.moving], [7, 8, false]);
  c.slide(5, 5);
  assert.ok(!c.moving);
});
