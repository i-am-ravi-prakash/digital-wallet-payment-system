"""Seed the local simulator using the same BCrypt registration path as the UI."""
import csv
import itertools
import json
import os
import random
import secrets
import subprocess
import time
from urllib.error import HTTPError
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.request import Request, urlopen
from uuid import UUID

ROOT = Path(__file__).resolve().parents[1]
PRIVATE = ROOT / '.local'
FIRST = """Aarav Aditi Advait Akash Ananya Anjali Arjun Asha Bhavna Chaitanya Deepak
Devika Dhruv Divya Farah Gaurav Harini Isha Kabir Kavya Kiran Lakshmi Madhav Meera
Mohit Nandini Neha Nikhil Nisha Omkar Pallavi Pooja Pranav Priya Radhika Rajesh
Rohan Rohit Saanvi Sakshi Sameer Sanjana Shreya Sneha Suraj Tara Varun Vikram
Yash Zoya""".split()
LAST = """Agarwal Banerjee Bhat Bose Chandra Chauhan Das Desai Gupta Iyer Jain Joshi
Kapoor Khan Kulkarni Kumar Malhotra Menon Mehta Mishra Mukherjee Nair Patel Patil
Pillai Rao Reddy Sharma Shah Singh Verma Yadav""".split()
LEGACY = {
    'ravi': ['Ravi Prakash', 'Ravi Menon'],
    'amit': ['Amit Kumar', 'Amit Joshi'],
    'alice': ['Anika Desai', 'Aarti Rao', 'Avni Kapoor', 'Akshara Das', 'Anusha Reddy'],
    'bruno': ['Bharat Singh', 'Bhavesh Patel', 'Bimal Roy', 'Bhuvan Shah', 'Brijesh Verma'],
    'carol': ['Charu Sharma', 'Chitra Nair', 'Chandni Mehta', 'Chetna Jain', 'Charvi Iyer'],
}


def sql(db, statement):
    return subprocess.check_output(
        ['docker','compose','exec','-T','postgres','psql','-XqAt','-v','ON_ERROR_STOP=1',
         '-U', db, '-d', db], input=statement, cwd=ROOT, text=True).splitlines()


def backfill():
    rows = sql('wallet', """SELECT user_id,handle FROM users
           WHERE created_at IS NULL AND (full_name IS NULL OR email IS NULL)
           ORDER BY mobile_number""")
    if not rows:
        return
    taken = set(sql('wallet', 'SELECT full_name FROM users WHERE full_name IS NOT NULL'))
    values = []
    for row in rows:
        uid, handle = row.split('|')
        choices = next((names for prefix,names in LEGACY.items() if handle.startswith(prefix)), [])
        name = next((n for n in choices if n not in taken), None)
        if not name:
            name = next(f'{a} {b}' for a,b in itertools.product(FIRST,LAST)
                        if f'{a} {b}' not in taken)
        taken.add(name)
        email = name.lower().replace(' ', '.') + '.' + uid[:8] + '@example.com'
        values.append(f'{UUID(uid)}\t{name}\t{email}')
    sql('wallet', """BEGIN;
        CREATE TEMP TABLE profiles(id uuid, name text, email text) ON COMMIT DROP;
        COPY profiles FROM STDIN;
""" + '\n'.join(values) + """
\\.
        UPDATE users u SET full_name=coalesce(u.full_name,p.name), email=coalesce(u.email,p.email)
        FROM profiles p WHERE u.user_id=p.id;
        COMMIT;""")
    print('Filled missing legacy profile fields:', len(rows), flush=True)


def generate_pin():
    while True:
        pin=str(100000+secrets.randbelow(900000))
        if len(set(pin))==6 and pin not in '012345678901234' and pin not in '987654321098765' and pin not in ('123654','159753','147258'):
            return pin


