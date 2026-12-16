'use strict';
const {randomUUID} = require('node:crypto');
const {mediaUrl, bodyFits} = require('./protocol.cjs');

const HLS = 'application/vnd.apple.mpegurl';
const MAX_MANIFEST = 128 * 1024;
const labels = {
  master: 'Adaptive HLS', hls: 'HLS', playlist: 'HLS video', dash: 'DASH',
  video: 'Video', audio: 'Audio', audioPlaylist: 'HLS audio',
};
const rank = Object.keys(labels);
const isHls = kind => ['master', 'hls', 'playlist', 'audioPlaylist'].includes(kind);
const cleanType = type => String(type || '').split(';')[0].trim().toLowerCase();
const hlsType = type => /^(application|audio)\/(x-|vnd\.apple\.)?mpegurl$/i.test(type);
const fragment = path => /\.(ts|m2ts|m4s|cmfv|cmfa|m4f|key|vtt)$|\/(init|frag(?:ment)?|seg(?:ment)?|chunk|part)[-_.]?\d*\.(mp4|aac|m4a|webm)$/i.test(path);

function classify(url, type) {
  let path;
  try { path = new URL(mediaUrl(url)).pathname; } catch { return; }
  const mime = cleanType(type);
  if (/^(text\/html|application\/(json|xhtml\+xml))$/.test(mime)) return;
  if (hlsType(mime) || /\.m3u8$/i.test(path)) return {kind:'hls', mime:HLS};
  if (mime === 'application/dash+xml' || /\.mpd$/i.test(path)) return {kind:'dash', mime:'application/dash+xml'};
  if (fragment(path) || /^(video\/mp2t|(?:video|audio)\/iso\.segment)$/.test(mime)) return;
  if (mime.startsWith('audio/') || /\.(mp3|m4a|aac|ogg|opus|flac|wav)$/i.test(path)) return {kind:'audio', mime:mime.startsWith('audio/') ? mime : ''};
  if (mime.startsWith('video/') || /\.(mp4|webm|mkv|m4v|mov|flv)$/i.test(path)) return {kind:'video', mime:mime.startsWith('video/') ? mime : ''};
}

function shouldInspect(url, type) {
  const mime = cleanType(type);
  return !fragment(new URL(url).pathname) && (classify(url, mime)?.kind === 'hls' ||
    ['', 'text/plain', 'application/octet-stream', 'binary/octet-stream'].includes(mime));
}

// Parse only links needed to associate requests. Never fetch a playlist-provided URL here.
function inspectManifest(url, text) {
  if (typeof text !== 'string' || Buffer.byteLength(text) > MAX_MANIFEST ||
      !/^\uFEFF?#EXTM3U\s*(?:\r?\n|$)/.test(text) || !/^#EXT(?:-X-|INF:)/m.test(text)) return;
  const master = /^#EXT-X-STREAM-INF:/m.test(text);
  const links = new Map();
  let audioOnly = true, nextRole = 'playlist', linkBytes = 0;
  const add = (value, role) => {
    if (!value || links.size >= 512) return;
    try {
      const parsed = new URL(value, url);
      parsed.hash = '';
      const link = mediaUrl(parsed.href);
      linkBytes += Buffer.byteLength(link);
      if (linkBytes <= 2 * MAX_MANIFEST) links.set(link, role);
    } catch { /* Unsupported scheme or malformed reference. */ }
  };
  for (const line of text.split(/\r?\n/)) {
    if (!line || line.length > 8192) continue;
    if (line.startsWith('#EXT-X-STREAM-INF:')) {
      const codecs = /(?:[:,])CODECS="([^"]+)"/.exec(line)?.[1].split(',');
      const audio = codecs?.every(codec => /^(mp4a|ac-3|ec-3|ac-4|opus|flac|alac|vorbis|mp3)(?:\.|$)/i.test(codec.trim()))
        && !/(?:[:,])(RESOLUTION|VIDEO|FRAME-RATE)=/.test(line);
      nextRole = audio ? 'audioPlaylist' : 'playlist';
      if (!audio) audioOnly = false;
      continue;
    }
    if (!line.startsWith('#')) {
      add(line, master ? nextRole : 'segment');
      if (!master && !/\.(aac|mp3|m4a|cmfa)(?:\?|$)/i.test(line)) audioOnly = false;
      continue;
    }
    const tag = /^#EXT-X-(KEY|SESSION-KEY|MEDIA|MAP|PART|PRELOAD-HINT):/.exec(line)?.[1];
    if (!tag) continue;
    const uri = /(?:[:,])URI="([^"]+)"/.exec(line)?.[1];
    if (tag === 'MEDIA') {
      if (/(?:[:,])TYPE=AUDIO(?:,|$)/.test(line)) add(uri, 'audioPlaylist');
      if (/(?:[:,])TYPE=VIDEO(?:,|$)/.test(line)) add(uri, 'playlist');
    } else add(uri, tag.endsWith('KEY') ? 'key' : 'segment');
  }
  const audio = audioOnly && [...links.values()].some(role => role === 'audioPlaylist' || role === 'segment');
  return {kind:audio ? 'audioPlaylist' : master ? 'master' : 'playlist', mime:HLS, links};
}

// Preserve what Chromium actually sent, including its SameSite, path, partition and
// referrer-policy decisions. In particular, never look up cookies for a DOM-only URL.
function mediaHeaders(values) {
  const headers = {};
  for (const [name, value] of Object.entries(values)) {
    const key = ['User-Agent', 'Cookie', 'Referer', 'Origin'].find(k => k.toLowerCase() === name.toLowerCase());
    if (!key || typeof value !== 'string' || !value || value.length > 8192 || /[\x00-\x1f]/.test(value)) continue;
    if (key === 'Referer' || key === 'Origin') {
      if (key === 'Origin' && value === 'null') { headers.Origin = value; continue; }
      try {
        const url = new URL(mediaUrl(value));
        if (key === 'Origin' && url.origin !== value) continue;
      } catch { continue; }
    }
    headers[key] = value;
  }
  return headers;
}

