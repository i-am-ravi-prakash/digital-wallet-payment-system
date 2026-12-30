'use strict';
const el = id => document.getElementById(id);
const money = n => new Intl.NumberFormat('en-IN',{style:'currency',currency:'INR'}).format(n/100);
const dateTime = value => new Date(value).toLocaleString('en-IN',{dateStyle:'medium',timeStyle:'short',timeZone:'Asia/Kolkata'});
const form = el('move');
const names = {p2p:'Send money',request:'Request money',deposit:'Add from bank',withdrawal:'Withdraw to bank'};
// Same-origin frames share tab storage. Scope login and retry state to each phone.
const phone=new URLSearchParams(location.search).get('phone');
const prefix=['left','right'].includes(phone)?phone+':':'';
if(prefix) document.body.classList.add('paired');
const sessionKey=prefix+'pinAccounts';
function signOut(){
  sessionStorage.removeItem(sessionKey);
  if(user) sessionStorage.removeItem(prefix+'pending:'+user.id);
}
let accounts=JSON.parse(sessionStorage.getItem(sessionKey) || '[]');
let user = accounts[0], mode='p2p', busy=false, timeout, cursor, pages=1, revision=0;
el('date').value = new Date(Date.now()+19800000).toISOString().slice(0,10);

const icons={
  eye:'M2 12Q12 -3 22 12Q12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  send:'M5 19 19 5M6 5h13v13', request:'M19 5 5 19M18 19H5V6',
  home:'M3 10 12 3l9 7v11h-7v-7h-4v7H3Z', plus:'M12 4v16M4 12h16',
  refresh:'M21 4v6h-6M21 10a9 9 0 1 0-2 8', back:'M20 12H4m7-7-7 7 7 7',
  bank:'M2 9 12 3l10 6ZM5 12v6m7-6v6m7-6v6M2 21h20',
  activity:'M3 12a9 9 0 1 0 9-9 9 9 0 0 0-8 5M3 3v6h6M12 7v5l3 2',
  copy:'M9 8h12v13H9zM5 16H3V3h12v2',
  person:'M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21a8 7 0 0 1 16 0',
};
for(const button of document.querySelectorAll('[data-icon]')){
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
  const path=document.createElementNS(svg.namespaceURI,'path');
  svg.setAttribute('viewBox','0 0 24 24');
  svg.setAttribute('aria-hidden','true');
  path.setAttribute('d',icons[button.dataset.icon]);
  path.setAttribute('style','fill:none;stroke:currentColor;stroke-width:1.9;stroke-linecap:round;stroke-linejoin:round');
  svg.append(path);
  button.prepend(svg);
}
function tick(){
  el('clock').textContent=new Date().toLocaleTimeString('en-GB',{hour:'2-digit',minute:'2-digit'});
}
tick();
setInterval(tick,10000);

let pending;
function go(page){
  pending=null;
  el('review').hidden=true;
  form.hidden=false;
  for(const section of document.querySelectorAll('#desk>section')) section.hidden=section.id!==page;
  for(const button of el('dock').children) button.classList.toggle('active',button.dataset.go===page);
  el('scroll').scrollTop=0;
}
for(const button of document.querySelectorAll('[data-go]')) button.onclick=()=>go(button.dataset.go);

function notify(text,error=false){
  clearTimeout(timeout);
  const item=el('message');
  item.textContent=text;
  item.className=error?'error':'';
  item.hidden=false;
  timeout=setTimeout(()=>item.hidden=true,4200);
}

async function api(path,data,identity=user,key=crypto.randomUUID(),journey){
  const headers={'Content-Type':'application/json','Idempotency-Key':key};
  if(journey) headers['X-Correlation-ID']=journey;
  if(identity) headers.Authorization='Bearer '+identity.token;
  const result=await fetch('/api/v1/'+path,{headers,method:data?'POST':'GET',body:data?JSON.stringify(data):undefined});
  const json=await result.json();
  if(result.status===401 && identity && !path.startsWith('auth/')){
    signOut();
    location.reload();
    throw new Error('Sign in again');
  }
  if(!result.ok) throw new Error(json.message || json.error || 'Check the fields and try again.');
  return json;
}

async function run(task){
  if(busy) return;
  busy=true;
  document.querySelectorAll('main button,nav button,select,input').forEach(b=>b.disabled=true);
  try { await task(); }
  catch(e){ if(e!==cancelled) notify(e.message,true); }
  finally{
    busy=false;
    document.querySelectorAll('main button,nav button,select,input').forEach(b=>b.disabled=false);
    form.elements.peer.disabled=el('peerLabel').hidden;
  }
}

