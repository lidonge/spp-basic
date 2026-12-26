# APP interface adapters

Interface technology belongs to APP and PHY, never to SPP. A front-end scenario is business behavior; its HTTP verb,
path, query parameters, wire names and nesting, and the HTTP status of a business rejection are deployment choices.
This page describes the declarations the basic SDK reads for that, the runtime that serves them, the adapter that
calls other REST services, and the design (not yet built) for publishing events.

## Intercepting a scenario entry

Bind a scenario by name using the same APP and PHY declarations as a service.

```
technical services { receipt; }
intercept receive { before: receipt; after: receipt; failure: receipt; }
```

The PHY `technical service receipt` declaration names a Java implementation of
[TechnicalService](../appframe/src/main/java/com/servpp/service/technical/TechnicalService.java).
Native Java and Spring MyBatis run the declared phases through the same
[technical service contract](../EXTENSION-CONTRACTS.md#ext-1-technical-service-lifecycle).
The entry exposes detached request facts through `call().argumentFacts()`. A
before hook can let the scenario run or use `complete(response, businessResult)`
to skip its body and return a stored response or a business refusal. Supply the
response type used by the generated entry on that target.

After receives normal and business-rejected outcomes, including a short circuit.
Failure receives the original unhandled exception after the scenario's transaction
processing. Before runs ahead of scenario checks, local order-key claims, and
source transactions. After observes any independently committed stage through
`call().hasCommittedStage()`. An enclosing transaction can still be open.

TypeScript/Nest reports custom scenario interception as pending at compile time.
See the [Spring support table](design/emit-spring-mybatis.md#app-technical-interception).

## Serving a scenario over HTTP

### Declarations (APP annotations)

```
@parameter(path="{id}/Deposit/Initiate", method="POST")
@payload(request  = "order.facilityId=path.id, order.movementId=generate.uuid, order.amount=body.Deposit.Amount, order.days=query.days",
         response = "Reference=deposit.depositId, Deposit.Amount=deposit.amount, Deposit.Status=deposit.state")
{ initiateDeposit; }

@rejectionStatus(FACILITY_NOT_FOUND="404", FACILITY_NOT_ACTIVE="409", fallback="400") { }
```

`@parameter(path, method, tag)`

* The optional `tag` key overrides the domain name in OpenAPI. For example,
  `@parameter(tag="Deposits") { initiateDeposit; }` changes the group without
  changing the verb, path, payload or service name. A blank tag uses the domain.
  This applies to native YAML, Spring springdoc and Nest JSON.

* `method` is GET, POST, PUT, PATCH or DELETE. Native scenarios default to PUT.
  Spring and Nest derive [resource routes](design/emit-spring-mybatis.md#phase-1i-resource-http-endpoints)
  unless APP supplies the route. A custom `@payload` request with a path defaults to PUT.
* GET and DELETE operations carry no request body in the generated OpenAPI.

`@payload(request, response)` (optional, per scenario)

* A request entry is `participant.field=source`. The target is a field of a scenario participant. The source is
  `path.NAME` (a `{NAME}` placeholder of the path), `query.NAME` (a query parameter, declared in the OpenAPI as an
  optional query parameter), `body.A.B` (nested wire name in the JSON body) or `generate.uuid` (a server generated
  reference, for Initiate operations).
* A participant is addressed by its short name, or by its type name when it has none (`DepositInstruction.amount`);
  the runtime resolves both to the same request property.
* A response entry is `wire.name=participant.field`. A dotted wire name produces a nested object. Absent or null
  values are omitted. The generated HTTP operation reads the declared result fields and any facts used to format
  their values.
* Without `@payload` the JSON body is bound directly to the request participants and the whole request object is
  returned (the generated model names).
* Names are checked at compile time: unknown participants and fields, a path placeholder that no entry maps, a body
  source on GET or DELETE, and unknown source kinds are errors.

Several operation blocks on one scenario

* A scenario may be listed in more than one `@parameter`/`@payload` block. Each block is its own operation with its
  own path, method, tag and request/response projection, so one behaviour can be served under several resources:

  ```
  @parameter(path="CreditCard/{cardId}/IssuedDevice/{deviceId}/Retrieve", method="GET", tag="CreditCard")
  @payload(request="Card.accountId=path.cardId, Card.cardNumber=path.deviceId", response="IssuedDeviceReference=Card.cardNumber")
  { viewCard; }
  @parameter(path="IssuedDeviceAdministration/{adminId}/Retrieve", method="GET", tag="IssuedDeviceAdministration")
  @payload(request="Card.cardNumber=path.adminId", response="IssuedDeviceAllocation.IssuedDeviceReference=Card.cardNumber")
  { viewCard; }
  ```

* The first block is the scenario's primary operation: it keeps the scenario name as operation id and handler name,
  and its response projection is the one applied to in-process replies and `.spptest` replies. A further block gets the
  operation id and handler `<scenario>_2`, `<scenario>_3`, ... (native YAML marks it with `x-spp-scenario`).
* Two blocks of one scenario that resolve to the same method and path (placeholder names do not matter) are a compile
  error. A block that declares only a `tag` is grouping, not an operation.
* Spring and Nest emit a further block as a projected route, so it needs an explicit `path` and a `@payload` request;
  without them the target reports it as unsupported. The native YAML and `InterfaceCatalog` list every block.

Scenarios with collection participants

* An explicit projection may target a scenario whose participants include a collection (`Scenario authorize(...,
  PendingAuthorization[])`). Request entries address single participants only; the route starts each collection
  participant empty and the scenario fills it (`find ... into`), as on the native target. Without a response mapping
  the reply is the whole result, collections included.

`@rejectionStatus(CODE="status", ..., fallback="status") { }` (once per domain)

* Maps a business rejection code (a member of an enum of the domain, checked at compile time) to an HTTP status.
  A key is an enum member name or a wire code. A rejection reaches the runtime by its wire code, so a status declared
  by member name also applies to every wire code of that member (the member name itself is its wire code when the
  member declares none); a key written as a wire code wins over one derived from a member name. Two members that
  share a wire code must not declare different statuses by name (compile error); declare the wire code itself.
  Codes without an entry take `fallback`, or 400 when there is none. Unclassified failures answer 500 with `{"error":"INTERNAL_ERROR"}`.
  Infrastructure failures and unknown outcomes [answer 503](../sdk-tools/docs/user-guide.md#status-codes-and-client-retries).
* The native YAML lists `application/problem+json` responses by status. Each
  description and `x-spp-codes` list gives the possible wire codes found in
  reachable checks, including local providers, branches and nested blocks.
  A dynamic enum contributes its possible member values. With no statically
  known codes the declared APP table supplies candidates. The list is an
  approximation, since control flow can catch a rejection and an external
  provider can return another code.
* Without an entry and without `fallback`, a code that matches none of the name rules below answers 400 on native, on
  Spring (APP routes and derived routes) and on Nest. Spring and Nest derived routes and every Nest REST route first
  apply the name rules of their [resource status defaults](design/emit-spring-mybatis.md#phase-1i-resource-http-endpoints):
  `PERSISTENCE_NOT_FOUND` defaults to 400. `PARTICIPANT_NOT_IDENTIFIED` and other `*_NOT_FOUND` codes default to 404.
  `*_ALREADY_EXISTS`, `*_REUSED`, a code containing `STALE`, `REQUEST_IN_PROGRESS` and `REQUEST_RECOVERY_REQUIRED`
  default to 409. `INVALID_*`, `*_REQUIRED` and `MALFORMED_REQUEST` default to 400.
  Native and Spring routes with explicit request projections follow the native status table and answer 400 for those
  codes too. Spring derived routes and Nest take a declared status only when it is 4xx.

### Reply presentation

A `template KEY = "Default text {name}";` declares a domain display key.
Inside the scenario's adapter block, `format receipt.text = KEY(name: receipt.name);`
renders that key into the reply before response mapping. This leaves the stored
and in-process business facts available in their original representation.
The format can also be declared at domain scope, where it applies to scenarios
that declare the target participant and field. For locale bundles, enum labels,
date and number patterns, and fixture syntax, see the
[tutorial](tutorial/spp-tutorial.md#9-localize-a-reply-in-app).

### Generated artifacts

* Native generation writes `openapi/<domain>.spp.yaml`. Spring serves
  `/v3/api-docs`. Nest writes `openapi.json` in the output directory.
* Generated schemas use the participant wire name for each request object.
  Field descriptions use `business("...")` first, then adjacent `/** ... */`
  documentation. Scenario documentation describes the operation.
  Default schemas mark fields as required unless they are nullable
  (`int?`, `long?`, `decimal(...)?` or an APP `nullable` declaration).
  This metadata leaves SPP default values and calculation rules unchanged.
* the generated `<Domain>Interface.CATALOG` (typed Java in the domain's `catalog` package) carries the same declarations for the runtime (only written when
  something is declared).

### Runtime

The native web server starts through the generated application class. Its
`HttpRouteServer` serves APP payload operations at `/<domain>/<path>` with
the declared verb. The generated adapters bind the selected request facts and
write the declared reply fields. Application callers can continue posting
whole participants to `/api/<deployment-service-name>`. The typed
`InterfaceCatalog` records route declarations and rejection statuses.

## Calling another REST service: PHY `openApiClient`

The remote atomic stays as it is in SPP and APP (`remote { lookupParty; }`). Only the PHY changes:

```
remote lookupParty {
    adapter openApiClient;
    config baseUrl = "${directory.base}";
    config method = "GET";                                   // default POST
    config path = "/Party/{partyId}/Retrieve";
    config send = "path.partyId=PartyReference.partyId, query.view=PartyReference.view, body.Customer.Name=PartyReference.name";
    config receive = "PartyReference.name=Customer.Name, PartyReference.status=Status";
    config status = "404=ABSENT, 409=PARTY_CLOSED";
    config bearerToken = "${directory.token}";               // or: authHeaders = "com.acme.DirectoryAuth"
    config idempotencyHeader = "Idempotency-Key";
    config retries = "2"; config backoffMillis = "200"; config timeoutMillis = "3000";
}
```

* Participants are addressed by the simple class name (the S++ type name). `send` maps participant fields to path
  placeholders, query parameters and nested body fields; without `send` a body method sends the first participant as
  JSON. `receive` maps wire fields back onto participant fields; without `receive` the response body is hydrated into
  the first participant. A received participant is identified.
* Any 2xx succeeds. A status listed in `status` is a business outcome: `ABSENT` leaves the participants unhydrated and
  unidentified (the SPP decides with `identify` or a check), any other value is a rejection code that aborts the
  scenario with that code. Every other status is a technical failure. 502, 503, 504 and I/O errors are retried
  `retries` times.
* `authHeaders` names a class implementing `OpenApiClientRemoteAdapter.AuthHeaders` for signatures, rotating tokens
  or mTLS-derived headers; `bearerToken` is the static case. `idempotencyHeader` sends the outbound request serial.
* Configuration is validated at compile time (base URL, path, method) and at deployment (`send`, `receive`, `status`
  syntax, unmapped path placeholders).

Out of scope: building the call from a remote OpenAPI document automatically (an `oas2spp` extension can generate the
`config` lines), OAuth token refresh flows beyond the `AuthHeaders` hook, circuit breaking (wrap the HTTP client).

## Design note: publishing events from committed flow (not built)

BIAN service operations have Notify counterparts (AsyncAPI Created, Updated, Notify). SPP gets no event construct.

Principle: publication observes what was committed, after the vote, off the hot path. It cannot change the outcome of
the business transaction and it adds no latency to it.

Declaration (APP), same style as the interface annotations:

```
@event(on="initiateDeposit,executeDeposit", topic="SavingsAccount.Deposit", key="deposit.depositId",
       payload="Reference=deposit.depositId, Status=deposit.state")
```

The payload uses the `@payload` response grammar and shaper. PHY binds the sink: `eventSink kafka { adapter kafka; config
bootstrap = "..."; }` (also AMQP, HTTP webhook, in-process for tests).

Mechanism, in order of preference:

1. Journal relay (default). The quantum journal and the ordinary-write change records are already committed in the
   same local transaction. A relay thread (or separate process) reads committed rows past a persisted cursor, builds the
   payload for the declared scenario from the committed participants, and publishes. No dual write, no change to the
   commit path, replay from the cursor after a crash. Delivery is at least once; the idempotency key is the journal
   transaction id plus the event name, and the event key gives per-key ordering.
2. Post-commit hook for deployments without a journal table. A hook next to `ScenarioCommitEvidence`, fired after the
   physical commit returns, hands the scenario name, request serial and the committed participants to an in-memory
   queue drained by a publisher thread. Lost on a crash between commit and publish, so it is for best-effort
   notification only.

Failure behavior: the publisher failing, slow or down never rolls back or delays a scenario; events accumulate behind
the cursor and the relay exposes lag. A rejected scenario publishes nothing. Distributed modes (SAGA, TCC) publish per
committed branch with the global transaction id, never from a try phase.

Reuse: Kafka or AMQP clients and, for the relay, an outbox library such as Debezium or a polling `JdbcTemplate`
loop. The SDK writes only the sink adapter and the cursor.

Not decided: whether the journal relay is part of the open basic edition or an optional component, and the cursor
storage when several application instances share one database.

## Upgrade note: reference keys in REST paths

Regenerate Spring and NestJS clients for all routes addressed by a reference
key, including writes such as `POST /baskets/{memberMemberNo}/rename`.
The path supplies the nested key. The request body schema excludes that key
and retains any other required fields.

In Petstore, replace `POST /carts/{buyer.membershipNumber}` and its hidden
GET with the single public `GET /carts/{buyerMembershipNumber}`. For example,
send `GET /carts/M-1` without a body or query parameters.

In an explicit APP path, replace `{buyer.membershipNumber}` with
`{buyerMembershipNumber}`. A dotted placeholder is a compile error. If two
keys produce the same placeholder, the compiler reports both keys. Use
a derived route or an explicit request mapping to disambiguate them.
A placeholder with no exposed key binding also fails compilation. If the
compiler reports an internal binding error, it shows the expected and
generated names. Report that mismatch with the APP declaration.
See the [naming rules](design/emit-spring-mybatis.md#phase-1i-resource-http-endpoints).

Three APP declarations that could compile in 26.12.5 are rejected again
when they traverse a reference. Replace the nested field with a direct
field in each affected declaration.

| Declaration | Rejected form |
| --- | --- |
| Stored collection member key | `primarykey(Lot.holder.code)` |
| Reservation field | `@reserved(field="X.a.b")` |
| Number declaration | `number(X.a.b, …)` |

## Upgrade note: default rejection status

**Default status of a business rejection (REST).** A business rejection that the APP does not map (`@rejectionStatus`),
with no domain `fallback`, and whose code matches none of the name rules below now answers **400** on every target.
Before, native and the Spring routes declared in the APP answered 400, while the Spring routes derived from a scenario
and every TypeScript REST route answered 422. System codes change in the same way when no status is declared for them: every
system code that matches no name rule, for example `QUANTUM_BOUND_REJECTED`, `QUANTUM_TRANSFER_INVALID_AMOUNT`,
`QUANTUM_AMOUNT_ARITHMETIC`, `PERSISTENCE_VERSION_CONFLICT`, `SPP_DATETIME_INVALID` and the `SPP_DATE_*` and `SPP_TEXT_*`
codes. If a client, gateway rule or test relied on 422, either map
the code in the APP (`@rejectionStatus(CODE="422") { }`, or `fallback="422"` for the whole domain) or update the client
to 400. Declared 4xx statuses and `fallback` are unchanged. A status or `fallback` declared outside 4xx is not used by the Spring
derived routes and by TypeScript (they answer the default), so such a code also moves from 422 to 400 there.

A code ending in `_NOT_FOUND` (and `PARTICIPANT_NOT_IDENTIFIED`) answers 404, except that
`PERSISTENCE_NOT_FOUND` now defaults to 400. Codes ending in
`_ALREADY_EXISTS` or `_REUSED`, a code containing `STALE`, `REQUEST_IN_PROGRESS` and `REQUEST_RECOVERY_REQUIRED` answer
409, `INVALID_*`, `*_REQUIRED` and `MALFORMED_REQUEST` answer 400. A code that matches a name rule and has no declared
status still differs by target: the Spring derived routes and the TypeScript routes answer 404 or 409, native and the
Spring routes declared in the APP answer 400. OpenAPI documents now list unmapped rejections under 400 instead of 422.
