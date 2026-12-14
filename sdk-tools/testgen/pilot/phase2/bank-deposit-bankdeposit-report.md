# spp-testgen report: bank-deposit / domain bankdeposit

Generated tests passing on the current build: 305 {recorded-check=24, boundary=128, calculation=66, conservation=2, functional-recorded=53, functional=32}

Atomic services covered: 60 of 73

Scenarios with a functional test: 27 of 27

Mutation score (all mutants of the domain): 0 killed / 0 viable = 0.0% (0 stillborn: do not compile)

Mutation score (mutants inside services with generated tests): 0 / 0 = 0.0%

| operator | killed | survived | stillborn |
|---|---|---|---|

## Mutants


## Rejection codes

42 of 61 documented codes have a generated negative test (by kind of test: {EN249=[recorded-check], E1155=[boundary, functional], SPP_DATE_INVALID=[calculation], EN432=[boundary, functional, functional-recorded], EG877=[boundary, functional], EN113=[boundary, functional], EI090=[boundary, functional], NEGATIVE_DEPOSIT_ACCOUNTING_AMOUNT=[boundary, functional], DEPOSIT_ACCOUNTING_TOTAL_MISMATCH=[boundary, functional], EO082=[boundary, recorded-check, functional], INTERNAL_ACCOUNTS_MUST_DIFFER=[recorded-check, functional-recorded], INTERNAL_ACCOUNT_NUMBER_REQUIRED=[recorded-check, functional-recorded], EP192=[boundary, functional], ORIGINAL_DEPOSIT_ACCOUNT_MISMATCH=[recorded-check], PENDING_AUTHORIZATION=[boundary], E1095=[boundary, functional], DEPOSIT_POSTINGS_NOT_BALANCED=[boundary], EN175=[recorded-check], E1175=[boundary], EEC28=[boundary, recorded-check, functional-recorded], INVALID_INTEREST_PERIOD=[boundary, functional, functional-recorded], DEPOSIT_OPERATOR_CONTEXT_MISMATCH=[recorded-check], UNSUPPORTED_DEPOSIT_OPERATOR_PATH=[recorded-check], INVALID_ACCRUAL_UNIT=[boundary], UNSUPPORTED_CASH_REVERSAL_PATH=[boundary], INVALID_DETAIL_COUNT=[boundary, functional], DEPOSIT_FEE_RATE_NOT_FOUND=[recorded-check, functional-recorded], E1043=[boundary, functional], E1044=[boundary, functional], EE374=[recorded-check, functional-recorded], ORIGINAL_SETTLEMENT_ACCOUNTS_MISMATCH=[recorded-check], UNSUPPORTED_DEPOSIT_FEE_ACCOUNT=[boundary, functional], INVALID_CASH_REVERSAL_FACTS=[boundary, functional], EN097=[boundary, functional], EN134=[recorded-check, functional-recorded], INVALID_ORIGINAL_DEPOSIT_MOVEMENT=[boundary, functional], ORIGINAL_DEPOSIT_MOVEMENT_NOT_BALANCED=[boundary, functional, functional-recorded], DEPOSIT_ALREADY_REVERSED=[boundary, functional], INVALID_ORIGINAL_DEPOSIT_FEE=[boundary, functional], DEPOSIT_ACCOUNTING_NOT_BALANCED=[functional-recorded], PARTICIPANT_NOT_IDENTIFIED=[functional-recorded], INVALID_DEPOSIT_POSTING_RULES=[functional-recorded], PERSISTENCE_MISSING_KEY=[functional-recorded], INVALID_AGREEMENT_BANDS=[functional-recorded], DEPOSIT_FEE_TARIFF_MISMATCH=[functional-recorded]})

Without a generated negative test: [ACCOUNT_PARTICIPANTS_MISMATCH, DEPOSIT_AREA_NOT_FOUND, DEPOSIT_SUBBRANCH_RELATION_NOT_FOUND, EDF19, EN111, EN173, EN174, EN177, EN470, ES020, INVALID_AGREEMENT_PERIOD, INVALID_DEPOSIT_FEE_RATE, INVALID_DEPOSIT_POSTING_SIDE, INVALID_DEPOSIT_RANGE, INVALID_ORIGINAL_DEPOSIT_POSTINGS, ORIGINAL_DEPOSIT_LEDGER_EVIDENCE_MISMATCH, ORIGINAL_DEPOSIT_POSTING_AMOUNT_MISMATCH, ORIGINAL_DEPOSIT_POSTING_OWNER_MISMATCH, NET_BALANCE_INVARIANT]

## Services not generated

- quantum settleCashDeposit: statement other than a transfer
- calculate prepareCashReversalPostings: participant collection
- check checkAccrualDates: participant collection (statement other than require: int)
- calculate attachCashReversalPostings: participant collection
- quantum reverseCashDeposit: statement other than a transfer
- calculate calculateAgreementProduct: participant collection
- calculate calculateDepositPostings: participant collection
- calculate attachDepositPostings: participant collection
- check checkPostingRules: participant collection (statement other than require: int)
- calculate preserveDepositPostingEvidence: participant collection
- calculate calculateDepositAccrual: participant collection
- check checkAgreementProductInput: participant collection (statement other than require: int)
- check checkOriginalDepositPostings: participant collection (statement other than require: int)

