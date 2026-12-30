// The first screen: which world?
import { get, url } from './api.js';
import { $, element } from './dom.js';
import { ago } from './format.js';

const WORTH_SEARCHING = 9;

/** open(path) opens a world; it rejects with a reason when that fails. */
export function setUpStart(open) {
  $('worldSearch').addEventListener('input', () => {
    const words = $('worldSearch').value.toLowerCase().split(/\s+/);
    for (const card of $('worlds').children) card.hidden = !words.every((w) => card.textContent.toLowerCase().includes(w));
  });
  $('openFolder').addEventListener('submit', (e) => {
    e.preventDefault();
    if ($('folder').value.trim()) tryToOpen($('folder').value, open);
  });
}

export async function showWorlds(open) {
  $('openFolder').hidden = true; // the list would push it down, and a click meant for it would open some world
  $('worlds').replaceChildren(element('p', { class: 'empty' }, 'Looking for your worlds…'));
  try {
    const worlds = await get('worlds');
    $('worldSearch').hidden = worlds.length < WORTH_SEARCHING;
    $('worlds').replaceChildren(...worlds.map((w) => card(w, open)));
    if (!worlds.length) $('worlds').append(element('p', { class: 'empty' }, 'No worlds found in the usual launcher folders.'));
  } catch (e) {
    $('worlds').replaceChildren(element('p', { class: 'error', role: 'alert' }, `Could not look for worlds: ${e.message}`));
  } finally {
    $('openFolder').hidden = false;
  }
}

function card(world, open) {
  const picture = world.icon ? element('img', { src: url('icon', { path: world.path }), alt: '', loading: 'lazy' }) : element('i', { class: 'no-picture' });
  const details = world.error ?? `${world.version} · ${ago(world.lastPlayed)}`;
  return element('button', { class: 'world-card', title: world.path, disabled: Boolean(world.error), onclick: () => tryToOpen(world.path, open) },
    picture, element('span', {}, element('b', {}, world.name), element('small', {}, details), element('small', {}, world.where)));
}

async function tryToOpen(path, open) {
  $('start').classList.add('busy');
  $('openFolder').querySelector('.error')?.remove();
  try {
    await open(path);
  } catch (e) {
    $('openFolder').append(element('p', { class: 'error', role: 'alert' }, e.message));
  } finally {
    $('start').classList.remove('busy');
  }
}
