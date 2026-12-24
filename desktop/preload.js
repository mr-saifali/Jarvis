const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("jarvisBrowser", {
  state: () => ipcRenderer.invoke("browser:state"),
  navigate: (raw) => ipcRenderer.invoke("browser:navigate", raw),
  back: () => ipcRenderer.invoke("browser:back"),
  forward: () => ipcRenderer.invoke("browser:forward"),
  reload: () => ipcRenderer.invoke("browser:reload"),
  home: () => ipcRenderer.invoke("browser:home"),
  newTab: () => ipcRenderer.invoke("browser:new-tab"),
  selectTab: (id) => ipcRenderer.invoke("browser:select-tab", id),
  closeTab: (id) => ipcRenderer.invoke("browser:close-tab", id),
  bookmark: () => ipcRenderer.invoke("browser:bookmark"),
  clearHistory: () => ipcRenderer.invoke("browser:clear-history"),
  togglePrivateMode: () => ipcRenderer.invoke("browser:private-mode"),
  share: () => ipcRenderer.invoke("browser:share"),
  onState: (callback) => {
    ipcRenderer.on("browser:state", (_, next) => callback(next));
    return () => ipcRenderer.removeAllListeners("browser:state");
  }
});
