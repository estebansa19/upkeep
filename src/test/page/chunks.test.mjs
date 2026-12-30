import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Chunks, encode, outline } from '../../main/resources/web/chunks.js';

test('chunks are stored the way the program does', () => {
  const chunks = Chunks.of([0, 0], [31, 31], [-1, -1]);
  assert.deepEqual([...chunks.regions.keys()].sort(), ['-1,-1', '0,0']);
  assert.equal(chunks.regions.get('0,0')[0], 1, 'first bit of the first byte');
  assert.equal(chunks.regions.get('0,0')[127], 128, 'last bit of the last byte');
  assert.ok(chunks.has(-1, -1) && !chunks.has(-2, -1));
  assert.ok(Chunks.from({ '0,0': encode(chunks.regions.get('0,0')) }).has(31, 31), 'round trip');
});

test('sets know their size, bounds and what they share', () => {
  const a = Chunks.of([5, 5], [40, -3]), b = Chunks.of([5, 5], [6, 5]);
  assert.equal(a.size, 2);
  assert.equal(a.shared(b), 1);
  assert.deepEqual(a.bounds, { x1: 5, z1: -3, x2: 40, z2: 5 });
  assert.equal(new Chunks().bounds, null);
  b.set(6, 5, false);
  a.set(40, -3, false);
  assert.ok(a.equals(b), 'an emptied region is like none');
});

test('the outline of a block of chunks is four lines, also across regions', () => {
  const chunks = Chunks.of([1, 1], [2, 1], [1, 2], [2, 2]);
  assert.deepEqual(outline(chunks, 0, 0).sort(), [[1, 1, 3, 1], [1, 3, 3, 3], [1, 1, 1, 3], [3, 1, 3, 3]].sort());
  assert.equal(outline(Chunks.of([31, 0], [32, 0]), 0, 0).length, 3, 'no line between neighbours in two regions');
});
