"""Build offline simulator snapshots with Python 3.9+ and docker compose."""
import argparse
import json
import os
import subprocess
from datetime import datetime
from html import escape
from pathlib import Path
from tempfile import NamedTemporaryFile

ROOT = Path(__file__).resolve().parents[1]
# Restrict the export to the application's public schema. psql executes the
# SELECT generated for each table or view within one read-only DB snapshot.
EXPORT = r"""
SELECT format($query$
    SELECT json_build_object('name',%L,'kind',%L,'columns',%L::json,'count',count(*),
        'rows',coalesce(json_agg(row_to_json(t) ORDER BY t.%I),'[]'::json))
    FROM %I.%I t;
$query$, table_schema||'.'||table_name,table_type,
    json_agg(json_build_array(column_name,data_type) ORDER BY ordinal_position)::text,
    (array_agg(column_name ORDER BY ordinal_position))[1],table_schema,table_name)
FROM information_schema.columns JOIN information_schema.tables USING(table_schema,table_name)
WHERE table_schema='public' AND table_name NOT IN ('pin_import','pin_rate','payment_challenges') GROUP BY table_schema,table_name,table_type ORDER BY table_name
\gexec
SELECT json_build_object('name','Sequences','kind','METADATA',
    'columns','[["sequence","text"],["last_value","bigint"],["increment_by","bigint"]]'::json,
    'count',count(*),'rows',json_agg(json_build_object('sequence',schemaname||'.'||sequencename,
    'last_value',last_value,'increment_by',increment_by))) FROM pg_sequences
WHERE schemaname='public' HAVING count(*)>0;
"""


def query(db, sql):
    cmd = ['docker','compose','exec','-T','postgres','psql','-XqAt','-v','ON_ERROR_STOP=1',
           '-U',db,'-d',db]
    result = subprocess.check_output(cmd, text=True, cwd=ROOT, input=(
        'BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;\n'+sql+'\nCOMMIT;\n'))
    return [json.loads(row) for row in result.strip().split('\n')]


def cell(column, value):
    if value is None:
        return '<td><i>NULL</i></td>'
    text = escape(str(value))
    return f'<td>{text}</td>'


def panel(key, label, table):
    columns = table['columns']
    head = ''.join(f'<th>{escape(k)}<small>{escape(t)}</small></th>' for k,t in columns)
    rows = []
    for i, row in enumerate(table['rows'],1):
        values = ''.join(cell(k,row[k]) for k,_ in columns)
        rows.append(f'<tr><td>{i}</td>{values}</tr>')
    if len(rows) != table['count']:
        raise ValueError('Incomplete snapshot')
    return f"""
    <section data-key="{key}"><div class="tools"><h2>{label}</h2>
    <input type="search" placeholder="Filter rows by any visible value" aria-label="Filter {label}">
    <output>{len(rows)} rows</output></div>
    <article><table><thead><tr><th>#</th>{head}</tr></thead>
    <tbody>{''.join(rows)}</tbody></table></article></section>"""


def directory(databases):
    """Join the two snapshots locally without duplicating bank data in the wallet DB."""
    tables = {(db['name'], t['name']): t['rows'] for db in databases for t in db.get('tables',[])}
    accounts = {a['owner']:a for a in tables['bank','public.accounts']}
    profiles = {u['user_id']:u for u in tables['wallet','public.users']}
    rows = []
    for wallet in tables['wallet','public.wallet_summary']:
        user = profiles[wallet['user_id']]
        account = accounts.get(wallet['wallet_id'],{})
        rows.append(dict(full_name=user['full_name'], mobile=user['mobile_number'],
                         account_number=account.get('account_number'), email=user['email'],
                         handle=user['handle'], wallet_id=wallet['wallet_id']))
    return dict(name='customers', kind='DIRECTORY', rows=sorted(rows,key=lambda r:r['mobile']),
                count=len(rows), columns=[(c,'text' if c!='wallet_id' else 'uuid') for c in
                ('full_name','mobile','account_number','email','handle','wallet_id')])


def render(data):
    nav, panels, inventory = [], [], []
    count = records = 0
    customers = directory(data['databases'])
    nav.append(f'<h3>Combined snapshot</h3><nav><a href="#customers">Customers · {customers["count"]}</a></nav>')
    panels.append(panel('customers','Customer directory',customers))
    preferred = ['public.wallet_summary','public.users','public.wallets','public.wallet_balance']
    for db in data['databases']:
        name = escape(db['name'])
        tables = db.get('tables',[])
        status = 'Template' if db['template'] else 'Database'
        if not db['connect']:
            status += ' · connections disabled'
        inventory.append(f'<p><b>{name}</b> · {status}</p>')
        if not tables:
            continue
        nav.append(f'<h3>{name}</h3><nav>')
        tables.sort(key=lambda t: preferred.index(t['name']) if t['name'] in preferred else len(preferred))
        for table in tables:
            title = escape(table['name'].removeprefix('public.'))
            key = name+'-'+title
            label = title + (' (view)' if table['kind']=='VIEW' else '')
            nav.append(f'<a href="#{key}">{label} · {table["count"]}</a>')
            panels.append(panel(key,name+' / '+label,table))
            if table['kind']=='BASE TABLE':
                count += 1
                records += table['count']
        nav.append('</nav>')
    template = Path(__file__).with_name('explorer.html').read_text()
    summary = f"Captured {data['captured']} · {len(inventory)} databases · {count} tables · {records} stored rows"
    return (template.replace('{{inventory}}',summary).replace('{{databases}}',''.join(inventory))
            .replace('{{navigation}}',''.join(nav)).replace('{{tables}}',''.join(panels)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output',type=Path,default=ROOT/'.local'/'wallet-data')
    folder = parser.parse_args().output.resolve()
    os.umask(0o077)
    folder.mkdir(parents=True, exist_ok=True)
    databases = query('wallet',"""
        SELECT json_build_object('name',datname,'template',datistemplate,'connect',datallowconn)
        FROM pg_database ORDER BY datname='wallet' DESC, datname;
    """)
    for db in databases:
        if db['name'] in ('wallet','bank'):
            db['tables'] = query(db['name'],EXPORT)
            for table in db['tables']:
                for row in table['rows']:
                    for key in ('password_hash','mpin_hash','transaction_pin_hash'):
                        if key in row:
                            row[key]='[redacted]'
    data = dict(captured=datetime.now().astimezone().isoformat(timespec='seconds'),databases=databases)
    for name,content in [('explorer.html',render(data)),('snapshot.json',json.dumps(data,indent=2))]:
        with NamedTemporaryFile('w',dir=folder,delete=False,encoding='utf-8') as f:
            f.write(content)
        Path(f.name).replace(folder/name)
        print(folder/name)


if __name__ == '__main__':
    main()
