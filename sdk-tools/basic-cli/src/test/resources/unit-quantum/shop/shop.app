domain shop;
application quantumShop { environment testing { deploy shop; transactions { mode: LOCAL; resource: shopDb; } } }
transactions { default at resource shopDb; }
tables roles {
    table SHOP_BASKETS(Basket) { primarykey(Basket.code); }
    table SHOP_BUYERS(Buyer) { primarykey(Buyer.membershipNumber); }
    table SHOP_MERCHANTS(Merchant) { primarykey(Merchant.merchantCode); }
    table SHOP_PARTNERS(Partner) { primarykey(Partner.partnerCode); }
}
scope { local { pay; payUnnamed; payEither; paySplit; payShared; payChecked; payEach; payBasket; payMore; payBack; paySkip;
    checkout; checkoutUnnamed; checkoutEither; checkoutSplit; checkoutShared; checkoutChecked; checkoutEach; checkoutMore; checkoutBack; checkoutSkip; } }
