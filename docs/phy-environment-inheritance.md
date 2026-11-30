# PHY environment inheritance

Status: implemented on `feat/phy-environment-inheritance`. Motivation: in an application of several domains every
domain's PHY repeats the same environment: the store adapter, the quantum store, the quantum system and settlement
service, the coordinator, datasources, remote endpoints. The rules behind some of these repeats are implicit (a domain
with quantum updates needs a `quantum` binding, a domain owning quantum attributes needs a `quantumStore` binding), so
authors find them by trial and generators have to render them per domain.

## Mechanism

Environment-level PHY configuration is declared once in a `shared environment` and inherited by name:

```
// any .phy file of the project; the file still names a domain, as every PHY file does
domain Accounts;
phy {
    shared environment bank {
        repository records { adapter jdbcObjectRepository; config default = true; config table = "records"; ... }
        backend database { adapter localJdbc; at bankRecords; quantumStore ledger; repository records; ... }
        quantumStore ledger { adapter jdbcQuantum; config journalTable = "journal"; ... }
    }
}

// each domain's PHY, one line
domain Payments;
phy {
    environment testing inherits bank;                       // everything from bank
    environment qservice inherits bank {                     // bank plus an explicit override
        quantumStore ledger { adapter quantumService; config endpoint = "..."; }
    }
}
```

Grammar (App.g4): `environment NAME (inherits P1, P2, ...)? { phyItem* }`, `environment NAME inherits P ;` and
`shared environment NAME (inherits P1, ...)? { phyItem* }`. `shared` and `inherits` are contextual words.

One rule for every kind of environment configuration; quantum is one instance of it:

* An item is identified by its kind and name: `backend database`, `repository records`, `quantumStore ledger`,
  `remote billing`, `technical service trace`, `config table` (global config), `domainRoute customer`,
  `constants "en"`, `numeric X`, `blank Type`, `numeric rules`, `i18n resources`. Everything allowed in a PHY
  environment can be shared: quantum system and settlement service (the quantum store adapter and its config), the
  quantumStore assignment (`quantumStore` / `quantum` bindings in the backend), the coordinator and transaction
  engine (backend bindings `at`, `xa`, `tcc`, `saga` and their config), datasources and backends, remote
  endpoints and adapter defaults (timeouts, retries, auth config of `remote` items), interface hosts and domain
  routes, technical services.
* Shared environments are declared in any selected `.phy` file, once per name; they are not applied anywhere unless an
  environment inherits them. They are registered before any file is applied, so file names and sort order do not matter.
* Inheritance is explicit: nothing is inherited unless the environment says `inherits`. An environment is selected
  as before (`spp.environment`); a shared environment is never selected itself.

## Precedence (deterministic)

The effective items of an environment are, in order:

1. the items of each parent, in the order the parents are listed (a parent's own parents first, recursively);
2. an item the environment declares itself with the same key replaces the inherited item at the inherited
   position (an override is visible: the key is written in the inheriting environment). Items are replaced as a whole,
   not merged key by key: restate the complete item;
3. the environment's other items, in source order.

An environment that inherits nothing is processed exactly as before.

## Validation (compile errors)

* Unknown parent: `environment testing inherits unknown shared environment x`.
* Two parents define the same key: `Conflicting inherited PHY item backend database in environment testing: defined by
  shared environment a (a.phy:3) and shared environment b (b.phy:9); declare backend database in environment testing to
  choose`. Declaring the key in the inheriting environment is the explicit resolution; nothing else resolves a conflict.
  The same item reached through two paths (a diamond) is not a conflict.
* Cycle: `Shared environment inheritance cycle: a -> b -> a`.
* Duplicate shared environment name: both files and lines are named.
* Environments do not nest inside shared or inheriting environments.
* All existing PHY validation runs on the effective items exactly as it did on written-out items.

## Effect on generated output

The inherited items are applied through the same handlers as written items, in the order above. The generated
`physical.properties` (and everything downstream) of an inheriting environment is therefore identical to the one of the
written-out per-domain form, except the `physicalSourceFiles` line, which lists the extra shared file. An environment that does
not use `inherits` generates byte-identical output to before. Build generators (for example the BIAN phase 3 application
generator) no longer render the repeated environment per domain.

## APP technical defaults (design; not implemented in this change)

The same repetition exists on the APP side: a `transactions { default ... resource r; }` policy and
`quantum resource(...)` rules per domain and per service (finding G-R8: flow-local wiring is not reusable without
text rewriting). The application already owns part of this per environment (`application A { environment E {
transactions {...} quantum {...} } }`, which the planner pushes to every deployed domain). A clean extension keeps the
same rule: an `application` level `defaults` item with the technical declarations (default transaction policy and resource,
default quantum resource of a service kind) that every deployed domain inherits unless it declares its own, a domain
declaration overriding explicitly, and two defaults for the same key an error naming both. It is not implemented here
because `transactions` in a domain switches on source-plan generation and per-service resource resolution at parse
time (`RuleBlock.hasTransactionPolicy`), so inheriting it needs the application declarations resolved before any domain's
scope is processed; that is a separate change. Business declarations (tables, scope, plays, blank policies tied to
entities) always stay per domain.
