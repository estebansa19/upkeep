// The first screen: which world?
import { get, url } from './api.js';
import { $, element, fill } from './dom.js';
import { ago } from './format.js';

const WORTH_SEARCHING = 9;

/** open(path) opens a world; it rejects with a reason when that fails. */
export function setUpStart(open) {
  $('worldSearch').addEventListener('input', () => {
    const words = $('worldSearch').value.toLowerCase().split(/\s+/);
    for (const row of $('worlds').children) row.hidden = !words.every((w) => row.textContent.toLowerCase().includes(w));
  });
  $('openFolder').addEventListener('submit', (e) => {
    e.preventDefault();
    if ($('folder').value.trim()) tryToOpen($('folder').value, open);
  });
}

export async function showWorlds(open) {
  document.title = 'Upkeep';
  $('openFolder').hidden = true; // the list would push it down, and a click meant for it would open some world
  fill($('worlds'), element('p', { class: 'empty' }, 'Looking for your worlds…'));
  try {
    const worlds = await get('worlds');
    $('worldSearch').hidden = worlds.length < WORTH_SEARCHING;
    fill($('worlds'), ...worlds.map((w) => row(w, open)), !worlds.length && element('p', { class: 'empty' }, 'No worlds in the usual launcher folders.'));
  } catch (e) {
    fill($('worlds'), element('p', { class: 'error', role: 'alert' }, `Could not look for worlds: ${e.message}`));
  } finally {
    $('openFolder').hidden = false;
  }
}

function row(world, open) {
  return element('button', { class: 'world-row', title: world.path, disabled: Boolean(world.error), onclick: () => tryToOpen(world.path, open) },
    world.icon ? element('img', { src: url('icon', { path: world.path }), alt: '', loading: 'lazy' }) : element('i', { class: 'no-picture' }),
    element('span', { class: 'about' }, element('b', {}, world.name), element('small', {}, world.where)),
    element('small', { class: 'when' }, world.error ?? `Minecraft ${world.version}`, element('br'), ago(world.lastPlayed)));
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