function sameResource(a, b) {
  const left = new URL(a), right = new URL(b);
  if (left.origin !== right.origin || left.pathname !== right.pathname) return false;
  // Signed grants rotate. Keep every other query parameter (including duplicate
  // keys) so a shared endpoint cannot silently switch to a different title.
  const rotating = /^(sig(nature)?|token|access_token|auth(_token)?|exp(ires?|iry)?|e|hdnts|hdntl|hmac|hash|policy|key-pair-id|x-(amz|goog)-.+|_HLS_(msn|part|skip)|grant|nonce|jwt|timestamp)$/i;
  const stable = uri => JSON.stringify([...uri.searchParams].filter(([key]) => !rotating.test(key)).sort());
  return stable(left) === stable(right);
}

class MediaCatalog {
  constructor() {
    this.candidates = new Map();
    this.requests = new Map();
    this.revision = 0;
  }

  observe(url, type, headers) {
    const request = {url, headers, revision:++this.revision};
    this.requests.delete(url);
    this.requests.set(url, request);
    if (this.requests.size > 256) this.requests.delete(this.requests.keys().next().value);
    const info = classify(url, type);
    if (info) this.add(request, info);
    return request;
  }

  inspect(request, text) {
    if (!request || this.requests.get(request.url) !== request) return;
    const info = inspectManifest(request.url, text);
    if (info) this.add(request, info);
  }

  fromDom(url, audio) {
    if (this.candidates.has(url)) return;
    const observed = this.requests.get(url);
    if (fragment(new URL(url).pathname)) return;
    this.add(observed || {url, headers:{}, revision:0}, classify(url, '') || {kind:audio ? 'audio' : 'video', mime:''});
  }

  add(request, info) {
    const old = this.candidates.get(request.url);
    const rotated = !old && isHls(info.kind) && [...this.candidates.values()].find(
      prior => isHls(prior.kind) && sameResource(prior.url, request.url));
    if (rotated) this.candidates.delete(rotated.url);
    const item = {...request, ...info, id:old?.id || rotated?.id || randomUUID()};
    if (old?.links && info.kind === 'hls') Object.assign(item, {kind:old.kind, links:old.links});
    this.candidates.delete(item.url);
    this.candidates.set(item.url, item);
    if (this.candidates.size > 48) {
      // Do not let a long live stream's segment requests evict the master.
      const oldest = [...this.candidates.values()].find(c => c.kind !== 'master');
      this.candidates.delete(oldest?.url || this.candidates.keys().next().value);
    }
  }

  list() {
    const roles = new Map();
    for (const item of this.candidates.values()) {
      if (item.links) for (const [url, role] of item.links) roles.set(url, role);
    }
    const result = [];
    for (const item of this.candidates.values()) {
      const role = roles.get(item.url);
      if (role === 'segment' || role === 'key') continue;
      const kind = role === 'audioPlaylist' ? role : item.kind;
      result.push({id:item.id, kind, label:labels[kind], host:new URL(item.url).hostname});
    }
    return result.sort((a,b) => rank.indexOf(a.kind) - rank.indexOf(b.kind)).slice(0,32);
  }

  find(id) { return [...this.candidates.values()].find(item => item.id === id); }

  newerThan(previous) {
    return [...this.candidates.values()].reverse().find(item =>
      item.revision > previous.revision && isHls(item.kind) && sameResource(item.url, previous.url));
  }

  // Walk only the selected playlist graph, intersecting it with real, successful
  // requests from this page. One segment per directory leaves room for other hosts.
  grant(item, fields, userAgent) {
    const headersFor = entry => ({'User-Agent':userAgent, ...entry.headers});
    const body = {...fields, url:item.url, mime:item.mime, headers:headersFor(item)};
    if (!bodyFits(body)) throw Error('This video needs more session data than the TV accepts.');
    if (!item.links) return body;
    const seen = new Set([item.url]), scopes = [], directories = new Set();
    const queue = [item], extras = [];
    while (queue.length) {
      const next = queue.shift();
      for (const [url, role] of next.links || []) {
        if (seen.has(url)) continue;
        seen.add(url);
        const record = this.requests.get(url) || this.candidates.get(url);
        if (!record?.revision) continue;
        if (role === 'playlist' || role === 'audioPlaylist') {
          const playlist = this.candidates.get(url);
          if (playlist?.links) queue.push(playlist);
        }
        if (role === 'segment') {
          const directory = new URL('.', url).href;
          if (directories.has(directory)) continue;
          directories.add(directory);
        }
        extras.push({record, role});
      }
    }
    const priority = {key:0, playlist:1, audioPlaylist:1, segment:2};
    extras.sort((a,b) => priority[a.role] - priority[b.role]);
    for (const {record, role} of extras) {
      const scope = {url:record.url, headers:headersFor(record), ...(role === 'segment' ? {segment:true} : {})};
      if (bodyFits({...body, scopes:[...scopes, scope]})) scopes.push(scope);
      if (scopes.length === 12) break;
    }
    if (scopes.length) body.scopes = scopes;
    return body;
  }
}

module.exports = {MediaCatalog, classify, isHls, shouldInspect, inspectManifest, mediaHeaders, sameResource, MAX_MANIFEST};
