"""Exercise the two live applications with fresh synthetic identities and real Kafka."""
import json
import os
import re
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request, urlopen
from urllib.error import HTTPError

BASE = 'http://127.0.0.1:'+str(int(os.getenv('WALLET_PORT','8090')))+'/api/v1/'
suffix = uuid.uuid4().hex[:10]
mpin, txpin = '073591', '846291'


def raw(path, token='', data=None, key=None, expected=200):
    headers = {'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json',
               'Idempotency-Key': key or str(uuid.uuid4())}
    req = Request(BASE + path, json.dumps(data).encode() if data is not None else None, headers)
    try:
        with urlopen(req, timeout=25) as response:
            code, payload = response.status, response.read()
    except HTTPError as exc:
        code, payload = exc.code, exc.read()
    if code not in ([expected] if isinstance(expected, int) else expected):
        raise AssertionError((path, code, payload[:280]))
    return json.loads(payload) if payload else {}


def call(path, token='', data=None, key=None, expected=200):
    payload = data
    if data is not None and (path.startswith('transfers/') or path=='money-requests' or path.endswith('/accept')):
        accept = path.endswith('/accept')
        review = (path[:-6]+'challenge' if accept else
                  'authorizations/'+('request' if path=='money-requests' else path.split('/')[1]))
        codes = [200]+(expected if isinstance(expected,list) else [expected])
        challenge = raw(review,token,data,expected=codes)
        if 'id' not in challenge:
            assert expected!=200
            return challenge
        proof = dict(challengeId=challenge['id'],transactionPin=txpin)
        payload = proof if accept else dict(data,proof=proof)
    return raw(path,token,payload,key,expected)


def register(name):
    profile = dict(mpin=mpin,transactionPin=txpin)
    registration = dict(profile, fullName=name.title()+' Tester', email=name+'@example.com')
    call('auth/register', data=profile, expected=400)
    call('auth/register', data=dict(registration,fullName='  '), expected=400)
    created = call('auth/register', data=registration)
    call('auth/register', data=dict(registration,handle='customer_choice'), expected=400)
    mobile_login = dict(mobile=created['mobile'],mpin=mpin)
    session = call('auth/login', data=mobile_login)
    call('auth/login', data=dict(mobile_login,mpin='948253'), expected=401)
    call('auth/login', data=dict(mobile_login,handle='customer_choice'), expected=400)
    call('auth/login', data=profile, expected=400)
    account = balance(session['token'])
    assert all('handle' not in r for r in (created,session,account))
    assert account['email'] == registration['email']
    assert created['id'] == session['id']
    assert account['fullName'] == registration['fullName'] == session['fullName']
    assert re.fullmatch('[6-9][0-9]{9}', created['mobile'])
    assert created['mobile'] == session['mobile'] == account['mobile']
    return session['token']


def wait(token, payment, target='SUCCESS', receipt=False):
    for _ in range(120):
        r = call('transactions/'+payment['id'], token)
        if r['state'] == target and (not receipt or r['receipt']):
            return r
        time.sleep(.4)
    raise AssertionError(r)


def balance(token):
    return call('wallets/me/balance', token)


def bank(token):
    return call('bank-account', token)['balance']


def race(fn):
    with ThreadPoolExecutor(max_workers=8) as pool:
        return list(pool.map(fn, range(8)))


a, b, c = [register(name) for name in ('alice','bruno','carol')]
call('wallets/me/balance', expected=401)
accounts = [call('bank-account', token) for token in (a,b,c)]
numbers = [account['account_number'] for account in accounts]
assert len(set(numbers)) == 3 and all(re.fullmatch('[0-9]{15}', n) for n in numbers)
assert call('bank-account', a)['account_number'] == numbers[0]
assert balance(a)['total'] == 0 and bank(a) == 1000000
payment = call('transfers/deposit', a, dict(amount=20000, fault='DUPLICATE'), 'first')
wait(a, payment, receipt=True)
assert call('transfers/deposit', a, dict(amount=20000, fault='DUPLICATE'), 'first')['id'] == payment['id']
call('transfers/deposit', a, dict(amount=20001), 'first', 409)
call('transactions/'+payment['id'], c, expected=404)
assert balance(a)['total'] == 20000 and bank(a) == 980000
print('PASS   authentication, deposit, duplicate callback, Kafka receipt and idempotency', flush=True)

alice, bruno, carol = [balance(t)['mobile'] for t in (a,b,c)]
assert len({alice,bruno,carol}) == 3
call('wallets/resolve', data=dict(mobile=bruno), expected=401)
assert call('wallets/resolve', a, dict(mobile=bruno)) == dict(mobile=bruno, fullName='Bruno Tester')
send = dict(amount=6000, peer=bruno)
for invalid in ('5000000000','900000000','90000000000','+919000000000'):
    call('transfers/p2p', a, dict(send, peer=invalid), expected=400)
call('transfers/p2p', a, dict(send, peer='6000000000'), expected=404)
call('transfers/p2p', a, dict(send, peer=alice), expected=409)
call('money-requests', a, dict(send, peer=alice), expected=409)
call('transfers/deposit', a, send, expected=400)
for path in ('money-requests','transfers/p2p'):
    call(path,a,dict(send,peer='bruno'+suffix),expected=400)
print('PASS   mobile-only authentication, transfer addressing and recipient lookup', flush=True)
call('transfers/p2p', a, dict(send, amount=0), expected=400)
outcomes = race(lambda i: call('transfers/p2p', a, send, expected=[200,409]))
assert sum('id' in r for r in outcomes) == 3
assert all(r['peer']=='Bruno Tester' for r in outcomes if 'id' in r)
assert call('transactions',b)[0]['peer']=='Alice Tester'
assert balance(a)['available'] == 2000 and balance(b)['total'] == 18000
print('PASS   eight concurrent spends, exactly three affordable payments', flush=True)

