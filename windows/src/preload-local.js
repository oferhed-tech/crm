'use strict';
// Used only by the app's own setup page.
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('CRMSetup', {
  get: () => ipcRenderer.invoke('setup:get'),
  save: (data) => ipcRenderer.invoke('setup:save', data),
  openExternal: (url) => ipcRenderer.invoke('app:openExternal', url)
});
