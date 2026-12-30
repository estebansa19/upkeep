// Small helpers to build the page.

export const $ = (id) => document.getElementById(id);

/** element('button', {class: 'primary', onclick: f}, 'Text', child) */
export function element(tag, attributes = {}, ...children) {
  const e = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) {
    if (name.startsWith('on')) e.addEventListener(name.slice(2), value);
    else if (value === true) e.setAttribute(name, '');
    else if (value !== false && value != null) e.setAttribute(name, value);
  }
  append(e, children);
  return e;
}

/** Shows these children instead of what is there. Leaves out null and false, so conditions can be written in place. */
export function fill(e, ...children) {
  e.replaceChildren();
  append(e, children);
}

const append = (e, children) => e.append(...children.filter((c) => c != null && c !== false));

const SVG = 'http://www.w3.org/2000/svg';

export function icon(path, name = 'icon-shape') {
  const svg = document.createElementNS(SVG, 'svg'), shape = document.createElementNS(SVG, 'path');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', name);
  svg.setAttribute('aria-hidden', 'true');
  shape.setAttribute('d', path);
  shape.setAttribute('fill-rule', 'evenodd');
  svg.append(shape);
  return svg;
}

export const PLACE_ICONS = {
  HOME: 'M12 3 2.5 11.5H5.5V20.5H10.5V14.5H13.5V20.5H18.5V11.5H21.5z',
  SPAWN: 'M5 3v18h2.2v-7H19l-3.5-4L19 6H7.2V3z',
  STORAGE: 'M4 5h16v6h-6v-1h-4v1H4zM4 12.5h6v2h4v-2h6V19H4z',
  VILLAGERS: 'M12 3.5a4.2 4.2 0 1 0 0 8.4 4.2 4.2 0 0 0 0-8.4zM3.5 20.5c0-4.5 4-6.7 8.5-6.7s8.5 2.2 8.5 6.7z',
  FARM: 'M4 4h3.2v2.4H10V4h4v2.4h2.8V4H20v16.5h-5.5V15h-5v5.5H4z',
  END_ISLAND: 'M12 5.5C6.5 5.5 2.5 10.5 2.5 12s4 6.5 9.5 6.5 9.5-5 9.5-6.5-4-6.5-9.5-6.5zM12 8a4 4 0 1 1 0 8 4 4 0 0 1 0-8z',
  BUILD: 'M8.3 3.5h7.4v7.4H8.3zM4 12.7h7.3V20H4zM12.7 12.7H20V20h-7.3z',
  PORTAL: 'M5 3h14v18H5zM8.5 6.5v11h7v-11z',
  ANIMALS: 'M12 11.5c3 0 6 3.2 6 6.2 0 2.3-2 3.2-3.3 2.5-1.7-.9-3.7-.9-5.4 0C8 20.9 6 20 6 17.7c0-3 3-6.2 6-6.2zM4.7 8.5a2 2.3 0 1 0 0 4.6 2 2.3 0 0 0 0-4.6zM19.3 8.5a2 2.3 0 1 0 0 4.6 2 2.3 0 0 0 0-4.6zM9 3.5A2 2.5 0 1 0 9 8.5 2 2.5 0 0 0 9 3.5zM15 3.5a2 2.5 0 1 0 0 5 2 2.5 0 0 0 0-5z',
  PLAYER: 'M12 2.5a6.8 6.8 0 0 0-6.8 6.8c0 5 6.8 12.2 6.8 12.2s6.8-7.2 6.8-12.2A6.8 6.8 0 0 0 12 2.5zM12 6.5a2.8 2.8 0 1 1 0 5.6 2.8 2.8 0 0 1 0-5.6z',
  HANGOUT: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zm1 4v4.5l3.5 2-1 1.7L11 12.7V7z',
};

let hiding = null;

/** Says something for a few seconds; undo() adds a button that takes it back. */
export function toast(text, undo) {
  $('toast').replaceChildren(text, ...(undo ? [element('button', { onclick: () => { $('toast').hidden = true; undo(); } }, 'Undo')] : []));
  $('toast').hidden = false;
  clearTimeout(hiding);
  hiding = setTimeout(() => { $('toast').hidden = true; }, undo ? 7000 : 4500);
}
