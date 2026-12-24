/**
 * Jarvis personal browser — Electron main process.
 *
 * Each tab owns a BrowserView so pages are isolated and the address bar stays
 * in the main window. HTTPS-only navigation, history and bookmarks stored in
 * the app's userData directory, and optional read-only Brain URL resolution.
 */
const { app, BrowserWindow, BrowserView, ipcMain, shell, session } = require("electron");
const path = require("path");
const fs = require("fs");
const https = require("https");
const resolver = require("./renderer/resolver");

const BRAIN_URL = process.env.JARVIS_BRAIN_URL || "https://marcuss.vercel.app";
const BRAIN_TOKEN = process.env.JARVIS_DEVICE_TOKEN || "";

let mainWindow = null;
let nextTabId = 1;
const tabs = new Map(); // id -> { id, view, url, title, privateMode }
let activeTabId = null;

function storePath() {
  return path.join(app.getPath("userData"), "jarvis-browser.json");
}

function readStore() {
  try {
    return JSON.parse(fs.readFileSync(storePath(), "utf8"));
  } catch (_) {
    return { history: [], bookmarks: [] };
  }
}

function writeStore(data) {
  try {
    fs.writeFileSync(storePath(), JSON.stringify(data), "utf8");
  } catch (err) {
    console.error("Jarvis browser store error:", err.message);
  }
}

function recordHistory(url, title, privateMode) {
  if (privateMode || !url.startsWith("https://")) return;
  const data = readStore();
  data.history = [{ title: title || resolver.displayHost(url), url, at: Date.now() }]
    .concat(data.history.filter((item) => item.url !== url))
    .slice(0, 100);
  writeStore(data);
}

function resolveViaBrain(query) {
  return new Promise((resolve) => {
    if (!BRAIN_TOKEN) return resolve(null);
    const payload = JSON.stringify({ query: String(query).slice(0, 200) });
    const req = https.request(
      BRAIN_URL.replace(/\/$/, "") + "/api/agent/browser/resolve",
      {
        method: "POST",
        timeout: 3000,
        headers: {
          "Content-Type": "application/json",
          "X-Jarvis-Token": BRAIN_TOKEN,
          "Content-Length": Buffer.byteLength(payload)
        }
      },
      (res) => {
        let body = "";
        res.on("data", (chunk) => (body += chunk));
        res.on("end", () => {
          try {
            const json = JSON.parse(body);
            if (!json.ok || !json.url) return resolve(null);
            if (json.url.startsWith("https://")) return resolve(json.url);
            if (json.url.startsWith("http://")) return resolve("https://" + json.url.slice(7));
            resolve(null);
          } catch (_) {
            resolve(null);
          }
        });
      }
    );
    req.on("timeout", () => req.destroy());
    req.on("error", () => resolve(null));
    req.write(payload);
    req.end();
  });
}

function attachView(tab) {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  for (const other of tabs.values()) {
    if (other.id !== tab.id && other.view) mainWindow.removeBrowserView(other.view);
  }
  if (!mainWindow.getBrowserViews().includes(tab.view)) {
    mainWindow.addBrowserView(tab.view);
  }
  const bounds = mainWindow.getContentBounds();
  tab.view.setBounds({ x: 0, y: 96, width: bounds.width, height: Math.max(0, bounds.height - 126) });
  activeTabId = tab.id;
}

function emitState() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  const list = [...tabs.values()].map((t) => ({ id: t.id, url: t.url, title: t.title, privateMode: t.privateMode }));
  const active = tabs.get(activeTabId);
  mainWindow.webContents.send("browser:state", {
    tabs: list,
    activeId: activeTabId,
    address: active ? active.url : "",
    canGoBack: active ? active.view.webContents.navigationHistory.canGoBack() : false,
    canGoForward: active ? active.view.webContents.navigationHistory.canGoForward() : false,
    privateMode: active ? active.privateMode : false,
    history: readStore().history,
    bookmarks: readStore().bookmarks
  });
}

function createTab(url = resolver.HOME_URL, privateMode = false) {
  const id = nextTabId++;
  const partition = privateMode ? "jarvis-private-" + id : "persist:jarvis-browser";
  const view = new BrowserView({
    webPreferences: {
      partition,
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false
    }
  });
  const tab = { id, view, url, title: "New tab", privateMode };
  tabs.set(id, tab);

  view.webContents.on("did-navigate", (_, uri) => {
    tab.url = uri;
    recordHistory(uri, tab.title, tab.privateMode);
    emitState();
  });
  view.webContents.on("did-navigate-in-page", (_, uri) => {
    tab.url = uri;
    emitState();
  });
  view.webContents.on("page-title-updated", (_, title) => {
    tab.title = title;
    recordHistory(tab.url, title, tab.privateMode);
    emitState();
  });
  view.webContents.on("will-navigate", (event, uri) => {
    if (!uri.startsWith("https://")) {
      event.preventDefault();
      if (/^https?:/.test(uri)) return;
      shell.openExternal(uri).catch(() => {});
    }
  });
  view.webContents.setWindowOpenHandler(({ url: uri }) => {
    if (uri.startsWith("https://")) createTab(uri, tab.privateMode);
    else shell.openExternal(uri).catch(() => {});
    return { action: "deny" };
  });

  attachView(tab);
  emitState();
  const safe = resolver.resolve(url);
  tab.url = safe;
  view.webContents.loadURL(safe).catch(() => {});
  return tab;
}

