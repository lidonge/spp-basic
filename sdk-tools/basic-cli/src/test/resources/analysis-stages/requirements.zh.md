# 需求视图

## 业务域 `walletdemo`

### 场景

| 场景 | 完成结果 |
| --- | --- |
| `postTopUp` | The wallet is credited and a top-up receipt is recorded. |
| `inspectWallet` | The wallet can be identified. |

### 量子位台账

| 字段 | 类型 | 边界 | 对方仓位 / 去向 | 真实 / 虚拟 |
| --- | --- | --- | --- | --- |
| `Funding.cash` | `long` | [0, null] | Wallet.balance, `→ Wallet.balance` | 虚拟 |
| `Wallet.balance` | `long` | [0, null] | Funding.cash, `← Funding.cash` | 真实 |

### `postTopUp`

#### 参与者与角色

| 参与者 | 类型 | 类别 | 声明扮演者 / 来源 |
| --- | --- | --- | --- |
| `funding` | `Funding` | 实体 | — |
| `wallet` | `Wallet` | 实体 | — |
| `receipt` | `Receipt` | 实体 | — |
| `topUp` | `TopUp` | 契约 | — |

#### 流程

- 查询 · `findWallet`
- 校验 · `validateTopUp`
- 计算 · `prepareReceipt`
- 事务
    - 量子更新 · `moveTopUp bounds { funding.cash: [0, null]; wallet.balance: [0, null]; }`
- 留痕 · `insertReceipt`

#### 转账明细

| 服务 | 转出 | 转入 | 金额 | 调用边界 |
| --- | --- | --- | --- | --- |
| `moveTopUp` | `funding.cash` | `wallet.balance` | `topUp.amount` | `funding.cash: [0, null]`, `wallet.balance: [0, null]` |

### `inspectWallet`

#### 参与者与角色

| 参与者 | 类型 | 类别 | 声明扮演者 / 来源 |
| --- | --- | --- | --- |
| `walletView` | `WalletView` | 角色 | `Wallet` |

#### 流程

- 校验 · `identify(walletView)`

#### 转账明细

| 服务 | 转出 | 转入 | 金额 | 调用边界 |
| --- | --- | --- | --- | --- |

### 待办事项

- `validateTopUp` (校验)
- `prepareReceipt` (计算)

### 来源引文

- `wallet.spp:3` · Wallet requirements §3
- `wallet.spp:33` · Wallet requirements §4
- `wallet.spp:41` · Wallet requirements §1 \| Top-up result
- `wallet.spp:54` · Wallet requirements §2
