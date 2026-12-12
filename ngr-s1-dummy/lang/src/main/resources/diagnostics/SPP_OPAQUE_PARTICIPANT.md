# SPP_OPAQUE_PARTICIPANT

## Rule

A service parameter has a single-letter name, a letter with a number, or a numbered name sharing its stem with another participant.

## Review rationale

Name the participant for its business responsibility so readers can check argument order. An array also fits when all occurrences play the same role.

## Examples

Wrong

```spp
Role A short a;  Role B short b;
take Account as A;  take Account as B;
Scenario transfer(A, B) { post(a, b); }
```

Right

```spp
Role Payer short payer;  Role Payee short payee;
take Account as Payer;  take Account as Payee;
Scenario transfer(Payer, Payee) { post(payer, payee); }
```
