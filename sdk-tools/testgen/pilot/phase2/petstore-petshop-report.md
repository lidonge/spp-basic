# spp-testgen report: petstore / domain petshop

Generated tests passing on the current build: 361 {calculation=156, boundary=102, conservation=2, recorded-check=10, functional-recorded=53, functional=38}

Atomic services covered: 79 of 94

Scenarios with a functional test: 27 of 28

Mutation score (all mutants of the domain): 0 killed / 0 viable = 0.0% (0 stillborn: do not compile)

Mutation score (mutants inside services with generated tests): 0 / 0 = 0.0%

| operator | killed | survived | stillborn |
|---|---|---|---|

## Mutants


## Rejection codes

21 of 27 documented codes have a generated negative test (by kind of test: {INVALID_QUANTITY=[boundary, functional], INVALID_GOODS_PRICE=[boundary], ORDER_NOT_SHIPPABLE=[boundary], ORDER_NOT_RETURNABLE=[boundary], REASON_REQUIRED=[boundary, functional], RETURN_NOT_REQUESTED=[boundary], TRACKING_REQUIRED=[boundary, functional], NAME_REQUIRED=[boundary, functional], EMAIL_REQUIRED=[boundary, functional], ADDRESS_REQUIRED=[boundary, functional], INVALID_MEMBER_TIER=[boundary, functional], CART_NOT_FOUND=[recorded-check], ORDER_NOT_CANCELLABLE=[boundary], INVALID_FUNDING_AMOUNT=[boundary, functional], ORDER_NOT_FOUND=[recorded-check], ITEM_REQUIRED=[boundary, functional], PRODUCT_UNAVAILABLE=[boundary], ORDER_NOT_PAYABLE=[boundary], INSUFFICIENT_FUNDS=[boundary], ORDER_NOT_DELIVERABLE=[boundary], MEMBERSHIP_NUMBER_REQUIRED=[boundary, functional], PARTICIPANT_NOT_IDENTIFIED=[functional-recorded]})

Without a generated negative test: [CUSTOMER_EXISTS, EMPTY_CART, INSUFFICIENT_STOCK, INVENTORY_ITEM_NOT_FOUND, RESERVATION_MISSING, SOLD_STOCK_MISSING]

## Services not generated

- check checkQuotationInput: participant collection (statement other than require: int)
- check checkReservedInventory: participant collection (statement other than require: for)
- calculate quoteOrder: participant collection
- calculate initializeCatalog: participant collection
- check checkOrderReservation: participant collection (statement other than require: for)
- calculate rejectPetReservation: participant collection
- calculate captureCartLines: participant collection
- check checkSoldInventory: participant collection (statement other than require: for)
- calculate prepareInventorySelection: participant collection
- calculate prepareReservationInventory: participant collection
- calculate filterProducts: participant collection
- calculate prepareOrderInventory: participant collection

## Rule-derived tests the current build disagrees with (dropped, to review)

- `refundCancellationFunds moves 30 [conservation]`: src/test/spp/generated.spptest:4393: refundCancellationFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundCancellationFunds moves 1 [conservation]`: src/test/spp/generated.spptest:4402: refundCancellationFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundReturnFunds moves 30 [conservation]`: src/test/spp/generated.spptest:7406: refundReturnFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundReturnFunds moves 1 [conservation]`: src/test/spp/generated.spptest:7415: refundReturnFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `payOrderFunds moves 30 [conservation]`: src/test/spp/generated.spptest:7424: payOrderFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `payOrderFunds moves 1 [conservation]`: src/test/spp/generated.spptest:7433: payOrderFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `reviseShopGoodsPrice rejected INVALID_GOODS_PRICE via checkGoodsPriceRevision goodsPriceRevisionAgreement.unitPrice=-0.01`: src/test/spp/generated.spptest:8885: reviseShopGoodsPrice rejected INVALID_GOODS_PRICE via checkGoodsPriceRevision goodsPriceRevisionAgreement.unitPrice=-0.01: expect rejected INVALID_GOODS_PRICE /   expected: rejected INVALID_GOODS_PRICE /   actual:   rejected PARTICIPANT_NOT_IDENTIFIED

## Calculations that could not be recorded

- `registerShopCustomer request profile A [recorded]`: 18.50

Elapsed: 3 min, 4 parallel builds
