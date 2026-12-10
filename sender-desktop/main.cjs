'use strict';
const { app, BrowserWindow, ipcMain, session, safeStorage } = require('electron');
const { Bonjour } = require('bonjour-service');
const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { mediaUrl, receiverUrl, request, playBody, isMedia } = require('./protocol.cjs');
if (process.env.SWITCHBOARD_SEND_TEST_DATA) app.setPath('userData', process.env.SWITCHBOARD_SEND_TEST_DATA);
let window, browser, bonjour, discovery;
let config = {}, media = new Map();
const remoteWindows = new Set();
const configPath = () => path.join(app.getPath('userData'), 'receiver.json');
function load() {
  try { config = JSON.parse(fs.readFileSync(configPath(), 'utf8')); } catch { config = {}; }
  config.clientId ||= randomUUID();
  // OS-backed encryption where available; private local file otherwise (never synced).
  if (config.encryptedToken) { try { config.token = safeStorage.decryptString(Buffer.from(config.encryptedToken, 'base64')); } catch { config.token = ''; } }
}
function save() {
  const stored = {...config}; delete stored.encryptedToken;
  if (stored.token && safeStorage.isEncryptionAvailable()) { stored.encryptedToken = safeStorage.encryptString(stored.token).toString('base64'); delete stored.token; }
  fs.mkdirSync(path.dirname(configPath()), {recursive:true}); fs.writeFileSync(configPath(), JSON.stringify(stored), {mode:0o600});
}
function requirePair() { if (!config.target || !config.token) throw Error('Join the TV with your name first.'); }
function notifyMedia(url, mime = '') {
  if (media.size >= 32 || media.has(url)) return;
  media.set(url, {url, mime}); window.webContents.send('media-found', {url, mime});
}
function openBrowser(value) {
  const url = mediaUrl(value);
  if (browser && !browser.isDestroyed()) browser.close();
  media.clear();
  const isolated = session.fromPartition('switchboard-web');
  isolated.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
  isolated.webRequest.onHeadersReceived((details, callback) => {
    const type = Object.entries(details.responseHeaders || {}).find(([k]) => k.toLowerCase() === 'content-type')?.[1]?.[0] || '';
    if (isMedia(details.url, type)) notifyMedia(details.url, type.split(';')[0]);
    callback({cancel:false});
  });
  browser = new BrowserWindow({width:1120,height:800,title:'Browse video · Switchboard Send',webPreferences:{session:isolated,sandbox:true,contextIsolation:true,nodeIntegration:false,webSecurity:true}});
  remoteWindows.add(browser);
  browser.webContents.setWindowOpenHandler(({url}) => { try { browser.loadURL(mediaUrl(url)); } catch {} return {action:'deny'}; });
  browser.webContents.on('will-navigate', (event, url) => { try {mediaUrl(url);}catch{event.preventDefault();} });
  browser.webContents.on('did-start-navigation', (_event,_url,_inPlace,isMainFrame) => {if(isMainFrame){media.clear();window.webContents.send('media-found',{reset:true});}});
  browser.on('closed', () => {remoteWindows.delete(browser);browser=null;});
  browser.loadURL(url);
}
app.whenReady().then(() => {
  load();
  window = new BrowserWindow({width:820,height:820,minWidth:520,title:'Switchboard Send',webPreferences:{preload:path.join(__dirname,'preload.cjs'),contextIsolation:true,sandbox:true,nodeIntegration:false}});
  window.loadFile('index.html');
  window.webContents.setWindowOpenHandler(() => ({action:'deny'}));
  window.webContents.on('will-navigate', event => event.preventDefault());
  ipcMain.handle('switchboard', async (event, action, value) => {
    if (event.sender !== window.webContents || event.senderFrame !== window.webContents.mainFrame) throw Error('Untrusted sender.');
    switch (action) {
      case 'config': return {target:config.target || '',source:config.source || '',paired:!!config.token,name:config.name||''};
      case 'discover': {
        if (discovery) discovery.stop(); bonjour ||= new Bonjour();
        discovery = bonjour.find({type:'switchboard'}, service => {
          const host = service.addresses.find(a => /^\d+\.\d+\.\d+\.\d+$/.test(a));
          if (!host) return;
          const target = `http://${host}:${service.port}`;
          if (service.txt.id === config.tvId) {config.target=target;save();}
          window.webContents.send('tv-discovered',{name:service.name,target,saved:service.txt.id === config.tvId});
        });
        setTimeout(() => discovery?.stop(),12000).unref(); return true;
      }
      case 'pair': {
        const target = receiverUrl(value.target);
        let response;
        try { response=await request(target,'/v1/join',{name:String(value.name).trim(),clientId:config.clientId},target===config.target?config.token:''); }
        catch(error) { if(error.status!==409)throw error;config.clientId=randomUUID();response=await request(target,'/v1/join',{name:String(value.name).trim(),clientId:config.clientId}); }
        config.name=response.name;config.target=target;config.token=response.token;config.tvId=response.id;save();return true;
      }
      case 'forget': {
        const {target,token,clientId}=config;
        config={clientId};save();
        if(target && token) {
          try { await request(target,'/v1/participants',{command:'leave'},token); }
          catch { /* The TV expires disconnected sessions. */ }
        }
        return true;
      }
      case 'send': {
        requirePair();const url=mediaUrl(value);const result=await request(config.target,'/v1/play',playBody(url),config.token);
        config.source=url;save();return result;
      }
      case 'control': requirePair(); if(!['pause','resume','stop'].includes(value))throw Error('Unknown control.'); return request(config.target,'/v1/control',{command:value,requestId:randomUUID()},config.token);
      case 'status': requirePair(); return request(config.target,'/v1/status',null,config.token);
      case 'browse': openBrowser(value);return true;
      case 'scan': {
        if(!browser || browser.isDestroyed())throw Error('Open a web page first.');
        // Fixed read-only script, never interpolate remote content into privileged code.
        const urls=await browser.webContents.executeJavaScript("Array.from(document.querySelectorAll('video,video source,audio,audio source')).map(v=>v.currentSrc||v.src).filter(u=>/^https?:/.test(u))");
        for(const url of urls.slice(0,32))notifyMedia(mediaUrl(url));return true;
      }
      case 'sendPage': if(!browser)throw Error('Open a web page first.');requirePair();return request(config.target,'/v1/play',playBody(browser.webContents.getURL()),config.token);
      case 'sendMedia': {
        requirePair();if(!media.has(value)||!browser)throw Error('Select a detected video from the open page.');
        const cookies=await browser.webContents.session.cookies.get({url:value});
        const headers={'User-Agent':browser.webContents.getUserAgent(),Referer:browser.webContents.getURL()};
        if(cookies.length)headers.Cookie=cookies.map(c=>`${c.name}=${c.value}`).join('; ');
        const body=playBody(value,true,headers);body.mime=media.get(value).mime;body.pageUrl=mediaUrl(browser.webContents.getURL());
        return request(config.target,'/v1/play',body,config.token);
      }
      default: throw Error('Unknown action.');
    }
  });
});
app.on('window-all-closed',()=>app.quit());
app.on('before-quit',()=>{discovery?.stop();bonjour?.destroy();});