function configure(next){
  mode=next;
  const bank=['withdrawal','deposit'].includes(mode);
  el('faultLabel').hidden=!bank;
  el('peerLabel').hidden=bank;
  form.elements.peer.disabled=bank;
  el('moveTitle').textContent=el('confirm').textContent=names[mode];
  form.elements.amount.value='';
  form.elements.fault.value='NORMAL';
  el('hint').textContent=bank?'Pending bank instructions settle asynchronously. A timeout keeps a withdrawal on hold.':
    mode==='request'?'The other user must approve before any funds move. Requests expire after seven days.':'Transfers between wallets settle immediately.';
  go('transfer');
}

el('copy').onclick=async()=>{
  const number=el('mobile').textContent;
  try {
    await navigator.clipboard.writeText(number);
    notify('10-digit number copied');
  } catch {
    notify('Your wallet number is '+number);
  }
};

async function enter(){
  el('welcome').hidden=!!user;
  el('desk').hidden=el('dock').hidden=!user;
  if(!user) return;
  sessionStorage.setItem(sessionKey,JSON.stringify(accounts));
  el('switchLabel').hidden=accounts.length<2;
  el('identity').replaceChildren(...accounts.map(person=>
    new Option(person.fullName || person.mobile,person.id,false,person===user)));
  form.reset();
  form.elements.peer.value=accounts.find(person=>person!==user)?.mobile || '';
  el('accountName').textContent=user.fullName || 'Not provided';
  el('accountEmail').textContent='—';
  el('myNumber').textContent='+91 '+user.mobile;
  el('mobile').textContent=user.mobile;
  el('side').value='incoming';
  pages=1;
  go('home');
  await refresh();
}

let registering=false;
const fields=el('login').elements;
// Only the six masked positions are rendered. No PIN enters browser storage.
const cancelled=Symbol('cancelled');
function askPin(title,details,action='Continue',expires=null){
  return new Promise((resolve,reject)=>{
    const pad=el('pinPad'), submit=el('pinSubmit');
    let value='', interval;
    el('pinTitle').textContent=title;
    el('pinDetails').textContent=details;
    el('pinTimer').textContent='';
    el('message').hidden=true;
    submit.textContent=action;
    pad.hidden=false;
    pad.scrollTop=0;
    el('pinClose').focus();
    function paint(){
      el('pinDots').textContent='●'.repeat(value.length)+'○'.repeat(6-value.length);
      el('pinDots').setAttribute('aria-label',value.length+' of 6 digits entered');
      submit.disabled=value.length!==6;
    }
    function close(){
      clearInterval(interval);
      document.removeEventListener('keydown',onKey);
      pad.hidden=true;
      pad.onclick=null;
      value='';
      paint();
    }
    function press(key){
      if(key==='Escape'){close();reject(cancelled);return;}
      if(key==='Enter' && value.length===6){resolve(value);close();return;}
      if(key==='Backspace') value=value.slice(0,-1);
      if(/^[0-9]$/.test(key) && value.length<6) value+=key;
      paint();
    }
    function onKey(e){
      if(/^[0-9]$/.test(e.key) || ['Backspace','Escape','Enter'].includes(e.key)){
        e.preventDefault();
        if(!e.repeat) press(e.key);
      }
    }
    function tickExpiry(){
      const seconds=Math.ceil((Date.parse(expires)-Date.now())/1000);
      if(seconds<=0){
        close();
        reject(new Error('Approval expired. Review the payment again.'));
      } else el('pinTimer').textContent=seconds+'s left to approve';
    }
    pad.onclick=e=>{const key=e.target.closest('button')?.dataset.key;if(key) press(key);};
    document.addEventListener('keydown',onKey);
    paint();
    if(expires){interval=setInterval(tickExpiry,500);tickExpiry();}
  });
}

