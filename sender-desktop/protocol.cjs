'use strict';
const { randomUUID } = require('node:crypto');
function mediaUrl(value) {
  if (typeof value !== 'string' || value.length > 8192 || /[\x00-\x1f]/.test(value)) throw Error('Enter an HTTP or HTTPS URL.');
  const u = new URL(value.trim());
  if (!['http:', 'https:'].includes(u.protocol) || u.username || u.password) throw Error('Enter an HTTP or HTTPS URL.');
  return u.href;
}
function receiverUrl(value) {
  const u = new URL(mediaUrl(value));
  if (u.pathname !== '/' || u.search || u.hash) throw Error('Use the TV address shown in Streaming.');
  return u.origin;
}
async function request(base, route, body, token = '') {
  const response = await fetch(receiverUrl(base) + route, {
    method: body ? 'POST' : 'GET', redirect: 'error', signal: AbortSignal.timeout(8000),
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  if (Number(response.headers.get('content-length')) > 65536) throw Error('Invalid TV response.');
  const reader = response.body.getReader(); let text = '', length = 0;
  const decoder = new TextDecoder();
  for (;;) { const {done, value} = await reader.read(); if (done) break; length += value.length; if (length > 65536) { await reader.cancel(); throw Error('Invalid TV response.'); } text += decoder.decode(value, {stream:true}); }
  const result = JSON.parse(text + decoder.decode());
  if (!response.ok) { const error=Error(result.error || `TV returned ${response.status}.`); error.status=response.status; throw error; }
  return result;
}
function playBody(url, direct = false, headers = {}) {
  return { url: mediaUrl(url), direct, headers, sponsorBlock: true, requestId: randomUUID() };
}
function isMedia(url, contentType = '') {
  try { return /\.(mp4|webm|mkv|m4v|mov|flv|m3u8|mpd|mp3|m4a|aac|ogg)$/i.test(new URL(mediaUrl(url)).pathname) || /^(video\/|audio\/|application\/(x-mpegurl|vnd\.apple\.mpegurl|dash\+xml))/i.test(contentType); } catch { return false; }
}
module.exports = { mediaUrl, receiverUrl, request, playBody, isMedia };
