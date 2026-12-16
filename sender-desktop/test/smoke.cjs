const { _electron: electron }=require('playwright');
const assert=require('node:assert/strict');const http=require('node:http');const path=require('node:path');const fs=require('node:fs');const os=require('node:os');
(async()=>{
 const plays=[], renewals=[];let controls=0, loads=0, polls=0;const data=fs.mkdtempSync(path.join(os.tmpdir(),'switchboard-send-test-'));
 const receiver=http.createServer((req,res)=>{let text='';req.on('data',d=>text+=d);req.on('end',()=>{
  if(req.url==='/page'){res.writeHead(200,{'Content-Type':'text/html','Set-Cookie':'fixture=media; Path=/movie.mp4'});res.end('<html><body><h1>Fixture video</h1><video controls src="/movie.mp4"></video></body></html>');return;}
  if(req.url==='/movie.mp4'){res.writeHead(200,{'Content-Type':'video/mp4'});res.end();return;}
  if(req.url==='/watch'){
    ++loads;
    res.writeHead(200,{'Content-Type':'text/html','Cache-Control':'no-store','Set-Cookie':[
      'playlist=cookie'+loads+'; HttpOnly; Path=/stream','key=key'+loads+'; HttpOnly; Path=/keys','news=private; Path=/unrelated',
    ]});
    res.end('<html><body><script>Promise.all(["/stream/master?sig='+loads+'","/video.m3u8","/audio.m3u8","/keys/key","/chunks/1.ts","/unrelated.mp4"].map(u=>fetch(u).then(r=>r.text()))).then(()=>document.title="Ready")</script></body></html>');
    return;
  }
  if(req.url.startsWith('/stream/master?')) {
    res.writeHead(200,{'Content-Type':'text/plain','Cache-Control':'no-store'});
    res.end('#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",URI="/audio.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO="en"\n/video.m3u8\n');return;
  }
  if(req.url==='/video.m3u8'||req.url==='/audio.m3u8'){
    res.writeHead(200,{'Content-Type':'application/vnd.apple.mpegurl','Cache-Control':'no-store'});
    res.end('#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="/keys/key"\n#EXTINF:6,\n/chunks/1.ts\n');return;
  }
  if(req.url==='/keys/key'||req.url==='/chunks/1.ts'||req.url==='/unrelated.mp4'){
    res.writeHead(200,{'Content-Type':req.url==='/keys/key'?'application/octet-stream':req.url==='/chunks/1.ts'?'video/mp2t':'video/mp4','Cache-Control':'no-store'});
    res.end('synthetic');return;
  }
  if(req.url==='/favicon.ico'){res.writeHead(404).end();return;}
  res.setHeader('Content-Type','application/json');
  if(req.url==='/v1/join'){assert.equal(JSON.parse(text).name,'Desktop guest');res.end(JSON.stringify({id:'fixture-tv',token:'fixture-secret',name:'Desktop guest',protocol:1}));return;}
  assert.equal(req.headers.authorization,'Bearer fixture-secret');
  if(req.url==='/v1/play'){plays.push(JSON.parse(text));res.end('{"accepted":true}');return;}
  if(req.url.startsWith('/v1/renewal?')){
    assert.equal(req.url,'/v1/renewal?playId='+plays[2].requestId);polls++;
    res.end(JSON.stringify(renewals.length ? {active:false} : {active:true,renewalId:'challenge',url:base+'/never-visit'}));return;
  }
  if(req.url==='/v1/renewal'){renewals.push(JSON.parse(text));res.end('{"accepted":true}');return;}
  if(req.url==='/v1/control'){controls++;res.end('{"accepted":true}');return;}
  res.end('{"state":"playing"}');
 });});await new Promise(r=>receiver.listen(0,'127.0.0.1',r));const base=`http://127.0.0.1:${receiver.address().port}`;
 let app;
 try{
  app=await electron.launch({executablePath:process.env.SWITCHBOARD_SEND_EXECUTABLE ? path.resolve(process.env.SWITCHBOARD_SEND_EXECUTABLE) : require('electron'),args:[...(process.env.SWITCHBOARD_SEND_EXECUTABLE ? [] : [path.resolve(__dirname,'..')]),'--no-sandbox','--disable-gpu',...(process.platform==='linux'?['--ozone-platform=x11']:[])],env:{...process.env,XDG_CONFIG_HOME:data,SWITCHBOARD_SEND_TEST_DATA:data},timeout:30000});
  const page=await app.firstWindow();await page.waitForLoadState('domcontentloaded');
  await page.getByLabel('TV address').fill(base);await page.getByLabel('Your name').fill('Desktop guest');await page.getByRole('button',{name:'Join TV'}).click();await page.getByText('Joined. This TV is saved for next time.').waitFor();
  await page.getByLabel('Video or web page URL').fill('https://youtube.com/watch?v=fixture');await page.getByRole('button',{name:'Send to TV ↗'}).click();await page.getByText('Sent. Use TV status to check playback.').waitFor();assert.equal(plays[0].url,'https://youtube.com/watch?v=fixture');assert.equal(plays[0].sponsorBlock,true);
  await page.getByRole('button',{name:'Pause',exact:true}).click();await page.getByRole('button',{name:'TV status'}).click();await page.getByText('playing',{exact:true}).waitFor();assert.equal(controls,1);
  await page.getByLabel('Video or web page URL').fill(base+'/page');const opened=app.waitForEvent('window');await page.getByRole('button',{name:'Browse for video'}).click();const browser=await opened;await browser.waitForLoadState('domcontentloaded');
  assert.equal(await browser.evaluate(()=>typeof window.switchboard),'undefined');assert.equal(await browser.evaluate(()=>typeof process),'undefined');
  await page.getByRole('button',{name:'Find page videos'}).click();const media=page.locator('#media button').first();await media.waitFor();await media.click();await page.getByText('Sent. Use TV status to check playback.').waitFor();assert.equal(plays[1].direct,true);assert.equal(plays[1].url,base+'/movie.mp4');assert.match(plays[1].headers.Cookie,/fixture=media/);
  if(process.env.SWITCHBOARD_SEND_SCREENSHOT)await page.screenshot({path:process.env.SWITCHBOARD_SEND_SCREENSHOT,fullPage:true});
  await browser.goto(base+'/watch');await browser.waitForFunction(()=>document.title==='Ready');
  await page.getByRole('button',{name:/Send HLS audio/}).waitFor({timeout:8000});
  await page.getByRole('button',{name:/Send HLS video/}).waitFor({timeout:8000});
  const first=page.locator('#media button').first();assert.match(await first.innerText(),/Adaptive HLS/);
  assert.equal(await page.locator('#media button').count(),4);
  assert.doesNotMatch(await page.locator('#media').innerHTML(),/sig=|cookie1|key1|master|chunks/);
  await first.click();
  await page.getByText('Video link refreshed.',{exact:true}).waitFor({timeout:16000});
  assert.equal(plays[2].url,base+'/stream/master?sig=1');
  assert.equal(plays[2].pageUrl,base+'/watch');assert.equal(plays[2].renewable,true);
  assert.equal(plays[2].headers.Cookie,'playlist=cookie1');assert.equal(plays[2].headers.Referer,base+'/watch');
  assert.equal(plays[2].scopes.find(s=>s.url===base+'/keys/key').headers.Cookie,'key=key1');
  assert.equal(plays[2].scopes.some(s=>s.url===base+'/unrelated.mp4'),false);
  assert.deepEqual(plays[2].scopes.filter(s=>'segment' in s).map(s=>[s.url,s.segment]),[[base+'/chunks/1.ts',true]]);
  assert.equal(renewals.length,1);assert.equal(polls,1);assert.equal(loads,2);
  assert.equal(renewals[0].playId,plays[2].requestId);assert.equal(renewals[0].renewalId,'challenge');
  assert.equal(renewals[0].url,base+'/stream/master?sig=2');assert.equal(renewals[0].headers.Cookie,'playlist=cookie2');
  assert.equal(renewals[0].scopes.find(s=>s.url===base+'/keys/key').headers.Cookie,'key=key2');
  assert.deepEqual(renewals[0].scopes.filter(s=>'segment' in s).map(s=>[s.url,s.segment]),[[base+'/chunks/1.ts',true]]);
  assert.doesNotMatch(fs.readFileSync(path.join(data,'receiver.json'),'utf8'),/sig=|cookie1|cookie2|key1|key2|master|chunks|watch/);
  await browser.close();await page.getByRole('button',{name:'Forget',exact:true}).click();await page.getByText('TV forgotten.').waitFor();
  console.log('Electron smoke: pairing, original URLs, controls, HTML5 detection, scoped HLS grants, automatic renewal, remote isolation, and forgetting passed.');
 }finally{if(app)await app.close();receiver.closeAllConnections();await new Promise(r=>receiver.close(r));fs.rmSync(data,{recursive:true,force:true});}
})().catch(e=>{console.error(e);process.exitCode=1});
