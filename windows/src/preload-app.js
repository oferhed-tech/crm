'use strict';
// Runs next to the CRM site. It gives the page only two small things: bring the window
// up (used when a notification is clicked) and try loading the site again.
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('CRMDesktop', {
  show: () => ipcRenderer.invoke('app:show'),
  retry: () => ipcRenderer.invoke('app:retry')
});
