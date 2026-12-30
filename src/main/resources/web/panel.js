// The side panel: dimensions, places to keep, what is worth a look, and what the new world will be like.
import { $, element, fill, icon, PLACE_ICONS } from './dom.js';
import { count, describe, nameInText, number, position, sentence, size, title } from './format.js';
import { drawThumbnail } from './tiles.js';

const FIRST_PLACES = 60;

/**
 * actions: switchTo(dimension), setRegenerate(on), togglePlace(place, keep), showPlace(place), pointAt(place or null),
 * showIssue(issue), keepIssues(issues), setMargin(chunks), create()
 */
export class Panel {
  #app;
  #actions;
  #tiles;
  #rows = []; // { place, row, tick, facts }
  #listed = null; // the dimension the rows are about
  #all = false; // more than the first ones are shown
  #late = false; // the list has to change, but the mouse is on it
  #thumbnails;

  constructor(app, tiles, actions) {
    this.#app = app;
    this.#tiles = tiles;
    this.#actions = actions;
    this.#thumbnails = new IntersectionObserver((seen) => seen.filter((s) => s.isIntersecting).forEach((s) => this.#drawPicture(s.target)), { root: $('scroller'), rootMargin: '200px' });
    $('margin').append(...Array.from({ length: 9 }, (_, i) => element('option', { value: i }, i)));
    $('margin').addEventListener('change', () => actions.setMargin(Number($('margin').value)));
    $('places').addEventListener('pointerleave', () => { if (this.#late) { this.#listPlaces(); this.updatePlaces(); } });
    $('copyDimension').addEventListener('click', () => { this.#showOptions(false); actions.setRegenerate(false); });
    $('regenerateDimension').addEventListener('click', () => actions.setRegenerate(true));
    $('createButton').addEventListener('click', actions.create);
    $('moreButton').addEventListener('click', () => this.#showOptions($('more').hidden));
  }

  #showOptions(open) {
    $('more').hidden = !open;
    $('moreButton').setAttribute('aria-expanded', String(open));
  }

  showWorld() {
    const { world, dimensions } = this.#app;
    $('worldName').textContent = world.name;
    fill($('dimensions'), ...[...dimensions.values()].map((d) => element('button', { 'data-key': d.key, onclick: () => this.#actions.switchTo(d) }, element('span', {}, d.label), element('small', {}, '\u00a0'))));
  }

  /** Everything about the dimension on the map. */
  showDimension() {
    const { current: d } = this.#app, name = nameInText(d);
    for (const tab of $('dimensions').children) tab.setAttribute('aria-current', String(tab.dataset.key === d.key));
    for (const mode of document.querySelectorAll('[data-mode]:not([data-mode=move])')) mode.disabled = !d.ready || !d.plan.regenerate;
    $('moreButton').disabled = !d.ready;
    if (!d.ready) this.#showOptions(false);
    $('placesSection').hidden = !d.plan.regenerate;
    $('untouched').hidden = d.plan.regenerate;
    $('untouchedText').textContent = `${sentence(name)} is copied as it is. Regenerate it when a new Minecraft version changed how it generates.`;
    $('regenerateDimension').textContent = `Regenerate ${name}`;
    $('regenerateDimension').disabled = !d.ready;
    $('copyDimension').textContent = `Copy ${name} as it is`;
    if (this.#listed !== d) this.#all = false;
    const samePlaces = this.#rows.every((r, i) => r.place === d.plan.places[i]);
    this.#late = this.#listed === d && !samePlaces && $('places').matches(':hover'); // nothing moves under the mouse
    if (!this.#late) this.#listPlaces();
    this.updatePlaces();
  }

  // ---- places

  #listPlaces() {
    const { current: d } = this.#app, places = d.plan.places, shown = this.#all ? places : places.slice(0, FIRST_PLACES);
    const known = new Map(this.#listed === d ? this.#rows.map((r) => [r.place, r]) : []);
    this.#thumbnails.disconnect();
    this.#rows = shown.map((place) => known.get(place) ?? this.#row(place));
    this.#listed = d;
    this.#late = false;
    fill($('places'), ...this.#rows.map((r) => r.row),
      shown.length < places.length && element('button', { class: 'link', onclick: () => { this.#all = true; this.#listPlaces(); this.updatePlaces(); } }, `Show ${places.length - shown.length} more`),
      !d.ready && element('p', { class: 'empty' }, 'Looking for what you built…'),
      d.ready && !places.length && element('p', { class: 'empty' }, 'Nothing here looks built. To keep some land anyway, choose Keep above the map and paint it.'));
    this.#rows.forEach((r) => this.#thumbnails.observe(r.row));
  }

  #row(place) {
    const name = title(place), facts = element('small', {});
    const tick = element('input', { type: 'checkbox', 'aria-label': `Keep ${name} at ${position(place.x, place.z)}`, onchange: () => this.#actions.togglePlace(place, tick.checked) });
    const row = element('div', { class: 'place', onpointerenter: () => this.#actions.pointAt(place), onpointerleave: () => this.#actions.pointAt(null) },
      element('label', { class: 'tick' }, tick),
      element('button', { class: 'show', title: 'Show on the map', onclick: () => this.#actions.showPlace(place) },
        element('canvas', { width: 96, height: 96 }),
        element('span', { class: 'about' }, element('span', { class: 'name' }, icon(PLACE_ICONS[place.kind]), element('b', {}, name), element('span', { class: 'where' }, position(place.x, place.z))), facts)));
    return { place, row, tick, facts };
  }

  #drawPicture(row) {
    this.#thumbnails.unobserve(row);
    const { place } = this.#rows.find((r) => r.row === row), box = place.area.bounds, { current: d } = this.#app;
    const blocks = Math.min(1024, Math.max(96, 16 * Math.max(box.x2 - box.x1 + 1, box.z2 - box.z1 + 1)));
    drawThumbnail(row.querySelector('canvas'), this.#tiles, this.#app.world.id, d, { x: place.x, z: place.z, blocks });
  }

  /** Brings ticks and counts up to date after chunks changed. */
  updatePlaces() {
    const { plan, ready } = this.#app.current, current = new Set(plan.places);
    for (const { place, row, tick, facts } of this.#rows) {
      const state = plan.stateOf(place), what = sentence(describe(place).slice(0, 2).join(', '));
      row.dataset.state = state;
      tick.checked = state !== 'lost';
      tick.disabled = !ready || !current.has(place);
      tick.indeterminate = state === 'partly';
      facts.textContent = state === 'lost' ? `Loses ${what}` : state === 'partly' ? `Only partly kept: ${what}` : what;
    }
    const kept = plan.places.filter((p) => plan.stateOf(p) !== 'lost').length;
    $('placeCount').textContent = !plan.places.length ? '' : kept === plan.places.length ? number(kept) : `${number(kept)} of ${number(plan.places.length)}`;
    $('handMade').hidden = plan.automatic;
    $('margin').value = plan.margin;
    $('undo').disabled = !plan.canUndo;
    $('redo').disabled = !plan.canRedo;
  }

  /** Marks the row of a place that the mouse is on in the map; `scroll` also brings it into view. */
  pointAt(place, { scroll = false } = {}) {
    for (const r of this.#rows) {
      r.row.classList.toggle('pointed', r.place === place);
      if (scroll && r.place === place) r.row.scrollIntoView({ block: 'nearest' });
    }
  }

  // ---- what the new world will be like

  showSummary() {
    const { report, reading } = this.#app;
    $('reading').hidden = reading >= 1;
    $('readingBar').value = reading;
    $('sizeText').hidden = !report;
    $('createButton').disabled = !report || !report.dimensions.some((d) => d.regenerated);
    this.#showFates(report);
    this.#showNotes(report);
    if (!report) {
      fill($('checkSummary'), element('span', {}, reading < 1 ? `Reading the world, ${Math.floor(reading * 100)}%` : 'Checking…'));
      return;
    }
    const dangers = report.issues.filter((i) => i.level === 'DANGER'), one = dangers.length === 1;
    $('checkSummary').classList.toggle('danger', dangers.length > 0);
    fill($('checkSummary'),
      element('b', {}, !report.dimensions.some((d) => d.regenerated) ? 'Nothing to regenerate yet' : one ? `${title(dangers[0].place)} would be lost` : dangers.length ? `${count(dangers.length, 'place')} would be lost` : 'Everything you built stays'),
      dangers.length > 0 && element('button', { onclick: () => this.#actions.keepIssues(dangers) }, one ? 'Keep it' : 'Keep them'));
    $('sizeText').textContent = `${size(sum(report.dimensions, 'keptKilobytes'))} instead of ${size(sum(report.dimensions, 'kilobytes'))}. It grows as you explore.`;
  }

  /** The second line of each tab: what happens to that dimension. */
  #showFates(report) {
    for (const tab of $('dimensions').children) {
      const fate = report?.dimensions.find((d) => d.key === tab.dataset.key), lost = report?.issues.filter((i) => i.level === 'DANGER' && i.dimension === tab.dataset.key).length;
      tab.querySelector('small').textContent = !fate ? '\u00a0' : !fate.regenerated ? 'Copied' : lost ? `${number(lost)} lost` : `${number(fate.kept)} ${fate.kept === 1 ? 'chunk stays' : 'chunks stay'}`;
      tab.classList.toggle('danger', Boolean(lost));
    }
  }

  /** What isn't a listed place, or is in another dimension. */
  #showNotes(report) {
    const { current: d } = this.#app, listed = (i) => i.level === 'DANGER' && i.dimension === d?.key;
    const notes = report?.issues.filter((i) => !listed(i)) ?? [], more = (report?.issueCount ?? 0) - (report?.issues.length ?? 0);
    $('notes').hidden = !notes.length;
    fill($('notes'), element('h2', {}, 'Worth a look'), ...notes.map((i) => this.#note(i)), more > 0 && element('p', { class: 'muted' }, `And ${number(more)} more like these.`));
  }

  #note(issue) {
    const { place, dimension, text } = issue, where = dimension === this.#app.current.key ? '' : ` in ${nameInText(this.#app.dimensions.get(dimension))}`;
    const name = place && `${title(place)}${where}`, facts = place && describe(place).join(', ');
    return element('div', { class: 'note' },
      name && element('b', {}, name), element('p', {}, place ? `${sentence(facts)}. ${text}.` : `${text}${where}.`),
      element('div', {}, element('button', { class: 'link', onclick: () => this.#actions.showIssue(issue) }, 'Show'),
        issue.fix && element('button', { class: 'link', onclick: () => this.#actions.keepIssues([issue]) }, 'Keep it')));
  }
}

const sum = (items, field) => items.reduce((n, item) => n + item[field], 0);
