// The signs that stand on the map: an icon and a name for every place, as many as fit.
import { PLACE_ICONS } from './dom.js';
import { title } from './format.js';

const SIDE = 24, STEM = 6, DOT = 9, GAP = 4;
const FONT = '600 13px Bahnschrift, "DIN Alternate", system-ui, sans-serif';
const icons = Object.fromEntries(Object.entries(PLACE_ICONS).map(([kind, path]) => [kind, new Path2D(path)]));

/**
 * Draws a sign above each place that is in view and returns their boxes, the last one on top: { place, x, y, w, h }.
 * Places come most important first, so when there is no room the others get only their icon, or a dot.
 */
export function drawSigns(c, places, { toPixel, width, height, colors, pointedAt, isLost }) {
  const signs = [];
  c.font = FONT;
  c.textBaseline = 'middle';
  for (const place of pointedAt ? [pointedAt, ...places.filter((p) => p !== pointedAt)] : places) {
    const at = toPixel(place.x, topOf(place));
    if (at.x < 0 || at.x > width || at.y < 0 || at.y > height + SIDE) continue;
    const label = title(place), full = box(place, at, SIDE + 14 + c.measureText(label).width, SIDE), short = box(place, at, SIDE, SIDE), dot = box(place, at, DOT, DOT);
    const fits = (b) => b.x + b.w <= width && !signs.some((s) => overlaps(s, b));
    if (place === pointedAt || fits(full)) signs.push({ ...full, label });
    else if (fits(short)) signs.push(short);
    else signs.push({ ...dot, dot: true });
  }
  signs.sort((a, b) => a.y - b.y);
  if (pointedAt) signs.push(...signs.splice(signs.findIndex((s) => s.place === pointedAt), 1));
  for (const sign of signs) draw(c, sign, isLost(sign.place) ? colors.danger : colors.keep, isLost(sign.place) ? colors.panel : colors.onKeep, colors);
  return signs;
}

const box = (place, at, w, h) => ({ place, x: Math.round(at.x - h / 2), y: Math.round(at.y - STEM - h), w: Math.round(w), h });
const overlaps = (a, b) => a.x < b.x + b.w + GAP && b.x < a.x + a.w + GAP && a.y < b.y + b.h + GAP && b.y < a.y + a.h + GAP;

/** The northern edge of a place's land, so its sign never covers what was built. */
function topOf(place) {
  if (place.top === undefined) {
    const cx = place.x >> 4, { z1, z2 } = place.area.bounds;
    let cz = z1;
    while (cz < z2 && !place.area.has(cx, cz)) cz++;
    place.top = cz * 16;
  }
  return place.top;
}

function draw(c, { place, x, y, w, h, label, dot }, color, iconColor, colors) {
  const middle = x + h / 2;
  c.fillStyle = colors.edge;
  c.fillRect(x - 1, y - 1, w + 2, h + 2);
  c.beginPath();
  c.moveTo(middle - STEM - 1, y + h);
  c.lineTo(middle, y + h + STEM + 1);
  c.lineTo(middle + STEM + 1, y + h);
  c.fill();
  c.fillStyle = color;
  c.beginPath();
  c.moveTo(middle - STEM + 1, y + h - 1);
  c.lineTo(middle, y + h + STEM - 1);
  c.lineTo(middle + STEM - 1, y + h - 1);
  c.fill();
  c.fillRect(x, y, h, h);
  if (dot) return;
  c.save();
  c.translate(x + 4, y + 4);
  c.scale(16 / 24, 16 / 24);
  c.fillStyle = iconColor;
  c.fill(icons[place.kind], 'evenodd');
  c.restore();
  if (!label) return;
  c.fillStyle = colors.panel;
  c.fillRect(x + h, y, w - h, h);
  c.fillStyle = colors.ink;
  c.fillText(label, x + h + 7, y + h / 2 + 1);
}
