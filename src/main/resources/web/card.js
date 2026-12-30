// The card that opens on the map: what is at a spot, and a button to keep or regenerate it.
import { $, element, fill, icon, PLACE_ICONS } from './dom.js';
import { contents, describe, duration, position, sentence, structure, title } from './format.js';

const WORDS = { kept: 'Stays as it is', partly: 'Partly kept', lost: 'Generated again' };
let anchor = null; // the block it points at: { x, z }
let onHide = null;

export function setUpCard(hidden) { onHide = hidden; }

export function hideCard() {
  if ($('card').hidden) return;
  $('card').hidden = true;
  onHide();
}

/** state: "kept", "partly" or "lost"; null when the dimension is copied as it is. */
export function showPlaceCard(place, state, change) {
  const { x1, z1, x2, z2 } = place.area.bounds, beside = { x: (x2 + 1) * 16, z: (z1 + z2 + 1) * 8 };
  show(beside, [icon(PLACE_ICONS[place.kind]), title(place)], position(place.x, place.z), [...describe(place).map(sentence), `${x2 - x1 + 1} × ${z2 - z1 + 1} chunks`], state, change);
}

export function showChunkCard({ cx, cz, chunk, state }, at, change) {
  const where = position(cx * 16 + 8, cz * 16 + 8);
  if (!chunk.exists) {
    show(at, ['Not explored yet'], where, ['Minecraft generates this land when somebody gets close.'], null, change);
    return;
  }
  const facts = [
    ...contents({ ...chunk.contents, hours: 0 }), chunk.minutes > 0 && `${duration(chunk.minutes)} spent near here`,
    chunk.structures.length > 0 && `Part of a ${chunk.structures.map(structure).join(', ')}`, chunk.damaged && 'Damaged: Minecraft generates it again either way',
  ].filter(Boolean);
  show(at, ['One chunk'], where, facts.length ? facts : ['Nothing placed by a player'], state, change);
}

function show(at, heading, where, facts, state, change) {
  const keep = state !== 'kept', card = $('card');
  fill(card,
    element('button', { class: 'quiet close', 'aria-label': 'Close', onclick: hideCard }, icon('M6.4 5 12 10.6 17.6 5 19 6.4 13.4 12 19 17.6 17.6 19 12 13.4 6.4 19 5 17.6 10.6 12 5 6.4z')),
    element('h3', {}, ...heading), element('p', { class: 'where' }, where), element('ul', {}, ...facts.map((f) => element('li', {}, f))),
    state && element('p', { class: 'fate' }, element('i', { class: `swatch ${state === 'lost' ? 'regenerate' : 'keep'}` }), WORDS[state]),
    state && element('button', { class: 'act', onclick: () => { hideCard(); change(keep); } }, keep ? 'Keep it' : 'Regenerate it'));
  anchor = at;
  card.hidden = false;
}

/** Puts the card next to its spot, wherever the map shows that now. */
export function moveCard(map) {
  const card = $('card');
  if (card.hidden) return;
  const { clientWidth: w, clientHeight: h } = card.parentElement, at = map.toPixel(anchor.x, anchor.z), side = card.offsetWidth;
  if (at.x < -40 || at.y < -40 || at.x > w + 40 || at.y > h + 40) { hideCard(); return; }
  const x = at.x + 14 + side > w - 8 ? at.x - side - 14 : at.x + 14, y = at.y - 28;
  card.style.translate = `${Math.round(Math.max(8, Math.min(x, w - side - 8)))}px ${Math.round(Math.max(8, Math.min(y, h - card.offsetHeight - 8)))}px`;
}
