'use strict';
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('switchboard', {
  invoke: (action, value) => ipcRenderer.invoke('switchboard', action, value),
  onDiscovery: callback => ipcRenderer.on('tv-discovered', (_event, value) => callback(value)),
  onRenewal: callback => ipcRenderer.on('renewal-status', (_event, value) => callback(value)),
  onMedia: callback => ipcRenderer.on('media-found', (_event, value) => callback(value)),
});
