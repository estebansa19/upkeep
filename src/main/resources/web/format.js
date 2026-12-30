// Numbers, sizes, times and names as people read them.

export const number = (n) => Math.round(n).toLocaleString('en');
export const count = (n, one, many = one + 's') => `${number(n)} ${n === 1 ? one : many}`;

export function size(kilobytes) {
  if (kilobytes < 1024) return `${number(kilobytes)} KB`;
  const megabytes = kilobytes / 1024;
  return megabytes < 1000 ? `${number(megabytes)} MB` : `${(megabytes / 1024).toFixed(1)} GB`;
}

export function duration(minutes) {
  if (minutes < 60) return count(minutes, 'minute');
  const hours = Math.floor(minutes / 60);
  return minutes % 60 && hours < 10 ? `${hours} h ${minutes % 60} min` : count(hours, 'hour');
}

export function ago(time, now = Date.now()) {
  const days = Math.floor((now - time) / 86_400_000);
  if (!time) return 'never played';
  if (days < 1) return 'played today';
  if (days < 2) return 'played yesterday';
  if (days < 60) return `played ${days} days ago`;
  return days < 730 ? `played ${Math.round(days / 30.4)} months ago` : `played ${Math.round(days / 365)} years ago`;
}

export const position = (x, z) => `${Math.round(x)}, ${Math.round(z)}`;

const TITLES = {
  HOME: 'Home', SPAWN: 'World spawn', STORAGE: 'Storage', VILLAGERS: 'Villagers', FARM: 'Farm in a structure', END_ISLAND: 'End island',
  BUILD: 'Build', PORTAL: 'Portal', ANIMALS: 'Pets and animals', PLAYER: 'Where a player is', HANGOUT: 'Where you spent time',
};
export const title = (place) => TITLES[place.kind] ?? 'Place';

/** What is in a place, the most telling things first. */
export function contents(c) {
  const parts = [
    c.blocks && count(c.blocks, 'block'), c.filledContainers && count(c.filledContainers, 'chest'), c.traders && count(c.traders, 'villager'),
    c.ownedMobs && count(c.ownedMobs, 'pet'), c.portals && 'portal',
    !c.filledContainers && c.workstations && count(c.workstations, 'chest or workstation', 'chests and workstations'), c.hours && `${count(c.hours, 'hour')} here`,
  ];
  return parts.filter(Boolean);
}

const WITHOUT_CONTENTS = { PORTAL: 'leads to another dimension', SPAWN: 'new players start here', PLAYER: 'a player is or sleeps here', END_ISLAND: 'exit portal and dragon fight' };

/** The same for a place, which may be one for another reason than its contents. */
export function describe(place) {
  const parts = contents(place.kind === 'PORTAL' ? { ...place.contents, portals: 0 } : place.contents);
  return parts.length ? parts : [WITHOUT_CONTENTS[place.kind] ?? 'something somebody placed'];
}

/** "minecraft:village_plains" as "village plains" */
export const structure = (id) => id.replace(/^.*:/, '').replaceAll('_', ' ');

/** "120 -340", "120, 64, -340" or "x=120 z=-340" as {x, z}; null when it isn't a position. */
export function parsePosition(text) {
  const numbers = (text.match(/-?\d+(\.\d+)?/g) ?? []).map(Number);
  if (numbers.length < 2 || numbers.length > 3) return null;
  return { x: numbers[0], z: numbers.at(-1) };
}
