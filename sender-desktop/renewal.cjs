'use strict';
const {setTimeout:delay} = require('node:timers/promises');
const {request} = require('./protocol.cjs');

// One cancellable poll loop per playback. A challenge contains only opaque IDs.
// Never use a receiver-provided address, script, or header to drive the browser.
async function renewPlayback({target, token, playId, item, page, pageUrl, signal,
  notify, send = request, interval = 3000, wait = delay}) {
  let failures = 0, previousId;
  const current = () => !signal.aborted && page.pageUrl === pageUrl;
  const pause = ms => wait(ms, undefined, {signal});
  while (current()) {
    try {
      await pause(interval);
      if (!current()) return;
      const response = await send(target, '/v1/renewal?playId=' + encodeURIComponent(playId), null, token, signal);
      if (!current() || response.active !== true) return;
      const {renewalId} = response;
      if (!renewalId || renewalId === previousId) { failures = 0; continue; }
      if (typeof renewalId !== 'string' || !/^[A-Za-z0-9_-]{1,80}$/.test(renewalId)) return;
      const ids = {playId, renewalId};
      let next = page.catalog.newerThan(item);
      if (!next) {
        const reloadSignal = AbortSignal.any([signal, AbortSignal.timeout(1000)]);
        const refreshing = await Promise.race([page.refresh(pageUrl, reloadSignal), pause(1000).then(() => false)]);
        if (!current()) return;
        notify(refreshing ? 'Refreshing the video link…' : 'Start the video again on the open page to refresh its link.');
        // The receiver waits 15 s including its poll delay. Leave time to submit.
        for (let i = 0; !next && i < 32; ++i) {
          await pause(250);
          if (!current()) return;
          next = page.catalog.newerThan(item);
        }
      }
      let answer = {...ids, declined:true};
      if (next) {
        await pause(350); // Allow the browser to request linked playlists and keys.
        if (!current()) return;
        next = page.catalog.newerThan(item);
        if (next) {
          try { answer = page.catalog.grant(next, ids, page.agent); } catch { /* Decline oversized grants. */ }
        }
      }
      await send(target, '/v1/renewal', answer, token, signal);
      if (!current()) return;
      previousId = renewalId;
      failures = 0;
      if (answer.declined) notify('Couldn’t refresh this link. Play the video on the page and send it again.');
      else { item = next; notify('Video link refreshed.'); }
    } catch (error) {
      if (signal.aborted || (error.status >= 400 && error.status < 500) || ++failures >= 3) return;
    }
  }
}

module.exports = {renewPlayback};
