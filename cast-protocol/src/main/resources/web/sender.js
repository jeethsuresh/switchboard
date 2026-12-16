'use strict';
(() => {
  const $ = id => document.getElementById(id);
  let tvId='',clientId='',token='',name='',needsName=true,timer,busy=false,checking=false,authVersion=0;
  let queue={revision:-1,items:[]},library={revision:-1,playlists:[]},selected='',detail=null;
  const requestId=()=>Array.from(crypto.getRandomValues(new Uint8Array(16)),n=>n.toString(16).padStart(2,'0')).join('');
  const joined=()=>!!token&&!needsName;
  const key=()=>`switchboard-web:${tvId}`;
  function save(){try{localStorage.removeItem(key());if(token)sessionStorage.setItem(key(),JSON.stringify({clientId,token,name}));else sessionStorage.removeItem(key());return true;}catch{return false;}}
  function message(text,error=false){$('message').textContent=text;$('message').classList.toggle('error',error);}
  function pairedUI(){
    $('pairing').hidden=joined();$('identity-panel').hidden=!joined();$('forget').hidden=!joined();
    for(const id of ['queue-panel','library-panel','people-panel'])$(id).hidden=!joined();
    $('pair').disabled=busy||!tvId;
    for(const id of ['send','enqueue','refresh','rename','create-playlist','save-queue','rename-playlist','delete-playlist'])$(id).disabled=busy||!joined();
    $('clear-queue').disabled=busy||!joined()||!queue.items.length;
    $('play-playlist').disabled=$('append-playlist').disabled=busy||!joined()||!detail?.items.length;
    document.querySelectorAll('[data-control],[data-queue],[data-library]').forEach(b=>b.disabled=busy||!joined()||b.dataset.bounded==='true');
    $('connection').textContent=document.body.classList.contains('offline')?'TV unavailable':joined()?`Joined as ${name}`:'TV ready to join';
    $('connection').classList.toggle('connected',joined());
  }
  function unpair(){token='';needsName=true;authVersion++;clearTimeout(timer);save();queue={revision:-1,items:[]};library={revision:-1,playlists:[]};selected='';detail=null;
    for(const id of ['queue-list','library-list','participants'])$(id).replaceChildren();$('current-title').textContent=$('current-sender').textContent='';$('playback').textContent='Join to start sending.';pairedUI();}
  async function api(path,body,auth=true){
    const controller=new AbortController(),timeout=setTimeout(()=>controller.abort(),8000),credential=token;
    try{const response=await fetch(path,{method:body?'POST':'GET',credentials:'omit',redirect:'error',cache:'no-store',signal:controller.signal,headers:{...(body?{'Content-Type':'application/json'}:{}),...(auth?{Authorization:`Bearer ${credential}`}:{})},...(body?{body:JSON.stringify(body)}:{})});
      const result=await response.json();if(!response.ok){if(response.status===401&&auth&&credential===token){unpair();message('Join this TV again with your name.',true);}const error=new Error(result.error||'The TV could not accept this request.');error.status=response.status;throw error;}
      document.body.classList.remove('offline');if(tvId)pairedUI();return result;
    }catch(error){if(error instanceof TypeError||error.name==='AbortError'){document.body.classList.add('offline');pairedUI();throw new Error('TV unavailable. Check that the TV is online and connected to your network.');}throw error;}
    finally{clearTimeout(timeout);}
  }
  function schedule(){clearTimeout(timer);if(token&&!document.hidden)timer=setTimeout(refresh,2800+Math.random()*500);}
  async function refresh(){if(!token||checking)return;checking=true;const version=authVersion;
    try{const session=await api('/v1/session');if(version!==authVersion)return;const self=session.people.self;
      name=self.name;needsName=!!self.needsName;save();if(document.activeElement!==$('display-name'))$('display-name').value=name;
      const current=session.status,labels={waiting:'Waiting for a video.',pending:'Open Streaming on the TV to play the pending video.',resolving:'Opening your video…',renewing:'Refreshing the stream…',buffering:'Buffering…',playing:'Playing',paused:'Paused',ended:'Video finished.',error:'Playback failed.'};
      const seconds=Math.max(0,Math.floor(Number(current.positionSeconds)||0)),position=['playing','paused'].includes(current.state)?current.live?' · Live':` · ${Math.floor(seconds/60)}:${String(seconds%60).padStart(2,'0')}`:'';
      $('playback').textContent=(labels[current.state]||'TV ready.')+position+(current.error?` ${current.error}`:'');$('current-title').textContent=current.title||current.url||'';$('current-sender').textContent=current.senderName?`From ${current.senderName}`:'';
      renderQueue(session.queue);renderLibrary(session.library);renderPeople(session.people);
      if(selected&&(!detail||detail.id!==selected||detail.revision!==library.revision)){const id=selected;try{const fresh=await api('/v1/playlists/'+encodeURIComponent(id));if(selected===id){detail=fresh;renderDetail();}}catch(error){if(error.status===400){selected='';detail=null;renderDetail();}else throw error;}}
      pairedUI();
    }catch(error){if(version===authVersion)$('playback').textContent=error.message;}finally{checking=false;schedule();}
  }
  async function action(button,task){if(busy)return;busy=true;pairedUI();try{await task();}catch(error){message(error.message,true);}finally{busy=false;pairedUI();}}
  function command(path,body){return api(path,{...body,requestId:requestId()});}
  async function join(value){let result;try{result=await api('/v1/join',{clientId,name:value},!!token);}catch(error){if(error.status!==409)throw error;clientId=requestId();token='';result=await api('/v1/join',{clientId,name:value},false);}
    if(result.id!==tvId)throw new Error('This TV changed. Scan the current QR code and reload.');token=result.token;name=result.name;needsName=false;authVersion++;$('name').value=name;$('display-name').value=name;message(save()?'Joined for this session.':'Joined for this tab. Browser storage is unavailable.');pairedUI();await refresh();}
  $('pair-form').addEventListener('submit',event=>{event.preventDefault();action($('pair'),()=>join($('name').value.trim()));});
  $('profile-form').addEventListener('submit',event=>{event.preventDefault();action($('rename'),()=>join($('display-name').value.trim()));});
  $('send-form').addEventListener('submit',event=>{event.preventDefault();if(!joined()){message('Join with your name first.',true);return;}const enqueue=event.submitter===$('enqueue');
    action(enqueue?$('enqueue'):$('send'),async()=>{let url;try{const raw=$('url').value.trim();if(raw.length>8192||/[\x00-\x1f]/.test(raw))throw Error();url=new URL(raw);if(!['http:','https:'].includes(url.protocol)||url.username||url.password)throw Error();}catch{throw new Error('Enter an HTTP or HTTPS video or page link.');}
      const body={url:url.href,title:$('title').value.trim(),sponsorBlock:$('sponsors').checked};
      if(!enqueue)await command('/v1/play',body);else if($('destination').value==='queue')renderQueue(await command('/v1/queue',{...body,command:'add'}));else handleLibrary(await command('/v1/playlists',{...body,command:'add',playlistId:$('destination').value}));
      message(enqueue?$('destination').value==='queue'?'Added to the shared queue.':'Added to the saved playlist.':'Sent to the TV.');await refresh();
    });
  });
  $('destination').addEventListener('change',()=>$('enqueue').textContent=$('destination').value==='queue'?'Add to queue':'Add to playlist');
  function renderRows(list,items,revision,saved){list.replaceChildren();items.forEach((item,index)=>{
    const row=document.createElement('li');row.className='queue-item';row.dataset.id=item.id;const label=item.title||new URL(item.url).hostname;
    for(const [css,value]of [['queue-name',`${index+1}. ${label}`],['sender-tag',`From ${item.senderName||'Guest'}`],['queue-url',item.url]]){const span=document.createElement('span');span.className=css;span.textContent=value;row.append(span);}
    const actions=document.createElement('div');actions.className='queue-actions';for(const [kind,text,bounded]of [['up','Up',index===0],['down','Down',index===items.length-1],['play','Play now',false],['remove','Remove',false]]){
      const button=document.createElement('button');button.type='button';button.textContent=text;button.setAttribute('aria-label',`${text}: ${label}`);button.dataset.queue=kind;button.dataset.bounded=String(bounded);
      button.addEventListener('click',()=>action(button,async()=>{const current=saved?detail:queue;if(!current)return;const at=current.items.findIndex(video=>video.id===item.id);if(at<0||(kind==='up'&&at===0)||(kind==='down'&&at===current.items.length-1))return;
        const body={command:kind,id:item.id,revision:current.revision};if(saved){body.playlistId=selected;if(kind==='play')body.command='play-item';}
        if(kind==='up'||kind==='down'){body.command='move';body.beforeId=kind==='up'?current.items[at-1].id:current.items[at+2]?.id||'';}
        try{const result=await command(saved?'/v1/playlists':'/v1/queue',body);if(saved)handleLibrary(result);else renderQueue(result);message(kind==='play'?'Playing the selected video.':'Playlist updated.');}catch(error){await refresh();throw error;}await refresh();
      }));actions.append(button);
    }row.append(actions);list.append(row);
  });pairedUI();}
  function renderQueue(shared){if(queue.revision===shared.revision)return;queue=shared;$('queue-count').textContent=queue.items.length?`${queue.items.length} video${queue.items.length===1?'':'s'} queued`:'Your shared queue is empty.';renderRows($('queue-list'),queue.items,queue.revision,false);}
  function renderLibrary(shared){if(library.revision===shared.revision)return;library=shared;const list=$('library-list');list.replaceChildren();const destination=$('destination').value;$('destination').replaceChildren(new Option('Up next','queue'));
    for(const playlist of library.playlists){$('destination').add(new Option(playlist.name,playlist.id));const row=document.createElement('li'),button=document.createElement('button');button.type='button';button.dataset.library=playlist.id;button.textContent=`${playlist.name} · ${playlist.count} videos`;button.setAttribute('aria-label',`Open: ${playlist.name}`);button.addEventListener('click',()=>action(button,async()=>{selected=playlist.id;detail=await api('/v1/playlists/'+encodeURIComponent(selected));renderDetail();}));row.append(button);list.append(row);}
    if([...$('destination').options].some(option=>option.value===destination))$('destination').value=destination;$('destination').dispatchEvent(new Event('change'));
    if(selected&&!library.playlists.some(playlist=>playlist.id===selected)){selected='';detail=null;renderDetail();}pairedUI();
  }
  function handleLibrary(result){renderLibrary(result);if(result.playlist){selected=result.playlist.id;detail=result.playlist;renderDetail();}}
  function renderDetail(){$('playlist-detail').hidden=!detail||!selected;if(!detail||!selected)return;$('playlist-title').textContent=detail.name;if(document.activeElement!==$('playlist-rename'))$('playlist-rename').value=detail.name;renderRows($('playlist-videos'),detail.items,detail.revision,true);}
  function renderPeople(people){const list=$('participants');list.replaceChildren();for(const person of people.participants){const row=document.createElement('li'),label=document.createElement('span'),presence=document.createElement('span');label.textContent=person.name+(person.id===people.self.id?' (you)':'');presence.className='presence';presence.textContent='Here';row.append(label,presence);list.append(row);}}
  $('library-form').addEventListener('submit',event=>{event.preventDefault();const button=event.submitter||$('create-playlist');action(button,async()=>{const value=$('playlist-name').value.trim();if(!value)throw new Error('Enter a playlist name.');handleLibrary(await command('/v1/playlists',{command:button===$('save-queue')?'save-queue':'create',name:value}));$('playlist-name').value='';$('destination').value=selected;$('destination').dispatchEvent(new Event('change'));message('Playlist saved.');await refresh();});});
  $('playlist-rename-form').addEventListener('submit',event=>{event.preventDefault();action($('rename-playlist'),async()=>{handleLibrary(await command('/v1/playlists',{command:'rename',playlistId:selected,revision:detail.revision,name:$('playlist-rename').value.trim()}));message('Playlist renamed.');});});
  for(const [id,kind]of [['play-playlist','play'],['append-playlist','append']])$(id).addEventListener('click',()=>action($(id),async()=>{handleLibrary(await command('/v1/playlists',{command:kind,playlistId:selected,revision:detail.revision}));message(kind==='play'?'Playing the playlist.':'Playlist added to up next.');await refresh();}));
  $('delete-playlist').addEventListener('click',()=>{if(!detail||!confirm(`Delete “${detail.name}”?`))return;action($('delete-playlist'),async()=>{handleLibrary(await command('/v1/playlists',{command:'delete',playlistId:selected,revision:detail.revision}));selected='';detail=null;renderDetail();message('Playlist deleted.');});});
  $('close-playlist').addEventListener('click',()=>{selected='';detail=null;renderDetail();});
  document.querySelectorAll('[data-control]').forEach(button=>button.addEventListener('click',()=>action(button,async()=>{const kind=button.dataset.control;await command('/v1/control',{command:kind==='back'||kind==='forward'?'seek-relative':kind,...(kind==='back'||kind==='forward'?{seconds:kind==='back'?-10:10}:{})});message('TV control accepted.');await refresh();})));
  $('clear-queue').addEventListener('click',()=>{if(!joined()||!confirm('Remove all queued videos? Current playback will continue.'))return;action($('clear-queue'),async()=>{try{renderQueue(await command('/v1/queue',{command:'clear',revision:queue.revision}));message('Shared queue cleared.');}finally{await refresh();}});});
  $('refresh').addEventListener('click',refresh);
  $('forget').addEventListener('click',()=>action($('forget'),async()=>{try{await api('/v1/participants',{command:'leave'});}finally{unpair();name='';$('name').value='';$('display-name').value='';message('You left this TV. Playback continues.');}}));
  document.addEventListener('visibilitychange',()=>{clearTimeout(timer);if(!document.hidden)refresh();});window.addEventListener('pagehide',()=>clearTimeout(timer));window.addEventListener('pageshow',event=>{if(event.persisted)refresh();});$('retry').addEventListener('click',connect);
  async function connect(){$('retry').hidden=true;try{const info=await api('/v1/info',null,false);if(info.protocol!==1||typeof info.id!=='string')throw new Error('This TV needs a newer version of Switchboard.');tvId=info.id;
    try{const saved=JSON.parse(sessionStorage.getItem(key())||'{}');clientId=saved.clientId||'';token=saved.token||'';name=saved.name||'';}catch{}
    if(typeof clientId!=='string'||!/^[a-zA-Z0-9-]{8,80}$/.test(clientId))clientId=requestId();if(typeof token!=='string'||!/^[a-zA-Z0-9_-]{43}$/.test(token))token='';if(typeof name!=='string')name='';$('name').value=name;save();pairedUI();if(token)await refresh();
  }catch(error){$('connection').textContent='TV unavailable';$('retry').hidden=false;message(error.message,true);}}
  connect();
})();
