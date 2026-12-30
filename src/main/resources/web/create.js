// The dialog that writes the new world: a few choices, progress, and what to do next.
import { get, post } from './api.js';
import { $, element, toast } from './dom.js';
import { count, number, position, size, title } from './format.js';

const dialog = $('createDialog');

export class CreateDialog {
  #app;
  #actions;
  #server = null; // what the sharp borders still need
  #writing = null; // id of the creation shown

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
    dialog.replaceChildren(element('form', { id: 'createForm', onsubmit: (e) => { e.preventDefault(); this.#create(); } },
      element('h2', { id: 'createTitle' }, 'Create new world'),
      element('p', { id: 'createSummary', class: 'muted' }),
      element('div', { id: 'createDanger' }),
      element('label', { class: 'field' }, 'Name', element('input', { id: 'newName', value: world.newName, required: true, maxlength: 80, autocomplete: 'off', spellcheck: 'false' })),
      element('label', { class: 'field' }, 'Minecraft version you will play it in',
        element('select', { id: 'newVersion', onchange: (e) => { this.#actions.changeVersion(e.target.value); this.#loadServer(); } }, ...versions.map((v) => element('option', { selected: v === version }, v)))),
      element('fieldset', {}, element('legend', {}, 'Where new land meets yours'),
        border('blended', 'Smooth', 'Minecraft blends the ground over a few chunks when your land is from an older version.', 'M0 22C14 20 22 22 32 17S50 9 64 8V40H0z', true),
        border('sharp', 'Exact', 'New land starts right at your chunks. There can be steps at the border.', 'M0 22C10 21 20 23 32 20V8H64V40H0z', false)),
      element('div', { id: 'serverBox' }),
      element('details', {}, element('summary', {}, 'Save it somewhere else'),
        element('label', { class: 'field' }, 'Folder', element('input', { id: 'newParent', value: world.parent, autocomplete: 'off', spellcheck: 'false' }))),
      element('p', { id: 'createError', class: 'error', role: 'alert', hidden: true }),
      element('footer', {}, element('button', { type: 'button', onclick: () => dialog.close() }, 'Cancel'), element('button', { id: 'createNow', class: 'primary' }, 'Create'))));
    for (const choice of dialog.querySelectorAll('[name=border]')) choice.addEventListener('change', () => this.#loadServer());
    this.#server = null;
  }

  get #sharp() { return dialog.querySelector('[name=border]:checked').value === 'sharp'; }

  /** Brings the form up to date with the check, the download and whether Minecraft is open. */
  update() {
    const { report, state } = this.#app;
    if (!dialog.open || this.#writing || !$('createForm')) return;
    const dangers = report?.issues.filter((i) => i.level === 'DANGER') ?? [];
    $('createSummary').textContent = report ? report.dimensions.map(describeDimension).join(' ') : 'Checking…';
    $('createDanger').replaceChildren(...(dangers.length ? [this.#danger(dangers)] : []));
    $('serverBox').replaceChildren(...(this.#needsServer() ? [this.#serverSteps(state.download)] : []));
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
    if (this.#sharp) this.#server = await get('server', { version: $('newVersion').value }).catch(() => null);
    this.update();
  }

  #serverSteps(download) {
    const version = $('newVersion').value, server = this.#server;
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
      const { id } = await post('create', { name: $('newName').value, parent: $('newParent').value, version: $('newVersion').value, sharp: this.#sharp });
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
      dialog.replaceChildren(element('div', { id: 'writing' }, element('h2', { id: 'createTitle' }, 'Creating your new world'), element('p', { id: 'writingPhase' }), element('div', { id: 'writingBar' }),
        element('footer', {}, element('button', { onclick: () => post('cancel') }, 'Stop'))));
    }
    $('writingPhase').textContent = creation.total ? `${creation.phase}: ${number(creation.done)} of ${number(creation.total)}` : creation.phase + '…';
    $('writingBar').replaceChildren(progress(creation));
  }

  #showResult(result) {
    const { version } = this.#app, name = result.output.split(/[\\/]/).at(-1);
    if (result.problems.length) {
      this.#end('Written, but something is not right', element('div', { class: 'box danger' }, ...result.problems.slice(0, 5).map((p) => element('p', {}, p))),
        element('p', {}, 'Your original world was not changed. Keep using it, and please report this on GitHub.'), element('button', { onclick: () => post('reveal') }, 'Show folder'));
      return;
    }
    this.#end('Your new world is ready',
      element('p', {}, element('b', {}, name), ` has your ${count(result.keptChunks, 'chunk')} and takes ${size(result.bytes / 1024)}. ${count(result.removedChunks, 'chunk')} will be new land.`),
      element('p', {}, `Open it in Minecraft ${version} and walk past the edge of what you built: that is where new land appears.`),
      ...result.notes.map((n) => element('p', { class: 'muted' }, n)), element('button', { onclick: () => post('reveal') }, 'Show folder'));
  }

  #end(heading, ...content) {
    dialog.replaceChildren(element('div', { class: 'ended' }, element('h2', { id: 'createTitle' }, heading), ...content,
      element('footer', {}, element('button', { class: 'primary', onclick: () => dialog.close() }, 'Done'))));
    this.#writing = null;
  }
}

function describeDimension(d) {
  if (!d.regenerated) return `${d.label}: copied as it is.`;
  return `${d.label}: ${number(d.kept)} of ${count(d.chunks, 'chunk')} stay, the rest is new.`;
}

function progress({ done, total }) { return total ? element('progress', { value: done, max: total }) : element('progress'); }

function border(value, name, text, ground, checked) {
  const picture = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  picture.setAttribute('viewBox', '0 0 64 40');
  picture.setAttribute('aria-hidden', 'true');
  for (const [d, c] of [[ground, 'new'], ['M0 22C10 21 20 23 32 20V40H0z', 'old']]) {
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', value === 'blended' && c === 'old' ? 'M0 22C10 20.600 20 21.700 26 20V40H0z' : d);
    path.setAttribute('class', c);
    picture.append(path);
  }
  return element('label', { class: 'choice' }, element('input', { type: 'radio', name: 'border', value, checked }), picture, element('span', {}, element('b', {}, name), element('small', {}, text)));
}
