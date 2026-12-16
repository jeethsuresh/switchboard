'use strict';
const {mediaUrl} = require('./protocol.cjs');
const {MediaCatalog, mediaHeaders, MAX_MANIFEST, shouldInspect} = require('./media.cjs');

// Inspect the browser's existing responses, never issuing a second (possibly
// signed, single-use, or stateful) request to guess a stream's type.
function watchPage(contents, publish, leave) {
  const {webRequest} = contents.session;
  const sent = new Map(), bodies = new Map();
  let catalog = new MediaCatalog(), lastList = '', getPage, refreshing, lastRefresh = 0;
  function notify() {
    const list = catalog.list();
    const key = JSON.stringify(list);
    if (key !== lastList) { lastList = key; publish(list); }
  }
  function reset() {
    sent.clear();
    bodies.clear();
    getPage = null;
    const previous = catalog;
    catalog = new MediaCatalog();
    catalog.revision = previous.revision;
    notify();
  }
  contents.on('did-start-navigation', event => {
    if (!event.isMainFrame) return;
    const expected = refreshing && refreshing === event.url && !event.isSameDocument;
    refreshing = null;
    if (!expected) leave();
    reset();
  });
  contents.on('did-navigate-in-page', (_event, url, main) => {
    if (main && url !== getPage) { leave(); reset(); }
  });
  webRequest.onSendHeaders(details => {
    if (details.webContentsId !== contents.id || details.method !== 'GET' ||
        !['xhr','media','other','object','mainFrame'].includes(details.resourceType)) return;
    if (sent.size >= 128) sent.delete(sent.keys().next().value);
    sent.set(details.id, {url:details.url, headers:mediaHeaders(details.requestHeaders)});
  });
  webRequest.onErrorOccurred(details => sent.delete(details.id));
  webRequest.onResponseStarted(details => {
    const info = sent.get(details.id);
    sent.delete(details.id);
    if (!info || details.statusCode < 200 || details.statusCode >= 300 || details.url !== info.url) return;
    const type = Object.entries(details.responseHeaders || {}).find(([k]) => k.toLowerCase() === 'content-type')?.[1]?.[0] || '';
    try {
      const url = mediaUrl(details.url);
      if (details.resourceType === 'mainFrame') {
        if (/^text\/html\b/i.test(type)) getPage = url;
        return;
      }
      if (/^(application\/(json|javascript)|text\/(css|html)|image\/|font\/)/i.test(type)) return;
      catalog.observe(url, type, info.headers);
      notify();
    } catch { /* Invalid or non-network resource. */ }
  });

  const inspector = contents.debugger;
  function onNetwork(_event, method, data) {
    const {requestId} = data;
    if (method === 'Network.responseReceived') {
      const response = data.response;
      if (!['Fetch','XHR','Media','Other'].includes(data.type) || !catalog.requests.has(response.url) ||
          !shouldInspect(response.url, response.mimeType) || bodies.size >= 32) return;
      bodies.set(requestId, {request:catalog.requests.get(response.url), bytes:0});
      return;
    }
    const candidate = bodies.get(requestId);
    if (!candidate) return;
    if (method === 'Network.dataReceived') {
      candidate.bytes += data.dataLength;
      if (candidate.bytes > MAX_MANIFEST) bodies.delete(requestId);
    } else if (method === 'Network.loadingFailed') {
      bodies.delete(requestId);
    } else if (method === 'Network.loadingFinished') {
      bodies.delete(requestId);
      if (data.encodedDataLength > MAX_MANIFEST) return;
      const page = catalog;
      inspector.sendCommand('Network.getResponseBody', {requestId}).then(({body, base64Encoded}) => {
        if (page !== catalog || body.length > 2 * MAX_MANIFEST) return;
        page.inspect(candidate.request, base64Encoded ? Buffer.from(body, 'base64').toString('utf8') : body);
        notify();
      }).catch(() => {}); // Unavailable, too large or evicted. Keep MIME detection.
    }
  }
  try {
    inspector.attach('1.3');
    inspector.on('message', onNetwork);
    inspector.sendCommand('Network.enable', {
      maxTotalBufferSize:4 * MAX_MANIFEST, maxResourceBufferSize:MAX_MANIFEST, maxPostDataSize:0,
    }).catch(() => {});
  } catch { /* DevTools may already own the session. */ }

  return {
    get catalog() { return catalog; },
    get pageUrl() { return mediaUrl(contents.getURL()); },
    get agent() { return contents.getUserAgent(); },
    async scan() {
      const page = catalog;
      // Keep the page out of the privileged world and bound the result before IPC.
      const elements = await contents.executeJavaScriptInIsolatedWorld(1001, [{code:
        "Array.from(document.querySelectorAll('video,video source,audio,audio source')).slice(0,32).map(v=>({url:v.currentSrc||v.src,audio:!!v.closest('audio')})).filter(v=>v.url&&v.url.length<=8192&&/^https?:/.test(v.url))"
      }]);
      if (page !== catalog) return;
      for (const item of elements) {
        try { page.fromDom(mediaUrl(item.url), item.audio); } catch { /* Ignore invalid sources. */ }
      }
      notify();
    },
    async refresh(pageUrl, signal) {
      // A previously observed plain GET only. Never replay form/login/payment
      // pages or follow a URL supplied by a receiver. Rate-limit automatic reloads.
      if (getPage !== pageUrl || !safePage(pageUrl) || Date.now() - lastRefresh < 60000 ||
          contents.isLoadingMainFrame()) return false;
      const page = catalog;
      const safe = await contents.executeJavaScriptInIsolatedWorld(1001, [{code:
        "!document.querySelector('form,input,textarea,[contenteditable],iframe[src*=login i]')"
      }]).catch(() => false);
      if (!safe || signal.aborted || page !== catalog || contents.getURL() !== pageUrl) return false;
      refreshing = pageUrl;
      lastRefresh = Date.now();
      contents.reloadIgnoringCache();
      return true;
    },
    dispose() {
      webRequest.onSendHeaders(null);
      webRequest.onErrorOccurred(null);
      webRequest.onResponseStarted(null);
      inspector.removeListener('message', onNetwork);
      if (!contents.isDestroyed() && inspector.isAttached()) inspector.detach();
      reset();
    },
  };
}

function safePage(url) {
  try {
    const parsed = new URL(mediaUrl(url));
    const target = decodeURIComponent(parsed.pathname + parsed.search);
    return !parsed.hash && !/(?:login|logout|sign[-_]?in|sign[-_]?out|auth|token|code=|session|callback|checkout|purchase|payment|delete|remove|unsubscribe|confirm|verify|reset|submit)/i.test(target);
  } catch { return false; }
}

module.exports = {watchPage, safePage};
