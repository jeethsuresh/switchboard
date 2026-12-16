'use strict';
const { lookup } = require('node:dns/promises');
const { randomUUID } = require('node:crypto');
function mediaUrl(value) {
  if (typeof value !== 'string' || value.length > 8192 || /[\x00-\x1f]/.test(value)) throw Error('Enter an HTTP or HTTPS URL.');
  let u;
  try { u = new URL(value.trim()); } catch { throw Error('Enter an HTTP or HTTPS URL.'); }
  if (!['http:', 'https:'].includes(u.protocol) || u.username || u.password) throw Error('Enter an HTTP or HTTPS URL.');
  return u.href;
}
function receiverUrl(value) {
  const u = new URL(mediaUrl(value));
  const host = u.hostname;
  const local = /^(127\.|10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.|169\.254\.)/.test(host) &&
    /^\d+\.\d+\.\d+\.\d+$/.test(host);
  const privateV6 = /^\[(::1\]|f[cd][a-f0-9]{2}:|fe[89ab][a-f0-9]:)/.test(host);
  if (u.pathname !== '/' || u.search || u.hash || !(local || privateV6 || host === 'localhost' || /^[a-z0-9.-]+\.local$/.test(host)))
    throw Error('Use the local TV address shown in Streaming.');
  return u.origin;
}
async function localReceiver(base) {
  const url = new URL(receiverUrl(base));
  if (url.hostname.endsWith('.local')) {
    // Pin the checked address so DNS cannot change between validation and fetch.
    const {address} = await lookup(url.hostname, {family:4});
    url.hostname = address;
  }
  return receiverUrl(url.href);
}
function bodyFits(body) { return Buffer.byteLength(JSON.stringify(body)) <= 16384; }
async function request(base, route, body, token = '', signal) {
  if (body && !bodyFits(body)) throw Error('This request is too large for the TV.');
  const timeout = AbortSignal.timeout(8000);
  const response = await fetch(await localReceiver(base) + route, {
    method: body ? 'POST' : 'GET', redirect: 'error', signal: signal ? AbortSignal.any([signal,timeout]) : timeout,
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
module.exports = { mediaUrl, receiverUrl, request, playBody, bodyFits };