## Rule-derived tests the current build disagrees with (dropped, to review)

- `checkPlan #2 depositPlan.newAccountBalance=-0.01 -> rejected NET_BALANCE_INVARIANT`: src/test/spp/generated.spptest:1625: checkPlan #2 depositPlan.newAccountBalance=-0.01 -> rejected NET_BALANCE_INVARIANT: expect rejected NET_BALANCE_INVARIANT /   expected: rejected NET_BALANCE_INVARIANT /   actual:   rejected net balance invariant
- `checkPlan #3 depositPlan.newAccountBalance=0.01 -> rejected NET_BALANCE_INVARIANT`: src/test/spp/generated.spptest:1630: checkPlan #3 depositPlan.newAccountBalance=0.01 -> rejected NET_BALANCE_INVARIANT: expect rejected NET_BALANCE_INVARIANT /   expected: rejected NET_BALANCE_INVARIANT /   actual:   rejected net balance invariant
- `bookOverdraftClaims rejected E1155 via checkOverdraftCharge overdraftCharge.interest=-0.01`: src/test/spp/generated.spptest:7091: bookOverdraftClaims rejected E1155 via checkOverdraftCharge overdraftCharge.interest=-0.01: expect rejected E1155 /   expected: rejected E1155 /   actual:   rejected PARTICIPANT_NOT_IDENTIFIED
- `previewCashReversal rejected UNSUPPORTED_CASH_REVERSAL_PATH via checkBankDepositCashReversalPath cashChannel.teller=false`: src/test/spp/generated.spptest:7171: previewCashReversal rejected UNSUPPORTED_CASH_REVERSAL_PATH via checkBankDepositCashReversalPath cashChannel.teller=false: expect rejected UNSUPPORTED_CASH_REVERSAL_PATH /   expected: rejected UNSUPPORTED_CASH_REVERSAL_PATH /   actual:   rejected PARTICIPANT_NOT_IDENTIFIED
- `previewDepositAccrual rejected INVALID_ACCRUAL_UNIT via checkAccrualPolicy depositInterestPolicy.normalUnit=-0.01`: src/test/spp/generated.spptest:7235: previewDepositAccrual rejected INVALID_ACCRUAL_UNIT via checkAccrualPolicy depositInterestPolicy.normalUnit=-0.01: expect rejected INVALID_ACCRUAL_UNIT /   expected: rejected INVALID_ACCRUAL_UNIT /   actual:   rejected EE374
- `previewDepositAccrual rejected E1155 via checkAccrualPolicy depositAccount.overdraftPrincipal=0.01`: src/test/spp/generated.spptest:7241: previewDepositAccrual rejected E1155 via checkAccrualPolicy depositAccount.overdraftPrincipal=0.01: expect rejected E1155 /   expected: rejected E1155 /   actual:   rejected EE374
- `reverseCash rejected UNSUPPORTED_CASH_REVERSAL_PATH via checkBankDepositCashReversalPath cashChannel.teller=false`: src/test/spp/generated.spptest:7403: reverseCash rejected UNSUPPORTED_CASH_REVERSAL_PATH via checkBankDepositCashReversalPath cashChannel.teller=false: expect rejected UNSUPPORTED_CASH_REVERSAL_PATH /   expected: rejected UNSUPPORTED_CASH_REVERSAL_PATH /   actual:   rejected PARTICIPANT_NOT_IDENTIFIED
- `depositCash rejected UNSUPPORTED_DEPOSIT_FEE_ACCOUNT via checkFeeAccount depositFeeParty.accountKind=NormalSavingsX`: src/test/spp/generated.spptest:7521: depositCash rejected UNSUPPORTED_DEPOSIT_FEE_ACCOUNT via checkFeeAccount depositFeeParty.accountKind=NormalSavingsX: expect rejected UNSUPPORTED_DEPOSIT_FEE_ACCOUNT /   expected: rejected UNSUPPORTED_DEPOSIT_FEE_ACCOUNT /   actual:   rejected PARTICIPANT_NOT_IDENTIFIED

## Calculations that could not be recorded

- `calculateInterestProduct profile B [recorded]`: rejected / by zero
- `calculateAccrual profile B [recorded]`: rejected / by zero
- `checkOriginalDepositAccount profile A [recorded]`: rejected Cannot invoke "com.servpp.bankdeposit.generated.bankdeposit.model.DepositAccount.getAccountNumber()" because the return value of "com.servpp.bankdeposi
- `checkOriginalDepositAccount profile B [recorded]`: rejected Cannot invoke "com.servpp.bankdeposit.generated.bankdeposit.model.DepositAccount.getAccountNumber()" because the return value of "com.servpp.bankdeposi
- `checkOriginalSettlementAccounts profile A [recorded]`: rejected Cannot invoke "com.servpp.bankdeposit.generated.bankdeposit.model.CashSettlementAccount.getAccountNumber()" because the return value of "com.servpp.ban
- `checkOriginalSettlementAccounts profile B [recorded]`: rejected Cannot invoke "com.servpp.bankdeposit.generated.bankdeposit.model.CashSettlementAccount.getAccountNumber()" because the return value of "com.servpp.ban
- `openDepositAccount request profile A [recorded]`: 14.50

Elapsed: 1 min, 4 parallel builds
