"""Read-only validation of monitoring. No credentials or log payloads are printed."""
import base64
import json
import os
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

grafana = "http://127.0.0.1:" + str(int(os.getenv("GRAFANA_PORT","13000")))
prom = "http://127.0.0.1:" + str(int(os.getenv("PROMETHEUS_PORT","19090")))
password = os.getenv("GRAFANA_PASSWORD") or Path(".local/grafana-password").read_text().strip()


def get(path):
    headers = {"Authorization": "Basic " + base64.b64encode(("admin:"+password).encode()).decode()}
    with urlopen(Request(grafana+"/api/"+path, headers=headers), timeout=5) as response:
        return json.load(response)


def query(expr):
    with urlopen(prom+"/api/v1/query?"+urlencode({"query":expr}), timeout=5) as response:
        return json.load(response)["data"]["result"]


for _ in range(30):
    targets = query('up{job="wallet"}')
    if len(targets)==2 and all(t["value"][1]=="1" for t in targets):
        break
    time.sleep(2)
else:
    raise RuntimeError("Missing scrape target")
assert query('payment_events_total{event="PAYMENT_SUCCESS"}')
assert query('wallet_bank_pending')
types = query('wallet_payments_total{service="wallet-service"}')
assert {(s["metric"]["type"], s["metric"]["outcome"]) for s in types} == {
    (kind,result) for kind in ("P2P","DEPOSIT","WITHDRAWAL") for result in ("SUCCESS","FAILED")}
assert query('hikaricp_connections_max')
for dashboard in ("payments","runtime","pools","delivery"):
    panels = get("dashboards/uid/wallet-"+dashboard)["dashboard"]["panels"]
    assert len(panels)==(5 if dashboard=="payments" else 4)
    if dashboard=="payments":
        assert any("wallet_payments_total" in p["targets"][0]["expr"] for p in panels)
    for panel in panels:
        query(panel["targets"][0]["expr"])
print("PASS   both services, business and pool metrics, 17 Grafana panel queries")
if os.getenv("CHECK_ALERTS")=="1":
    groups = get("prometheus/grafana/api/v1/rules")["data"]["groups"]
    rules = [r for g in groups if g["name"]=="wallet" for r in g["rules"]]
    assert len(rules)==5 and all(r["health"]=="ok" for r in rules)
    assert get("v1/provisioning/policies")["receiver"]=="incident-context"
    print("PASS   five alert evaluations and webhook route")
