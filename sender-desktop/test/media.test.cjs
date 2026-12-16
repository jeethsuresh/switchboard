'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {MediaCatalog, classify, mediaHeaders, inspectManifest, MAX_MANIFEST, sameResource} = require('../media.cjs');
const {safePage} = require('../browser-media.cjs');
const {receiverUrl, bodyFits} = require('../protocol.cjs');
const {renewPlayback} = require('../renewal.cjs');

const origin = 'https://video.example';
const master = origin + '/event/master?sig=secret';
const pageUrl = origin + '/watch?id=1';
function playlist(catalog, url, body, cookie = 'media=one') {
  const request = catalog.observe(url, 'text/plain', {Cookie:cookie});
  catalog.inspect(request, '#EXTM3U\n' + body);
  return catalog.candidates.get(url);
}

test('detects extensionless HLS by MIME or signature, never HTML, oversized responses, or chunks', () => {
  assert.equal(classify(master, 'Application/X-MPEGURL; charset=utf-8').kind, 'hls');
  assert.equal(classify(master, 'audio/mpegurl').kind, 'hls');
  assert.equal(classify(master, 'video/mp4').kind, 'video');
  assert.equal(classify(master, 'audio/mpeg').kind, 'audio');
  assert.equal(classify(origin + '/list.m3u8?a=b', '').kind, 'hls');
  assert.equal(classify(origin + '/list.m3u8', 'text/html'), undefined);
  for (const part of ['init.mp4','frag_001.mp4','segment.ts','clip.m4s','012.cmfv']) {
    assert.equal(classify(origin + '/' + part, 'video/mp4'), undefined);
  }
  assert.equal(classify(master, 'video/mp2t'), undefined);
  assert.equal(inspectManifest(master, '<html>#EXTM3U\n#EXTINF:5,\n'), undefined);
  assert.equal(inspectManifest(master, '#EXTM3U\n#EXTINF:5,\n' + 'a'.repeat(MAX_MANIFEST)), undefined);
  assert.equal(inspectManifest(master, '\uFEFF#EXTM3U\r\n#EXTINF:4,\r\nseg.ts').kind, 'playlist');
});

test('only observed and linked playlists, keys and segments can contribute credentials', () => {
  const catalog = new MediaCatalog();
  const request = catalog.observe(origin + '/event/video.m3u8', 'application/x-mpegurl', {Cookie:'video=v'});
  catalog.inspect(request, '#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="https://keys.example/key"\n#EXTINF:3,\nfrag.mp4\n#EXTINF:3,\nother.ts');
  catalog.observe('https://keys.example/key','application/octet-stream',{Cookie:'key=ok'});
  catalog.observe(origin+'/event/frag.mp4','video/mp4',{Cookie:'segment=s'});
  catalog.observe(origin+'/event/audio.m3u8','application/x-mpegurl',{Cookie:'audio=a'});
  catalog.observe(origin+'/event/other.mp4','video/mp4',{Cookie:'unrelated=private'});
  catalog.fromDom('https://foreign.example/unseen.m3u8', false);
  const selected = playlist(catalog, master,
    '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",URI="audio.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nhttps://foreign.example/unseen.m3u8');
  const list = catalog.list();
  assert.equal(list[0].kind, 'master');
  assert.equal(list.at(-1).kind, 'audioPlaylist');
  assert.equal(list.filter(item => item.kind === 'video').length, 1);
  assert.doesNotMatch(JSON.stringify(list), /sig|secret|private|Cookie|event/);
  const body = catalog.grant(selected, {direct:true}, 'Agent');
  assert.equal(body.headers.Cookie, 'media=one');
  assert.deepEqual(body.scopes.map(s => s.headers.Cookie).sort(), ['audio=a','key=ok','segment=s','video=v']);
  assert.deepEqual(body.scopes.filter(s => 'segment' in s).map(s => [s.url, s.segment]), [[origin+'/event/frag.mp4',true]]);
  assert.doesNotMatch(JSON.stringify(body), /unseen|private/);
  assert.deepEqual(catalog.grant(catalog.candidates.get('https://foreign.example/unseen.m3u8'), {}, 'Agent').headers, {'User-Agent':'Agent'});
});

test('scope count and serialized UTF-8 size are bounded even for large cookies', () => {
  const catalog = new MediaCatalog();
  let contents = '';
  for (let i = 1; i <= 18; i++) {
    contents += '#EXT-X-STREAM-INF:BANDWIDTH=' + i + '\n' + i + '.m3u8\n';
    catalog.observe(origin + '/event/' + i + '.m3u8', '', {Cookie:'package=' + i});
  }
  const selected = playlist(catalog, master, contents);
  assert.equal(catalog.grant(selected, {}, 'UA').scopes.length, 12);
  const body = catalog.grant(selected, {pageUrl:'é'.repeat(7850)}, 'UA');
  assert.ok(body.scopes.length < 12);
  assert.ok(bodyFits(body));
  assert.throws(() => catalog.grant(selected, {pageUrl:'é'.repeat(8200)}, 'UA'), /session data/);
});

