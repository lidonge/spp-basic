# Requirements

## Domain `walletdemo`

### Scenarios

| Scenario | Completion result |
| --- | --- |
| `postTopUp` | The wallet is credited and a top-up receipt is recorded. |
| `inspectWallet` | The wallet can be identified. |

### Quantum ledger

| Field | Type | Bounds | Counter-position / destination | Real / virtual |
| --- | --- | --- | --- | --- |
| `Funding.cash` | `long` | [0, null] | Wallet.balance, `→ Wallet.balance` | Virtual |
| `Wallet.balance` | `long` | [0, null] | Funding.cash, `← Funding.cash` | Real |

### `postTopUp`

#### Participants and roles

| Participant | Type | Kind | Declared players / source |
| --- | --- | --- | --- |
| `funding` | `Funding` | Entity | — |
| `wallet` | `Wallet` | Entity | — |
| `receipt` | `Receipt` | Entity | — |
| `topUp` | `TopUp` | Contract | — |

#### Flow

- Query · `findWallet`
- Check · `validateTopUp`
- Calculate · `prepareReceipt`
- Transaction
    - Quantum update · `moveTopUp bounds { funding.cash: [0, null]; wallet.balance: [0, null]; }`
- Record · `insertReceipt`

#### Transfers

| Service | From | To | Amount | Call bounds |
| --- | --- | --- | --- | --- |
| `moveTopUp` | `funding.cash` | `wallet.balance` | `topUp.amount` | `funding.cash: [0, null]`, `wallet.balance: [0, null]` |

### `inspectWallet`

#### Participants and roles

| Participant | Type | Kind | Declared players / source |
| --- | --- | --- | --- |
| `walletView` | `WalletView` | Role | `Wallet` |

#### Flow

- Check · `identify(walletView)`

#### Transfers

| Service | From | To | Amount | Call bounds |
| --- | --- | --- | --- | --- |

### Open items

- `validateTopUp` (Check)
- `prepareReceipt` (Calculate)

### Source citations

- `wallet.spp:3` · Wallet requirements §3
- `wallet.spp:33` · Wallet requirements §4
- `wallet.spp:41` · Wallet requirements §1 \| Top-up result
- `wallet.spp:54` · Wallet requirements §2
