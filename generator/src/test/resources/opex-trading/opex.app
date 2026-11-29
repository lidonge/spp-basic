domain opex;
application opexApp { deploy opex; }
transactions { default at resource records; }

tables entities {
    table MARKETS(Market) { primarykey(Market.symbol); }
    table ASSETS(Asset) { primarykey(Asset.code); }
    table CONTRACTS(TraderContract) { primarykey(TraderContract.trader); }
    table POSITIONS(Position) { primarykey(Position.account); }
    table GATEWAYS(Gateway) { primarykey(Gateway.asset); }
}
quantumStore values { attribute Position.balance; attribute Gateway.balance; }

// Market binding: names only. Asset codes and ticks are facts of Market; positions are Position rows.
markets exchangeMarkets for Market {
    key symbol;
    payment paymentAsset;  commodity commodityAsset;
    priceTick priceTick;   quantityTick quantityTick;
    position Position(account) balance owner trader asset asset;
    feeAccount FeeAccount(asset) balance;
}
scope { local {
    order resource(tradingUnits) placeLimit;
    order resource(tradingUnits) placeMarket;
    order resource(tradingUnits) cancelResting;
    quantum resource(tradingUnits, Gateway.balance, Position.balance) creditDeposit;
    quantum resource(tradingUnits, Position.balance, Gateway.balance) debitWithdrawal;
} }
