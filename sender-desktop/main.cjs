'use strict';
const { app, BrowserWindow, ipcMain, session, safeStorage } = require('electron');
const { Bonjour } = require('bonjour-service');
const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { mediaUrl, receiverUrl, request, playBody } = require('./protocol.cjs');
const { watchPage } = require('./browser-media.cjs');
const { isHls } = require('./media.cjs');
const { renewPlayback } = require('./renewal.cjs');
if (process.env.SWITCHBOARD_SEND_TEST_DATA) app.setPath('userData', process.env.SWITCHBOARD_SEND_TEST_DATA);
let window, browser, bonjour, discovery;
let config = {}, page, renewal;
const configPath = () => path.join(app.getPath('userData'), 'receiver.json');
function load() {
  try { config = JSON.parse(fs.readFileSync(configPath(), 'utf8')); } catch { config = {}; }
  config.clientId ||= randomUUID();
  // OS-backed encryption where available; private local file otherwise (never synced).
  if (config.encryptedToken) { try { config.token = safeStorage.decryptString(Buffer.from(config.encryptedToken, 'base64')); } catch { config.token = ''; } }
  if ('source' in config) { delete config.source; save(); }
}
function save() {
  const stored = {...config}; delete stored.encryptedToken;
  if (stored.token && safeStorage.isEncryptionAvailable()) { stored.encryptedToken = safeStorage.encryptString(stored.token).toString('base64'); delete stored.token; }
  fs.mkdirSync(path.dirname(configPath()), {recursive:true}); fs.writeFileSync(configPath(), JSON.stringify(stored), {mode:0o600});
}
function requirePair() { if (!config.target || !config.token) throw Error('Join the TV with your name first.'); }
function stopRenewal() {
  renewal?.abort();
  renewal = null;
}
function tell(channel, value) {
  if (window && !window.isDestroyed()) window.webContents.send(channel, value);
}
function openBrowser(value) {
  const url = mediaUrl(value);
  stopRenewal();
  if (browser && !browser.isDestroyed()) browser.destroy();
  const isolated = session.fromPartition('switchboard-web');
  isolated.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
  isolated.setPermissionCheckHandler(() => false);
  const child = new BrowserWindow({width:1120,height:800,title:'Browse video · Switchboard Send',
    webPreferences:{session:isolated,sandbox:true,contextIsolation:true,nodeIntegration:false,webSecurity:true}});
  browser = child;
  const contents = child.webContents;
  const monitor = watchPage(contents, items => tell('media-found', items), stopRenewal);
  page = monitor;
  contents.setWindowOpenHandler(({url}) => {
    try { child.loadURL(mediaUrl(url)).catch(() => {}); } catch {}
    return {action:'deny'};
  });
  for (const event of ['will-navigate','will-redirect']) {
    contents.on(event, details => {
      try { mediaUrl(details.url); } catch { details.preventDefault(); }
    });
  }
  child.on('closed', () => {
    if (browser !== child) return;
    stopRenewal();
    monitor.dispose();
    browser = page = null;
  });
  child.loadURL(url).catch(() => {});
}
async function sendMedia(id) {
  requirePair();
  const monitor = page;
  const item = monitor?.catalog.find(id);
  if (!item) throw Error('Select a detected video from the open page.');
  const {target, token} = config;
  const pageUrl = monitor.pageUrl;
  const body = monitor.catalog.grant(item, {
    ...playBody(item.url, true), pageUrl,
    ...(isHls(item.kind) && item.revision ? {renewable:true} : {}),
  }, monitor.agent);
  stopRenewal();
  const controller = new AbortController();
  renewal = controller;
  const result = await request(target, '/v1/play', body, token, controller.signal);
  if (body.renewable && !controller.signal.aborted && result.accepted && target === config.target && token === config.token) {
    renewPlayback({target, token, playId:body.requestId, item, page:monitor, pageUrl,
      signal:controller.signal, notify:message => tell('renewal-status', message)}).catch(() => {});
  }
  return result;
}
app.whenReady().then(() => {
  load();
  window = new BrowserWindow({width:820,height:820,minWidth:520,title:'Switchboard Send',webPreferences:{preload:path.join(__dirname,'preload.cjs'),contextIsolation:true,sandbox:true,nodeIntegration:false}});
  window.on('closed', () => { stopRenewal(); browser?.destroy(); });
  window.loadFile('index.html');
  window.webContents.setWindowOpenHandler(() => ({action:'deny'}));
  window.webContents.on('will-navigate', event => event.preventDefault());
  ipcMain.handle('switchboard', async (event, action, value) => {
    if (event.sender !== window.webContents || event.senderFrame !== window.webContents.mainFrame) throw Error('Untrusted sender.');
    switch (action) {
      case 'config': return {target:config.target || '',paired:!!config.token,name:config.name||''};
      case 'discover': {
        if (discovery) discovery.stop(); bonjour ||= new Bonjour();
        discovery = bonjour.find({type:'switchboard'}, service => {
          const host = service.addresses.find(a => /^\d+\.\d+\.\d+\.\d+$/.test(a));
          if (!host) return;
          const target = `http://${host}:${service.port}`;
          try { receiverUrl(target); } catch { return; }
          if (config.tvId && service.txt.id === config.tvId && config.target !== target) { stopRenewal();config.target=target;save(); }
          window.webContents.send('tv-discovered',{name:service.name,target,saved:service.txt.id === config.tvId});
        });
        setTimeout(() => discovery?.stop(),12000).unref(); return true;
      }
      case 'pair': {
        const target = receiverUrl(value.target);
        stopRenewal();
        let response;
        try { response=await request(target,'/v1/join',{name:String(value.name).trim(),clientId:config.clientId},target===config.target?config.token:''); }
        catch(error) { if(error.status!==409)throw error;config.clientId=randomUUID();response=await request(target,'/v1/join',{name:String(value.name).trim(),clientId:config.clientId}); }
        config.name=response.name;config.target=target;config.token=response.token;config.tvId=response.id;save();return true;
      }
      case 'forget': {
        stopRenewal();
        const {target,token,clientId}=config;
        config={clientId};save();
        if(target && token) {
          try { await request(target,'/v1/participants',{command:'leave'},token); }
          catch { /* The TV expires disconnected sessions. */ }
        }
        return true;
      }
      case 'send':
      case 'sendPage': {
        requirePair();
        if (action === 'sendPage' && !page) throw Error('Open a web page first.');
        const url = action === 'send' ? mediaUrl(value) : page.pageUrl;
        stopRenewal();
        return request(config.target, '/v1/play', playBody(url), config.token);
      }
      case 'control':
        requirePair();
        if (!['pause','resume','stop'].includes(value)) throw Error('Unknown control.');
        if (value === 'stop') stopRenewal();
        return request(config.target,'/v1/control',{command:value,requestId:randomUUID()},config.token);
      case 'status': requirePair(); return request(config.target,'/v1/status',null,config.token);
      case 'browse': openBrowser(value);return true;
      case 'scan':
        if (!page) throw Error('Open a web page first.');
        await page.scan();
        return true;
      case 'sendMedia': return sendMedia(value);
      default: throw Error('Unknown action.');
    }
  });
});
app.on('window-all-closed',()=>app.quit());
app.on('before-quit',()=>{stopRenewal();discovery?.stop();bonjour?.destroy();});
