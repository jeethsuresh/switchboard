'use strict';
const test=require('node:test');const assert=require('node:assert/strict');const http=require('node:http');
const {mediaUrl,receiverUrl,request,playBody}=require('../protocol.cjs');
const {classify}=require('../media.cjs');
test('only HTTP media and plain receiver origins are accepted',()=>{
  assert.equal(mediaUrl(' https://youtu.be/abc '),'https://youtu.be/abc');
  for(const bad of ['file:///etc/passwd','javascript:alert(1)','https://user:pass@host/a','https://host/a\nfoo'])assert.throws(()=>mediaUrl(bad));
  assert.equal(receiverUrl('http://tv.local:8787/'),'http://tv.local:8787');
  for(const bad of ['http://tv/secret','http://tv/?token=secret','http://tv/#secret'])assert.throws(()=>receiverUrl(bad));
});
test('preserve source URLs and create distinct command identities',()=>{
  const a=playBody('https://youtube.com/watch?v=abc'),b=playBody(a.url);
  assert.equal(a.sponsorBlock,true);assert.equal(a.direct,false);assert.notEqual(a.requestId,b.requestId);
  assert.equal(classify('https://cdn/a.m3u8?token=expiring').kind,'hls');
  assert.equal(classify('https://cdn/blob','video/mp4').kind,'video');
  assert.equal(classify('blob:https://host/id','video/mp4'),undefined);
});
test('receiver requests use JSON and bearer authorization; never follow redirects',async()=>{
  const seen=[];const server=http.createServer((req,res)=>{let body='';req.on('data',d=>body+=d);req.on('end',()=>{seen.push({url:req.url,headers:req.headers,body});
    if(req.url==='/redirect'){res.writeHead(302,{Location:'http://127.0.0.1/'}).end();return;}
    if(req.url==='/fail'){res.writeHead(403,{'Content-Type':'application/json'}).end('{"error":"Pair first"}');return;}
    res.setHeader('Content-Type','application/json');res.end('{"accepted":true}');
  });});await new Promise(r=>server.listen(0,'127.0.0.1',r));const base=`http://127.0.0.1:${server.address().port}`;
  try{assert.equal((await request(base,'/v1/play',playBody('https://example.com/video'),'secret')).accepted,true);
    assert.equal(seen[0].headers.authorization,'Bearer secret');assert.equal(seen[0].headers['content-type'],'application/json');assert.equal(JSON.parse(seen[0].body).url,'https://example.com/video');
    await assert.rejects(request(base,'/redirect',null,'secret'));await assert.rejects(request(base,'/fail',null),/Pair first/);
  }finally{await new Promise(r=>server.close(r));}
});
