/* Jarvis personal browser — Electron renderer chrome. */
(function () {
  "use strict";
  const api = window.jarvisBrowser;
  const $ = (sel) => document.querySelector(sel);
  const tabsEl = $("#tabs");
  const addressEl = $("#address");
  const statusEl = $("#status");
  const libraryEl = $("#library");
  const libraryListEl = $("#library-list");
  const privateBtn = $("#private-btn");
  let state = { tabs: [], activeId: null, history: [], bookmarks: [] };
  let libraryOpen = false;
  let libraryKind = "history";

  function render() {
    tabsEl.replaceChildren();
    for (const tab of state.tabs) {
      const el = document.createElement("div");
      el.className = "tab" + (tab.id === state.activeId ? " active" : "");
      const label = document.createElement("span");
      label.textContent = (tab.privateMode ? "🔒 " : "") + (tab.title || window.JarvisResolver.displayHost(tab.url));
      const close = document.createElement("button");
      close.textContent = "×";
      close.title = "Close tab";
      close.addEventListener("click", (e) => { e.stopPropagation(); api.closeTab(tab.id); });
      el.append(label, close);
      el.addEventListener("click", () => api.selectTab(tab.id));
      tabsEl.append(el);
    }
    if (document.activeElement !== addressEl) addressEl.value = state.address || "";
    $('[data-action="back"]').disabled = !state.canGoBack;
    $('[data-action="forward"]').disabled = !state.canGoForward;
    privateBtn.textContent = state.privateMode ? "Private" : "Normal";
    privateBtn.classList.toggle("private", !!state.privateMode);
    const active = state.tabs.find((t) => t.id === state.activeId);
    statusEl.textContent = active
      ? `${active.title || window.JarvisResolver.displayHost(active.url)} · ${active.url} · Electron / Node.js` +
        (state.privateMode ? " · Private (no history)" : "")
      : "Jarvis Personal Browser";
    if (libraryOpen) renderLibrary();
  }

  function renderLibrary() {
    libraryListEl.replaceChildren();
    const places = libraryKind === "bookmarks" ? state.bookmarks : state.history;
    document.querySelectorAll("[data-library]").forEach((btn) => {
      const kind = btn.getAttribute("data-library");
      if (kind === "history" || kind === "bookmarks") {
        btn.style.color = kind === libraryKind ? "var(--text)" : "var(--muted)";
      }
    });
    if (!places.length) {
      const empty = document.createElement("div");
      empty.className = "place";
      empty.textContent = libraryKind === "bookmarks" ? "No bookmarks yet" : "No history yet";
      libraryListEl.append(empty);
      return;
    }
    for (const place of places) {
      const row = document.createElement("div");
      row.className = "place";
      const title = document.createElement("strong");
      title.textContent = place.title || window.JarvisResolver.displayHost(place.url);
      const url = document.createElement("small");
      url.textContent = place.url;
      row.append(title, url);
      row.addEventListener("click", () => { libraryOpen = false; libraryEl.hidden = true; api.navigate(place.url); });
      libraryListEl.append(row);
    }
  }

  document.addEventListener("click", (event) => {
    const btn = event.target.closest("button");
    if (!btn) return;
    if (btn.hasAttribute("data-library")) {
      const kind = btn.getAttribute("data-library");
      if (kind === "close") { libraryOpen = false; libraryEl.hidden = true; }
      else if (kind === "clear") api.clearHistory();
      else { libraryKind = kind; renderLibrary(); }
      return;
    }
    const action = btn.getAttribute("data-action");
    if (!action) return;
    if (action === "history") {
      libraryOpen = !libraryOpen;
      libraryEl.hidden = !libraryOpen;
      if (libraryOpen) renderLibrary();
      return;
    }
    const handlers = {
      back: api.back, forward: api.forward, reload: api.reload, home: api.home,
      newtab: api.newTab, bookmark: api.bookmark, share: api.share,
      private: api.togglePrivateMode
    };
    if (handlers[action]) handlers[action]();
  });

  $("#address-form").addEventListener("submit", (event) => {
    event.preventDefault();
    api.navigate(addressEl.value);
    addressEl.blur();
  });

  document.addEventListener("keydown", (event) => {
    const mod = event.ctrlKey || event.metaKey;
    if (mod && event.key.toLowerCase() === "l") { event.preventDefault(); addressEl.focus(); addressEl.select(); }
    else if (mod && event.key.toLowerCase() === "t") { event.preventDefault(); api.newTab(); }
    else if (mod && event.key.toLowerCase() === "w") { event.preventDefault(); api.closeTab(); }
    else if (event.altKey && event.key === "ArrowLeft") { event.preventDefault(); api.back(); }
    else if (event.altKey && event.key === "ArrowRight") { event.preventDefault(); api.forward(); }
    else if (event.key === "Escape" && libraryOpen) { libraryOpen = false; libraryEl.hidden = true; }
  });

  window.jarvisBrowser.state().then((next) => { state = next; render(); });
  // Main process pushes state after navigations, tab changes and store updates.
  if (api.onState) api.onState((next) => { state = next; render(); });
})();
