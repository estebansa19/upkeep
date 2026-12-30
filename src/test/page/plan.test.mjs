import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Chunks } from '../../main/resources/web/chunks.js';
import { Plan } from '../../main/resources/web/plan.js';

const masks = (...points) => { const plan = new Plan(() => {}), chunks = Chunks.of(...points); plan.keep = chunks; return plan.encoded(chunks.regions.keys()); };
const house = { kind: 'BUILD', core: masks([1, 1]), area: masks([1, 1], [2, 1]) }, farm = { kind: 'FARM', core: masks([3, 1]), area: masks([2, 1], [3, 1]) };

function plan() {
  const changes = [], p = new Plan((keys) => changes.push(...keys));
  p.exists = Chunks.of([1, 1], [2, 1], [3, 1], [40, 1]);
  p.load({ keep: masks([1, 1], [2, 1], [3, 1]), places: [house, farm], regenerate: true, margin: 1 });
  return { p, changes };
}

test('painting is one step to undo, and land that never existed is left alone', () => {
  const { p, changes } = plan();
  p.change(() => { p.paint(40, 1, true); p.paint(99, 1, true); p.paint(1, 1, false); });
  assert.ok(p.keep.has(40, 1) && !p.keep.has(99, 1) && !p.keep.has(1, 1));
  assert.deepEqual(changes.sort(), ['0,0', '1,0'], 'only regions that changed are saved');
  p.undo();
  assert.ok(!p.keep.has(40, 1) && p.keep.has(1, 1));
  assert.ok(!p.canUndo && p.canRedo);
  p.redo();
  assert.ok(p.keep.has(40, 1) && !p.keep.has(1, 1));
});

test('what was painted by hand can be brought back after the suggestions replaced it', () => {
  const { p } = plan(), suggested = { keep: masks([1, 1], [2, 1], [3, 1]), places: [house, farm], regenerate: true, margin: 1 };
  p.change(() => p.paint(40, 1, true));
  p.load(suggested, { undoable: true });
  assert.ok(p.automatic && !p.keep.has(40, 1));
  p.undo();
  assert.ok(!p.automatic && p.keep.has(40, 1));
  p.load({ ...suggested, keep: masks([1, 1], [2, 1], [3, 1], [40, 1]) }, { undoable: true });
  p.undo();
  assert.ok(!p.keep.has(40, 1), 'the same selection again is not a step');
});

test('a stroke that changes nothing is not a step', () => {
  const { p, changes } = plan();
  p.change(() => p.paint(1, 1, true));
  assert.ok(!p.canUndo);
  assert.equal(changes.length, 0);
});

test('giving up a place leaves the land it shares with the next one', () => {
  const { p } = plan();
  const [first, second] = p.places;
  p.toggle(first, false);
  assert.ok(!p.keep.has(1, 1) && p.keep.has(2, 1));
  assert.equal(p.stateOf(first), 'lost');
  assert.equal(p.stateOf(second), 'kept');
  p.toggle(second, false);
  assert.equal(p.keep.size, 0, 'nobody needs it any more');
});

test('undoing back to the suggestions is following them again', () => {
  const { p } = plan();
  assert.ok(p.automatic);
  p.toggle(p.places[0], false);
  assert.ok(!p.automatic);
  p.undo();
  assert.ok(p.automatic);
});
