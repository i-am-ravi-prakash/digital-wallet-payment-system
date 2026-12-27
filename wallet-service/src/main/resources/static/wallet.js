'use strict';
const el = id => document.getElementById(id);
const money = n => new Intl.NumberFormat('en-IN',{style:'currency',currency:'INR'}).format(n/100);
const dateTime = value => new Date(value).toLocaleString('en-IN',{dateStyle:'medium',timeStyle:'short',timeZone:'Asia/Kolkata'});
const form = el('move');
const names = {p2p:'Send money',request:'Request money',deposit:'Add from bank',withdrawal:'Withdraw to bank'};
let accounts = JSON.parse(sessionStorage.getItem('accounts') || '[]');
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
  people:'M12 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M1 20a7 6 0 0 1 14 0M16 4a4 4 0 0 1 0 8m1 3q5 0 5 5'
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

async function api(path,data,identity=user,key=crypto.randomUUID()){
  const headers={'Content-Type':'application/json','Idempotency-Key':key};
  if(identity) headers.Authorization='Bearer '+identity.token;
  const result=await fetch('/api/v1/'+path,{headers,method:data?'POST':'GET',body:data?JSON.stringify(data):undefined});
  const json=await result.json();
  if(result.status===401 && identity && !path.startsWith('auth/')){
    sessionStorage.removeItem('accounts');
    location.reload();
    throw new Error('Sign in again');
  }
  if(!result.ok) throw new Error(json.message || json.error || 'Check the fields and try again.');
  return json;
}

async function run(task){
  if(busy) return;
  busy=true;
  document.querySelectorAll('button,select,input').forEach(b=>b.disabled=true);
  try { await task(); }
  catch(e){ notify(e.message,true); }
  finally{
    busy=false;
    document.querySelectorAll('button,select,input').forEach(b=>b.disabled=false);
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
  sessionStorage.setItem('accounts',JSON.stringify(accounts));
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
el('reveal').onclick=()=>{
  const visible=fields.password.type==='text';
  fields.password.type=visible?'password':'text';
  el('reveal').setAttribute('aria-label',visible?'Show password':'Hide password');
};
el('toggleAuth').onclick=()=>{
  registering=!registering;
  el('signup').hidden=!registering;
  el('loginLabel').hidden=registering;
  fields.fullName.required=registering;
  fields.mobile.required=!registering;
  fields.password.type='password';
  el('reveal').setAttribute('aria-label','Show password');
  fields.password.autocomplete=registering?'new-password':'current-password';
  fields.password.placeholder=registering?'At least 10 characters':'Enter password';
  el('authTitle').textContent=registering?'Create a wallet':'Welcome back';
  el('authHint').textContent=registering?'We’ll assign your simulated mobile number.':'Sign in to your wallet.';
  el('submitAuth').textContent=registering?'Create wallet':'Sign in';
  el('toggleAuth').textContent=registering?'Back to sign in':'Create a wallet';
  fields.email.value='';
  fields.mobile.value='';
  fields.password.value='';
  el('scroll').scrollTop=0;
};
el('login').onsubmit=e=>{
  e.preventDefault();
  const input={password:fields.password.value};
  if(registering){
    input.fullName=fields.fullName.value.trim();
    if(!input.fullName) return notify('Enter a name.',true);
    if(fields.email.value) input.email=fields.email.value;
  } else input.mobile=fields.mobile.value;
  run(async()=>{
    user=await api(registering?'auth/register':'auth/login',input);
    accounts=[user];
    e.target.reset();
    await enter();
    if(registering) notify('Save '+user.mobile+' for your next sign-in.');
  });
};
el('demo').onclick=()=>run(async()=>{
  const create=fullName=>api('auth/register',{fullName,password:crypto.randomUUID()});
  accounts=await Promise.all([create('Ravi Prakash'),create('Amit Kumar')]);
  user=accounts[0];
  await api('transfers/deposit',{amount:50000});
  await enter();
  notify('₹500 deposit started. Switch wallets in Account.');
});
el('logout').onclick=()=>{sessionStorage.clear();location.reload();};
el('identity').onchange=e=>run(async()=>{
  user=accounts.find(person=>person.id===e.target.value);
  accounts=[user,...accounts.filter(x=>x!==user)];
  await enter();
});
for(const button of el('tabs').children) button.onclick=()=>configure(button.dataset.mode);

// Keep a retry key for an ambiguous network failure, even across a page reload.
async function command(path,payload){
  const slot='pending:'+user.id;
  const fingerprint=JSON.stringify([path,payload]);
  const last=JSON.parse(sessionStorage.getItem(slot)||'null');
  const key=last?.fingerprint===fingerprint?last.key:crypto.randomUUID();
  sessionStorage.setItem(slot,JSON.stringify({fingerprint,key}));
  const result=await api(path,payload,user,key);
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
    const recipient=body.peer ? await api('wallets/resolve',{mobile:body.peer}) : null;
    el('direction').textContent=names[mode];
    el('recipient').textContent=recipient?.fullName || 'Simulated bank';
    el('destination').textContent=recipient ? '+91 '+recipient.mobile : el('accountNumber').textContent;
    el('sum').textContent=money(amount);
    pending=body;
    form.hidden=true;
    el('review').hidden=false;
    el('scroll').scrollTop=0;
  });
};
el('edit').onclick=()=>go('transfer');
el('confirm').onclick=()=>run(async()=>{
    if(!pending) return;
    const body=pending;
    const result=await command(mode==='request'?'money-requests':'transfers/'+mode,body);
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
          await command('money-requests/'+r.id+'/'+action,{});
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
    const title=r.peer?(credit?'From ':'To ')+r.peer:r.kind==='DEPOSIT'?'Bank deposit':'Bank withdrawal';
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
