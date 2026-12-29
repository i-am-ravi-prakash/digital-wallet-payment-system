# Digital Wallet & Payment Processing System

Rupee is a digital wallet simulator for peer payments and bank transfers in Indian rupees. Two Java services built with Spring Boot manage the wallet and the simulated bank independently. All funds are fictional.

The central design challenge is keeping balances correct when customers retry payments, spend from the same wallet at the same time, or lose contact with the bank mid-transfer.

## What customers can do

- Send money by mobile number and confirm the recipient’s name before approving the payment.
- Request money from another customer. Funds move only when the payer accepts.
- Add money from a bank account or withdraw money to it.
- Check available funds and review weekly, monthly, quarterly or yearly transaction history.

Two phone simulators can run side by side, so the sender and recipient can see the same payment from their own accounts.

## How a withdrawal works

```mermaid
flowchart TD
    A["Customer approves a withdrawal"] --> B{"Enough available funds?"}
    B -->|No| C["Decline without moving money"]
    B -->|Yes| D["Reserve funds and record a pending withdrawal"]
    D --> E["Check bank status using the payment ID"]
    E -->|No record| F["Submit withdrawal with the same ID"]
    F --> G{"Bank outcome"}
    E -->|Existing transfer| G
    E -->|No response| H["Keep funds on hold"]
    G -->|Unknown| H
    H -->|Retry later| E
    G -->|Success| I["Debit the wallet and clear the hold"]
    G -->|Failure| J["Release the hold without a debit"]
```

### What if the bank accepts a ₹300 withdrawal but the response gets lost?

A customer starts with ₹1,000. The bank takes longer than expected to respond. The wallet shows ₹700 available while it checks the payment status.

| Outcome | Wallet balance | On hold | Available to spend |
| --- | ---: | ---: | ---: |
| Waiting for confirmation | ₹1,000 | ₹300 | ₹700 |
| Bank confirms success | ₹700 | ₹0 | ₹700 |
| Bank confirms failure | ₹1,000 | ₹0 | ₹1,000 |

A timeout leaves the withdrawal pending. If the bank stays unreachable, the hold remains until the outcome can be confirmed.

## How the system keeps balances consistent

- **Simultaneous transfers.** For a peer payment, the wallet locks both balance records in a consistent order. PostgreSQL commits the debit, credit and ledger entry together, or rolls them all back.
- **Repeated requests.** Each payment instruction carries a unique key. Retrying the same instruction returns the original payment ID. Reusing the key with different details is rejected.
- **Late bank responses.** A bank notification prompts a fresh status check. Only a pending payment can be finalized, so a duplicate response cannot debit the wallet again.
- **Delayed receipts.** The wallet records the receipt event alongside the payment result. A background process publishes it to Kafka. The consumer uses the payment ID to discard duplicates, so receipt delivery can catch up after an outage.

[Payment design and failure handling](docs/DESIGN.md) · [Wallet API](docs/API.md) · [PIN and payment approvals](docs/PINS.md)

For throughput, latency and receipt backlog measurements, see the [isolated load test and results](docs/LOAD-TEST.md).
