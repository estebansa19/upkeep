// The side panel: dimensions, places to keep, and what the new world will be like.
import { $, element, icon, PLACE_ICONS } from './dom.js';
import { contents, count, number, position, size, title } from './format.js';
import { drawThumbnail } from './tiles.js';

const FIRST_PLACES = 60;

/**
 * actions: switchTo(dimension), setRegenerate(on), togglePlace(place, keep), showPlace(place), hoverPlace(place or null),
 * showIssue(issue), keepIssue(issue), setMargin(chunks), create()
 */
export class Panel {
  #app;
  #actions;
  #tiles;
  #rows = []; // { place, row, toggle }
  #thumbnails;

  constructor(app, tiles, actions) {
    this.#app = app;
    this.#tiles = tiles;
    this.#actions = actions;
    this.#thumbnails = new IntersectionObserver((seen) => seen.filter((s) => s.isIntersecting).forEach((s) => this.#drawPicture(s.target)), { root: $('places') });
    $('margin').append(...Array.from({ length: 9 }, (_, i) => element('option', { value: i }, i)));
    $('margin').addEventListener('change', () => actions.setMargin(Number($('margin').value)));
    $('regenerate').addEventListener('change', () => actions.setRegenerate($('regenerate').checked));
    $('createButton').addEventListener('click', actions.create);
    $('moreButton').addEventListener('click', () => {
      $('more').hidden = !$('more').hidden;
      $('moreButton').setAttribute('aria-expanded', String(!$('more').hidden));
    });
  }

