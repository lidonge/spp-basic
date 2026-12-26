domain shop;
application unsettledShop { environment testing { deploy shop; transactions { mode: LOCAL; resource: shopDb; } } }
transactions { default at resource shopDb; }
tables roles {
    table SHOP_BUYERS(Buyer) { primarykey(Buyer.membershipNumber); }
    table SHOP_MERCHANTS(Merchant) { primarykey(Merchant.merchantCode); }
}
tables entities { table SHOP_DEPOSITS(Deposit) { primarykey(Deposit.depositNumber); } }
scope { local { payBound; payHalf; checkoutBound; checkoutHalf; findBuyer; showBuyer; } }
