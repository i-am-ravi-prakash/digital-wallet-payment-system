// Exercise the simulator handlers with real HTTP, mock DOM and scripted PIN entry.
// Only run this against a disposable compose project with its own database.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import {setTimeout as delay} from 'node:timers/promises';
const {WALLET_PORT:port, COMPOSE_PROJECT_NAME:project, OBS_DIR:dir}=process.env;
assert.ok(['walletjourney','walletobs'].includes(project) && /^\d+$/.test(port) && Number(port)!==8090 && dir);
const base='http://127.0.0.1:'+Number(port);
const correct='846291', wrong='948253';
const storage=new Map(), nodes=new Map(), calls=[];
function element(id){
  if(!nodes.has(id)) nodes.set(id,{children:[],elements:{peer:{},amount:{},fault:{}}});
  return nodes.get(id);
}
const context=vm.createContext({
  crypto, URLSearchParams, location:{search:''},
  document:{getElementById:element,querySelectorAll:()=>[]},
  sessionStorage:{getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},
  setInterval(){},setTimeout(){},clearTimeout(){},
  fetch:async(path,options)=>{
    const res=await fetch(base+path,options);
    calls.push({path,status:res.status,id:res.headers.get('X-Request-ID'),trace:res.headers.get('X-Correlation-ID')});
    return res;
  }
});
const run=script=>vm.runInContext(script,context);
run(readFileSync('wallet-service/src/main/resources/static/wallet.js','utf8'));
await delay(0);
const register=name=>run(`api('auth/register', {fullName:'${name}',mpin:'073591',transactionPin:'${correct}'})`);
context.sender=await register('Journey Sender');
context.receiver=await register('Journey Receiver');
run("user=sender; refresh=async()=>{}; form.elements.peer.value=receiver.mobile; form.elements.amount.value='1'");
const deposit=await run(`(async()=>{
 const c=await api('authorizations/deposit',{amount:100});
 return api('transfers/deposit',{amount:100,proof:{challengeId:c.id,transactionPin:'${correct}'}});
})()`);
for(let i=0;i<50;i++){
  if((await run("api('transactions/"+deposit.id+"')")).state==='SUCCESS') break;
  await delay(300);
}
assert.equal((await run("api('wallets/me/balance')")).total,100);
calls.length=0;
run('form.onsubmit({preventDefault(){}})');
for(let i=0;i<100 && run('busy');i++) await delay(50);
for(const pin of [wrong,correct]){
  await run(`askPin=async()=>'${pin}'; el('confirm').onclick()`);
}
assert.deepEqual(calls.map(x=>x.status),[200,200,403,200,200]);
assert.equal(new Set(calls.map(x=>x.id)).size,5);
const trace=calls[0].trace;
assert.ok(trace && calls.every(x=>x.trace===trace && x.id));
assert.equal((await run("api('wallets/me/balance')")).total,0);
assert.equal((await run("api('wallets/me/balance',undefined,receiver)")).total,100);
assert.notEqual(run("paymentJourney('transfers/p2p',{amount:100,peer:receiver.mobile}).journey"),trace);
function events(){
  return readFileSync(dir+'/wallet-service/local/application.log','utf8').trim().split('\n')
    .filter(line=>line.includes(trace)).map(line=>JSON.parse(line));
}
for(let i=0;i<50 && !events().some(e=>e.message==='RECEIPT_SAVED');i++) await delay(300);
const rows=events();
assert.equal(rows.find(e=>e.httpStatus===403)?.reason,'INVALID_TRANSACTION_PIN');
for(const event of ['RECIPIENT_RESOLVED','TRANSACTION_PIN_VERIFIED','APPROVAL_CONSUMED',
  'BALANCES_LOCKED','WALLET_DEBITED','WALLET_CREDITED','PAYMENT_SUCCESS','OUTBOX_SENT','RECEIPT_SAVED']){
  assert.equal(rows.filter(e=>e.message===event).length,1,event);
}
assert.equal(rows.filter(e=>e.message==='CHALLENGE_ISSUED').length,2);
assert.equal(new Set(rows.filter(e=>e.paymentId).map(e=>e.paymentId)).size,1);
for(const e of rows){
  for(const field of Object.keys(e)) assert.ok(['timestamp','service','environment','level','message',
    'correlationId','paymentId','requestId','paymentType','httpStatus','reason'].includes(field));
  assert.ok(![correct,wrong,context.sender.mobile,context.receiver.mobile].some(v=>e.message.includes(v)));
}
console.log('PASS   simulator lookup, PIN rejection, retry, single transfer and receipt',trace);
