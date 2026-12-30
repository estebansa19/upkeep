// The card that opens where you click on the map: what is there, and a button to keep or regenerate it.
import { $, element, icon, PLACE_ICONS } from './dom.js';
import { contents, count, describe, duration, position, structure, title } from './format.js';

export function hideCard() { $('card').hidden = true; }

/** state: "kept", "partly" or "lost"; null when the dimension is copied as it is. */
export function showPlaceCard(place, state, pixel, change) {
  const facts = [...describe(place), count(place.area.size, 'chunk')];
  show(pixel, element('h3', {}, icon(PLACE_ICONS[place.kind]), title(place)), position(place.x, place.z), facts, state, change);
}

export function showChunkCard({ cx, cz, chunk, state }, pixel, change) {
  if (!chunk.exists) {
    show(pixel, element('h3', {}, 'New land'), position(cx * 16 + 8, cz * 16 + 8), ['Nobody has been here: Minecraft generates it when you get close'], null, change);
    return;
  }
  const facts = [
    ...contents({ ...chunk.contents, hours: 0 }), chunk.minutes > 0 && `${duration(chunk.minutes)} spent near here`,
    chunk.structures.length > 0 && `Part of a ${chunk.structures.map(structure).join(', ')}`, chunk.damaged && 'Damaged: Minecraft generates it again either way',
  ].filter(Boolean);
  show(pixel, element('h3', {}, 'One chunk'), position(cx * 16 + 8, cz * 16 + 8), facts.length ? facts : ['Nothing placed by a player'], state, change);
}

const WORDS = { kept: 'Stays as it is', partly: 'Partly kept', lost: 'Will be generated again' };

function show(pixel, heading, where, facts, state, change) {
  const card = $('card');
  card.replaceChildren(
    element('button', { class: 'icon close', 'aria-label': 'Close', onclick: hideCard }, '✕'), heading, element('p', { class: 'where' }, where),
    element('ul', {}, ...facts.map((f) => element('li', {}, f))));
  if (state) {
    const keep = state !== 'kept';
    card.append(element('p', { class: 'fate' }, element('i', { class: `swatch ${state === 'lost' ? 'regenerate' : 'keep'}` }), WORDS[state]),
      element('button', { class: keep ? 'primary' : '', onclick: () => { hideCard(); change(keep); } }, keep ? 'Keep it' : 'Regenerate it'));
  }
  card.hidden = false;
  const area = card.parentElement, x = pixel.x + 18, y = pixel.y - 20;
  card.style.left = `${Math.max(8, x + card.offsetWidth > area.clientWidth - 8 ? pixel.x - card.offsetWidth - 18 : x)}px`;
  card.style.top = `${Math.max(8, Math.min(y, area.clientHeight - card.offsetHeight - 8))}px`;
}
