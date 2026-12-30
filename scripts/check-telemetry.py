"""Run a single ambiguous deposit in an explicitly isolated simulator and check its trace."""
import json
import os
import time
import uuid
from pathlib import Path
from urllib.request import Request, urlopen

port = int(os.environ["WALLET_PORT"])
if port == 8090 or os.environ.get("COMPOSE_PROJECT_NAME") != "walletobs":
    raise SystemExit("Use the isolated walletobs test project on a separate port")
root = Path(os.environ["OBS_DIR"])
trace = str(uuid.uuid4())
mpin, transaction = "073591", "846291"


def request(path, data=None, token=""):
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json",
               "Idempotency-Key": str(uuid.uuid4()), "X-Correlation-ID": trace}
    req = Request(f"http://127.0.0.1:{port}/api/v1/" + path,
                  None if data is None else json.dumps(data).encode(), headers)
    with urlopen(req, timeout=10) as res:
        assert res.headers["X-Correlation-ID"] == trace
        return json.load(res)


customer = request("auth/register", dict(fullName="Telemetry Probe", mpin=mpin, transactionPin=transaction))
token = customer["token"]
payment = dict(amount=100, fault="TIMEOUT")
challenge = request("authorizations/deposit", payment, token)
payment["proof"] = dict(challengeId=challenge["id"], transactionPin=transaction)
identifier = request("transfers/deposit", payment, token)["id"]
for _ in range(60):
    time.sleep(0.5)
    row = request("transactions/" + identifier, token=token)
    if row["state"] == "SUCCESS" and row["receipt"]:
        break
else:
    raise AssertionError("Payment did not settle")
assert request("wallets/me/balance", token=token)["total"] == 100
time.sleep(1)
events = set()
for service in ("wallet-service", "financial-gateway-simulator"):
    for line in (root / service / "local/application.log").read_text().splitlines():
        entry = json.loads(line)
        if entry.get("paymentId") == identifier:
            assert entry["correlationId"] == trace
            events.add(entry["message"].split()[0])
        if entry.get("correlationId") == trace:
            assert entry["service"] == service
            assert all(value not in entry["message"] for value in
                       (token, mpin, transaction, customer["mobile"], "Telemetry Probe"))
assert {"PAYMENT_SUBMITTED", "BANK_ACCEPTED", "BANK_RETRY", "PAYMENT_SUCCESS",
        "OUTBOX_SENT", "RECEIPT_SAVED"} <= events, events
print("PASS   timeout, settlement, Kafka receipt and correlated JSON logs")
