# Top-down modelling with staged checks

Start with the business outcomes and expand the S++ sources in four layers.
Run `spp-basic check --stage <stage> --source <dir>` after each layer.

| Stage | What to write | What the check requires |
| --- | --- | --- |
| `scenarios` | A domain and scenario names such as `Scenario postTopUp() { }`. Describe each completion result in its doc comment. | At least one scenario. Empty bodies and parameter lists are accepted. |
| `model` | Entities, roles, `take` mappings, contracts and typed quantum fields. Leave ordinary facts that the model does not yet need for later. | Each domain with scenarios has participant declarations. |
| `flow` | Scenario parameters, calls and transaction boundaries. Write the quantum updates and their call bounds. Add the ordinary facts needed by the flow and leave unfinished atomic services empty. | Each scenario has a call and each declared quantum update contains a transfer. |
| `full` | Fill in the check and calculate bodies and complete the ordinary facts. Provide deployment mappings in APP and PHY. | The standard compiler and deployment validation used by `spp-basic check`. |

The first three stages read `.spp` and `.enum` sources. They run the usual S++
language checks on the code you have written, including service calls, quantum
assignments, debit bounds, and calculation order and reads around transfers.
APP/PHY bindings are checked at `full`, the default stage. Early checks and
`req` emit `SPP_READ_KEYS_DEFERRED` for `find ... by ...` because its key
source mappings depend on APP. Earlier stages also
accept work from subsequent layers. The progress summary lists defined scenarios,
scenarios with flow, quantum updates with transfers, implemented and empty
atomic services, and the presence of source citations. With `--format json`,
diagnostics remain JSON Lines on standard output and progress goes to standard error.

## Generate the requirements view

```sh
spp-basic req --source src/main/spp --lang en --out requirements.md
spp-basic req --source src/main/spp --lang zh --out requirements.zh.md
```

The language flag selects report headings and labels. Names, expressions, and
doc-comment text come directly from the source. The Markdown lists scenario
outcomes, participants and their declared players, the quantum ledger, ordered
scenario calls and transaction boundaries, a transfer table, empty service
bodies, and source citations with relative file and line locations. An ordinary
update after a transaction is shown as a record step. Bodyless queries appear
as open S++ implementations and can be supplied through APP.

Use adjacent `/** ... */` doc comments to record outcomes and source citations.
Use the prose before the tags or an `@result` line for the scenario completion result.
Use one `@source` line per citation on any declaration or rule.

```spp
/**
 * The wallet is credited and a receipt is recorded.
 * @source Wallet requirements §1
 */
Scenario postTopUp() { }
```

On a quantum field, use `@bounds` for the business interval, `@counterparty` for
the other position or destination, and `@position real` or `@position virtual` for
the nature of the position. These comments describe the model and have no runtime
effect. The ledger also includes bounds and counterpart positions it can resolve
from S++ calls and transfers. A dash marks information the report could not find.

```spp
Entity Wallet {
    /**
     * @bounds [0, null]
     * @counterparty Funding.cash
     * @position real
     * @source Wallet requirements §3
     */
    quantum long balance;
}
```
