domain shop;
play Merchant by people.Person { customerNumber = customerNumber; name = name; }
play Partner by people.Person { customerNumber = customerNumber; name = name; }
transactions { default at resource keyDb; }
tables roles {
    table SHOP_BUYERS(Buyer) { primarykey(Buyer.membershipNumber); }
    table SHOP_MERCHANTS(Merchant) { primarykey notnull String merchantRowId; }
    table SHOP_PARTNERS(Partner) { primarykey notnull String(1) partnerRowId; }
}
scope { local { pay; settle; payUnnamed; nameMerchant; findBuyer; showBuyer; } }
