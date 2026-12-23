domain shop;
application shopDemo { environment testing { deploy shop; transactions { mode: LOCAL; resource: shopResource; } } }
tables roles {
    table SHOP_BUYERS(Buyer) { primarykey(Buyer.membershipNumber); }
    table SHOP_PARTNERS(Partner) { primarykey notnull String(1) partnerRowId; index byName(Partner.partnerName); }
    table SHOP_MERCHANTS(Merchant) { primarykey notnull String merchantRowId; index byName(Merchant.tradingName); }
}
transactions { default at resource shopResource; }
scope { local {
    pay;
    payAll;
    settle;
    repository buyer where (membershipNumber == buyer.membershipNumber) using records findBuyer;
    repository partner where (partnerName == partner.partnerName) using records findPartner;
    repository merchant where (tradingName == merchant.tradingName) using records findMerchant;
} }
