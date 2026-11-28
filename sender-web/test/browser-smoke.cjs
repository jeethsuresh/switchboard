'use strict';
const {chromium}=require('../../sender-desktop/node_modules/playwright');
const {spawn}=require('node:child_process');
const fs=require('node:fs');const path=require('node:path');const readline=require('node:readline');const assert=require('node:assert/strict');
(async()=>{
 const root=path.resolve(__dirname,'../..');
 const classpath=fs.readFileSync(path.join(root,'cast-protocol/build/web-test-classpath.txt'),'utf8').trim();
 const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin/java'):'java';
 const fixture=spawn(java,['-cp',classpath,'ca.jeeth.switchboard.cast.WebSenderFixture'],{cwd:root,stdio:['pipe','pipe','inherit']});
 const events=[];let readyResolve;const ready=new Promise(resolve=>readyResolve=resolve);
 const lines=readline.createInterface({input:fixture.stdout});lines.on('line',line=>{try{const event=JSON.parse(line);events.push(event);if(event.event==='ready')readyResolve(event);}catch{}});
 let browser;
 try{
  const info=await Promise.race([ready,new Promise((_,reject)=>setTimeout(()=>reject(Error('Receiver fixture did not start')),15000).unref())]);
  browser=await chromium.launch({headless:true,...(process.env.SWITCHBOARD_WEB_CHROMIUM?{executablePath:process.env.SWITCHBOARD_WEB_CHROMIUM}:{}),args:['--no-sandbox']});
  const context=await browser.newContext({viewport:{width:390,height:844},isMobile:true,hasTouch:true});
  // No randomUUID on ordinary LAN HTTP. Keep this absent even on the loopback test origin.
  await context.addInitScript(()=>Object.defineProperty(Crypto.prototype,'randomUUID',{value:undefined,configurable:true}));
  const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error));
  const network=[];page.on('request',request=>network.push(request.url()));
  await page.goto(info.url);await page.getByText('TV ready to connect',{exact:true}).waitFor();
  await page.getByLabel('TV PIN',{exact:true}).fill(info.pin);await page.getByRole('button',{name:'Connect',exact:true}).click();
  await page.getByText('Connected to your TV',{exact:true}).waitFor();assert.equal(await page.locator('#pairing').isVisible(),false);
  await page.getByLabel('Video or page link').fill('https://youtube.com/watch?v=browser-fixture');
  await page.getByRole('button',{name:'Send to TV',exact:true}).click();await page.getByText('Sent to the TV.',{exact:true}).waitFor();
  assert.match(await page.locator('#playback').textContent(),/Playing/);
  const commands=()=>events.filter(e=>e.event==='command').map(e=>e.request);
  assert.equal(commands()[0].url,'https://youtube.com/watch?v=browser-fixture');assert.equal(commands()[0].sponsorBlock,true);
  await page.getByRole('button',{name:'Pause',exact:true}).click();await page.getByText('Paused · 1:05',{exact:true}).waitFor();
  await page.getByRole('button',{name:'Play',exact:true}).click();await page.getByText('Playing · 1:05',{exact:true}).waitFor();
  const count=commands().length;await page.reload();await page.getByText('Connected to your TV',{exact:true}).waitFor();assert.equal(commands().length,count,'Reload must not repeat a send');
  await page.getByLabel('Video or page link').fill('https://twitch.tv/fixture');await page.getByLabel('Skip sponsors on YouTube videos').uncheck();
  await page.getByRole('button',{name:'Send to TV',exact:true}).click();await page.getByText('Sent to the TV.',{exact:true}).waitFor();assert.equal(commands().at(-1).sponsorBlock,false);
  await page.getByLabel('Video or page link').fill('javascript:alert(1)');await page.getByRole('button',{name:'Send to TV',exact:true}).click();await page.getByText('Enter an HTTP or HTTPS video or page link.',{exact:true}).waitFor();assert.equal(commands().length,count+1);
  for(const name of ['First <video>','Second']){
   await page.getByLabel('Video or page link').fill(`https://example.com/${encodeURIComponent(name)}`);await page.getByLabel('Name (optional)').fill(name);
   await page.getByRole('button',{name:'Add to queue',exact:true}).click();await page.getByText('Added to the shared queue.',{exact:true}).waitFor();
  }
  await page.getByText('2 videos queued',{exact:true}).waitFor();assert.equal(await page.locator('#queue-list video').count(),0,'Queue names must remain text');
  await page.setViewportSize({width:320,height:740});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,'Visible queue must fit a narrow mobile screen');
  if(process.env.SWITCHBOARD_QUEUE_SCREENSHOT)await page.screenshot({path:process.env.SWITCHBOARD_QUEUE_SCREENSHOT,fullPage:true});
  await page.setViewportSize({width:390,height:844});
  const secondContext=await browser.newContext({viewport:{width:390,height:844}});const second=await secondContext.newPage();
  await second.goto(info.url);await second.getByLabel('TV PIN',{exact:true}).fill(info.pin);await second.getByRole('button',{name:'Connect',exact:true}).click();await second.getByText('2 videos queued',{exact:true}).waitFor();
  await second.getByRole('button',{name:'Up: Second',exact:true}).click();await second.getByText('1. Second',{exact:true}).waitFor();
  await page.getByRole('button',{name:'Refresh',exact:true}).click();await page.getByText('1. Second',{exact:true}).waitFor();
  await page.getByRole('button',{name:'Remove: First <video>',exact:true}).click();await page.getByText('1 video queued',{exact:true}).waitFor();
  const beforeQueueReload=commands().length;await page.reload();await page.getByText('1 video queued',{exact:true}).waitFor();assert.equal(commands().length,beforeQueueReload,'Queue reload must not replay playback');
  await page.getByRole('button',{name:'Play now: Second',exact:true}).click();await page.getByText('Your shared queue is empty.',{exact:true}).waitFor();assert.equal(commands().at(-1).url,'https://example.com/Second');
  await page.getByLabel('Video or page link').fill('https://example.com/clear');await page.getByRole('button',{name:'Add to queue',exact:true}).click();await page.getByText('1 video queued',{exact:true}).waitFor();
  page.once('dialog',dialog=>dialog.accept());await page.getByRole('button',{name:'Clear queue',exact:true}).click();await page.getByText('Your shared queue is empty.',{exact:true}).waitFor();
  await secondContext.close();
  await page.getByRole('button',{name:'Forget this browser',exact:true}).click();await page.getByRole('heading',{name:'Connect to your TV'}).waitFor();assert.equal(await page.getByRole('button',{name:'Send to TV',exact:true}).isDisabled(),true);
  await page.getByLabel('TV PIN',{exact:true}).fill(info.pin);await page.getByRole('button',{name:'Connect',exact:true}).click();await page.getByText('Connected to your TV',{exact:true}).waitFor();
  fixture.stdin.write('revoke\n');await page.getByRole('button',{name:'Refresh',exact:true}).click();await page.getByRole('heading',{name:'Connect to your TV'}).waitFor();await page.getByText('This TV forgot this browser. Enter its current PIN to reconnect.',{exact:true}).waitFor();
  await page.setViewportSize({width:320,height:740});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,'Mobile layout must not overflow');
  assert.equal(network.every(url=>url.startsWith(info.url)),true,'Sender must not call a public service');assert.deepEqual(errors,[]);
  await page.goto(info.url);await page.getByText('TV ready to connect',{exact:true}).waitFor();
  if(process.env.SWITCHBOARD_WEB_SCREENSHOT)await page.screenshot({path:process.env.SWITCHBOARD_WEB_SCREENSHOT,fullPage:true});
  const desktop=await browser.newPage({viewport:{width:1280,height:960}});await desktop.goto(info.url);await desktop.getByText('TV ready to connect',{exact:true}).waitFor();
  if(process.env.SWITCHBOARD_WEB_DESKTOP_SCREENSHOT)await desktop.screenshot({path:process.env.SWITCHBOARD_WEB_DESKTOP_SCREENSHOT,fullPage:true});
  await context.close();console.log('Web sender: pairing, sends/controls, no replay, SponsorBlock, two-sender shared queue add/reorder/remove/play/clear, safe titles, remembered queue, revocation, responsive layout and local-only requests passed.');
 }finally{
  if(browser)await browser.close();fixture.stdin.write('stop\n');fixture.stdin.end();lines.close();fixture.kill('SIGTERM');
 }
})().catch(error=>{console.error(error);process.exitCode=1});