async function newPin(label){
  const pin=await askPin('Set '+label,'Use six digits. Avoid common and repeating patterns.');
  if(pin!==await askPin('Confirm '+label,'Enter the same six digits again.','Confirm'))
    throw new Error('PINs didn’t match. Please try again.');
  return pin;
}
for(const button of document.querySelectorAll('[data-change]')){
  button.onclick=()=>run(async()=>{
    const type=button.dataset.change;
    const label=type==='MPIN'?'MPIN':'transaction PIN';
    const currentPin=await askPin('Current '+label,'Verify your existing PIN before changing it.');
    const replacement=await newPin(label);
    await api('pins/change',{type,currentPin,newPin:replacement});
    signOut();
    user=null;
    accounts=[];
    await enter();
    fields.mobile.value='';
    notify('PIN changed. Sign in with your MPIN.');
  });
}
el('toggleAuth').onclick=()=>{
  registering=!registering;
  el('signup').hidden=!registering;
  el('loginLabel').hidden=registering;
  fields.fullName.required=registering;
  fields.mobile.required=!registering;
  el('authTitle').textContent=registering?'Create a wallet':'Welcome back';
  el('authHint').textContent=registering?'We’ll assign your simulated mobile number.':'Use your mobile number and six-digit MPIN.';
  el('submitAuth').textContent=registering?'Set up PINs':'Continue to MPIN';
  el('toggleAuth').textContent=registering?'Back to sign in':'Create a wallet';
  fields.email.value='';
  fields.mobile.value='';
  el('scroll').scrollTop=0;
};
el('login').onsubmit=e=>{
  e.preventDefault();
  const input={};
  if(registering){
    input.fullName=fields.fullName.value.trim();
    if(!input.fullName) return notify('Enter a name.',true);
    if(fields.email.value) input.email=fields.email.value;
  } else input.mobile=fields.mobile.value;
  run(async()=>{
    if(registering){
      input.mpin=await newPin('MPIN');
      input.transactionPin=await newPin('transaction PIN');
      if(input.mpin===input.transactionPin) throw new Error('Choose two different PINs.');
    } else input.mpin=await askPin('Enter MPIN','Sign in to +91 '+input.mobile,'Sign in');
    user=await api(registering?'auth/register':'auth/login',input);
    accounts=[user];
    e.target.reset();
    const created=registering;
    if(created) el('toggleAuth').onclick();
    await enter();
    if(created) notify('Save '+user.mobile+' for your next sign-in.');
  });
};
el('logout').onclick=()=>{signOut();location.reload();};
el('identity').onchange=e=>run(async()=>{
  user=accounts.find(person=>person.id===e.target.value);
  accounts=[user,...accounts.filter(x=>x!==user)];
  await enter();
});
for(const button of el('tabs').children) button.onclick=()=>configure(button.dataset.mode);

// Keep a retry key for an ambiguous network failure, even across a page reload.
function paymentJourney(path,payload){
  const slot=prefix+'pending:'+user.id;
  const fingerprint=JSON.stringify([path,payload]);
  const last=JSON.parse(sessionStorage.getItem(slot)||'null');
  const retry=last?.fingerprint===fingerprint;
  return {slot,path,payload,fingerprint,key:retry?last.key:crypto.randomUUID(),
          journey:(retry && last.journey) || crypto.randomUUID()};
}

async function command({slot,path,payload,fingerprint,key,journey},proof){
  sessionStorage.setItem(slot,JSON.stringify({fingerprint,key,journey}));
  const body=proof ? (path.endsWith('/accept')?proof:{...payload,proof}) : payload;
  const result=await api(path,body,user,key,journey);
  sessionStorage.removeItem(slot);
  return result;
}
form.onsubmit=e=>{
  e.preventDefault();
  const [whole,fraction='']=form.elements.amount.value.split('.');
  const amount=Number(whole)*100+Number(fraction.padEnd(2,'0'));
  if(amount<1 || amount>100000000) return notify('Enter ₹0.01 to ₹10,00,000.',true);
  const body=el('peerLabel').hidden?{amount,fault:form.elements.fault.value}:{amount,peer:form.elements.peer.value};
  run(async()=>{
    const attempt=paymentJourney(mode==='request'?'money-requests':'transfers/'+mode,body);
    const recipient=body.peer ? await api('wallets/resolve',{mobile:body.peer},user,undefined,attempt.journey) : null;
    el('direction').textContent=names[mode];
    el('recipient').textContent=recipient?.fullName || 'Simulated bank';
    el('destination').textContent=recipient ? '+91 '+recipient.mobile : el('accountNumber').textContent;
    el('sum').textContent=money(amount);
    pending=attempt;
    form.hidden=true;
    el('review').hidden=false;
    el('scroll').scrollTop=0;
  });
};
el('edit').onclick=()=>go('transfer');
el('confirm').onclick=()=>run(async()=>{
    if(!pending) return;
    const attempt=pending;
    const body=attempt.payload;
    const challenge=await api('authorizations/'+mode,body,user,undefined,attempt.journey);
    const details=[names[mode],money(body.amount),el('recipient').textContent,el('destination').textContent].join(' · ');
    const transactionPin=await askPin('Transaction PIN',details,'Approve',challenge.expires);
    const result=await command(attempt,{challengeId:challenge.id,transactionPin});
    if(mode==='request') el('side').value='outgoing';
    form.elements.amount.value='';
    go(mode==='request'?'inbox':'home');
    notify(mode==='request'?'Request sent':result.state==='PENDING'?'Bank transfer submitted':'Payment sent');
    pages=1;
    await refresh();
});

