# spp-testgen report: petstore / domain petshop

Generated tests passing on the current build: 180 {calculation=76, boundary=102, conservation=2}

Services covered: 61 of 94

Mutation score (all mutants of the domain): 119 killed / 243 viable = 49.0% (0 stillborn: do not compile)

Mutation score (mutants inside services with generated tests): 119 / 125 = 95.2%

| operator | killed | survived | stillborn |
|---|---|---|---|
| AOR | 1 | 21 | 0 |
| CNG | 2 | 17 | 0 |
| CRP | 18 | 22 | 0 |
| LCR | 4 | 4 | 0 |
| QTA | 1 | 3 | 0 |
| QTD | 1 | 3 | 0 |
| RCR | 29 | 13 | 0 |
| ROR | 34 | 28 | 0 |
| RQD | 29 | 13 | 0 |

## Mutants

- killed: M001 RQD checkCartAdditionAgreementInput petshop-05-checks.spp:4 `require(cartAdditionAgreement.quantity != null && cartAdditionAgreement.quantity > 0, RejectionCode.INVALID_QUANTITY);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M002 RCR checkCartAdditionAgreementInput petshop-05-checks.spp:4 `RejectionCode.INVALID_QUANTITY` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M003 LCR checkCartAdditionAgreementInput petshop-05-checks.spp:4 `&&` -> `||` (1 tests, e.g. `(from resumed run)`)
- killed: M004 ROR checkCartAdditionAgreementInput petshop-05-checks.spp:4 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M005 ROR checkCartAdditionAgreementInput petshop-05-checks.spp:4 `>` -> `>=` (1 tests, e.g. `(from resumed run)`)
- killed: M006 CRP checkCartAdditionAgreementInput petshop-05-checks.spp:4 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- killed: M007 RQD checkCartQuantityAgreementInput petshop-05-checks.spp:8 `require(cartQuantityAgreement.quantity != null && cartQuantityAgreement.quantity > 0, RejectionCode.INVALID_QUANTITY);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M008 RCR checkCartQuantityAgreementInput petshop-05-checks.spp:8 `RejectionCode.INVALID_QUANTITY` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M009 LCR checkCartQuantityAgreementInput petshop-05-checks.spp:8 `&&` -> `||` (1 tests, e.g. `(from resumed run)`)
- killed: M010 ROR checkCartQuantityAgreementInput petshop-05-checks.spp:8 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M011 ROR checkCartQuantityAgreementInput petshop-05-checks.spp:8 `>` -> `>=` (1 tests, e.g. `(from resumed run)`)
- killed: M012 CRP checkCartQuantityAgreementInput petshop-05-checks.spp:8 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M013 AOR captureCartLines petshop-10-services.spp:7 `+=` -> `-=`
- survived (service has no generated test): M014 RQD checkCart petshop-10-services.spp:12 `require(cart.buyer == buyer, RejectionCode.CART_NOT_FOUND);` -> `;`
- survived (service has no generated test): M015 RCR checkCart petshop-10-services.spp:12 `RejectionCode.CART_NOT_FOUND` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M016 ROR checkCart petshop-10-services.spp:12 `==` -> `!=`
- survived (service has no generated test): M017 CRP addCartProduct petshop-10-services.spp:18 `0` -> `1`
- survived (service has no generated test): M018 CNG addCartProduct petshop-10-services.spp:20 `line.goods.sku != goods.sku` -> `!(line.goods.sku != goods.sku)`
- survived (service has no generated test): M019 ROR addCartProduct petshop-10-services.spp:20 `!=` -> `==`
- survived (service has no generated test): M020 AOR addCartProduct petshop-10-services.spp:21 `+=` -> `-=`
- survived (service has no generated test): M021 AOR addCartProduct petshop-10-services.spp:26 `+` -> `-`
- survived (service has no generated test): M022 CNG setCartProductQuantity petshop-10-services.spp:34 `line.goods.sku != goods.sku` -> `!(line.goods.sku != goods.sku)`
- survived (service has no generated test): M023 ROR setCartProductQuantity petshop-10-services.spp:34 `!=` -> `==`
- survived (service has no generated test): M024 AOR setCartProductQuantity petshop-10-services.spp:35 `+=` -> `-=`
- survived (service has no generated test): M025 CNG removeCartProduct petshop-10-services.spp:46 `line.goods.sku != goods.sku` -> `!(line.goods.sku != goods.sku)`
- survived (service has no generated test): M026 ROR removeCartProduct petshop-10-services.spp:46 `!=` -> `==`
- survived (service has no generated test): M027 AOR removeCartProduct petshop-10-services.spp:47 `+=` -> `-=`
- killed: M028 RQD checkGoodsCredential petshop-10-services.spp:8 `require(goods.sku != BLANK, RejectionCode.ITEM_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M029 RCR checkGoodsCredential petshop-10-services.spp:8 `RejectionCode.ITEM_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M030 ROR checkGoodsCredential petshop-10-services.spp:8 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M031 RQD checkGoodsSale petshop-10-services.spp:12 `require(goods.active, RejectionCode.PRODUCT_UNAVAILABLE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M032 RCR checkGoodsSale petshop-10-services.spp:12 `RejectionCode.PRODUCT_UNAVAILABLE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M033 CRP initializeCatalog petshop-15-store-opening.spp:15 `1200` -> `1201`
- survived (service has no generated test): M034 CRP initializeCatalog petshop-15-store-opening.spp:18 `29.90` -> `29.91`
- survived (service has no generated test): M035 CRP initializeCatalog petshop-15-store-opening.spp:21 `12.35` -> `12.36`
- survived (service has no generated test): M036 CRP initializeCatalog petshop-15-store-opening.spp:24 `1800` -> `1801`
- killed: M037 CNG configureStoreOpening petshop-15-store-opening.spp:65 `storeOpeningAgreement.tradingName == BLANK` -> `!(storeOpeningAgreement.tradingName == BLANK)` (1 tests, e.g. `(from resumed run)`)
- killed: M038 ROR configureStoreOpening petshop-15-store-opening.spp:65 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M039 CNG configureStoreOpening petshop-15-store-opening.spp:68 `storeOpeningAgreement.shopName == BLANK` -> `!(storeOpeningAgreement.shopName == BLANK)` (1 tests, e.g. `(from resumed run)`)
- killed: M040 ROR configureStoreOpening petshop-15-store-opening.spp:68 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M041 CNG filterProducts petshop-40-queries.spp:25 `goods.category == BLANK || product.category == goods.category` -> `!(goods.category == BLANK || product.category == goods.category)`
- survived (service has no generated test): M042 LCR filterProducts petshop-40-queries.spp:25 `||` -> `&&`
- survived (service has no generated test): M043 ROR filterProducts petshop-40-queries.spp:25 `==` -> `!=`
- survived (service has no generated test): M044 ROR filterProducts petshop-40-queries.spp:25 `==` -> `!=`
- survived (service has no generated test): M045 AOR filterProducts petshop-40-queries.spp:26 `+=` -> `-=`
- killed: M046 RQD checkStockReceiptQuantity petshop-scene-receiveShopStock.spp:4 `require(stockReceiptAgreement.quantity > 0, RejectionCode.INVALID_QUANTITY);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M047 RCR checkStockReceiptQuantity petshop-scene-receiveShopStock.spp:4 `RejectionCode.INVALID_QUANTITY` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M048 ROR checkStockReceiptQuantity petshop-scene-receiveShopStock.spp:4 `>` -> `>=` (1 tests, e.g. `(from resumed run)`)
- killed: M049 CRP checkStockReceiptQuantity petshop-scene-receiveShopStock.spp:4 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- killed: M050 RQD checkGoodsPriceRevision petshop-scene-reviseShopGoodsPrice.spp:9 `require(goodsPriceRevisionAgreement.unitPrice >= 0, RejectionCode.INVALID_GOODS_PRICE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M051 RCR checkGoodsPriceRevision petshop-scene-reviseShopGoodsPrice.spp:9 `RejectionCode.INVALID_GOODS_PRICE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M052 ROR checkGoodsPriceRevision petshop-scene-reviseShopGoodsPrice.spp:9 `>=` -> `>` (1 tests, e.g. `(from resumed run)`)
- killed: M053 CRP checkGoodsPriceRevision petshop-scene-reviseShopGoodsPrice.spp:9 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- killed: M054 RQD checkShipmentAgreementInput petshop-05-checks.spp:4 `require(shipmentAgreement.tracking != BLANK, RejectionCode.TRACKING_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M055 RCR checkShipmentAgreementInput petshop-05-checks.spp:4 `RejectionCode.TRACKING_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M056 ROR checkShipmentAgreementInput petshop-05-checks.spp:4 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M057 RQD checkShipmentEligibility petshop-05-checks.spp:8 `require(shopOrder.status == OrderStatus.PAID, RejectionCode.ORDER_NOT_SHIPPABLE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M058 RCR checkShipmentEligibility petshop-05-checks.spp:8 `RejectionCode.ORDER_NOT_SHIPPABLE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M059 ROR checkShipmentEligibility petshop-05-checks.spp:8 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M060 RQD checkDeliveryEligibility petshop-05-checks.spp:12 `require(shopOrder.status == OrderStatus.SHIPPED, RejectionCode.ORDER_NOT_DELIVERABLE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M061 RCR checkDeliveryEligibility petshop-05-checks.spp:12 `RejectionCode.ORDER_NOT_DELIVERABLE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M062 ROR checkDeliveryEligibility petshop-05-checks.spp:12 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M063 CNG checkReservedInventory petshop-05-checks.spp:19 `stock.goods.sku == line.goods.sku` -> `!(stock.goods.sku == line.goods.sku)`
- survived (service has no generated test): M064 ROR checkReservedInventory petshop-05-checks.spp:19 `==` -> `!=`
- survived (service has no generated test): M065 CRP checkReservedInventory petshop-05-checks.spp:20 `0` -> `1`
- survived (service has no generated test): M066 CNG checkReservedInventory petshop-05-checks.spp:22 `ordered.goods.sku == line.goods.sku` -> `!(ordered.goods.sku == line.goods.sku)`
- survived (service has no generated test): M067 ROR checkReservedInventory petshop-05-checks.spp:22 `==` -> `!=`
- survived (service has no generated test): M068 AOR checkReservedInventory petshop-05-checks.spp:23 `+=` -> `-=`
- survived (service has no generated test): M069 RQD checkReservedInventory petshop-05-checks.spp:26 `require(stock.reserved >= needed, RejectionCode.RESERVATION_MISSING);` -> `;`
- survived (service has no generated test): M070 RCR checkReservedInventory petshop-05-checks.spp:26 `RejectionCode.RESERVATION_MISSING` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M071 ROR checkReservedInventory petshop-05-checks.spp:26 `>=` -> `>`
- survived (service has no generated test): M072 RQD checkReservedInventory petshop-05-checks.spp:30 `require(found, RejectionCode.INVENTORY_ITEM_NOT_FOUND);` -> `;`
- survived (service has no generated test): M073 RCR checkReservedInventory petshop-05-checks.spp:30 `RejectionCode.INVENTORY_ITEM_NOT_FOUND` -> `RejectionCode.ADDRESS_REQUIRED`
- killed: M074 CRP prepareShipment petshop-20-calculations.spp:4 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- survived: M075 AOR prepareShipment petshop-20-calculations.spp:6 `+=` -> `-=`
- killed: M076 CRP initializeShipmentAgreement petshop-30-agreements.spp:7 `0` -> `1` (1 tests, e.g. `(from resumed run)`)
- killed: M077 RQD checkProfileAgreementInput petshop-05-checks.spp:4 `require(profileAgreement.newName != BLANK, RejectionCode.NAME_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M078 RCR checkProfileAgreementInput petshop-05-checks.spp:4 `RejectionCode.NAME_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M079 ROR checkProfileAgreementInput petshop-05-checks.spp:4 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M080 RQD checkProfileAgreementInput petshop-05-checks.spp:5 `require(profileAgreement.newEmail != BLANK, RejectionCode.EMAIL_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M081 RCR checkProfileAgreementInput petshop-05-checks.spp:5 `RejectionCode.EMAIL_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M082 ROR checkProfileAgreementInput petshop-05-checks.spp:5 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M083 RQD checkProfileAgreementInput petshop-05-checks.spp:6 `require(profileAgreement.newAddress != BLANK, RejectionCode.ADDRESS_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M084 RCR checkProfileAgreementInput petshop-05-checks.spp:6 `RejectionCode.ADDRESS_REQUIRED` -> `RejectionCode.CART_NOT_FOUND` (1 tests, e.g. `(from resumed run)`)
- killed: M085 ROR checkProfileAgreementInput petshop-05-checks.spp:6 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M086 RQD checkProfileAgreementInput petshop-05-checks.spp:7 `require(
        profileAgreement.newTier == MemberTier.NORMAL || profileAgreement.newTier == MemberTier.VIP,
        RejectionCode.INVALID_MEMBER_TIER
    );` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M087 RCR checkProfileAgreementInput petshop-05-checks.spp:9 `RejectionCode.INVALID_MEMBER_TIER` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M088 LCR checkProfileAgreementInput petshop-05-checks.spp:8 `||` -> `&&` (1 tests, e.g. `(from resumed run)`)
- killed: M089 ROR checkProfileAgreementInput petshop-05-checks.spp:8 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M090 ROR checkProfileAgreementInput petshop-05-checks.spp:8 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M091 RQD checkCustomerProfile petshop-10-services.spp:4 `require(buyer.name != BLANK, RejectionCode.NAME_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M092 RCR checkCustomerProfile petshop-10-services.spp:4 `RejectionCode.NAME_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M093 ROR checkCustomerProfile petshop-10-services.spp:4 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M094 RQD checkCustomerProfile petshop-10-services.spp:5 `require(buyer.email != BLANK, RejectionCode.EMAIL_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M095 RCR checkCustomerProfile petshop-10-services.spp:5 `RejectionCode.EMAIL_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M096 ROR checkCustomerProfile petshop-10-services.spp:5 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M097 RQD checkCustomerProfile petshop-10-services.spp:6 `require(buyer.address != BLANK, RejectionCode.ADDRESS_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M098 RCR checkCustomerProfile petshop-10-services.spp:6 `RejectionCode.ADDRESS_REQUIRED` -> `RejectionCode.CART_NOT_FOUND` (1 tests, e.g. `(from resumed run)`)
- killed: M099 ROR checkCustomerProfile petshop-10-services.spp:6 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M100 RQD checkCustomerProfile petshop-10-services.spp:7 `require(buyer.tier == MemberTier.NORMAL || buyer.tier == MemberTier.VIP, RejectionCode.INVALID_MEMBER_TIER);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M101 RCR checkCustomerProfile petshop-10-services.spp:7 `RejectionCode.INVALID_MEMBER_TIER` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M102 LCR checkCustomerProfile petshop-10-services.spp:7 `||` -> `&&` (1 tests, e.g. `(from resumed run)`)
- killed: M103 ROR checkCustomerProfile petshop-10-services.spp:7 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M104 ROR checkCustomerProfile petshop-10-services.spp:7 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M105 RQD checkNewCustomer petshop-10-services.spp:25 `require(!buyer, RejectionCode.CUSTOMER_EXISTS);` -> `;`
- survived (service has no generated test): M106 RCR checkNewCustomer petshop-10-services.spp:25 `RejectionCode.CUSTOMER_EXISTS` -> `RejectionCode.ADDRESS_REQUIRED`
- killed: M107 RQD checkBuyerCredential petshop-10-services.spp:29 `require(buyer.membershipNumber != BLANK, RejectionCode.MEMBERSHIP_NUMBER_REQUIRED);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M108 RCR checkBuyerCredential petshop-10-services.spp:29 `RejectionCode.MEMBERSHIP_NUMBER_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M109 ROR checkBuyerCredential petshop-10-services.spp:29 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M110 RQD checkQuotationInput petshop-05-checks.spp:4 `require(cart.lines != null, RejectionCode.EMPTY_CART);` -> `;`
- survived (service has no generated test): M111 RCR checkQuotationInput petshop-05-checks.spp:4 `RejectionCode.EMPTY_CART` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M112 ROR checkQuotationInput petshop-05-checks.spp:4 `!=` -> `==`
- survived (service has no generated test): M113 CRP checkQuotationInput petshop-05-checks.spp:5 `0` -> `1`
- survived (service has no generated test): M114 RQD checkQuotationInput petshop-05-checks.spp:7 `require(line != null && line.quantity != null && line.quantity > 0, RejectionCode.INVALID_QUANTITY);` -> `;`
- survived (service has no generated test): M115 RCR checkQuotationInput petshop-05-checks.spp:7 `RejectionCode.INVALID_QUANTITY` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M116 LCR checkQuotationInput petshop-05-checks.spp:7 `&&` -> `||`
- survived (service has no generated test): M117 LCR checkQuotationInput petshop-05-checks.spp:7 `&&` -> `||`
- survived (service has no generated test): M118 ROR checkQuotationInput petshop-05-checks.spp:7 `!=` -> `==`
- survived (service has no generated test): M119 ROR checkQuotationInput petshop-05-checks.spp:7 `!=` -> `==`
- survived (service has no generated test): M120 ROR checkQuotationInput petshop-05-checks.spp:7 `>` -> `>=`
- survived (service has no generated test): M121 CRP checkQuotationInput petshop-05-checks.spp:7 `0` -> `1`
- survived (service has no generated test): M122 CNG checkQuotationInput petshop-05-checks.spp:10 `product.sku == line.goods.sku` -> `!(product.sku == line.goods.sku)`
- survived (service has no generated test): M123 ROR checkQuotationInput petshop-05-checks.spp:10 `==` -> `!=`
- survived (service has no generated test): M124 RQD checkQuotationInput petshop-05-checks.spp:14 `require(found, RejectionCode.PRODUCT_UNAVAILABLE);` -> `;`
- survived (service has no generated test): M125 RCR checkQuotationInput petshop-05-checks.spp:14 `RejectionCode.PRODUCT_UNAVAILABLE` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M126 AOR checkQuotationInput petshop-05-checks.spp:15 `+=` -> `-=`
- survived (service has no generated test): M127 CRP checkQuotationInput petshop-05-checks.spp:15 `1` -> `2`
- survived (service has no generated test): M128 RQD checkQuotationInput petshop-05-checks.spp:17 `require(count > 0, RejectionCode.EMPTY_CART);` -> `;`
- survived (service has no generated test): M129 RCR checkQuotationInput petshop-05-checks.spp:17 `RejectionCode.EMPTY_CART` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M130 ROR checkQuotationInput petshop-05-checks.spp:17 `>` -> `>=`
- survived (service has no generated test): M131 CRP checkQuotationInput petshop-05-checks.spp:17 `0` -> `1`
- killed: M132 RQD checkUnpaidCancellationAgreementInput petshop-05-checks.spp:21 `require(
        unpaidCancellationAgreement.reason != BLANK,
        RejectionCode.REASON_REQUIRED
    );` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M133 RCR checkUnpaidCancellationAgreementInput petshop-05-checks.spp:23 `RejectionCode.REASON_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M134 ROR checkUnpaidCancellationAgreementInput petshop-05-checks.spp:22 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M135 RQD checkUnpaidCancellation petshop-05-checks.spp:28 `require(shopOrder.status == OrderStatus.UNPAID, RejectionCode.ORDER_NOT_CANCELLABLE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M136 RCR checkUnpaidCancellation petshop-05-checks.spp:28 `RejectionCode.ORDER_NOT_CANCELLABLE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M137 ROR checkUnpaidCancellation petshop-05-checks.spp:28 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- killed: M138 RQD checkPaidCancellationAgreementInput petshop-05-checks.spp:32 `require(
        paidCancellationAgreement.reason != BLANK,
        RejectionCode.REASON_REQUIRED
    );` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M139 RCR checkPaidCancellationAgreementInput petshop-05-checks.spp:34 `RejectionCode.REASON_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M140 ROR checkPaidCancellationAgreementInput petshop-05-checks.spp:33 `!=` -> `==` (1 tests, e.g. `(from resumed run)`)
- killed: M141 RQD checkPaidCancellation petshop-05-checks.spp:39 `require(shopOrder.status == OrderStatus.PAID, RejectionCode.ORDER_NOT_CANCELLABLE);` -> `;` (1 tests, e.g. `(from resumed run)`)
- killed: M142 RCR checkPaidCancellation petshop-05-checks.spp:39 `RejectionCode.ORDER_NOT_CANCELLABLE` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `(from resumed run)`)
- killed: M143 ROR checkPaidCancellation petshop-05-checks.spp:39 `==` -> `!=` (1 tests, e.g. `(from resumed run)`)
- survived (service has no generated test): M144 CNG checkOrderReservation petshop-05-checks.spp:46 `stock.goods.sku == line.goods.sku` -> `!(stock.goods.sku == line.goods.sku)`
- survived (service has no generated test): M145 ROR checkOrderReservation petshop-05-checks.spp:46 `==` -> `!=`
- survived (service has no generated test): M146 CRP checkOrderReservation petshop-05-checks.spp:47 `0` -> `1`
- survived (service has no generated test): M147 CNG checkOrderReservation petshop-05-checks.spp:49 `ordered.goods.sku == line.goods.sku` -> `!(ordered.goods.sku == line.goods.sku)`
- survived (service has no generated test): M148 ROR checkOrderReservation petshop-05-checks.spp:49 `==` -> `!=`
- survived (service has no generated test): M149 AOR checkOrderReservation petshop-05-checks.spp:50 `+=` -> `-=`
- survived (service has no generated test): M150 RQD checkOrderReservation petshop-05-checks.spp:53 `require(stock.available >= needed, RejectionCode.INSUFFICIENT_STOCK);` -> `;`
- survived (service has no generated test): M151 RCR checkOrderReservation petshop-05-checks.spp:53 `RejectionCode.INSUFFICIENT_STOCK` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M152 ROR checkOrderReservation petshop-05-checks.spp:53 `>=` -> `>`
- survived (service has no generated test): M153 RQD checkOrderReservation petshop-05-checks.spp:57 `require(found, RejectionCode.INVENTORY_ITEM_NOT_FOUND);` -> `;`
- survived (service has no generated test): M154 RCR checkOrderReservation petshop-05-checks.spp:57 `RejectionCode.INVENTORY_ITEM_NOT_FOUND` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M155 QTD refundCancellationFunds petshop-10-services.spp:9 `merchant.cash -> buyer.wallet` -> `buyer.wallet -> merchant.cash`
- survived (service has no generated test): M156 QTA refundCancellationFunds petshop-10-services.spp:9 `paidCancellationAgreement.refundAmount` -> `(paidCancellationAgreement.refundAmount) + 1`
- survived (service has no generated test): M157 CNG prepareOrderInventory petshop-10-services.spp:18 `stock.goods.sku == line.goods.sku` -> `!(stock.goods.sku == line.goods.sku)`
- survived (service has no generated test): M158 ROR prepareOrderInventory petshop-10-services.spp:18 `==` -> `!=`
- survived (service has no generated test): M159 CNG prepareOrderInventory petshop-10-services.spp:22 `!exists` -> `!(!exists)`
- killed: M160 AOR priceLine petshop-20-calculations.spp:4 `*` -> `/` (1 tests, e.g. `(from resumed run)`)
- survived: M161 CRP priceLine petshop-20-calculations.spp:4 `2` -> `3`
- survived (service has no generated test): M162 CRP quoteOrder petshop-20-calculations.spp:9 `0` -> `1`
- survived (service has no generated test): M163 CRP quoteOrder petshop-20-calculations.spp:14 `0` -> `1`
- survived (service has no generated test): M164 CNG quoteOrder petshop-20-calculations.spp:17 `product.sku == cartLine.goods.sku` -> `!(product.sku == cartLine.goods.sku)`
- survived (service has no generated test): M165 ROR quoteOrder petshop-20-calculations.spp:17 `==` -> `!=`
- survived (service has no generated test): M166 AOR quoteOrder petshop-20-calculations.spp:24 `+=` -> `-=`
- survived (service has no generated test): M167 AOR quoteOrder petshop-20-calculations.spp:25 `+=` -> `-=`
- survived (service has no generated test): M168 CRP quoteOrder petshop-20-calculations.spp:29 `0` -> `1`
- survived (service has no generated test): M169 CNG quoteOrder petshop-20-calculations.spp:30 `buyer.tier == MemberTier.VIP` -> `!(buyer.tier == MemberTier.VIP)`
- survived (service has no generated test): M170 ROR quoteOrder petshop-20-calculations.spp:30 `==` -> `!=`
- survived (service has no generated test): M171 AOR quoteOrder petshop-20-calculations.spp:31 `*` -> `/`
- survived (service has no generated test): M172 CRP quoteOrder petshop-20-calculations.spp:31 `0.1` -> `0.2`
- survived (service has no generated test): M173 CRP quoteOrder petshop-20-calculations.spp:31 `2` -> `3`
- survived (service has no generated test): M174 CRP quoteOrder petshop-20-calculations.spp:33 `8` -> `9`
- survived (service has no generated test): M175 CNG quoteOrder petshop-20-calculations.spp:34 `shopOrder.subtotal - shopOrder.discount >= 100` -> `!(shopOrder.subtotal - shopOrder.discount >= 100)`
- survived (service has no generated test): M176 ROR quoteOrder petshop-20-calculations.spp:34 `>=` -> `>`
- survived (service has no generated test): M177 AOR quoteOrder petshop-20-calculations.spp:34 `-` -> `+`
- survived (service has no generated test): M178 CRP quoteOrder petshop-20-calculations.spp:34 `100` -> `101`
- survived (service has no generated test): M179 CRP quoteOrder petshop-20-calculations.spp:35 `0` -> `1`
- survived (service has no generated test): M180 AOR quoteOrder petshop-20-calculations.spp:37 `+` -> `-`
- survived (service has no generated test): M181 AOR quoteOrder petshop-20-calculations.spp:37 `-` -> `+`
- survived (service has no generated test): M182 CRP quoteOrder petshop-20-calculations.spp:37 `2` -> `3`
- killed: M183 CRP reserveOrder petshop-20-calculations.spp:41 `0` -> `1` (2 tests, e.g. `reserveOrder profile A [recorded]`)
- survived: M184 AOR reserveOrder petshop-20-calculations.spp:43 `+=` -> `-=`
- survived (service has no generated test): M185 RQD checkOrderOwner petshop-20-calculations.spp:50 `require(shopOrder.buyer == buyer, RejectionCode.ORDER_NOT_FOUND);` -> `;`
- survived (service has no generated test): M186 RCR checkOrderOwner petshop-20-calculations.spp:50 `RejectionCode.ORDER_NOT_FOUND` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M187 ROR checkOrderOwner petshop-20-calculations.spp:50 `==` -> `!=`
- killed: M188 CRP prepareUnpaidCancellation petshop-20-calculations.spp:54 `0` -> `1` (2 tests, e.g. `prepareUnpaidCancellation profile A [recorded]`)
- survived: M189 AOR prepareUnpaidCancellation petshop-20-calculations.spp:56 `+=` -> `-=`
- killed: M190 CRP preparePaidCancellation petshop-20-calculations.spp:63 `0` -> `1` (2 tests, e.g. `preparePaidCancellation profile A [recorded]`)
- survived: M191 AOR preparePaidCancellation petshop-20-calculations.spp:65 `+=` -> `-=`
- killed: M192 CRP initializeUnpaidCancellationAgreement petshop-30-agreements.spp:7 `0` -> `1` (2 tests, e.g. `initializeUnpaidCancellationAgreement profile A [recorded]`)
- killed: M193 CRP initializePaidCancellationAgreement petshop-30-agreements.spp:15 `0` -> `1` (2 tests, e.g. `initializePaidCancellationAgreement profile A [recorded]`)
- killed: M194 CRP initializePaidCancellationAgreement petshop-30-agreements.spp:16 `0` -> `1` (2 tests, e.g. `initializePaidCancellationAgreement profile A [recorded]`)
- killed: M195 RQD checkPaymentEligibility petshop-05-checks.spp:4 `require(shopOrder.status == OrderStatus.UNPAID, RejectionCode.ORDER_NOT_PAYABLE);` -> `;` (7 tests, e.g. `checkPaymentEligibility #2 shopOrder.status=PAID -> rejected ORDER_NOT_PAYABLE`)
- killed: M196 RCR checkPaymentEligibility petshop-05-checks.spp:4 `RejectionCode.ORDER_NOT_PAYABLE` -> `RejectionCode.ADDRESS_REQUIRED` (7 tests, e.g. `checkPaymentEligibility #2 shopOrder.status=PAID -> rejected ORDER_NOT_PAYABLE`)
- killed: M197 ROR checkPaymentEligibility petshop-05-checks.spp:4 `==` -> `!=` (10 tests, e.g. `checkPaymentEligibility #1 baseline shopOrder.status=UNPAID, shopOrder.total=100.00, buyer.wallet=100.00 -> accepted`)
- killed: M198 RQD checkPaymentEligibility petshop-05-checks.spp:5 `require(buyer.wallet >= shopOrder.total, RejectionCode.INSUFFICIENT_FUNDS);` -> `;` (1 tests, e.g. `checkPaymentEligibility #9 buyer.wallet=99.99 -> rejected INSUFFICIENT_FUNDS`)
- killed: M199 RCR checkPaymentEligibility petshop-05-checks.spp:5 `RejectionCode.INSUFFICIENT_FUNDS` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `checkPaymentEligibility #9 buyer.wallet=99.99 -> rejected INSUFFICIENT_FUNDS`)
- killed: M200 ROR checkPaymentEligibility petshop-05-checks.spp:5 `>=` -> `>` (1 tests, e.g. `checkPaymentEligibility #1 baseline shopOrder.status=UNPAID, shopOrder.total=100.00, buyer.wallet=100.00 -> accepted`)
- survived (service has no generated test): M201 QTD payOrderFunds petshop-10-services.spp:4 `buyer.wallet -> merchant.cash` -> `merchant.cash -> buyer.wallet`
- survived (service has no generated test): M202 QTA payOrderFunds petshop-10-services.spp:4 `paymentAgreement.paymentAmount` -> `(paymentAgreement.paymentAmount) + 1`
- killed: M203 CRP initializePaymentAgreement petshop-30-agreements.spp:8 `0` -> `1` (2 tests, e.g. `initializePaymentAgreement profile A [recorded]`)
- killed: M204 RQD checkFundingAmount petshop-scene-fundShopWallet.spp:4 `require(walletFundingAgreement.amount > 0, RejectionCode.INVALID_FUNDING_AMOUNT);` -> `;` (2 tests, e.g. `checkFundingAmount #2 walletFundingAgreement.amount=-0.01 -> rejected INVALID_FUNDING_AMOUNT`)
- killed: M205 RCR checkFundingAmount petshop-scene-fundShopWallet.spp:4 `RejectionCode.INVALID_FUNDING_AMOUNT` -> `RejectionCode.ADDRESS_REQUIRED` (2 tests, e.g. `checkFundingAmount #2 walletFundingAgreement.amount=-0.01 -> rejected INVALID_FUNDING_AMOUNT`)
- killed: M206 ROR checkFundingAmount petshop-scene-fundShopWallet.spp:4 `>` -> `>=` (1 tests, e.g. `checkFundingAmount #3 walletFundingAgreement.amount=0.00 -> rejected INVALID_FUNDING_AMOUNT`)
- killed: M207 CRP checkFundingAmount petshop-scene-fundShopWallet.spp:4 `0` -> `1` (1 tests, e.g. `checkFundingAmount #1 baseline walletFundingAgreement.amount=0.01 -> accepted`)
- killed: M208 QTD transferWalletFunds petshop-scene-fundShopWallet.spp:14 `settlementAccount.balance -> buyer.wallet` -> `buyer.wallet -> settlementAccount.balance` (2 tests, e.g. `transferWalletFunds moves 30 [conservation]`)
- killed: M209 QTA transferWalletFunds petshop-scene-fundShopWallet.spp:14 `walletFundingAgreement.amount` -> `(walletFundingAgreement.amount) + 1` (2 tests, e.g. `transferWalletFunds moves 30 [conservation]`)
- killed: M210 RQD checkReservationQuantity petshop-35-reservation.spp:13 `require(petReservationAgreement.quantity > 0, RejectionCode.INVALID_QUANTITY);` -> `;` (2 tests, e.g. `checkReservationQuantity #2 petReservationAgreement.quantity=-1 -> rejected INVALID_QUANTITY`)
- killed: M211 RCR checkReservationQuantity petshop-35-reservation.spp:13 `RejectionCode.INVALID_QUANTITY` -> `RejectionCode.ADDRESS_REQUIRED` (2 tests, e.g. `checkReservationQuantity #2 petReservationAgreement.quantity=-1 -> rejected INVALID_QUANTITY`)
- killed: M212 ROR checkReservationQuantity petshop-35-reservation.spp:13 `>` -> `>=` (1 tests, e.g. `checkReservationQuantity #3 petReservationAgreement.quantity=0 -> rejected INVALID_QUANTITY`)
- killed: M213 CRP checkReservationQuantity petshop-35-reservation.spp:13 `0` -> `1` (1 tests, e.g. `checkReservationQuantity #1 baseline petReservationAgreement.quantity=1 -> accepted`)
- survived (service has no generated test): M214 CNG rejectPetReservation petshop-35-reservation.spp:40 `item.goods.sku == petReservationAgreement.goods.sku
            && item.available < petReservationAgreement.quantity` -> `!(item.goods.sku == petReservationAgreement.goods.sku
            && item.available < petReservationAgreement.quantity)`
- survived (service has no generated test): M215 LCR rejectPetReservation petshop-35-reservation.spp:41 `&&` -> `||`
- survived (service has no generated test): M216 ROR rejectPetReservation petshop-35-reservation.spp:40 `==` -> `!=`
- survived (service has no generated test): M217 ROR rejectPetReservation petshop-35-reservation.spp:41 `<` -> `<=`
- killed: M218 RQD checkReturnRequest petshop-05-checks.spp:4 `require(shopOrder.status == OrderStatus.DELIVERED, RejectionCode.ORDER_NOT_RETURNABLE);` -> `;` (7 tests, e.g. `checkReturnRequest #2 shopOrder.status=UNPAID -> rejected ORDER_NOT_RETURNABLE`)
- killed: M219 RCR checkReturnRequest petshop-05-checks.spp:4 `RejectionCode.ORDER_NOT_RETURNABLE` -> `RejectionCode.ADDRESS_REQUIRED` (7 tests, e.g. `checkReturnRequest #2 shopOrder.status=UNPAID -> rejected ORDER_NOT_RETURNABLE`)
- killed: M220 ROR checkReturnRequest petshop-05-checks.spp:4 `==` -> `!=` (8 tests, e.g. `checkReturnRequest #1 baseline shopOrder.status=DELIVERED -> accepted`)
- killed: M221 RQD checkReturnApproval petshop-05-checks.spp:8 `require(shopOrder.status == OrderStatus.RETURN_REQUESTED, RejectionCode.RETURN_NOT_REQUESTED);` -> `;` (7 tests, e.g. `checkReturnApproval #2 shopOrder.status=UNPAID -> rejected RETURN_NOT_REQUESTED`)
- killed: M222 RCR checkReturnApproval petshop-05-checks.spp:8 `RejectionCode.RETURN_NOT_REQUESTED` -> `RejectionCode.ADDRESS_REQUIRED` (7 tests, e.g. `checkReturnApproval #2 shopOrder.status=UNPAID -> rejected RETURN_NOT_REQUESTED`)
- killed: M223 ROR checkReturnApproval petshop-05-checks.spp:8 `==` -> `!=` (8 tests, e.g. `checkReturnApproval #1 baseline shopOrder.status=RETURN_REQUESTED -> accepted`)
- survived (service has no generated test): M224 CNG checkSoldInventory petshop-05-checks.spp:15 `stock.goods.sku == line.goods.sku` -> `!(stock.goods.sku == line.goods.sku)`
- survived (service has no generated test): M225 ROR checkSoldInventory petshop-05-checks.spp:15 `==` -> `!=`
- survived (service has no generated test): M226 CRP checkSoldInventory petshop-05-checks.spp:16 `0` -> `1`
- survived (service has no generated test): M227 CNG checkSoldInventory petshop-05-checks.spp:18 `ordered.goods.sku == line.goods.sku` -> `!(ordered.goods.sku == line.goods.sku)`
- survived (service has no generated test): M228 ROR checkSoldInventory petshop-05-checks.spp:18 `==` -> `!=`
- survived (service has no generated test): M229 AOR checkSoldInventory petshop-05-checks.spp:19 `+=` -> `-=`
- survived (service has no generated test): M230 RQD checkSoldInventory petshop-05-checks.spp:22 `require(stock.sold >= needed, RejectionCode.SOLD_STOCK_MISSING);` -> `;`
- survived (service has no generated test): M231 RCR checkSoldInventory petshop-05-checks.spp:22 `RejectionCode.SOLD_STOCK_MISSING` -> `RejectionCode.ADDRESS_REQUIRED`
- survived (service has no generated test): M232 ROR checkSoldInventory petshop-05-checks.spp:22 `>=` -> `>`
- survived (service has no generated test): M233 RQD checkSoldInventory petshop-05-checks.spp:26 `require(found, RejectionCode.INVENTORY_ITEM_NOT_FOUND);` -> `;`
- survived (service has no generated test): M234 RCR checkSoldInventory petshop-05-checks.spp:26 `RejectionCode.INVENTORY_ITEM_NOT_FOUND` -> `RejectionCode.ADDRESS_REQUIRED`
- killed: M235 RQD checkReturnRequestAgreementInput petshop-05-checks.spp:31 `require(returnRequestAgreement.reason != BLANK, RejectionCode.REASON_REQUIRED);` -> `;` (1 tests, e.g. `checkReturnRequestAgreementInput #2 returnRequestAgreement.reason=<unset> -> rejected REASON_REQUIRED`)
- killed: M236 RCR checkReturnRequestAgreementInput petshop-05-checks.spp:31 `RejectionCode.REASON_REQUIRED` -> `RejectionCode.ADDRESS_REQUIRED` (1 tests, e.g. `checkReturnRequestAgreementInput #2 returnRequestAgreement.reason=<unset> -> rejected REASON_REQUIRED`)
- killed: M237 ROR checkReturnRequestAgreementInput petshop-05-checks.spp:31 `!=` -> `==` (2 tests, e.g. `checkReturnRequestAgreementInput #1 baseline returnRequestAgreement.reason=X1 -> accepted`)
- survived (service has no generated test): M238 QTD refundReturnFunds petshop-10-services.spp:5 `merchant.cash -> buyer.wallet` -> `buyer.wallet -> merchant.cash`
- survived (service has no generated test): M239 QTA refundReturnFunds petshop-10-services.spp:5 `returnRefundAgreement.refundAmount` -> `(returnRefundAgreement.refundAmount) + 1`
- killed: M240 CRP prepareReturnApproval petshop-20-calculations.spp:13 `0` -> `1` (2 tests, e.g. `prepareReturnApproval profile A [recorded]`)
- survived: M241 AOR prepareReturnApproval petshop-20-calculations.spp:15 `+=` -> `-=`
- killed: M242 CRP initializeReturnRefundAgreement petshop-30-agreements.spp:21 `0` -> `1` (2 tests, e.g. `initializeReturnRefundAgreement profile A [recorded]`)
- killed: M243 CRP initializeReturnRefundAgreement petshop-30-agreements.spp:22 `0` -> `1` (2 tests, e.g. `initializeReturnRefundAgreement profile A [recorded]`)

## Services not generated

- check checkQuotationInput: statement other than require: int
- check checkReservedInventory: statement other than require: for
- calculate quoteOrder: participant collection
- calculate initializeCatalog: participant collection
- calculate initializeReturnRequestAgreement: no scalar participant output
- check checkOrderReservation: statement other than require: for
- calculate removeCartProduct: no scalar participant output
- calculate initializeCartRemovalAgreement: no scalar participant output
- calculate initializeCartClearingAgreement: no scalar participant output
- calculate addCartProduct: no scalar participant output
- check checkNewCustomer: non-scalar buyer
- calculate initializeCartQuantityAgreement: no scalar participant output
- calculate rejectPetReservation: participant collection
- calculate initializeProfileAgreement: no scalar participant output
- calculate initializeCartAdditionAgreement: no scalar participant output
- calculate captureCartLines: participant collection
- check checkCart: non-scalar cart.buyer
- check checkSoldInventory: statement other than require: for
- calculate locateBuyerCart: no scalar participant output
- calculate initializeDeliveryAgreement: no scalar participant output
- calculate prepareInventorySelection: participant collection
- calculate prepareReservationInventory: participant collection
- calculate filterProducts: participant collection
- calculate initializeRegistrationAgreement: no scalar participant output
- check checkOrderOwner: non-scalar shopOrder.buyer
- calculate prepareOrderInventory: participant collection
- calculate clearCartProducts: no scalar participant output
- calculate prepareStockReceipt: no scalar participant output
- calculate setCartProductQuantity: no scalar participant output
- calculate registerCustomer: no scalar participant output

## Rule-derived tests the current build disagrees with (dropped, to review)

- `refundCancellationFunds moves 30 [conservation]`: src/test/spp/generated.spptest:882: refundCancellationFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundCancellationFunds moves 1 [conservation]`: src/test/spp/generated.spptest:891: refundCancellationFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundReturnFunds moves 30 [conservation]`: src/test/spp/generated.spptest:1565: refundReturnFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `refundReturnFunds moves 1 [conservation]`: src/test/spp/generated.spptest:1574: refundReturnFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `payOrderFunds moves 30 [conservation]`: src/test/spp/generated.spptest:1583: payOrderFunds moves 30 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.
- `payOrderFunds moves 1 [conservation]`: src/test/spp/generated.spptest:1592: payOrderFunds moves 1 [conservation]: expect accepted /   expected: accepted /   actual:   rejected Quantum object identity for Merchant is incomplete: APP DDL table SHOP_MERCHANTS requires platform primary key [merchantRowId], missing [merchantRowId]. Bind the Role performer identity and current Contract composition before execution.

## Calculations that could not be recorded


Elapsed: 15 min, 4 parallel builds
