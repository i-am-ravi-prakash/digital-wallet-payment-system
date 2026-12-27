'use strict';
const el = id => document.getElementById(id);
const money = n => new Intl.NumberFormat('en-IN',{style:'currency',currency:'INR'}).format(n/100);
const dateTime = value => new Date(value).toLocaleString('en-IN',{dateStyle:'medium',timeStyle:'short',timeZone:'Asia/Kolkata'});
const form = el('move');
const names = {p2p:'Send money',request:'Request money',deposit:'Add from bank',withdrawal:'Withdraw to bank'};
let accounts = JSON.parse(sessionStorage.getItem('accounts') || '[]');
let user = accounts[0], mode='p2p', busy=false, timeout, cursor, pages=1, revision=0;
el('date').value = new Date(Date.now()+19800000).toISOString().slice(0,10);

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
  el('confirm').textContent=names[mode];
  el('hint').textContent=bank?'Pending bank instructions settle asynchronously. A timeout keeps a withdrawal on hold.':
    mode==='request'?'The other user must approve before any funds move. Requests expire after seven days.':'Transfers between wallets settle immediately.';
  document.querySelectorAll('[data-mode]').forEach(b=>b.classList.toggle('active',b.dataset.mode===mode));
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
  el('desk').hidden=el('profile').hidden=!user;
  if(!user) return;
  // Upgrade sessions created before mobile numbers were assigned.
  await Promise.all(accounts.filter(person=>!person.mobile).map(async person=>{
    person.mobile=(await api('wallets/me/balance',null,person)).mobile;
  }));
  sessionStorage.setItem('accounts',JSON.stringify(accounts));
  el('identity').replaceChildren(...accounts.map(person=>new Option('@'+person.handle,person.handle,false,person===user)));
  el('greeting').textContent=user.fullName || '@'+user.handle;
  form.reset();
  form.elements.peer.value=accounts.find(person=>person!==user)?.mobile || '';
  el('mobile').textContent=user.mobile;
  configure('p2p');
  pages=1;
  return refresh();
}

let registering=false;
const fields=el('login').elements;
el('toggleAuth').onclick=()=>{
  registering=!registering;
  el('signup').hidden=!registering;
  fields.fullName.required=registering;
  fields.identifier.pattern=registering?'[a-z][a-z0-9_]{2,31}':'[a-z][a-z0-9_]{2,31}|[6-9][0-9]{9}';
  fields.identifier.placeholder=registering?'ravi_01':'Handle or 10 digits';
  fields.password.autocomplete=registering?'new-password':'current-password';
  el('authTitle').textContent=registering?'Create a wallet':'Open your wallet';
  el('loginLabel').textContent=registering?'Handle':'Handle or mobile number';
  el('submitAuth').textContent=registering?'Register':'Sign in';
  el('toggleAuth').textContent=registering?'Back to sign in':'Create a wallet';
  fields.email.value='';
};
el('login').onsubmit=e=>{
  e.preventDefault();
  const identifier=fields.identifier.value;
  const input={password:fields.password.value};
  if(registering){
    input.handle=identifier;
    input.fullName=fields.fullName.value.trim();
    if(!input.fullName) return notify('Enter a name.',true);
    if(fields.email.value) input.email=fields.email.value;
  } else input[/^[0-9]/.test(identifier)?'mobile':'handle']=identifier;
  run(async()=>{
    user=await api(registering?'auth/register':'auth/login',input);
    accounts=[user];
    e.target.reset();
    await enter();
  });
};
el('demo').onclick=()=>run(async()=>{
  const suffix=crypto.randomUUID().slice(0,7);
  const create=(name,fullName)=>api('auth/register',{handle:name+'_'+suffix,fullName,password:crypto.randomUUID()});
  accounts=await Promise.all([create('ravi','Ravi Prakash'),create('amit','Amit Kumar')]);
  user=accounts[0];
  await api('transfers/deposit',{amount:50000});
  await enter();
  notify('Two temporary wallets created. Your ₹500 deposit is processing.');
});
el('logout').onclick=()=>{sessionStorage.clear();location.reload();};
el('identity').onchange=e=>run(async()=>{
  user=accounts.find(person=>person.handle===e.target.value);
  accounts=[user,...accounts.filter(x=>x!==user)];
  await enter();
});
el('tabs').onclick=e=>{if(e.target.dataset.mode) configure(e.target.dataset.mode);};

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
    if(body.peer){
      const recipient=await api('wallets/resolve',{mobile:body.peer});
      const action=mode==='request'?'Request '+money(amount)+' from':'Send '+money(amount)+' to';
      const display=recipient.fullName===recipient.handle?'@'+recipient.handle:recipient.fullName;
      if(!window.confirm(action+' '+display+' (+91 '+recipient.mobile+')?')) return;
    }
    const result=await command(mode==='request'?'money-requests':'transfers/'+mode,body);
    if(mode==='request') el('side').value='outgoing';
    form.elements.amount.value='';
    notify(mode==='request'?'Request sent':result.state==='PENDING'?'Bank transfer submitted':'Payment sent');
    pages=1;
    await refresh();
  });
};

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
    const handle=incoming?r.requester:r.payer;
    const name=incoming?r.requester_name:r.payer_name;
    const row=entry((incoming?'From ':'To ')+(name || '@'+handle),dateTime(r.created),r);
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
  el('requests').replaceChildren(...(list.length?list:[node('p','No '+side+' requests.','small')]));
}
async function refresh(){
  const ticket=++revision, side=el('side').value;
  const params=new URLSearchParams({period:el('period').value.toLowerCase(),date:el('date').value,limit:10});
  if(!el('date').value) params.delete('date');
  const [balance,bank,requests,history]=await Promise.all([
    api('wallets/me/balance'),api('bank-account').catch(()=>null),api('money-requests/'+side),api('transactions?'+params)
  ]);
  if(ticket!==revision) return;
  el('greeting').textContent=balance.fullName || '@'+balance.handle;
  el('accountNumber').textContent=bank?.account_number || 'Unavailable';
  el('total').textContent=money(balance.total);
  el('hold').textContent=money(balance.reserved);
  el('available').textContent=money(balance.available);
  el('bank').textContent=bank?money(bank.balance):'Offline';
  drawRequests(requests,side);
  el('history').replaceChildren();
  append(history);
  pages=1;
}
function append(items){
  if(!items.length && !el('history').children.length) el('history').append(node('p','No transactions in this period.','small'));
  for(const r of items){
    const credit=r.direction==='CREDIT';
    const title=r.peer?(credit?'From @':'To @')+r.peer:r.kind==='DEPOSIT'?'Bank deposit':'Bank withdrawal';
    const row=entry(title,dateTime(r.created)+' IST · '+r.id.slice(0,8)+(r.receipt?' · Receipt delivered':''),r,credit);
    row.title=r.id;
    el('history').append(row);
  }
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