function node(tag,text,cls=''){
  const n=document.createElement(tag);
  n.textContent=text;
  n.className=cls;
  return n;
}
function entry(title,subtitle,r,credit=false){
  const row=node('div','','entry row'), left=node('div',''), right=node('div','');
  left.append(node('b',title),node('small',subtitle));
  right.append(node('strong',(r.direction?(credit?'+':'−'):'')+money(r.amount),credit?'credit':''),node('br',''),node('em',r.state,r.state));
  row.append(left,right);
  return row;
}
function drawRequests(items,side){
  const incoming=side==='incoming';
  const list=items.map(r=>{
    const name=incoming?r.requester_name:r.payer_name;
    const row=entry((incoming?'From ':'To ')+(name || 'Wallet customer'),dateTime(r.created),r);
    if(r.state==='PENDING'){
      const actions=node('div','','row');
      for(const action of incoming?['accept','reject']:['cancel']){
        const b=node('button',action==='accept'?'Pay now':action==='reject'?'Reject':'Cancel',action==='accept'?'':'plain');
        b.onclick=()=>run(async()=>{
          const path='money-requests/'+r.id+'/';
          const attempt=paymentJourney(path+action,{});
          let proof;
          if(action==='accept'){
            const challenge=await api(path+'challenge',{},user,undefined,attempt.journey);
            const transactionPin=await askPin('Transaction PIN','Pay '+money(r.amount)+' to '+name,
                                              'Approve payment',challenge.expires);
            proof={challengeId:challenge.id,transactionPin};
          }
          await command(attempt,proof);
          await refresh();
        });
        actions.append(b);
      }
      row.append(actions);
    }
    return row;
  });
  el('requests').replaceChildren(...(list.length?list:[node('p','No '+side+' requests.','empty')]));
}
async function refresh(){
  const ticket=++revision, side=el('side').value;
  const params=new URLSearchParams({period:el('period').value.toLowerCase(),date:el('date').value,limit:10});
  if(!el('date').value) params.delete('date');
  const [balance,bank,requests,history]=await Promise.all([
    api('wallets/me/balance'),api('bank-account').catch(()=>null),api('money-requests/'+side),api('transactions?'+params)
  ]);
  if(ticket!==revision) return;
  el('greeting').textContent=balance.fullName || balance.mobile;
  el('accountName').textContent=balance.fullName || 'Not provided';
  el('accountEmail').textContent=balance.email || 'Not provided';
  el('accountNumber').textContent=bank?.account_number || 'Unavailable';
  el('total').textContent=money(balance.total);
  el('hold').textContent=money(balance.reserved);
  el('available').textContent=money(balance.available);
  el('bank').textContent=bank?money(bank.balance):'Offline';
  drawRequests(requests,side);
  el('history').replaceChildren();
  append(history);
  const recent=await api('transactions?period=yearly&limit=3');
  if(ticket!==revision) return;
  el('recent').replaceChildren(...recent.map(paymentRow));
  if(!recent.length) el('recent').append(node('p','No payments this year.','empty'));
  pages=1;
}
function paymentRow(r){
    const credit=r.direction==='CREDIT';
    const title=r.peer?(credit?'From ':'To ')+r.peer:
      r.kind==='SIMULATOR_CREDIT'?'Simulator credit':r.kind==='DEPOSIT'?'Bank deposit':'Bank withdrawal';
    const row=entry(title,dateTime(r.created)+' IST · '+r.id.slice(0,8)+(r.receipt?' · Receipt delivered':''),r,credit);
    row.title=r.id;
    return row;
  }
function append(items){
  if(!items.length && !el('history').children.length) el('history').append(node('p','No transactions in this period.','empty'));
  el('history').append(...items.map(paymentRow));
  cursor=items.at(-1)?.id;
  el('more').hidden=items.length<10;
}
el('more').onclick=()=>run(async()=>{
  pages++;
  const q=new URLSearchParams({period:el('period').value.toLowerCase(),before:cursor,limit:10});
  if(el('date').value) q.set('date',el('date').value);
  append(await api('transactions?'+q));
});
for(const id of ['period','date','side']) el(id).onchange=()=>run(refresh);
el('refresh').onclick=()=>run(refresh);
run(enter);
setInterval(()=>{
  if(user && !busy && pages===1 && !document.hidden) refresh().catch(e=>notify(e.message,true));
},5000);
