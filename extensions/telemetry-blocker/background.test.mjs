// Runs background.js against fake Chromium and Firefox APIs: node background.test.mjs
import fs from "node:fs";
import vm from "node:vm";
const src = fs.readFileSync(new URL("./background.js", import.meta.url), "utf8");
const check = (name, ok) => { console.log(ok ? "ok  " : "FAIL", name); if (!ok) process.exitCode = 1; };
const event = () => ({ addListener() {} });
const settle = () => new Promise((resolve) => setTimeout(resolve, 10));

// firefox leaves out what Firefox does not have: runtime.requestUpdateCheck.
// status is the collector's answer; w.down makes it unreachable and w.clock
// moves the time.
function browser({ firefox, installType, status = { connected: true, blocking_sites: [] } }) {
  const w = { checks: 0, reloads: 0, sockets: [], errors: [], stored: {}, status, down: false, clock: 0 };
  const runtime = {
    getManifest: () => ({ version: "0.11.0" }), reload: () => w.reloads++,
    onMessage: event(), onUpdateAvailable: event(), onInstalled: event(), onStartup: event(),
  };
  if (!firefox) runtime.requestUpdateCheck = async () => { w.checks++; return { status: "update_available" }; };
  const chrome = {
    runtime,
    extension: { isAllowedIncognitoAccess: async () => true },
    management: { getSelf: async () => ({ installType }) },
    storage: { local: { get: async (key) => (key in w.stored ? { [key]: w.stored[key] } : {}), set: async (values) => void Object.assign(w.stored, values), remove: async (key) => void delete w.stored[key] }, session: { get: async () => ({}), set: async () => {} } },
    tabs: { query: async (q) => (q && q.windowId ? [{ id: 5, url: "https://x.com/home", title: "Home / X", active: true, incognito: false }] : []), sendMessage: async () => {}, onActivated: event(), onUpdated: event() },
    windows: { onFocusChanged: event(), getLastFocused: async () => ({ id: 1, focused: true }) },
    alarms: { create() {}, onAlarm: event() },
    action: { setBadgeText() {}, setBadgeBackgroundColor() {} },
    scripting: { executeScript: async () => {} },
  };
  class WebSocket {
    static OPEN = 1;
    constructor(address) { this.address = address; this.readyState = 0; w.sockets.push(this); }
    send() {}
  }
  w.requests = [];
  class Clock extends Date {
    constructor(...args) { super(...(args.length ? args : [Clock.now()])); }
    static now() { return Date.now() + w.clock; }
  }
  const ctx = { chrome, WebSocket, URL, Date: Clock, console, setTimeout: () => 0, setInterval: () => 0, clearInterval() {},
    fetch: async (address, options) => {
      w.requests.push({ address, body: options && options.body });
      if (w.down) throw new TypeError("Failed to fetch");
      return { ok: true, status: 200, json: async () => (address.endsWith("/api/0/info") ? { hostname: "plagiarism.local" } : w.status) };
    } };
  if (firefox) ctx.browser = { runtime: { getBrowserInfo: async () => ({ name: "LibreWolf" }) } };
  w.ctx = ctx;
  vm.createContext(ctx);
  process.on("unhandledRejection", (error) => w.errors.push(error));
  vm.runInContext(src, ctx);
  w.hello = (version) => w.sockets[0].onmessage({ data: JSON.stringify({ type: "hello", extension_version: version }) });
  return w;
}

let w = browser({ firefox: false, installType: "admin" });
w.hello("0.12.0");
await settle();
check("Chromium installed by policy is asked to fetch the update", w.checks === 1 && w.reloads === 0 && w.errors.length === 0);

w = browser({ firefox: true, installType: "admin" });
check("the background script starts in Firefox", w.sockets.length === 1 && w.sockets[0].address === "ws://127.0.0.1:5600/api/telemetry/events");
w.hello("0.12.0");
await settle();
check("Firefox installed by policy waits for its own update check", w.checks === 0 && w.reloads === 0 && w.errors.length === 0);

