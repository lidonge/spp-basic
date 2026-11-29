# Quantum order

Requirement QO-1. A `quantum order` service trades one asset for another through an
order engine. It is the Basic implementation of the trading syntax of design
OPEX2SPP V0.8, chapter 14 (decisions D-027 and A-001 to A-008). The `->` transfer keeps
its meaning, same-asset and conserving; the new arrow `=>` states an intent that the
engine expands into same-asset transfers.

## Grammar

```
OrderService = "quantum" "order" Name "(" ParamTypes ")" "{" OrderStmt "}" ;
PlaceStmt    = Endpoint "=>" Endpoint "on" Market ("limit" | "market") "{" { Clause ";" } "}" ;
CancelStmt   = "cancel" "on" Market "{" "order" ":" Expr ";" "owner" ":" Expr ";" "result" ":" Participant ";" "}" ;
Clause       = "quantity" ":" Expr | "budget" ":" Expr | "price" ":" Expr
             | "tif" ":" ( Expr | "gtc" | "ioc" ) | "makerRate" ":" Expr | "takerRate" ":" Expr
             | "result" ":" Participant ;
```

`limit`, `market`, `cancel` and `on` are contextual: they are keywords only inside the
statement. A participant is written by short name (`pay.balance`) or by type name
(`PayPosition.balance`); the compiler resolves a type name to the parameter of that type.

| Kind | Required clauses | Optional |
| --- | --- | --- |
| `limit` | `quantity`, `price`, `tif`, `makerRate`, `takerRate`, `result` | |
| `market` | `takerRate`, `result`, and at least one of `quantity` and `budget` | `quantity`, `budget` |
| `cancel` | `order`, `owner`, `result` | |

* The direction is derived from the asset of the pay position (the engine sees the asset
  code of both positions and the payment and commodity asset of the market). The request
  has no side field.
* A `market` order is always immediate-or-cancel, so it has no `tif`, `price` or
  `makerRate`. The compiler requires `quantity` or `budget`; the engine requires exactly
  one of them to have a value (`ORDER_SIZE_EXCLUSIVE`). One service therefore serves a
  buy by amount and a trade by quantity.
* `tif` is the literal `gtc` or `ioc`, or an enum value whose enum has the members `GTC`
  and `IOC`. Other members (`FOK`, post-only) compile and are refused at run time.
* `result` names a participant of the service that the engine fills in place in the same
  transaction. It has the fixed slots `orderId` (String), `status` (an enum with the
  members `NEW`, `PARTIALLY_FILLED`, `FILLED`, `CANCELED`, `REJECTED`), `remaining` (number)
  and `fills` (a collection of a participant with `price`, `quantity`, `amount`, `fee`
  and `feeAsset`).
* One `transaction` block contains at most one order call. The order id is the id of the
  source transaction, and the idempotency key of the command is derived from it.

## Bounds

The pay endpoint is a debited position. The scenario call site must write a bounds entry
for it, `bounds { pay.balance: [-contract.creditLine, null]; }`, or `[null, null]` for no
limit. This is the explicit-debit-bounds rule of `SPP_QUANTUM_BOUND_REQUIRED`
([quantum transfer](quantum-transfer.md)); for an order the diagnostic is
`SPP_ORDER_SCENARIO_BOUNDS`. A bound endpoint may be any numeric expression over
participant facts, including a unary minus. The receive endpoint is only credited and the
cancel has no endpoints, so neither needs a bound. The bound limits the worst-case debit:
a limit buy debits at most `price * quantity`, a limit sell `quantity`, a market buy by
budget at most the budget; after the debit the balance may not fall below the minimum.

## APP binding

```app
markets exchangeMarkets for Market {
    key symbol;
    payment paymentAsset;  commodity commodityAsset;
    priceTick priceTick;   quantityTick quantityTick;
    position Position(account) balance owner trader asset asset;
    feeAccount FeeAccount(asset) balance;
}
scope { local {
    order resource(tradingUnits) placeLimit;
    order resource(tradingUnits) placeMarket;
    order resource(tradingUnits) cancelResting;
} }
```

`markets name for Market { ... }` maps names only: which fact of the market participant is
the key, the payment and commodity asset code, and the two ticks, and which entity is the
account position (its key fact, its quantum fact, and the facts that hold the owner and
the asset code). The values stay facts of the S++ participants. The optional `feeAccount`
documents the platform fee account that the engine owns; it is not read by the generated
code. `order resource(unit) service;` binds one service to the unit of the engine, one
declaration per service, like every scope item. The unit is the transaction resource id
of the service (mode QUANTUM). A missing binding is `APP_MARKET_BINDING_MISSING`.

## Runtime port

A generated order service builds an `OrderCommand` and sends it to the port installed for
its unit, `QuantumOrderPorts.install("tradingUnits", port)`.

```java
public interface QuantumOrderPort {
    OrderResult submit(OrderCommand command);        // throws OrderRejectedException
    default void commit(String key) { }              // the source transaction committed
    default void rollback(String key) { }            // it rolled back after a successful submit
}
```

