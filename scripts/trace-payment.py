"""Follow a wallet history ID through the current local log files."""
import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re

cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("reference", help="First eight characters or full payment or correlation UUID")
ref = cli.parse_args().reference.lower()
if not re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})?", ref):
    cli.error("Expected an eight-character prefix or full UUID")
root = Path(os.getenv("OBS_DIR", Path(__file__).resolve().parents[1] / ".local/observability"))
rows = []
for service in ("wallet-service", "financial-gateway-simulator"):
    path = root / service / "local/application.log"
    if not path.is_file():
        continue
    with path.open() as log:
        for line in log:
            try:
                row = json.loads(line)
                if row.get("correlationId"):
                    rows.append(row)
            except json.JSONDecodeError:
                continue  # The last line may still be in flight.
matches = {r["correlationId"] for r in rows if r.get("paymentId","").startswith(ref)
           or r["correlationId"].startswith(ref)}
if not matches:
    cli.error("No matching event in the current logs. Check the running checkout and log rotation.")
if len(matches) > 1:
    cli.error("Ambiguous reference. Use the full correlation UUID.")
journey = matches.pop()
print("Correlation ID", journey)
print("IST           Service                       Request   Event")
for row in sorted((r for r in rows if r["correlationId"] == journey), key=lambda r:r["timestamp"]):
    timestamp = datetime.fromisoformat(row["timestamp"].replace("Z","+00:00"))
    ist = timestamp.astimezone(timezone(timedelta(hours=5,minutes=30)))
    print(ist.strftime("%H:%M:%S.%f")[:-3], row["service"].ljust(29), row.get("requestId","-")[:8].ljust(9),
          row["message"], row.get("httpStatus",""), row.get("reason",""), row.get("paymentType",""))
