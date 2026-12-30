// Drives a headless Chrome or Edge through its DevTools protocol, so testing the page needs no packages.
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const PLACES = [
  process.env.CHROME_PATH, '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
  ...[process.env.ProgramFiles, process.env['ProgramFiles(x86)'], process.env.LOCALAPPDATA].filter(Boolean)
    .flatMap((folder) => [join(folder, 'Google/Chrome/Application/chrome.exe'), join(folder, 'Microsoft/Edge/Application/msedge.exe')]),
];

export const findBrowser = () => PLACES.find((path) => path && existsSync(path));

export const sleep = (milliseconds) => new Promise((resolve) => setTimeout(resolve, milliseconds));

export async function until(what, condition, seconds = 10) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end; await sleep(50)) {
    const result = await condition();
    if (result) return result;
  }
  throw new Error(`Waited ${seconds} s for ${what}`);
}

export class Page {
  errors = [];
  #process;
  #profile;
  #socket;
  #calls = new Map();
  #id = 0;

  static async open(url, options = {}) {
    const page = new Page();
    try {
      await page.#start(url, options);
    } catch (e) {
      await page.close();
      throw e;
    }
    return page;
  }

  async #start(url, { width = 1360, height = 860, dark = true, flags = [] }) {
    this.#profile = await mkdtemp(join(tmpdir(), 'upkeep-chrome-'));
    this.#process = spawn(findBrowser(), ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${this.#profile}`, '--no-first-run', '--no-sandbox',
      '--force-color-profile=srgb', `--window-size=${width},${height}`, ...flags, 'about:blank'], { stdio: 'ignore' });
    const portFile = join(this.#profile, 'DevToolsActivePort');
    const port = await until('the browser', async () => existsSync(portFile) && (await readFile(portFile, 'utf8')).split('\n')[0], 90); // the first start on a new machine is slow
    const target = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page');
    await this.#connect(target.webSocketDebuggerUrl);
    await this.resize(width, height);
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }, { name: 'prefers-reduced-motion', value: 'reduce' }] });
    await this.send('Page.navigate', { url });
  }

  resize(width, height) { return this.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false }); }

  async #connect(address) {
    this.#socket = new WebSocket(address);
    await new Promise((resolve, reject) => { this.#socket.onopen = resolve; this.#socket.onerror = reject; });
    this.#socket.onmessage = ({ data }) => {
      const { id, result, error, method, params } = JSON.parse(data);
      if (id) error ? this.#calls.get(id).reject(new Error(error.message)) : this.#calls.get(id).resolve(result);
      if (method === 'Runtime.exceptionThrown') this.errors.push(params.exceptionDetails.exception?.description ?? params.exceptionDetails.text);
      if (method === 'Log.entryAdded' && params.entry.level === 'error') this.errors.push(`${params.entry.text} ${params.entry.url ?? ''}`);
    };
    for (const domain of ['Page', 'Runtime', 'Log']) await this.send(`${domain}.enable`);
  }

  send(method, params = {}) {
    const id = ++this.#id;
    return new Promise((resolve, reject) => {
      this.#calls.set(id, { resolve, reject });
      this.#socket.send(JSON.stringify({ id, method, params }));
    });
  }

  /** Runs a function in the page and returns what it returns. */
  async run(f, ...args) {
    const { result, exceptionDetails } = await this.send('Runtime.evaluate', { expression: `(${f})(...${JSON.stringify(args)})`, awaitPromise: true, returnByValue: true });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  }

  text(selector) { return this.run((s) => document.querySelector(s)?.innerText ?? null, selector); }

  shows(selector) { return this.run((s) => [...document.querySelectorAll(s)].some((e) => e.checkVisibility()), selector); }

  untilText(selector, pattern, seconds) { return until(`${selector} to say ${pattern}`, async () => pattern.test(await this.text(selector) ?? ''), seconds); }

  /** The middle of the first visible element that matches, and has this text if given. Waits until a click there would hit it. */
  async find(selector, text = '') {
    return until(`${selector} ${text}`, () => this.run((s, t) => {
      const e = [...document.querySelectorAll(s)].find((x) => x.checkVisibility() && x.innerText?.includes(t) !== false);
      if (!e) return null;
      e.scrollIntoView({ block: 'nearest' });
      const box = e.getBoundingClientRect();
      const x = box.x + box.width / 2, y = box.y + box.height / 2;
      return e.contains(document.elementFromPoint(x, y)) ? { x, y } : null;
    }, selector, text), 5);
  }

  async click(selector, text) {
    const { x, y } = await this.find(selector, text);
    await this.drag([[x, y]]);
  }

  hover(x, y) { return this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y }); }

  /** Presses the mouse at the first point, moves through the others and lets go. */
  async drag(points, { button = 'left', shift = false } = {}) {
    const event = (type, [x, y]) => this.send('Input.dispatchMouseEvent', { type, x, y, button, buttons: button === 'left' ? 1 : 2, clickCount: 1, modifiers: shift ? 8 : 0 });
    await this.hover(...points[0]);
    await event('mousePressed', points[0]);
    for (const p of points.slice(1)) await event('mouseMoved', p);
    await event('mouseReleased', points.at(-1));
  }

  async key(key, { ctrl = false } = {}) {
    const event = { key, code: /^[a-z]$/.test(key) ? `Key${key.toUpperCase()}` : key, modifiers: ctrl ? 2 : 0, text: key === 'Enter' ? '\r' : ctrl || key.length > 1 ? undefined : key, windowsVirtualKeyCode: key.length === 1 ? key.toUpperCase().charCodeAt(0) : { Escape: 27, Enter: 13, Tab: 9 }[key] };
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', ...event });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...event });
  }

  async type(selector, text) {
    await this.find(selector);
    await this.run((s) => { const e = document.querySelector(s); e.focus(); e.select(); }, selector);
    await this.send('Input.insertText', { text });
  }

  async screenshot() { return Buffer.from((await this.send('Page.captureScreenshot', { format: 'png' })).data, 'base64'); }

  async close() {
    const gone = new Promise((resolve) => { if (this.#process.exitCode !== null) resolve(); else this.#process.on('exit', resolve); });
    if (this.#socket) this.send('Browser.close').catch(() => {});
    else this.#process.kill();
    await gone;
    await rm(this.#profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
  }
}