`OrderCommand` is `Limit{unit, key, space, pay, receive, payBound, qty, price, tif,
makerRate, takerRate}`, `Market{..., budget, qty, takerRate}` or `Cancel{unit, key, space,
orderId, principal}`. `space` carries the market key, both asset codes and both ticks;
`pay` and `receive` carry the position key, the owner and the asset; `payBound` is the
interval from the call site; `key` is `transactionId:unit`. The command names follow the
engine commands of design section 14.8. `OrderResult` carries `orderId`, `status`,
`remaining` and `fills`; the service copies them into the result participant. A rejection
is an `OrderRejectedException` with one of the fixed codes `ORDER_ASSET_MISMATCH`,
`ORDER_ENDPOINT_MISSING`, `ORDER_TICK_REJECTED`, `ORDER_SIZE_EXCLUSIVE`,
`ORDER_TIF_UNSUPPORTED`, `ORDER_RATE_INVALID`, `ORDER_BUDGET_REQUIRES_BUY`,
`ORDER_NOT_FOUND`, `ORDER_NOT_OPEN` or `QUANTUM_BOUND_REJECTED`; the transaction rolls back
and no result is produced. The service enlists a `QuantumOrderParticipant`, which calls
`commit` or `rollback` with the end of the transaction.

`InMemoryQuantumOrderPort` is the reference engine for tests and examples: price-time
priority, maker-price settlement, GTC and IOC, market orders by budget or quantity, cancel,
self-trade prevention that cancels the newest order, fees on the received asset rounded up
at the settlement precision, and exact rollback. It keeps its own balances (`open`); a real
engine shares the quantum store. A production adapter maps `submit` to the Limit, Market
and Cancel commands of the QService order interface and the two completions to the commit
or abort of the same QService transaction.

## Choosing the engine in the PHY

The port is a PHY decision; the S++ and APP sources do not change. A backend that binds the
quantum unit selects it with `config orderPort`:

```phy
backend tradingCore {
    adapter localJdbc;
    quantum tradingUnits;
    config orderPort = "memory";          // the reference engine
    ...
}
```

`memory` installs `InMemoryQuantumOrderPort`. Any other value is the class name of a
`QuantumOrderPortFactory` (public constructor without arguments), which receives the unit
and every `config` entry of the backend and returns the port. `GeneratedApplicationDeployment`
installs the configured ports when it loads the PHY catalog, so no code installs a port by
hand. The QService order engine is selected the same way
(`config orderPort = "com.servpp.integration.oqe.OqeOrderPortFactory"`,
`config orderPortCluster = "opex"`); its adapter belongs to the QService repository, which
depends on the Basic runtime and not the other way round.

## Golden scenarios

`OpexGoldenDriver` (appframe test jar, package `...quantum.order.golden`) drives the OPEX
trading domain through its generated services: the design sweep with the platform fees,
IOC remainders, FIFO at one price, the buyer as maker, the fee example, cancels and their
rejections, bounds and the credit line, budget and quantity market orders, self-trade
prevention, and a transaction refused after its order was accepted. It records what a
caller sees (tickets, rejections, every position, fees, conservation totals) as a
transcript in which order ids are numbered by first appearance. The expected text is the
resource `opex-golden/transcript.txt`; `OpexGoldenRuntimeTest` reproduces it on the in-memory
port, and every other engine behind the same sources must reproduce it byte for byte.

## Diagnostics

| Code | Condition |
| --- | --- |
| `SPP_ORDER_STATEMENT_PLACE` | An order statement outside a `quantum order`, a body that is not one statement, or an `on` market that is not a parameter |
| `SPP_ORDER_ENDPOINT` | An endpoint that is not a scalar numeric quantum fact of a parameter, or both endpoints the same participant or type |
| `SPP_ORDER_CLAUSE_MISSING`, `SPP_ORDER_CLAUSE_UNKNOWN` | A required clause is absent; a clause the kind does not have, or a repeated clause |
| `SPP_ORDER_CLAUSE_EXCLUSIVE` | A `market` order with neither `quantity` nor `budget` |
| `SPP_ORDER_CLAUSE_TYPE`, `SPP_ORDER_TIF_LITERAL` | A clause of the wrong type; a `tif` literal other than `gtc` or `ioc` |
| `SPP_ORDER_RESULT_SLOT` | The result participant lacks a fixed slot |
| `SPP_ORDER_SCENARIO_BOUNDS` | The call site has no bound for the pay endpoint |
| `SPP_ORDER_SINGLE_PER_TRANSACTION` | Two order calls in one transaction block |
| `APP_MARKET_BINDING_MISSING` | The market has no `markets` binding, a binding item is missing or names an absent fact, or the service has no `order resource` |

Each code has a page: `spp-basic explain <code>`.

## Example

`generator/src/test/resources/opex-trading` holds the trading domain of design section 14.9
(`opex.spp`, `opex.app`, `opex.phy`). `OpexTradingRuntimeTest` generates it, compiles it and
runs the scenarios on H2 against `InMemoryQuantumOrderPort`: deposits and withdrawals through
ordinary quantum updates, limit and market orders, a fill with fees, partial fills, cancel,
bound rejections with and without a credit line, runtime rejections, and self-trade
prevention.
