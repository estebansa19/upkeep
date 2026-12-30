// The dialog that writes the new world: a few choices, progress, and what to do next.
import { get, post } from './api.js';
import { $, element, fill, toast } from './dom.js';
import { count, nameInText, number, position, sentence, size, timeLeft, title } from './format.js';

const dialog = $('createDialog');

export class CreateDialog {
  #app;
  #actions;
  #server = null; // what exact borders still need
  #writing = null; // id of the creation shown
  #phase = {}; // { name, since }: to tell how long it still takes

  /** actions: changeVersion(version), keepIssues(issues), saved() */
  constructor(app, actions) {
    this.#app = app;
    this.#actions = actions;
    dialog.addEventListener('cancel', (e) => { if (this.#writing) e.preventDefault(); });
    dialog.addEventListener('close', () => { this.#writing = null; });
  }

  async open() {
    this.#writing = null;
    this.#showForm();
    dialog.showModal();
    this.update();
  }

  /** New state from the program: progress, or Minecraft opening the world. */
  onState({ creation, download }) {
    if (creation?.running && !this.#writing) { // the page was reloaded while a world is being written
      this.#writing = creation.id;
      if (!dialog.open) dialog.showModal();
    }
    if (this.#writing && creation?.id === this.#writing) this.#showCreation(creation);
    else if (dialog.open && !this.#writing) {
      if (this.#server && download && !download.running && !this.#server.downloaded && !download.error) this.#loadServer();
      this.update();
    }
  }

  // ---- the choices

  #showForm() {
    const { world, versions, version } = this.#app;
    fill(dialog, element('form', { id: 'createForm', onsubmit: (e) => { e.preventDefault(); this.#create(); } },
      element('h2', { id: 'createTitle' }, 'Create new world'),
      element('p', { id: 'createSummary' }),
      element('div', { id: 'createDanger' }),
      element('label', { class: 'field' }, 'Name', element('input', { id: 'newName', value: world.newName, required: true, maxlength: 80, autocomplete: 'off', spellcheck: 'false' })),
      versions.length > 1 && element('label', { class: 'field' }, 'Minecraft version you will play it in',
        element('select', { id: 'newVersion', onchange: (e) => { this.#actions.changeVersion(e.target.value); this.#loadServer(); } }, ...versions.map((v) => element('option', { selected: v === version }, v)))),
      element('fieldset', {}, element('legend', {}, 'Where new land meets yours'),
        border('blended', 'Smooth', 'The ground slopes into the new land over a few chunks.', [5, 6, 6, 7, 8, 9], true),
        border('sharp', 'Exact', 'New land starts right after your last chunk, even if that makes a cliff.', [10, 10, 9, 10, 11, 11], false)),
      element('div', { id: 'serverBox' }),
      element('details', {}, element('summary', {}, 'Save it somewhere else'),
        element('label', { class: 'field' }, 'Folder', element('input', { id: 'newParent', value: world.parent, autocomplete: 'off', spellcheck: 'false' }))),
      element('p', { id: 'createError', class: 'error', role: 'alert', hidden: true }),
      element('footer', {}, element('button', { type: 'button', onclick: () => dialog.close() }, 'Cancel'), element('button', { id: 'createNow', class: 'primary' }, 'Create'))));
    for (const choice of dialog.querySelectorAll('[name=border]')) choice.addEventListener('change', () => this.#loadServer());
    this.#server = null;
  }

  get #version() { return $('newVersion')?.value ?? this.#app.version; }
  get #sharp() { return dialog.querySelector('[name=border]:checked').value === 'sharp'; }

  /** Brings the form up to date with the check, the download and whether Minecraft is open. */
  update() {
    const { report, state } = this.#app;
    if (!dialog.open || this.#writing || !$('createForm')) return;
    const dangers = report?.issues.filter((i) => i.level === 'DANGER') ?? [];
    $('createSummary').textContent = report ? describePlan(report.dimensions) : 'Checking…';
    fill($('createDanger'), dangers.length > 0 && this.#danger(dangers));
    fill($('serverBox'), this.#needsServer() && this.#serverSteps(state.download));
    const problem = state.locked ? 'Minecraft has this world open. Close it first.' : null;
    if (problem || $('createError').dataset.live) {
      $('createError').hidden = !problem;
      $('createError').textContent = problem ?? '';
      $('createError').dataset.live = problem ? 'yes' : '';
    }
    $('createNow').disabled = !report || state.locked || (this.#needsServer() && !this.#serverReady());
    $('createNow').textContent = dangers.length ? 'Create anyway' : 'Create';
  }

  #danger(dangers) {
    const names = dangers.slice(0, 3).map((i) => `${title(i.place)} at ${position(i.place.x, i.place.z)}`).join(', ');
    return element('div', { class: 'box danger' }, element('p', {}, element('b', {}, `${count(dangers.length, 'place')} would be lost: `), names, dangers.length > 3 ? ` and ${dangers.length - 3} more.` : '.'),
      element('button', { type: 'button', onclick: () => this.#actions.keepIssues(dangers) }, dangers.length > 1 ? 'Keep them' : 'Keep it'));
  }

  // ---- exact borders next to older land need Minecraft's own server once

  #needsServer() { return this.#sharp && this.#app.report?.sharpNeedsServer; }
  #serverReady() { return this.#server?.downloaded && this.#server.eulaAccepted && this.#server.hasJava; }

  async #loadServer() {
    if (this.#sharp) this.#server = await get('server', { version: this.#version }).catch(() => null);
    this.update();
  }

  #serverSteps(download) {
    const version = this.#version, server = this.#server;
    if (!server) return element('p', { class: 'muted' }, 'Checking…');
    if (!server.hasJava) return element('p', { class: 'box' }, `Exact borders need Java ${server.javaNeeded}, which your launcher installs. Start Minecraft ${version} once, then come back.`);
    if (this.#serverReady()) return element('p', { class: 'muted' }, `Your chunks are from an older version, so Minecraft ${version} saves them once again in the new world. This takes a little longer.`);
    if (download?.running) return element('div', { class: 'box' }, element('p', {}, download.phase + '…'), progress(download));
    return element('div', { class: 'box' },
      element('p', {}, `Your chunks are from an older version. To keep Minecraft ${version} from smoothing the border, Upkeep needs its official server once. It downloads it from Mojang, about 60 MB. `,
        element('a', { href: 'https://aka.ms/MinecraftEULA', target: '_blank', rel: 'noreferrer' }, 'Read the Minecraft EULA')),
      download?.error && element('p', { class: 'error' }, download.error),
      element('button', { type: 'button', onclick: () => this.#prepareServer(version) }, 'Accept the EULA and download'));
  }

  async #prepareServer(version) {
    try {
      await post('server', { version, acceptEula: true });
    } catch (e) {
      this.#fail(e);
    }
  }

  // ---- writing

  async #create() {
    $('createNow').disabled = true;
    try {
      await this.#actions.saved();
      const { id } = await post('create', { name: $('newName').value, parent: $('newParent').value, version: this.#version, sharp: this.#sharp });
      this.#writing = id;
      this.onState(this.#app.state); // a small world may be done already
    } catch (e) {
      this.#fail(e);
    }
  }

  #fail(e) {
    $('createError').textContent = e.message;
    $('createError').hidden = false;
    $('createNow').disabled = false;
  }

  #showCreation(creation) {
    if (creation.running) this.#showProgress(creation);
    else if (creation.result) this.#showResult(creation.result);
    else if (creation.error) this.#end('The new world could not be written', element('p', { class: 'box danger' }, creation.error), element('p', {}, 'Nothing was left behind, and your world was not changed.'));
    else {
      dialog.close();
      toast('Stopped. Nothing was left behind.');
    }
  }

  #showProgress(creation) {
    if (!$('writing')) {
      fill(dialog, element('div', { id: 'writing' }, element('h2', { id: 'createTitle' }, 'Creating your new world'), element('div', { id: 'writingBar' }), element('p', { id: 'writingPhase' }), element('p', { id: 'writingTime', class: 'muted' }),
        element('footer', {}, element('button', { onclick: () => post('cancel') }, 'Stop'))));
    }
    $('writingPhase').textContent = creation.total ? `${creation.phase}: ${number(creation.done)} of ${number(creation.total)}` : creation.phase + '…';
    fill($('writingBar'), progress(creation));
    if (this.#phase.name !== creation.phase) this.#phase = { name: creation.phase, since: Date.now() };
    $('writingTime').textContent = timeLeft(creation.done, creation.total, Date.now() - this.#phase.since) ?? 'You can keep using your computer. The original world is only read.';
  }

  #showResult(result) {
    const { version } = this.#app, name = result.output.split(/[\\/]/).at(-1);
    if (result.problems.length) {
      this.#end('Written, but something is not right', element('div', { class: 'box danger' }, ...result.problems.slice(0, 5).map((p) => element('p', {}, p))),
        element('p', {}, 'Your original world was not changed. Keep using it, and please report this on GitHub.'), element('button', { onclick: () => post('reveal') }, 'Show folder'));
      return;
    }
    this.#end(`${name} is ready`,
      element('p', {}, `Open it in Minecraft ${version} and walk past the edge of what you built. That is where the new land begins.`),
      element('p', { class: 'muted' }, `${count(result.keptChunks, 'chunk')} kept, ${number(result.removedChunks)} to be generated again, ${size(result.bytes / 1024)} on disk.`),
      ...result.notes.map((n) => element('p', { class: 'muted' }, n)), element('button', { onclick: () => post('reveal') }, 'Show folder'));
  }

  #end(heading, ...content) {
    fill(dialog, element('div', { class: 'ended' }, element('h2', { id: 'createTitle' }, heading), ...content,
      element('footer', {}, element('button', { class: 'primary', onclick: () => dialog.close() }, 'Done'))));
    this.#writing = null;
  }
}

function describePlan(dimensions) {
  const kept = dimensions.filter((d) => d.regenerated), copied = dimensions.filter((d) => !d.regenerated).map(nameInText);
  const names = new Intl.ListFormat('en').format(copied);
  return [...kept.map((d) => `${number(d.kept)} of ${count(d.chunks, 'chunk')} in ${nameInText(d)} stay.`),
    copied.length > 0 && `${sentence(names)} ${copied.length > 1 ? 'are' : 'is'} copied.`].filter(Boolean).join(' ');
}

function progress({ done, total }) { return total ? element('progress', { value: done, max: total }) : element('progress'); }

const YOURS = [5, 5, 4, 5, 5, 5]; // heights in blocks, for the little cross-sections

function border(value, name, text, heights, checked) {
  const blocks = [...YOURS, ...heights].flatMap((height, x) => Array.from({ length: height }, (_, y) => {
    const block = document.createElementNS('http://www.w3.org/2000/svg', 'rect');
    for (const [k, v] of Object.entries({ x, y: 12 - height + y, width: 1.02, height: 1.02, class: `${x < YOURS.length ? 'yours' : 'new'} ${y ? 'ground' : 'grass'}` })) block.setAttribute(k, v);
    return block;
  }));
  const picture = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  picture.setAttribute('viewBox', '0 0 12 12');
  picture.setAttribute('preserveAspectRatio', 'none');
  picture.setAttribute('aria-hidden', 'true');
  picture.append(...blocks);
  return element('label', { class: 'choice' }, element('input', { type: 'radio', name: 'border', value, checked }), picture, element('b', {}, name), element('small', {}, text));
}
