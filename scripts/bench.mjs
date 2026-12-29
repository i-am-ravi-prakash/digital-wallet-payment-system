// Node 22+. Targets only the disposable Compose stack.
import {execFileSync} from 'node:child_process';
import {performance as clock} from 'node:perf_hooks';
import {setTimeout as sleep} from 'node:timers/promises';
import {writeFileSync,readFileSync} from 'node:fs';
const dir='.local/bench/', count=144, transactionPin='846291', mpin='073591';
function sql(query,db='wallet'){
  return execFileSync('docker',['exec','-i','walletbench-postgres-1','psql','-XqAt','-v','ON_ERROR_STOP=1','-U',db,'-d',db],
    {input:query,encoding:'utf8'}).trim();
}
async function api(path,user,data){
  const headers={'Content-Type':'application/json'};
  if(user) headers.Authorization='Bearer '+user.token;
  if(data) headers['Idempotency-Key']=crypto.randomUUID();
  const r=await fetch('http://127.0.0.1:18090/api/v1/'+path,{
    method:data?'POST':'GET',headers,body:JSON.stringify(data),signal:AbortSignal.timeout(15000),redirect:'error'});
  const body=await r.text();
  if(r.status!==200) throw Error(path.split('/')[0]+'-'+r.status);
  return JSON.parse(body);
}
const parallel=(n,fn)=>Promise.all(Array.from({length:n},(_,i)=>fn(i)));
const file=dir+'users.json';
let users=[],seq=0;
const mode=process.argv[2];
if(mode==='stock'){
  if(sql('select count(*) from wallets')!=='0')throw Error('Need fresh stack');
  await parallel(8,async i=>{
    for(let j=i;j<count;j+=8)users[j]=await api('auth/register',null,{fullName:'Benchmark User '+j,transactionPin,mpin});
  });
  writeFileSync(file,JSON.stringify(users),{mode:0o600});
  sql(`begin;
    insert into payments(id,owner,kind,amount,state) select gen_random_uuid(),wallet_id,'SIMULATOR_CREDIT',100000,'SUCCESS' from wallets;
    update wallet_balance set total_balance=100000;
    commit;`);
}else users=JSON.parse(readFileSync(file));
async function operation(type,i){
  const a=users[i%count],b=users[(i+1+Math.floor(i/count)%(count-1))%count];
  if(type==='balance'){
    const r=await api('wallets/me/balance',a);
    if(r.mobile!==a.mobile||r.available<0||r.total!==r.available+r.reserved)throw Error('balance');
    return;
  }
  if(type==='history'){
    const r=await api('transactions?period='+['weekly','monthly','quarterly','yearly'][Math.floor(i/4)%4],a);
    if(!Array.isArray(r)||!r.length)throw Error('history');
    return;
  }
  const data={amount:100};
  if(['p2p','request'].includes(type))data.peer=b.mobile;
  async function proof(path,user,payload){
    const {id}=await api(path,user,payload);
    return {challengeId:id,transactionPin};
  }
  data.proof=await proof('authorizations/'+type,a,data);
  let r;
  if(type==='request'){
    const {id}=await api('money-requests',a,data);
    const path='money-requests/'+id+'/';
    r=await api(path+'accept',b,await proof(path+'challenge',b,{}));
  }else r=await api('transfers/'+type,a,data);
  if(type==='deposit'||type==='withdrawal'){
    while(r.state==='PENDING'){
      if(clock.now()-startedBank>120000)throw Error('settlement timeout');
      await sleep(300);
      r=await api('transactions/'+r.id,a);
    }
  }
  if(!r.id||r.state!=='SUCCESS'||r.amount!==100)throw Error('payment');
  return r.id;
}
let startedBank;
async function stage(label,n,seconds,types,max=Infinity,rate=0){
  const errors={},times=[],ids=new Set(),byType={},bins={};
  let attempts=0;
  const start=clock.now();
  startedBank=start;
  await parallel(n,async()=>{
    while((rate||clock.now()-start<seconds*1000)&&attempts<max){
      const index=attempts++,type=types[index%types.length];
      const t=rate?start+index*1000/rate:clock.now();
      if(rate)await sleep(Math.max(0,t-clock.now()));
      try{
        const id=await operation(type,seq++);
        if(id&&ids.has(id))throw Error('duplicate');
        if(id)ids.add(id);
        times.push(clock.now()-t);
        const bin=Math.floor((clock.now()-start)/10000);
        bins[bin]=(bins[bin]||0)+1;
        byType[type]=(byType[type]||0)+1;
      }catch(e){
        errors[e.message]=(errors[e.message]||0)+1;
        if(attempts-times.length>n+100)break;
      }
    }
  });
  const elapsed=(clock.now()-start)/1000;
  times.sort((a,b)=>a-b);
  const p=q=>Math.ceil(times[Math.ceil(q*times.length)-1])||null;
  console.log(JSON.stringify({label,n,elapsed:+elapsed.toFixed(3),attempts,byType,errors,
    okPerSec:+(times.length/elapsed).toFixed(2),p50:p(.5),p95:p(.95),p99:p(.99),max:p(1),bins}));
}
if(mode==='stock'){
  // Start near the beginning of a fresh fixed minute to avoid crossing windows.
  const second=new Date().getSeconds();
  await sleep((61-second)*1000);
  await stage('stock',16,25,['p2p'],120);
}
if(mode==='ramp'){
  await stage('warmup',8,6,['p2p']);
  for(const n of [1,4,8,16,32,64,128])await stage('p2p',n,10,['p2p']);
}
if(mode==='hold')await stage('hold',Number(process.argv[3]||8),120,['p2p']);
if(mode==='other'||mode==='repeat'){
  await stage('request+accept',12,15,['request']);
  if(mode==='other')await stage('bank',16,60,['deposit','withdrawal'],48);
  if(mode==='other')for(const n of [8,32,128,256])await stage('read',n,8,['balance','history','balance','balance']);
  await stage('mixed',32,30,['balance','history','p2p','balance','request','balance','history','balance','balance','p2p']);
}
if(mode==='audit'){
  // A successful payment can precede its receipt. Give the publisher time to drain.
  for(let i=0;i<60;i++){
    if(sql('select (select count(*) from outbox)-(select count(*) from inbox)')==='0')break;
    await sleep(2000);
  }
  console.log(sql(`select kind,state,count(*) from payments group by 1,2 order by 1,2;
    select 'requests',state,count(*) from requests group by state;
    select 'balances',count(*),sum(total_balance),min(available_balance),sum(reserved_balance) from wallet_balance;
    select 'outbox',count(*),count(*) filter(where not sent),count(*) filter(where i.id is null),
      percentile_cont(.95) within group(order by extract(epoch from (received-created))),max(received-created)
      from outbox o left join inbox i using(id);
    select 'deadlocks',deadlocks from pg_stat_database where datname='wallet';`));
  console.log(sql("select 'bank',count(*),sum(balance-1000000) from accounts; select kind,state,count(*) from operations group by 1,2;",'bank'));
  const fields="id,owner,kind,amount,state";
  const fromWallet=sql("select "+fields+" from payments where kind in ('DEPOSIT','WITHDRAWAL') order by id");
  const fromBank=sql("select "+fields+" from operations order by id",'bank');
  if(fromBank!==fromWallet)throw Error('Bank records differ');
  if(sql(`select count(*) from accounts a where balance<>1000000+coalesce(
      (select sum(case kind when 'DEPOSIT' then -amount else amount end)
       from operations o where o.owner=a.owner and state='SUCCESS'),0)`,'bank')!=='0')throw Error('Bank balance mismatch');
  if(sql(`select count(*) from payments p left join outbox o using(id) left join inbox i using(id)
          where p.state<>'SUCCESS' or o.sent is not true or i.id is null`)!=='0')throw Error('Unsettled or missing receipts');
  console.log('Bank records, balances and payment receipts matched');
}

if(mode==='paced'){
  const rate=Number(process.argv[3]),seconds=Number(process.argv[4]);
  if(!Number.isInteger(rate)||rate<1||rate>100||!Number.isInteger(seconds)||seconds<1||seconds>600)throw Error('Bad rate or duration');
  await stage('paced-'+rate,32,seconds,['p2p'],rate*seconds,rate);
}
