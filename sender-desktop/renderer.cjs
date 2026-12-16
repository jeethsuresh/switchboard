'use strict';
const $=id=>document.getElementById(id);
const call=async(action,value)=>{try {const result=await window.switchboard.invoke(action,value);$('message').textContent=action==='status'?`${result.state}${result.error?': '+result.error:''}`:action==='pair'?'Joined. This TV is saved for next time.':action.startsWith('send')?'Sent. Use TV status to check playback.':action==='discover'?'Finding TVs…':action==='forget'?'TV forgotten.':'Ready.';return result;}catch(e){$('message').textContent=e.message.replace(/^Error invoking remote method '[^']+': Error: /,'');}};
window.switchboard.invoke('config').then(c=>{$('target').value=c.target;$('name').value=c.name||'';$('message').textContent=c.paired?'Saved TV ready. Open Streaming on the TV.':'Join with your name to begin.';if(c.paired)window.switchboard.invoke('discover').catch(()=>{});});
$('pair').onclick=()=>call('pair',{target:$('target').value,name:$('name').value});
$('forget').onclick=async()=>{await call('forget');$('target').value='';$('name').value='';};
for(const action of ['discover','scan','sendPage','status'])$(action).onclick=()=>call(action);
$('send').onclick=()=>call('send',$('source').value);$('browse').onclick=()=>call('browse',$('source').value);
document.querySelectorAll('[data-control]').forEach(button=>button.onclick=()=>call('control',button.dataset.control));
window.switchboard.onDiscovery(tv=>{if(tv.saved)$('target').value=tv.target;const button=document.createElement('button');button.textContent=`${tv.name} · ${tv.target}`;button.onclick=()=>{$('target').value=tv.target;};$('tvs').append(button);});
window.switchboard.onRenewal(text => { $('message').textContent = text; });
window.switchboard.onMedia(items => {
  const list = $('media');
  const focused = document.activeElement.dataset.mediaId;
  const counts = new Map();
  list.replaceChildren();
  if (!items.length) {
    const empty = document.createElement('p');
    empty.className = 'muted';
    empty.textContent = 'No web video detected yet.';
    list.append(empty);
  }
  for (const {id, label, host} of items) {
    const button = document.createElement('button');
    const key = label + ' · ' + host;
    const count = (counts.get(key) || 0) + 1;
    counts.set(key, count);
    button.textContent = 'Send ' + key + (count === 1 ? '' : ' (' + count + ')');
    button.dataset.mediaId = id;
    button.onclick = () => call('sendMedia', id);
    list.append(button);
    if (focused === id) button.focus({preventScroll:true});
  }
});
