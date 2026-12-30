// Talks to the Upkeep program on this computer.

const token = document.querySelector('meta[name="upkeep-token"]').content;

let about = {};
/** Which world everything is about from now on: the program refuses what is about another one. */
export const setWorld = (id) => { about = id ? { world: id } : {}; };

export const url = (route, params = {}) => `/api/${route}?${new URLSearchParams({ ...about, ...params, token })}`;

async function send(route, params, options) {
  const response = await fetch(`/api/${route}?${new URLSearchParams({ ...about, ...params })}`, { ...options, headers: { 'X-Upkeep-Token': token } });
  const type = response.headers.get('content-type') ?? '';
  const answer = await (type.includes('json') ? response.json() : type.includes('octet-stream') ? response.arrayBuffer() : response.text());
  if (!response.ok) throw new Error(answer.error ?? answer);
  return answer;
}

export const get = (route, params = {}) => send(route, params, {});
export const post = (route, body = {}) => send(route, {}, { method: 'POST', body: JSON.stringify(body) });

/** Sends something while the page is closing. */
export const postOnExit = (route, body) => navigator.sendBeacon(url(route), JSON.stringify(body));

/** Calls onState with everything that changes on its own (reading, writing, Minecraft opening the world), and onLost when Upkeep is gone. */
export function listen(onState, onLost) {
  const events = new EventSource(url('events'));
  let timer = null;
  events.onmessage = (e) => {
    clearTimeout(timer);
    timer = null;
    onLost(false);
    onState(JSON.parse(e.data));
  };
  events.onerror = () => { timer ??= setTimeout(() => onLost(true), 2500); };
}