  showWorld() {
    const { world, dimensions } = this.#app;
    $('worldName').textContent = world.name;
    $('worldVersion').textContent = `Minecraft ${world.version}`;
    $('dimensions').replaceChildren(...[...dimensions.values()].map((d) => element('button', { role: 'tab', 'data-key': d.key, onclick: () => this.#actions.switchTo(d) }, d.label)));
  }

  /** Everything about the dimension on the map. */
  showDimension() {
    const { current: d } = this.#app, name = d.label === 'Overworld' ? 'the Overworld' : d.label === 'Nether' ? 'the Nether' : d.label;
    for (const tab of $('dimensions').children) tab.setAttribute('aria-selected', String(tab.dataset.key === d.key));
    $('regenerateLabel').textContent = `Regenerate ${name}`;
    $('regenerate').checked = d.plan.regenerate;
    $('regenerate').disabled = !d.ready;
    for (const mode of document.querySelectorAll('[data-mode]:not([data-mode=move])')) mode.disabled = !d.plan.regenerate;
    $('regenerateHint').textContent = d.plan.regenerate ? 'Everything you don\'t keep is generated again' : 'Off: copied exactly as it is';
    $('placesSection').hidden = !d.plan.regenerate;
    $('untouched').hidden = d.plan.regenerate;
    $('untouched').textContent = `Nothing changes in ${name}. Turn it on when a new Minecraft version changed how it generates.`;
    this.#listPlaces();
    this.updatePlaces();
  }

  #listPlaces(all = false) {
    const { current: d } = this.#app, places = d.plan.places, shown = all ? places : places.slice(0, FIRST_PLACES);
    this.#thumbnails.disconnect();
    this.#rows = shown.map((place) => this.#row(place));
    $('places').replaceChildren(...this.#rows.map((r) => r.row));
    if (shown.length < places.length) $('places').append(element('button', { class: 'link', onclick: () => { this.#listPlaces(true); this.updatePlaces(); } }, `Show ${places.length - shown.length} more`));
    if (!d.ready) $('places').append(element('p', { class: 'empty' }, 'Looking for what you built…'));
    else if (!places.length) $('places').append(element('p', { class: 'empty' }, 'Nothing here looks like somebody built it. Choose Keep above the map to paint what should stay.'));
    this.#rows.forEach((r) => this.#thumbnails.observe(r.row));
  }

  #row(place) {
    const name = title(place), what = contents(place.contents).slice(0, 2).join(' · ') || count(place.core.size, 'chunk');
    const toggle = element('input', { type: 'checkbox', role: 'switch', 'aria-label': `Keep ${name} at ${position(place.x, place.z)}`, onchange: () => this.#actions.togglePlace(place, toggle.checked) });
    const row = element('div', { class: 'place', onpointerenter: () => this.#actions.hoverPlace(place), onpointerleave: () => this.#actions.hoverPlace(null) },
      element('button', { class: 'show', title: 'Show on the map', onclick: () => this.#actions.showPlace(place) },
        element('span', { class: 'picture' }, element('canvas', { width: 104, height: 104 }), icon(PLACE_ICONS[place.kind])),
        element('span', { class: 'about' }, element('b', {}, name), element('small', {}, what), element('small', { class: 'where' }, position(place.x, place.z)))),
      toggle);
    return { place, row, toggle };
  }

  #drawPicture(row) {
    this.#thumbnails.unobserve(row);
    const { place } = this.#rows.find((r) => r.row === row), box = place.area.bounds, { current: d } = this.#app;
    const blocks = Math.min(1024, Math.max(96, 16 * Math.max(box.x2 - box.x1 + 1, box.z2 - box.z1 + 1)));
    drawThumbnail(row.querySelector('canvas'), this.#tiles, d.key, d.plan.exists.regions, { x: place.x, z: place.z, blocks });
  }

  /** Brings switches and counts up to date after chunks changed. */
  updatePlaces() {
    const { plan } = this.#app.current;
    let kept = 0;
    for (const { place, row, toggle } of this.#rows) {
      const state = plan.stateOf(place);
      row.dataset.state = state;
      toggle.checked = state !== 'lost';
      toggle.indeterminate = state === 'partly';
    }
    for (const place of plan.places) if (plan.stateOf(place) !== 'lost') kept++;
    $('placeCount').textContent = !plan.places.length ? '' : kept === plan.places.length ? number(kept) : `${number(kept)} of ${number(plan.places.length)}`;
    $('handMade').hidden = plan.automatic;
    $('margin').value = plan.margin;
    $('undo').disabled = !plan.canUndo;
    $('redo').disabled = !plan.canRedo;
  }

  // ---- what the new world will be like

  showSummary() {
    const { report, reading } = this.#app, button = $('createButton');
    $('sizes').hidden = !report;
    button.disabled = !report || !report.dimensions.some((d) => d.regenerated);
    if (!report) {
      $('checkSummary').replaceChildren(element('span', { class: 'busy-dot' }), reading < 1 ? `Reading the world: ${Math.floor(reading * 100)}%` : 'Checking…');
      $('issues').replaceChildren();
      return;
    }
    const before = sum(report.dimensions, 'kilobytes'), after = sum(report.dimensions, 'keptKilobytes');
    $('meterFill').style.width = `${Math.max(1, 100 * after / Math.max(1, before))}%`;
    $('sizeText').replaceChildren('New world starts at ', element('b', {}, size(after)), ` (now ${size(before)})`);
    this.#showIssues(report);
  }

  #showIssues({ issues, issueCount, dimensions }) {
    const dangers = issues.filter((i) => i.level === 'DANGER').length, others = issueCount - dangers;
    const state = !dimensions.some((d) => d.regenerated) ? ['warning', 'Every dimension is copied as it is'] : dangers ? ['danger', `${count(dangers, 'place')} would be lost`] : ['good', 'Every place found is kept'];
    $('checkSummary').replaceChildren(element('span', { class: `status ${state[0]}` }), element('b', {}, state[1]), others > 0 && element('span', { class: 'muted' }, ` · ${count(others, 'note')}`));
    $('checks').classList.toggle('has-issues', issueCount > 0);
    $('issues').replaceChildren(...issues.map((i) => this.#issue(i)));
    if (issueCount > issues.length) $('issues').append(element('p', { class: 'muted' }, `And ${number(issueCount - issues.length)} more like these.`));
  }

  #issue(issue) {
    const place = issue.place, name = place && `${title(place)} at ${position(place.x, place.z)}`;
    const facts = place && contents(place.contents).join(', '), what = !place ? issue.text : issue.level === 'DANGER' ? facts : `${facts}. ${issue.text}`;
    return element('div', { class: `issue ${issue.level.toLowerCase()}` },
      element('p', {}, name && element('b', {}, name + ': '), what || 'Something of yours'),
      element('div', {}, element('button', { class: 'link', onclick: () => this.#actions.showIssue(issue) }, 'Show'),
        issue.fix && element('button', { class: 'link', onclick: () => this.#actions.keepIssue(issue) }, 'Keep it')));
  }
}

const sum = (items, field) => items.reduce((n, item) => n + item[field], 0);