def profiles():
    # Write credentials before sending any requests so an interrupted run can resume.
    file = PRIVATE / 'seed-pins.csv'
    if not file.exists():
        names = list(itertools.product(FIRST,LAST))
        random.Random(1701).shuffle(names)
        with file.open('x',newline='') as f:
            writer = csv.writer(f)
            writer.writerow(['fullName','email','mpin','transactionPin'])
            for i,(first,last) in enumerate(names[:1000],1):
                mpin, tx = generate_pin(), generate_pin()
                while tx==mpin:
                    tx=generate_pin()
                writer.writerow([first+' '+last,
                                 f'{first.lower()}.{last.lower()}.{i}@example.com',
                                 mpin,tx])
    with file.open() as f:
        result = list(csv.DictReader(f))
    if len({r['email'] for r in result}) != 1000 or len(result)!=1000:
        raise ValueError('Incomplete local login file')
    return result


def register(profile):
    req = Request('http://127.0.0.1:8090/api/v1/auth/register',
                  json.dumps({k: profile[k] for k in ('email','mpin','transactionPin','fullName')}).encode(), {'Content-Type':'application/json'})
    for attempt in range(3):
        try:
            with urlopen(req,timeout=30) as response:
                if json.load(response)['fullName'] != profile['fullName']:
                    raise ValueError('Unexpected name')
            return
        except HTTPError as e:
            if e.code != 429 or attempt==2:
                raise
            time.sleep(61)


def provision():
    owners = sql('wallet','SELECT wallet_id FROM wallets ORDER BY wallet_id')
    sql('bank', """BEGIN;
        CREATE TEMP TABLE owners(id uuid PRIMARY KEY) ON COMMIT DROP;
        COPY owners FROM STDIN;
""" + '\n'.join(str(UUID(owner)) for owner in owners) + """
\\.
        INSERT INTO accounts(owner)
        SELECT id FROM owners WHERE NOT EXISTS (SELECT FROM accounts WHERE owner=id)
        ORDER BY id ON CONFLICT(owner) DO NOTHING;
        COMMIT;""")
    bank = dict(row.split('|') for row in sql('bank','SELECT owner,account_number FROM accounts'))
    if not set(owners).issubset(bank) or len(set(bank.values())) != len(bank):
        raise ValueError('Missing or duplicate bank mapping')
    return bank


def seeded_mobiles():
    entries = sql('wallet', """
        SELECT email,mobile_number FROM users
        WHERE email ~ '^[a-z]+[.][a-z]+[.][0-9]+@example[.]com$'""")
    result = dict(row.split('|') for row in entries)
    if len(result) != len(entries):
        raise ValueError('Ambiguous seed email')
    return result


def export_logins(people):
    mobiles = seeded_mobiles()
    with (PRIVATE/'mobile-pins.csv').open('w',newline='') as f:
        writer = csv.writer(f)
        writer.writerow(['fullName','mobile','mpin','transactionPin'])
        for p in people:
            writer.writerow([p['fullName'],mobiles[p['email']],p['mpin'],p['transactionPin']])


def main():
    os.umask(0o077)
    PRIVATE.mkdir(exist_ok=True)
    existing = seeded_mobiles()
    if existing and not (PRIVATE/'seed-pins.csv').exists():
        if (PRIVATE/'pin-upgrade'/'wallet-pins.csv').exists() and len(existing)>=1000:
            print('Already migrated. Use .local/pin-upgrade/wallet-pins.csv')
            provision()
            return
        raise ValueError('Restore the matching .local/seed-pins.csv before resuming')
    sql('bank','SELECT account_number FROM accounts LIMIT 0')
    people = profiles()
    backfill()
    new = [p for p in people if p['email'] not in existing]
    with ThreadPoolExecutor(max_workers=2) as pool:
        for i,_ in enumerate(pool.map(register,new),1):
            if i%100==0:
                print('Registered',i,'of',len(new),flush=True)
    export_logins(people)
    bank = provision()
    print('Verified bank accounts:',len(bank))


if __name__ == '__main__':
    main()
