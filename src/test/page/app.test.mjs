// The whole app, used like a person would, in a real browser and on a small real world.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readdir, readFile, rm, utimes } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { findBrowser, Page, until } from './browser.mjs';

const { UPKEEP_JAVA, UPKEEP_JAR, UPKEEP_TEST_CLASS_PATH, CI } = process.env;
const skip = !findBrowser() && !CI ? 'no Chrome or Edge here' : !UPKEEP_JAR ? 'run it through build.java' : false;

test('the app', { skip, timeout: 180_000 }, async (t) => {
  const folder = await mkdtemp(join(tmpdir(), 'upkeep-page-')), saves = join(folder, 'saves'), world = join(saves, 'Demo'), data = join(folder, 'data');
  await mkdir(saves);
  const make = (type, ...args) => execFileSync(UPKEEP_JAVA, ['-cp', UPKEEP_TEST_CLASS_PATH, `io.github.estebansa19.upkeep.${type}`, ...args]);
  make('DemoWorld', world);
  make('SceneryWorld', join(folder, 'Green'), 'Green', '4', 'small');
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
  let failed = false; // each step goes on where the one before ended
  const step = (name, f) => t.test(name, { skip: failed && 'an earlier step failed' }, async () => {
    failed = true;
    await f();
    assert.deepEqual(page.errors.splice(0), [], 'errors in the console');
    failed = false;
  });

  await step('finds no worlds but its own', async () => {
    await page.untilText('#worlds', /No worlds in the usual/);
  });

  await step('says what is wrong with a path that is not a world', async () => {
    await page.type('#folder', folder);
    await page.click('#openFolder button');
    await page.untilText('#openFolder .error', /no Minecraft world/);
    page.errors.length = 0; // the browser logs the refused request
  });

  await step('finds what was built, without a click', async () => {
    await page.run(() => { // whether anything could be edited before the world was read
      window.early = 0;
      new MutationObserver(() => {
        if (/Looking for/.test(document.querySelector('#places').innerText) && !document.querySelector('[data-mode=keep]').disabled) window.early++;
      }).observe(document.body, { subtree: true, childList: true, attributes: true });
    });
    await page.type('#folder', world);
    await page.click('#openFolder button');
    await page.untilText('#checkSummary', /Everything you built stays/);
    assert.equal(await page.text('#worldName'), 'Demo');
    assert.equal(await page.text('#placeCount'), '4');
    assert.match(await page.text('.place'), /Storage[^]*blocks/);
    assert.match(await page.text('.tabs button'), /Overworld[^]*chunks stay/);
    assert.ok(!await page.shows('#handMade'));
    assert.equal(await page.run(() => window.early), 0, 'no editing while the world is read');
  });

  await step('warns when a place would be lost, and brings it back', async () => {
    const top = () => page.run(() => document.querySelector('.place').getBoundingClientRect().top), before = await top();
    for (const button of ['#checkSummary button', '.toast button']) {
      await page.click('.place input');
      assert.equal(await top(), before, 'the list stays under the mouse');
      await page.untilText('#checkSummary', /Storage would be lost/);
      assert.equal(await page.text('#placeCount'), '3 of 4');
      assert.match(await page.text('.place'), /Loses [\d,]+ blocks/);
      await page.click(button);
      await page.untilText('#checkSummary', /Everything you built stays/);
      assert.ok(!await page.shows('#handMade'), 'back to the suggestions');
    }
  });

  await step('leaves the map where it is when the brushes appear', async () => {
    const places = () => page.run(() => ['#map', '#undo', '#createButton'].map((e) => Object.values(document.querySelector(e).getBoundingClientRect().toJSON()).join()));
    for (const width of [1360, 900]) {
      await page.resize(width, 850);
      const before = await places();
      await page.click('[data-mode=keep]');
      assert.ok(await page.shows('#brushes'));
      assert.deepEqual(await places(), before);
      await page.click('[data-mode=move]');
    }
    await page.resize(1360, 850);
  });

  await step('shows the same place on the map and in the list', async () => {
    const pointer = () => page.run(() => document.querySelector('#map').style.cursor);
    const map = await page.run(() => document.querySelector('#map').getBoundingClientRect().toJSON());
    const sign = await until('a sign under the mouse', async () => {
      for (let y = map.top + 12; y < map.bottom; y += 16)
        for (let x = map.left + 12; x < map.right; x += 20) {
          await page.hover(x, y);
          if (await pointer() === 'pointer') return [x, y];
        }
      return null;
    });
    const name = await page.text('.place.pointed b');
    assert.ok(name, 'its row is marked');
    await page.drag([sign]);
    await page.untilText('#card h3', new RegExp(name));
    await page.key('Escape');
    assert.ok(!await page.shows('#card'));
  });

  await step('paints, undoes and redoes', async () => {
    await page.key('k');
    await page.click('[data-brush="3"]');
    await page.drag([[900, 240], [960, 280]]);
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
    await page.click('[data-brush=box]');
    await page.run(() => { // the browser gives up what is on its way when the page closes
      const real = window.fetch;
      window.fetch = (address, options) => (address.startsWith('/api/edit') ? new Promise(() => {}) : real(address, options));
    });
    await page.drag([[700, 300], [1100, 600]]);
    await page.send('Page.reload');
    await page.untilText('#checkSummary', /stays|lost/);
    assert.notEqual(await saved(), before);
  });

  await step('can undo going back to the suggestions', async () => {
    const mine = await saved();
    await page.click('#followAgain');
    await until('the suggestions', async () => /automatic=true/.test(await saved()));
    await page.click('.toast button', 'Undo');
    await until('my own selection', async () => await saved() === mine);
    await page.click('#followAgain');
    await until('the suggestions', async () => /automatic=true/.test(await saved()));
    await until('the page to show them', async () => !await page.shows('#handMade'));
  });

  await step('shows what is saved when something changes while an answer is on its way', async () => {
    const agrees = async (what) => {
      const [shown, kept] = await page.run(async () => {
        const { get } = await import('./api.js'), { places, keep } = await get('plan', { dimension: 'overworld' }), { Chunks } = await import('./chunks.js');
        return [[...document.querySelectorAll('.place input')].map((e) => e.checked), places.map((p) => Chunks.from(p.core).shared(Chunks.from(keep)) > 0)];
      });
      assert.deepEqual(shown, kept, what);
      return shown;
    };
    await page.run(() => { // answers with a whole selection come late
      const { fetch } = window;
      window.late = 0;
      window.fetch = async (address, ...rest) => {
        const answer = await fetch(address, ...rest);
        if (/api\/(follow|plan)/.test(address)) {
          await new Promise((done) => setTimeout(done, 600));
          window.late++;
        }
        return answer;
      };
    });
    const change = async (start) => {
      await page.run(() => { window.late = 0; });
      await start();
      await new Promise((done) => setTimeout(done, 200));
      await page.click('.place input');
      await page.untilText('#checkSummary', /Storage would be lost/);
      await until('the late answer', () => page.run(() => window.late > 0));
      await new Promise((done) => setTimeout(done, 1500));
    };
    await change(() => page.run(() => { const e = document.querySelector('#margin'); e.dispatchEvent(new Event('change')); }));
    assert.equal((await agrees('after going back to the suggestions'))[0], false);
    await page.click('.place input');
    await page.untilText('#checkSummary', /Everything you built stays/);
    const [region] = (await readdir(world, { recursive: true })).filter((f) => /overworld.region.r\.[-\d.]+mca$/.test(f));
    await utimes(join(world, region), new Date(), new Date(Date.now() + 30_000)); // somebody played
    await change(() => page.run(() => dispatchEvent(new Event('focus'))));
    assert.equal((await agrees('after the world was read again'))[0], false);
    await page.click('.place input');
    await page.untilText('#checkSummary', /Everything you built stays/);
    await until('the suggestions', async () => /automatic=true/.test(await saved()));
  });

  await step('keeps a change that is made while the world changes on disk', async () => {
    await page.run(() => { // changes take long to reach the program
      const { fetch } = window;
      window.plans = 0;
      window.fetch = async (address, ...rest) => {
        if (/api\/edit/.test(address)) await new Promise((done) => setTimeout(done, 700));
        const answer = await fetch(address, ...rest);
        if (/api\/plan/.test(address)) window.plans++;
        return answer;
      };
    });
    await page.click('.place input');
    const [region] = (await readdir(world, { recursive: true })).filter((f) => /overworld.region.r\.[-\d.]+mca$/.test(f));
    await utimes(join(world, region), new Date(), new Date(Date.now() + 60_000)); // somebody played
    await page.run(() => dispatchEvent(new Event('focus')));
    await until('the plan to be loaded again', () => page.run(() => window.plans > 0 && !document.querySelector('.place input').disabled));
    assert.equal(await page.run(() => document.querySelector('.place input').checked), false);
    await page.untilText('#checkSummary', /Storage would be lost/);
    assert.match(await saved(), /automatic=false/);
    await page.click('.place input');
    await page.untilText('#checkSummary', /Everything you built stays/);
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
    await page.click('#regenerateDimension');
    await page.untilText('#legend', /Generated again/);
    await page.click('#moreButton');
    await page.click('#copyDimension');
    await page.untilText('#legend', /All of this stays/);
    await page.click('.tabs button', 'Overworld');
  });

  await step('creates the new world', async () => {
    await page.untilText('#checkSummary', /Everything you built stays/);
    await page.click('#createButton');
    assert.equal(await page.run(() => document.querySelector('#newName').value), 'Demo (regenerated)');
    await page.click('#createNow');
    await page.untilText('#createTitle', /Demo \(regenerated\) is ready/);
    assert.ok(existsSync(join(saves, 'Demo (regenerated)', 'level.dat')));
    await page.click('#createDialog button', 'Done');
  });

  /** How much of the first place's picture is green: nothing in the stone world, a lot in the other one. */
  const green = () => page.run(() => {
    const canvas = document.querySelector('.place canvas'), { data } = canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height);
    let n = 0;
    for (let i = 0; i < data.length; i += 4) if (data[i + 1] > data[i] + 20 && data[i + 1] > data[i + 2] + 20) n++;
    return n * 4 / data.length;
  });

  await step('shows the land of the world that is open, not of the one before', async () => {
    assert.ok(await green() < 0.05);
    await page.run(() => { // answers that come late, as on a slow computer
      const { fetch } = window, late = { land: 300, plan: 600, check: 500 };
      window.fetch = async (address, ...rest) => {
        const answer = await fetch(address, ...rest);
        await new Promise((done) => setTimeout(done, late[/api\/(\w+)/.exec(address)?.[1]] ?? 0));
        return answer;
      };
    });
    await page.click('.place input');
    await page.click('.toast button', 'Undo'); // its check is still on the way when the other world opens
    await page.click('#otherWorld');
    await page.type('#folder', join(folder, 'Green'));
    await page.click('#openFolder button');
    await page.untilText('#worldName', /Green/);
    await page.untilText('#checkSummary', /Everything you built stays/);
    assert.ok(await page.shows('.place'), 'never says so before the places are listed');
    await until('green land', async () => await green() > 0.2);
    const [open] = await page.run(() => performance.getEntriesByType('resource').filter((e) => /api\/land/.test(e.name)).map((e) => new URL(e.name).searchParams.get('world')).slice(-1));
    page.errors = page.errors.filter((e) => !(/status of 400/.test(e) && !e.includes(`world=${open}&`))); // questions about the other world that came too late are refused
  });

  await step('remembers worlds outside the launcher folders', async () => {
    await page.click('#otherWorld');
    await page.untilText('#worlds', /Demo/);
    assert.match(await page.text('#worlds'), /Green/);
    await page.click('.world-row', 'Demo');
    await page.untilText('#worldName', /Demo/);
    await page.untilText('#checkSummary', /Everything you built stays/);
    await until('its own land again', async () => await green() < 0.05);
  });

  await step('lists places while the world is read, and nothing moves under the mouse', async () => {
    const { identifier } = await page.send('Page.addScriptToEvaluateOnNewDocument', { source: `(${() => {
      const { fetch } = window; // reading takes until finish() is called, and what is found so far is in another order
      window.EventSource = class extends EventSource {
        set onmessage(listen) {
          super.onmessage = (e) => {
            const state = JSON.parse(e.data);
            window.finish = () => { window.finished = true; listen(e); };
            if (!window.finished) for (const scan of Object.values(state.scan ?? {})) scan.ready = false;
            listen({ data: JSON.stringify(state) });
          };
        }
      };
      window.fetch = async (address, ...rest) => {
        const answer = await fetch(address, ...rest);
        if (!/api\/found/.test(address)) return answer;
        const plan = await answer.json();
        return Response.json({ ...plan, places: plan.places.reverse() });
      };
    }})()` });
    const names = () => page.run(() => [...document.querySelectorAll('.place b')].map((e) => e.textContent));
    await page.send('Page.reload');
    await until('the places', () => page.shows('.place'));
    const early = await names();
    assert.match(await page.text('#places'), /Looking for/);
    assert.ok(await page.run(() => [...document.querySelectorAll('.place input')].every((e) => e.disabled)), 'nothing can be changed yet');
    const { x, y } = await page.find('.place:nth-child(2) .show');
    await page.hover(x, y);
    await page.run(() => window.finish());
    await page.untilText('#checkSummary', /Everything you built stays/);
    assert.deepEqual(await names(), early, 'the mouse is on the list');
    await page.hover(700, 400);
    assert.deepEqual(await names(), early.toReversed());
    assert.ok(await page.run(() => [...document.querySelectorAll('.place input')].every((e) => !e.disabled)));
    await page.send('Page.removeScriptToEvaluateOnNewDocument', { identifier });
  });

  await step('says when Upkeep is gone', async () => {
    upkeep.kill();
    await until('the message', () => page.shows('#lost'));
    page.errors.length = 0; // the browser logs the lost connection
  });
});
