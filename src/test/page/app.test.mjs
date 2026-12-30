// The whole app, used like a person would, in a real browser and on a small real world.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readdir, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { findBrowser, Page, until } from './browser.mjs';

const { UPKEEP_JAVA, UPKEEP_JAR, UPKEEP_TEST_CLASS_PATH, CI } = process.env;
const skip = !findBrowser() && !CI ? 'no Chrome or Edge here' : !UPKEEP_JAR ? 'run it through build.java' : false;

test('the app', { skip, timeout: 180_000 }, async (t) => {
  const folder = await mkdtemp(join(tmpdir(), 'upkeep-page-')), saves = join(folder, 'saves'), world = join(saves, 'Demo'), data = join(folder, 'data');
  await mkdir(saves);
  execFileSync(UPKEEP_JAVA, ['-cp', UPKEEP_TEST_CLASS_PATH, 'io.github.estebansa19.upkeep.DemoWorld', world]);
  const upkeep = spawn(UPKEEP_JAVA, [`-Duser.home=${folder}`, '-jar', UPKEEP_JAR, '--no-window', '--port', '0', '--data-dir', data], {
    stdio: ['ignore', 'pipe', 'inherit'],
    env: { ...process.env, APPDATA: folder }, // with user.home: it must never find the worlds of whoever runs this
  });
  let page = null;
  t.after(async () => {
    await page?.close();
    upkeep.kill();
    await rm(folder, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
  });
  const address = await new Promise((resolve) => upkeep.stdout.on('data', (d) => { const m = /http:\S+/.exec(d); if (m) resolve(m[0]); }));
  page = await Page.open(address);

  const saved = async () => {
    const [own] = await readdir(join(data, 'worlds')), file = join(data, 'worlds', own, 'selections', 'overworld.csv');
    return existsSync(file) ? readFile(file, 'utf8') : '';
  };
  const step = (name, f) => t.test(name, async () => {
    await f();
    assert.deepEqual(page.errors.splice(0), [], 'errors in the console');
  });

  await step('finds no worlds but its own', async () => {
    await page.untilText('#worlds', /No worlds found/);
  });

  await step('says what is wrong with a path that is not a world', async () => {
    await page.type('#folder', folder);
    await page.click('#openFolder button');
    await page.untilText('#openFolder .error', /no Minecraft world/);
    page.errors.length = 0; // the browser logs the refused request
  });

  await step('finds what was built, without a click', async () => {
    await page.type('#folder', world);
    await page.click('#openFolder button');
    await page.untilText('#checkSummary', /Every place found is kept/);
    assert.equal(await page.text('#worldName'), 'Demo');
    assert.equal(await page.text('#placeCount'), '4');
    assert.match(await page.text('.place'), /Storage[^]*blocks/);
    assert.ok(!await page.shows('#handMade'));
  });

  await step('warns when a place would be lost, and keeps it again', async () => {
    await page.click('.place input');
    await page.untilText('#checkSummary', /1 place would be lost/);
    assert.equal(await page.text('#placeCount'), '3 of 4');
    await page.click('#checkSummary');
    await page.click('.issue.danger button', 'Keep it');
    await page.untilText('#checkSummary', /Every place found is kept/);
    assert.ok(!await page.shows('#handMade'), 'back to the suggestions');
  });

  await step('paints, undoes and redoes', async () => {
    await page.key('k');
    await page.click('[data-brush="3"]');
    await page.drag([[900, 200], [960, 240]]);
    await until('the change to be saved', async () => /automatic=false/.test(await saved()));
    const painted = await saved();
    await page.key('z', { ctrl: true });
    await until('the undo to be saved', async () => /automatic=true/.test(await saved()));
    await page.key('y', { ctrl: true });
    await until('the redo to be saved', async () => await saved() === painted);
    await page.key('m');
  });

  await step('does not lose a change made just before the page closes', async () => {
    const before = await saved();
    await page.click('[data-mode=regenerate]');
    await page.drag([[700, 300], [1100, 600]], { shift: true });
    await page.send('Page.reload');
    await page.untilText('#checkSummary', /kept|lost/);
    assert.notEqual(await saved(), before);
    await page.click('#followAgain');
    await until('the suggestions', async () => /automatic=true/.test(await saved()));
  });

  await step('shows what is in a chunk', async () => {
    await page.type('#goToInput', '490 138');
    await page.key('Enter');
    await until('the map to be there', async () => {
      await page.hover(850, 430);
      return /^4[89]\d, 1[234]\d$/.test(await page.text('#position'));
    });
    await page.drag([[850, 430]]);
    await page.untilText('#card', /120 blocks[^]*Regenerate it/);
  });

  await step('copies a dimension that is not regenerated as it is', async () => {
    await page.click('.tabs button', 'Nether');
    await page.untilText('#legend', /All of this stays/);
    await page.click('#regenerate');
    await page.untilText('#legend', /New land/);
    await page.click('#regenerate');
    await page.untilText('#legend', /All of this stays/);
    await page.click('.tabs button', 'Overworld');
  });

  await step('creates the new world', async () => {
    await page.untilText('#checkSummary', /Every place found is kept/);
    await page.click('#createButton');
    assert.equal(await page.run(() => document.querySelector('#newName').value), 'Demo (regenerated)');
    await page.click('#createNow');
    await page.untilText('#createTitle', /Your new world is ready/);
    assert.ok(existsSync(join(saves, 'Demo (regenerated)', 'level.dat')));
    await page.click('#createDialog button', 'Done');
  });

  await step('says when Upkeep is gone', async () => {
    upkeep.kill();
    await until('the message', () => page.shows('#lost'));
    page.errors.length = 0; // the browser logs the lost connection
  });
});
