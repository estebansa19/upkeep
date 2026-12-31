import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Saver } from '../../main/resources/web/saver.js';

test('changes are saved in order, together, and only once', async () => {
  const sent = [], saver = new Saver((dimension, keys) => [...keys].sort().join(' '), async (dimension, regions) => { sent.push(`${dimension}: ${regions}`); }, assert.fail);
  saver.add('overworld', ['0,0']);
  saver.add('overworld', ['0,0', '1,0']);
  saver.add('the_nether', ['5,5']);
  await saver.flush();
  await saver.flush();
  assert.deepEqual(sent, ['overworld: 0,0 1,0', 'the_nether: 5,5']);
});

test('what is not saved yet can be taken when the page closes', () => {
  const saver = new Saver((dimension, keys) => [...keys], assert.fail, assert.fail);
  saver.add('overworld', ['0,0']);
  assert.deepEqual(saver.take(), [['overworld', ['0,0']]]);
  assert.deepEqual(saver.take(), []);
});

test('what is on its way when the page closes is taken too, until it is saved', async () => {
  let confirm;
  const answer = new Promise((resolve) => { confirm = resolve; });
  const saver = new Saver((dimension, keys) => [...keys], () => answer, assert.fail);
  saver.add('overworld', ['0,0']);
  const saved = saver.flush();
  saver.add('overworld', ['1,0']);
  assert.deepEqual(saver.take(), [['overworld', ['0,0', '1,0']]]);
  confirm();
  await saved;
  assert.deepEqual(saver.take(), []);
});

test('a failed save is reported and does not stop the next one', async () => {
  const errors = [], sent = [];
  const saver = new Saver((dimension) => dimension, async (dimension) => { if (dimension === 'bad') throw new Error('disk full'); sent.push(dimension); }, (e) => errors.push(e.message));
  saver.add('bad', ['0,0']);
  saver.add('good', ['0,0']);
  await saver.flush();
  assert.deepEqual([errors, sent], [['disk full'], ['good']]);
});
