package com.servpp.lang.models.app;

/**
 * APP binding of a market participant to the order engine: {@code markets name for Market { ... }}. It only maps
 * names. Ticks, asset codes and keys stay facts of the S++ participants; the binding says which fact is which.
 */
public final class MarketBinding {
    /** The account position the engine debits and credits: {@code position Position(id) balance owner user asset asset;}. */
    public static final class Position {
        public final String entity, keyFact, quantumFact;
        public String ownerFact, assetFact;
        public Position(String entity, String keyFact, String quantumFact) {
            this.entity = entity; this.keyFact = keyFact; this.quantumFact = quantumFact;
        }
    }
    /** Platform fee account, one per asset: {@code feeAccount FeeAccount(asset) balance;}. Owned by the engine. */
    public record FeeAccount(String entity, String keyFact, String quantumFact) { }

    public final String name;
    public final String marketType;
    public final String sourceLocation;
    /** Fact names of the market participant. */
    public String keyFact, paymentFact, commodityFact, priceTickFact, quantityTickFact;
    public Position position;
    public FeeAccount feeAccount;

    public MarketBinding(String name, String marketType, String sourceLocation) {
        this.name = name; this.marketType = marketType; this.sourceLocation = sourceLocation;
    }
}
