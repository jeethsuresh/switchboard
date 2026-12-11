const { _electron: electron }=require('playwright');
const assert=require('node:assert/strict');const http=require('node:http');const path=require('node:path');const fs=require('node:fs');const os=require('node:os');
(async()=>{
 const plays=[];let controls=0;const data=fs.mkdtempSync(path.join(os.tmpdir(),'switchboard-send-test-'));
 const receiver=http.createServer((req,res)=>{let text='';req.on('data',d=>text+=d);req.on('end',()=>{
  if(req.url==='/page'){res.writeHead(200,{'Content-Type':'text/html','Set-Cookie':'fixture=media; Path=/'});res.end('<html><body><h1>Fixture video</h1><video controls src="/movie.mp4"></video></body></html>');return;}
  if(req.url==='/movie.mp4'){res.writeHead(200,{'Content-Type':'video/mp4'});res.end();return;}
  res.setHeader('Content-Type','application/json');
  if(req.url==='/v1/join'){assert.equal(JSON.parse(text).name,'Desktop guest');res.end(JSON.stringify({id:'fixture-tv',token:'fixture-secret',name:'Desktop guest',protocol:1}));return;}
  assert.equal(req.headers.authorization,'Bearer fixture-secret');
  if(req.url==='/v1/play'){plays.push(JSON.parse(text));res.end('{"accepted":true}');return;}
  if(req.url==='/v1/control'){controls++;res.end('{"accepted":true}');return;}
  res.end('{"state":"playing"}');
 });});await new Promise(r=>receiver.listen(0,'127.0.0.1',r));const base=`http://127.0.0.1:${receiver.address().port}`;
 let app;
 try{
  app=await electron.launch({executablePath:process.env.SWITCHBOARD_SEND_EXECUTABLE ? path.resolve(process.env.SWITCHBOARD_SEND_EXECUTABLE) : require('electron'),args:['--no-sandbox','--disable-gpu',...(process.platform==='linux'?['--ozone-platform=x11']:[])],env:{...process.env,XDG_CONFIG_HOME:data,SWITCHBOARD_SEND_TEST_DATA:data},timeout:30000});
  const page=await app.firstWindow();await page.waitForLoadState('domcontentloaded');
  await page.getByLabel('TV address').fill(base);await page.getByLabel('Your name').fill('Desktop guest');await page.getByRole('button',{name:'Join TV'}).click();await page.getByText('Joined. This TV is saved for next time.').waitFor();
  await page.getByLabel('Video or web page URL').fill('https://youtube.com/watch?v=fixture');await page.getByRole('button',{name:'Send to TV ↗'}).click();await page.getByText('Sent. Use TV status to check playback.').waitFor();assert.equal(plays[0].url,'https://youtube.com/watch?v=fixture');assert.equal(plays[0].sponsorBlock,true);
  await page.getByRole('button',{name:'Pause',exact:true}).click();await page.getByRole('button',{name:'TV status'}).click();await page.getByText('playing',{exact:true}).waitFor();assert.equal(controls,1);
  await page.getByLabel('Video or web page URL').fill(base+'/page');const opened=app.waitForEvent('window');await page.getByRole('button',{name:'Browse for video'}).click();const browser=await opened;await browser.waitForLoadState('domcontentloaded');
  assert.equal(await browser.evaluate(()=>typeof window.switchboard),'undefined');assert.equal(await browser.evaluate(()=>typeof process),'undefined');
  await page.getByRole('button',{name:'Find page videos'}).click();const media=page.locator('#media button').first();await media.waitFor();await media.click();await page.getByText('Sent. Use TV status to check playback.').waitFor();assert.equal(plays[1].direct,true);assert.equal(plays[1].url,base+'/movie.mp4');assert.match(plays[1].headers.Cookie,/fixture=media/);
  if(process.env.SWITCHBOARD_SEND_SCREENSHOT)await page.screenshot({path:process.env.SWITCHBOARD_SEND_SCREENSHOT,fullPage:true});
  await browser.close();await page.getByRole('button',{name:'Forget',exact:true}).click();await page.getByText('TV forgotten.').waitFor();
  console.log('Electron smoke: pairing, original URLs, controls, HTML5 detection, cookie-scoped send, remote isolation, and forgetting passed.');
 }finally{if(app)await app.close();receiver.closeAllConnections();await new Promise(r=>receiver.close(r));fs.rmSync(data,{recursive:true,force:true});}
})().catch(e=>{console.error(e);process.exitCode=1});
