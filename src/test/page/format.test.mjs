import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ago, contents, count, describe, duration, parsePosition, size, structure, timeLeft } from '../../main/resources/web/format.js';

test('sizes, counts and times', () => {
  assert.equal(size(512), '512 KB');
  assert.equal(size(413 * 1024), '413 MB');
  assert.equal(size(2.1 * 1024 * 1024), '2.1 GB');
  assert.equal(count(1, 'chunk'), '1 chunk');
  assert.equal(count(17562, 'block'), '17,562 blocks');
  assert.equal(duration(45), '45 minutes');
  assert.equal(duration(135), '2 h 15 min');
  assert.equal(duration(6000), '100 hours');
});

test('how long something still takes, once that can be told', () => {
  assert.equal(timeLeft(10, 100, 1000), null, 'too early');
  assert.equal(timeLeft(1, 100, 60_000), null, 'hardly started');
  assert.equal(timeLeft(25, 100, 60_000), 'about 3 minutes left');
  assert.equal(timeLeft(90, 100, 60_000), 'less than a minute left');
  assert.equal(timeLeft(100, 100, 60_000), null, 'done');
});

test('how long ago a world was played', () => {
  const now = Date.UTC(2026, 11, 24), days = (n) => now - n * 86_400_000;
  assert.deepEqual([0.5, 1, 12, 90, 800].map((n) => ago(days(n), now)), ['played today', 'played yesterday', 'played 12 days ago', 'played 3 months ago', 'played 2 years ago']);
  assert.equal(ago(0, now), 'never played');
});

test('positions as people type them', () => {
  assert.deepEqual(parsePosition('120 -340'), { x: 120, z: -340 });
  assert.deepEqual(parsePosition('120, 64, -340'), { x: 120, z: -340 }, 'with a height, as Minecraft shows them');
  assert.equal(parsePosition('home'), null);
  assert.equal(parsePosition('1 2 3 4'), null);
});

test('what is in a place, without the zeros', () => {
  const nothing = { blocks: 0, workstations: 0, filledContainers: 0, ownedMobs: 0, traders: 0, portals: 0, hours: 0 };
  assert.deepEqual(contents(nothing), []);
  assert.deepEqual(contents({ ...nothing, blocks: 1200, filledContainers: 3, workstations: 9, ownedMobs: 1 }), ['1,200 blocks', '3 chests', '1 pet']);
  assert.deepEqual(describe({ kind: 'SPAWN', contents: nothing }), ['new players start here']);
  assert.deepEqual(describe({ kind: 'SPAWN', contents: { ...nothing, blocks: 2 } }), ['2 blocks']);
  assert.equal(structure('minecraft:village_plains'), 'village plains');
});
