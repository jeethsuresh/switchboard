'use strict';
(() => {
  const $ = id => document.getElementById(id);
  let tvId = '', clientId = '', token = '', timer, busy = false, checking = false, authVersion = 0;
  const storageKey = () => `switchboard-web:${tvId}`;
  // getRandomValues works on LAN HTTP; randomUUID requires a secure context.
  function requestId() { return Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join(''); }
  function save() { try { localStorage.setItem(storageKey(), JSON.stringify({clientId, token})); return true; } catch { return false; } }
  function message(text, error = false) { $('message').textContent = text; $('message').classList.toggle('error', error); }
  function pairedUI() {
    $('pair').disabled = busy || !tvId;
    $('pairing').hidden = !!token; $('forget').hidden = !token;
    $('send').disabled = busy || !token; $('refresh').disabled = !token;
    document.querySelectorAll('[data-control]').forEach(b => b.disabled = busy || !token);
    $('connection').textContent = document.body.classList.contains('offline') ? 'TV unavailable' : token ? 'Connected to your TV' : 'TV ready to connect';
    $('connection').classList.toggle('connected', !!token);
  }
  function unpair() {
    token = ''; authVersion++; clearTimeout(timer); save(); pairedUI();
    $('playback').textContent = 'Connect to start sending.';
  }
  async function api(path, body, auth = true) {
    const controller = new AbortController(), timeout = setTimeout(() => controller.abort(), 8000);
    const credential = token;
    try {
      const response = await fetch(path, {
        method: body ? 'POST' : 'GET', credentials: 'omit', redirect: 'error', cache: 'no-store', signal: controller.signal,
        headers: {...(body ? {'Content-Type':'application/json'} : {}), ...(auth ? {Authorization:`Bearer ${credential}`} : {})},
        ...(body ? {body:JSON.stringify(body)} : {})
      });
      const result = await response.json();
      if (!response.ok) {
        if (response.status === 401 && auth && credential === token) { unpair(); message('This TV forgot this browser. Enter its current PIN to reconnect.', true); }
        throw new Error(result.error || 'The TV could not accept this request.');
      }
      document.body.classList.remove('offline'); if(tvId)pairedUI(); return result;
    } catch (error) {
      if (error instanceof TypeError || error.name === 'AbortError') {
        document.body.classList.add('offline'); pairedUI();
        throw new Error('TV unavailable. Open Streaming on the TV and stay on the same network.');
      }
      throw error;
    } finally { clearTimeout(timeout); }
  }
  function schedule() { clearTimeout(timer); if (token && !document.hidden) timer = setTimeout(refresh, 3000); }
  async function refresh() {
    if (!token || checking) return;
    checking = true; const version = authVersion;
    try {
      const result = await api('/v1/status'); if (version !== authVersion) return;
      const labels = {waiting:'Waiting for a video.',resolving:'Opening your video…',buffering:'Buffering…',playing:'Playing',paused:'Paused',ended:'Video finished.',error:'Playback failed.'};
      const seconds = Math.max(0, Math.floor(Number(result.positionSeconds) || 0));
      const position = ['playing','paused'].includes(result.state) ? ` · ${Math.floor(seconds/60)}:${String(seconds%60).padStart(2,'0')}` : '';
      $('playback').textContent = (labels[result.state] || 'TV ready.') + position + (result.error ? ` ${result.error}` : '');
    } catch (error) { if (version === authVersion) $('playback').textContent = error.message; }
    finally { checking = false; schedule(); }
  }
  async function action(button, task) {
    if (busy) return; busy = true; button.disabled = true; pairedUI();
    try { await task(); } catch (error) { message(error.message, true); }
    finally { busy = false; $('pair').disabled = false; pairedUI(); }
  }
  $('pair-form').addEventListener('submit', event => {
    event.preventDefault();
    action($('pair'), async () => {
      const result = await api('/v1/pair', {pin:$('pin').value.trim(),clientId}, false);
      if (result.id !== tvId) throw new Error('This TV changed. Scan the current QR code and reload the page.');
      token = result.token; authVersion++; $('pin').value = '';
      message(save() ? 'Connected. This browser will remember your TV.' : 'Connected for this tab. Browser storage is unavailable.');
      pairedUI(); await refresh();
    });
  });
  $('send-form').addEventListener('submit', event => {
    event.preventDefault(); if (!token) { message('Connect with the TV PIN first.', true); return; }
    action($('send'), async () => {
      let url;
      try {
        const raw = $('url').value.trim(); if (raw.length > 8192 || /[\x00-\x1f]/.test(raw)) throw Error();
        url = new URL(raw); if (!['http:','https:'].includes(url.protocol) || url.username || url.password) throw Error();
      } catch { throw new Error('Enter an HTTP or HTTPS video or page link.'); }
      await api('/v1/play', {url:url.href,requestId:requestId(),sponsorBlock:$('sponsors').checked});
      message('Sent to the TV.'); await refresh();
    });
  });
  document.querySelectorAll('[data-control]').forEach(button => button.addEventListener('click', () => {
    if (!token) return;
    action(button, async () => { await api('/v1/control', {command:button.dataset.control,requestId:requestId()}); message('TV control accepted.'); await refresh(); });
  }));
  $('refresh').addEventListener('click', refresh);
  $('forget').addEventListener('click', () => { unpair(); message('This browser is disconnected. Playback on the TV continues.'); });
  document.addEventListener('visibilitychange', () => { clearTimeout(timer); if (!document.hidden) refresh(); });
  window.addEventListener('pagehide', () => clearTimeout(timer));
  $('retry').addEventListener('click', connect);
  async function connect() {
    $('retry').hidden = true;
    try {
      const info = await api('/v1/info', null, false);
      if (info.protocol !== 1 || typeof info.id !== 'string') throw new Error('This TV needs a newer version of Switchboard.');
      tvId = info.id;
      try { const saved = JSON.parse(localStorage.getItem(storageKey()) || '{}'); clientId = saved.clientId || ''; token = saved.token || ''; } catch { }
      if (typeof clientId !== 'string' || !/^[a-zA-Z0-9-]{8,80}$/.test(clientId)) clientId = requestId();
      if (typeof token !== 'string' || !/^[a-zA-Z0-9_-]{43}$/.test(token)) token = '';
      save(); pairedUI(); if (token) await refresh();
    } catch (error) { $('connection').textContent = 'TV unavailable'; $('retry').hidden = false; message(error.message, true); }
  }
  connect();
})();