test('strictly filters browser headers and TV destinations', () => {
  assert.deepEqual(mediaHeaders({'user-agent':'Browser', COOKIE:'a=1', Origin:origin, Referer:pageUrl,
    Authorization:'private', 'X-Secret':'private'}), {'User-Agent':'Browser',Cookie:'a=1',Origin:origin,Referer:pageUrl});
  assert.deepEqual(mediaHeaders({cookie:'a=1\nother',referer:'javascript:test',origin:'file://tmp',Other:'x'}), {});
  for (const base of ['http://8.8.8.8','http://tv.example','http://192.168.1.1.evil','http://[2001:db8::1]']) assert.throws(() => receiverUrl(base));
  for (const base of ['http://192.168.1.1','http://172.16.1.2','http://10.0.0.2','http://[fd12::1]','http://[::1]']) assert.equal(receiverUrl(base), base);
  assert.ok(safePage(pageUrl));
  for (const path of ['/login','/auth?code=123','/cancel/payment','/sign-out','/session','/confirm','/page#new']) assert.equal(safePage(origin+path),false);
});

function fixture() {
  const catalog = new MediaCatalog(), controller = new AbortController();
  const item = playlist(catalog, master, '#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8');
  const messages = [], posts = [];
  let polls = 0;
  const opts = {
    playId:'play', target:'http://127.0.0.1', token:'paired', pageUrl, signal:controller.signal, item,
    page:{catalog,pageUrl,agent:'UA',refresh:async () => false},
    notify:message => messages.push(message), wait:async () => {},
    send:async (target, path, body, token) => {
      assert.equal(target, opts.target); assert.equal(token,opts.token);
      if (body) { assert.equal(path,'/v1/renewal'); posts.push(body); return {accepted:true}; }
      assert.equal(path,'/v1/renewal?playId=play');
      return ++polls <= 2 ? {active:true,renewalId:'challenge',url:'https://unrelated.example'} : {active:false};
    },
  };
  return {opts, posts, messages, catalog, controller};
}

test('a fresh same-resource session renews once per challenge and never uses a TV-provided address', async () => {
  const {opts,posts,catalog} = fixture();
  assert.equal(sameResource(master,origin+'/event/other'),false);
  assert.equal(sameResource(master,'https://other.example/event/master?sig=new'),false);
  assert.equal(sameResource(master,master+'&id=other'),false);
  const fresh = master.replace('secret','new');
  playlist(catalog, fresh, '#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8','media=two');
  await renewPlayback(opts);
  assert.equal(posts.length,1);
  assert.deepEqual(posts[0], {playId:'play',renewalId:'challenge',url:fresh,mime:'application/vnd.apple.mpegurl',
    headers:{'User-Agent':'UA',Cookie:'media=two'}});
});

test('an unsafe or stale grant declines, a refreshed cookie is accepted, and navigation cancels a pending reply', async () => {
  const a = fixture();
  await renewPlayback(a.opts);
  assert.deepEqual(a.posts,[{playId:'play',renewalId:'challenge',declined:true}]);
  const b = fixture();
  b.opts.page.refresh = async () => {
    playlist(b.catalog, master, '#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8','media=refreshed');
    return true;
  };
  await renewPlayback(b.opts);
  assert.equal(b.posts[0].headers.Cookie,'media=refreshed');
  const c = fixture();
  c.opts.page.refresh = async () => { c.opts.page.pageUrl = origin + '/elsewhere'; return false; };
  await renewPlayback(c.opts);
  assert.equal(c.posts.length,0);
});

test('older receivers, revoked access, and cancellation stop polling', async () => {
  for (const status of [401,403,404]) {
    const {opts} = fixture(); let count = 0;
    opts.send = async () => { ++count; throw Object.assign(Error('no'),{status}); };
    await renewPlayback(opts);
    assert.equal(count,1);
  }
  const {opts,posts,controller} = fixture();
  opts.page.refresh = async () => { controller.abort(); return false; };
  await renewPlayback(opts);
  assert.equal(posts.length,0);
});

test('distinguishes audio-only masters and linked audio conveyed in TS from regular adaptive video', () => {
  const catalog = new MediaCatalog();
  const audioOnly = '#EXT-X-STREAM-INF:BANDWIDTH=180000,CODECS="mp4a.40.2"\naudio.m3u8';
  const audio = playlist(catalog, master, audioOnly);
  assert.equal(audio.kind,'audioPlaylist');
  playlist(catalog, origin+'/event/audio.m3u8','#EXTINF:6,\naudio.ts');
  assert.deepEqual(catalog.list().map(i => i.label), ['HLS audio','HLS audio']);
  playlist(catalog,master,audioOnly+'\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,CODECS="avc1.4d401f,mp4a.40.2"\nvideo.m3u8');
  assert.deepEqual(catalog.list().map(i => i.label), ['Adaptive HLS','HLS audio']);
  playlist(catalog,master,'#EXT-X-MEDIA:TYPE=AUDIO,URI="audio.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=2500000\nvideo.m3u8');
  assert.deepEqual(catalog.list().map(i => i.label), ['Adaptive HLS','HLS audio']);
  assert.equal(inspectManifest(master,'#EXTM3U\n#EXTINF:6,\ntrack.aac').kind,'audioPlaylist');
});

test('rotating a signature updates an existing choice but never switches another resource into it', () => {
  const catalog = new MediaCatalog();
  const body = '#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8';
  const first = playlist(catalog,master,body);
  const second = playlist(catalog,master.replace('secret','updated'),body);
  assert.equal(catalog.list().length,1);
  assert.equal(catalog.find(first.id).url, second.url);
  assert.equal(sameResource(master+'&v=1',master+'&v=2'),false);
  assert.equal(sameResource(master,master+'&asset=other'),false);
  assert.equal(sameResource(master,master.replace('sig=secret','sig=next&expires=123')),true);
});