function navigate(raw) {
  const tab = tabs.get(activeTabId);
  if (!tab) return;
  const local = resolver.resolve(raw);
  tab.url = local;
  tab.view.webContents.loadURL(local).catch(() => {});
  emitState();
  if (!resolver.isUrlLike(raw)) {
    resolveViaBrain(raw).then((better) => {
      if (better && better !== local && tab.url === local && activeTabId === tab.id) {
        tab.url = better;
        tab.view.webContents.loadURL(better).catch(() => {});
        emitState();
      }
    });
  }
}

function closeTab(id = activeTabId) {
  const tab = tabs.get(id);
  if (!tab) return;
  const order = [...tabs.values()];
  const index = order.findIndex((t) => t.id === id);
  tabs.delete(id);
  tab.view.webContents.destroy();
  if (tabs.size === 0) {
    activeTabId = null;
    createTab();
    return;
  }
  const remaining = [...tabs.values()];
  attachView(remaining[Math.min(index, remaining.length - 1)]);
  emitState();
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 840,
    minWidth: 720,
    minHeight: 520,
    backgroundColor: "#0d0f14",
    title: "Jarvis Personal Browser",
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  mainWindow.on("resize", () => {
    const tab = tabs.get(activeTabId);
    if (tab && !mainWindow.isDestroyed()) {
      const bounds = mainWindow.getContentBounds();
      tab.view.setBounds({ x: 0, y: 96, width: bounds.width, height: Math.max(0, bounds.height - 126) });
    }
  });
  mainWindow.on("closed", () => {
    mainWindow = null;
  });
  mainWindow.loadFile(path.join(__dirname, "renderer", "index.html"));
  createTab();
}

function registerIpc() {
  ipcMain.handle("browser:state", () => emitState());
  ipcMain.handle("browser:navigate", (_, raw) => navigate(raw));
  ipcMain.handle("browser:back", () => tabs.get(activeTabId)?.view.webContents.goBack());
  ipcMain.handle("browser:forward", () => tabs.get(activeTabId)?.view.webContents.goForward());
  ipcMain.handle("browser:reload", () => tabs.get(activeTabId)?.view.webContents.reload());
  ipcMain.handle("browser:home", () => navigate(resolver.HOME_URL));
  ipcMain.handle("browser:new-tab", () => createTab(resolver.HOME_URL, tabs.get(activeTabId)?.privateMode || false));
  ipcMain.handle("browser:select-tab", (_, id) => {
    const tab = tabs.get(Number(id));
    if (tab) {
      attachView(tab);
      emitState();
    }
  });
  ipcMain.handle("browser:close-tab", (_, id) => closeTab(id == null ? undefined : Number(id)));
  ipcMain.handle("browser:bookmark", () => {
    const tab = tabs.get(activeTabId);
    if (!tab || !tab.url.startsWith("https://")) return false;
    const data = readStore();
    const exists = data.bookmarks.some((b) => b.url === tab.url);
    data.bookmarks = exists
      ? data.bookmarks.filter((b) => b.url !== tab.url)
      : [{ title: tab.title || resolver.displayHost(tab.url), url: tab.url, at: Date.now() }, ...data.bookmarks].slice(0, 100);
    writeStore(data);
    emitState();
    return !exists;
  });
  ipcMain.handle("browser:clear-history", () => {
    const data = readStore();
    data.history = [];
    writeStore(data);
    emitState();
  });
  ipcMain.handle("browser:private-mode", () => {
    const tab = tabs.get(activeTabId);
    if (!tab) return false;
    const url = tab.url;
    closeTab(tab.id);
    createTab(url, !tab.privateMode);
    return !tab.privateMode;
  });
  ipcMain.handle("browser:share", () => {
    const tab = tabs.get(activeTabId);
    if (tab) shell.openExternal(tab.url).catch(() => {});
  });
}

app.whenReady().then(() => {
  // Block cleartext HTTP at the network layer too, matching Android.
  session.defaultSession.webRequest.onBeforeRequest((details, callback) => {
    callback({ cancel: !details.url.startsWith("https://") && !details.url.startsWith("devtools://") });
  });
  registerIpc();
  createWindow();
  app.on("activate", () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