w = browser({ firefox: true, installType: "development" });
w.hello("0.12.0");
await settle();
check("a copy loaded from the folder reloads to take the new version", w.reloads === 1);
w.hello("0.11.0");
await settle();
check("and not for the version it has", w.reloads === 1);

// LibreWolf records the tab in front itself, in the web watcher's form, so
// no ActivityWatch add-on is needed there; Helium keeps its watcher.
w = browser({ firefox: true, installType: "admin" });
await w.ctx.recordTab();
const beat = w.requests.find((r) => r.address.includes("/heartbeat"));
check("LibreWolf records the tab in front", beat && beat.address.startsWith("http://127.0.0.1:5600/api/0/buckets/aw-watcher-web-librewolf_plagiarism.local/heartbeat?pulsetime=")
  && JSON.parse(beat.body).data.url === "https://x.com/home" && w.requests.some((r) => r.address.endsWith("/buckets/aw-watcher-web-librewolf_plagiarism.local")));
w = browser({ firefox: false, installType: "admin" });
await w.ctx.recordTab();
check("Chromium leaves it to the web watcher", !w.requests.some((r) => r.address.includes("/api/0/")));

// With a settings lock that opens after a wait, stopping Telemetry opens
// nothing for that long.
const locked = { connected: true, hold_minutes: 1440, single_pages: true, blocking_sites: ["x.com", "youtube.com", "nhentai.net"],
  allowed_sites: ["music.youtube.com"], open_addresses: ["youtube.com/watch?v=music"] };
const ask = (w, address) => w.ctx.decision(new URL(address).hostname, address);
w = browser({ firefox: true, installType: "admin", status: locked });
await settle();
w.down = true;
for (const [address, trim] of [["https://nhentai.net/g/1/", undefined], ["https://x.com/home", undefined], ["https://x.com/search?q=a", undefined],
  ["https://x.com/someone", undefined], ["https://x.com/someone/status/123", "x"], ["https://x.com/someone/status/123/photo/1", "x"],
  ["https://x.com/someone/status/123/likes", undefined], ["https://www.reddit.com/", undefined], ["https://www.reddit.com/r/learnart/", undefined],
  ["https://www.reddit.com/r/learnart/comments/1abc/x/", "reddit"], ["https://www.youtube.com/", undefined],
  ["https://www.youtube.com/results?search_query=a", undefined], ["https://www.youtube.com/shorts/abc", undefined], ["https://www.youtube.com/watch?v=abc", "youtube"]]) {
  const got = await ask(w, address);
  check(`stopping Telemetry keeps ${address} ${trim ? "as a single page" : "closed"}`, got && got.blocked && got.trim === trim);
}
for (const address of ["https://github.com/", "https://music.youtube.com/", "https://accounts.youtube.com/", "https://www.youtube.com/watch?v=music", "http://localhost:3000/", "https://notx.com/"]) {
  check(`and leaves ${address} open`, (await ask(w, address)) === null);
}
check("no new post of a day's posts shows meanwhile", (await w.ctx.showPosts("x.com", ["1"])).shown.length === 0);
check("no page address is kept", !JSON.stringify(w.stored).includes("status/123"));
w.clock = 23 * 3600000;
check("it still holds after 23 hours", (await ask(w, "https://x.com/home")).blocked);
w.clock = 24 * 3600000 + 60000;
check("and lets go after the wait", (await ask(w, "https://x.com/home")) === null && (await w.ctx.showPosts("x.com", ["1"])) === null);

w = browser({ firefox: true, installType: "admin", status: locked });
await settle();
w.status = { connected: true, hold_minutes: 0, blocking_sites: ["x.com"] };
await w.ctx.badge();
await settle();
w.down = true;
check("switching the lock off lets go at once", (await ask(w, "https://x.com/home")) === null);
w = browser({ firefox: true, installType: "admin", status: { connected: true, blocking_sites: ["x.com"] } });
await settle();
w.down = true;
check("without a waiting lock nothing is held, as before", (await ask(w, "https://x.com/home")) === null);