request = call('money-requests', a, send, 'mobile-retry')
assert request == call('money-requests', a, send, 'mobile-retry')
call('money-requests', a, dict(send, peer=carol), 'mobile-retry', 409)
call('money-requests/'+request['id']+'/cancel', a, {})

def ask():
    return 'money-requests/' + call('money-requests', a, dict(send, amount=1000))['id'] + '/'

r = ask()
assert call('money-requests/incoming', b)[0]['id'] in r
assert call('money-requests/incoming', b)[0]['requester_name'] == 'Alice Tester'
assert call('money-requests/outgoing', a)[0]['id'] in r
call(r+'accept', c, {}, expected=403)
answers = race(lambda i: call(r+'accept', b, {}, expected=[200,409]))
assert sum('id' in entry for entry in answers) == 1
assert balance(a)['total'] == 3000 and balance(b)['total'] == 17000
call(ask()+'reject', b, {})
call(ask()+'cancel', a, {})
print('PASS   request authorization, concurrent acceptance, rejection and cancellation', flush=True)

wait(a,call('transfers/withdrawal', a, dict(amount=2000,fault='DECLINE')), 'FAILED')
assert balance(a)['available'] == 3000
w = call('transfers/withdrawal', a, dict(amount=2500, fault='TIMEOUT'))
assert balance(a)['reserved'] == 2500
call('transfers/p2p', a, dict(send, amount=501), expected=409)
wait(a,w,receipt=True)
assert balance(a)['available'] == 500 and bank(a) == 982500
wait(a,call('transfers/deposit', a, dict(amount=1000001)), 'FAILED')
assert balance(a)['total'] == 500
print('PASS   denied withdrawal, ambiguous bank timeout, hold, reconciliation and denied deposit', flush=True)
for period in ['weekly','monthly','quarterly','yearly']:
    url = 'transactions?period='+period
    entries = call(url, a)
    assert len(entries) == 8 and entries[0]['state']=='FAILED'
    assert call(url+'&limit=2&before='+entries[1]['id'], a)==entries[2:4]
assert not call('transactions?period=yearly&date=2001-01-01', a)
print('PASS   four history periods, empty period and cursor pagination')

delayed = call('transfers/withdrawal', b, dict(amount=1000, fault='DELAY'))
assert balance(b)['reserved'] == 1000 and balance(b)['available'] == 16000
time.sleep(3)
assert call('transactions/'+delayed['id'], b)['state'] == 'PENDING'
wait(b, delayed, receipt=True)
assert balance(b)['reserved'] == 0 and balance(b)['total'] == 16000 and bank(b) == 1001000
print('PASS   delayed payout holds funds until confirmation')


# The challenge is one-use even under concurrent submission with different keys.
payload = dict(amount=9,peer=bruno)
proof = dict(challengeId=raw('authorizations/request',a,payload)['id'],transactionPin=txpin)
raw('money-requests',a,payload,expected=400)
raw('money-requests',a,dict(payload,amount=10,proof=proof),expected=409)
raw('money-requests',a,dict(payload,peer=carol,proof=proof),expected=409)
raw('transfers/p2p',a,dict(payload,proof=proof),expected=409)
raw('money-requests',c,dict(payload,proof=proof),expected=409)
results=race(lambda i: raw('money-requests',a,dict(payload,proof=proof),expected=[200,409]))
assert sum('id' in row for row in results)==1
print('PASS   authorization binding, replay and concurrent consumption',flush=True)

for weak in ('123456','111111','123123','000000','12345','abc123',txpin):
    raw('auth/register',data=dict(fullName='Invalid',mpin=weak,transactionPin=txpin),expected=400)
raw('auth/login',data=dict(mobile=alice,password='legacy-password'),expected=400)
raw('pins/change',c,dict(type='MPIN',currentPin=mpin,newPin=txpin),expected=400)
changed='482917'
raw('pins/change',c,dict(type='MPIN',currentPin=mpin,newPin=changed))
raw('wallets/me/balance',c,expected=401)
raw('auth/login',data=dict(mobile=carol,mpin=mpin),expected=401)
c=raw('auth/login',data=dict(mobile=carol,mpin=changed))['token']
old=raw('authorizations/request',c,payload)
raw('pins/change',c,dict(type='TRANSACTION',currentPin=txpin,newPin='385926'))
c=raw('auth/login',data=dict(mobile=carol,mpin=changed))['token']
raw('money-requests',c,dict(payload,proof=dict(challengeId=old['id'],transactionPin='385926')),expected=409)
fresh=raw('authorizations/request',c,payload)
wrong=dict(payload,proof=dict(challengeId=fresh['id'],transactionPin=txpin))
with ThreadPoolExecutor(max_workers=5) as pool:
    errors=list(pool.map(lambda _:raw('money-requests',c,wrong,expected=[403,423]),range(5)))
assert sum('locked' in e['message'] for e in errors)==1
raw('money-requests',c,dict(payload,proof=dict(challengeId=fresh['id'],transactionPin='385926')),expected=423)
raw('auth/login',data=dict(mobile=carol,mpin=changed))
for i in range(5):
    raw('auth/login',data=dict(mobile=carol,mpin=mpin),expected=401 if i<4 else 423)
raw('auth/login',data=dict(mobile=carol,mpin=changed),expected=423)
print('PASS   distinct PINs, changes, session revocation and independent concurrent lockouts')

# Start this check separately so the database controls the actual deadline.
expiry=raw('authorizations/request',a,payload)
time.sleep(61)
raw('money-requests',a,dict(payload,proof=dict(challengeId=expiry['id'],transactionPin=txpin)),expected=409)
print('PASS   one-minute authorization expiry')
