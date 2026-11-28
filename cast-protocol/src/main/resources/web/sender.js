'use strict';
(() => {
  const $ = id => document.getElementById(id);
  let tvId = '', clientId = '', token = '', timer, busy = false, checking = false, authVersion = 0;
  let queue = {revision:-1, items:[]};
  const storageKey = () => `switchboard-web:${tvId}`;
  // getRandomValues works on LAN HTTP; randomUUID requires a secure context.
  function requestId() { return Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join(''); }
  function save() { try { localStorage.setItem(storageKey(), JSON.stringify({clientId, token})); return true; } catch { return false; } }
  function message(text, error = false) { $('message').textContent = text; $('message').classList.toggle('error', error); }
  function pairedUI() {
    $('pair').disabled = busy || !tvId;
    $('pairing').hidden = !!token; $('forget').hidden = !token;
    $('send').disabled = busy || !token; $('refresh').disabled = !token;
    $('enqueue').disabled = busy || !token; $('queue-panel').hidden = !token;
    $('clear-queue').disabled = busy || !token || !queue.items.length;
    document.querySelectorAll('[data-queue]').forEach(b => b.disabled = busy || !token || b.dataset.bounded === 'true');
    document.querySelectorAll('[data-control]').forEach(b => b.disabled = busy || !token);
    $('connection').textContent = document.body.classList.contains('offline') ? 'TV unavailable' : token ? 'Connected to your TV' : 'TV ready to connect';
    $('connection').classList.toggle('connected', !!token);
  }
  function unpair() {
    token = ''; authVersion++; clearTimeout(timer); save(); pairedUI();
    $('playback').textContent = 'Connect to start sending.';
    $('current-title').textContent = ''; queue = {revision:-1,items:[]}; $('queue-list').replaceChildren();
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
      const [result, shared] = await Promise.all([api('/v1/status'), api('/v1/queue')]); if (version !== authVersion) return;
      const labels = {waiting:'Waiting for a video.',resolving:'Opening your video…',buffering:'Buffering…',playing:'Playing',paused:'Paused',ended:'Video finished.',error:'Playback failed.'};
      const seconds = Math.max(0, Math.floor(Number(result.positionSeconds) || 0));
      const position = ['playing','paused'].includes(result.state) ? ` · ${Math.floor(seconds/60)}:${String(seconds%60).padStart(2,'0')}` : '';
      $('playback').textContent = (labels[result.state] || 'TV ready.') + position + (result.error ? ` ${result.error}` : '');
      $('current-title').textContent = result.title || result.url || '';
      renderQueue(shared);
    } catch (error) { if (version === authVersion) $('playback').textContent = error.message; }
    finally { checking = false; schedule(); }
  }
  function renderQueue(shared) {
    if (queue.revision === shared.revision) return;
    queue = shared; const list = $('queue-list'); list.replaceChildren();
    $('queue-count').textContent = queue.items.length ? `${queue.items.length} video${queue.items.length === 1 ? '' : 's'} queued` : 'Your shared queue is empty.';
    queue.items.forEach((item, index) => {
      const row = document.createElement('li'); row.className = 'queue-item'; row.dataset.id = item.id;
      const name = item.title || new URL(item.url).hostname;
      const title = document.createElement('span'); title.className = 'queue-name'; title.textContent = `${index + 1}. ${name}`;
      const url = document.createElement('span'); url.className = 'queue-url'; url.textContent = item.url;
      const actions = document.createElement('div'); actions.className = 'queue-actions';
      for (const [command, label, bounded] of [['up','Up',index === 0],['down','Down',index === queue.items.length-1],['play','Play now',false],['remove','Remove',false]]) {
        const button = document.createElement('button'); button.type = 'button'; button.textContent = label;
        button.dataset.queue = command; button.dataset.bounded = String(bounded); button.setAttribute('aria-label', `${label}: ${name}`);
        button.addEventListener('click', () => action(button, async () => {
          const at = queue.items.findIndex(entry => entry.id === item.id); if (at < 0) return;
          if ((command === 'up' && at === 0) || (command === 'down' && at === queue.items.length-1)) return;
          const body = {id:item.id,revision:queue.revision,requestId:requestId(),command};
          if (command === 'up' || command === 'down') {
            body.command = 'move'; body.beforeId = command === 'up' ? queue.items[at-1].id : queue.items[at+2]?.id || '';
          }
          try { renderQueue(await api('/v1/queue', body)); message(command === 'play' ? 'Playing the queued video.' : 'Shared queue updated.'); }
          catch (error) { await refresh(); throw error; }
          await refresh();
        }));
        actions.append(button);
      }
      row.append(title, url, actions); list.append(row);
    });
    pairedUI();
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
    const enqueue = event.submitter === $('enqueue');
    action(enqueue ? $('enqueue') : $('send'), async () => {
      let url;
      try {
        const raw = $('url').value.trim(); if (raw.length > 8192 || /[\x00-\x1f]/.test(raw)) throw Error();
        url = new URL(raw); if (!['http:','https:'].includes(url.protocol) || url.username || url.password) throw Error();
      } catch { throw new Error('Enter an HTTP or HTTPS video or page link.'); }
      const body = {url:url.href,title:$('title').value.trim(),requestId:requestId(),sponsorBlock:$('sponsors').checked};
      if (enqueue) renderQueue(await api('/v1/queue', {...body,command:'add'}));
      else await api('/v1/play', body);
      message(enqueue ? 'Added to the shared queue.' : 'Sent to the TV.'); await refresh();
    });
  });
  document.querySelectorAll('[data-control]').forEach(button => button.addEventListener('click', () => {
    if (!token) return;
    action(button, async () => { await api('/v1/control', {command:button.dataset.control,requestId:requestId()}); message('TV control accepted.'); await refresh(); });
  }));
  $('refresh').addEventListener('click', refresh);
  $('clear-queue').addEventListener('click', () => {
    if (!token || !confirm('Remove all queued videos? Current playback will continue.')) return;
    action($('clear-queue'), async () => {
      try { renderQueue(await api('/v1/queue', {command:'clear',revision:queue.revision,requestId:requestId()})); message('Shared queue cleared.'); }
      finally { await refresh(); }
    });
  });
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
