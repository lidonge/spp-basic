package spp.gen.opexv11;

import com.servpp.calc.CalcRejection;
import com.servpp.hosted.spi.HostedPushInvocation;
import com.servpp.hosted.spi.HostedPushRow;
import com.servpp.hosted.spi.HostedPushRow.LocalArray;
import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.HostedPushNumbers;
import com.servpp.hosted.spi.HostedPushUnit;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class Push_OrderBook implements HostedPushUnit {
    private static final BigDecimal $decimal0 = HostedPushNumbers.literal("0");

    public boolean typedStorage() { return true; }
public HostedPushRow newRow(String type) {
if ("OrderRequest".equals(type)) return new Row_OrderRequest();
if ("TraderContract".equals(type)) return new Row_TraderContract();
if ("Position".equals(type)) return new Row_Position();
if ("Settlement".equals(type)) return new Row_Settlement();
if ("MarketAccount".equals(type)) return new Row_MarketAccount();
if ("BookQueue".equals(type)) return new Row_BookQueue();
if ("QueueItem".equals(type)) return new Row_QueueItem();
if ("MatchReport".equals(type)) return new Row_MatchReport();
if ("Fill".equals(type)) return new Row_Fill();
if ("Remainder".equals(type)) return new Row_Remainder();
if ("Market".equals(type)) return new Row_Market();
if ("CancelRequest".equals(type)) return new Row_CancelRequest();
if ("CancelTicket".equals(type)) return new Row_CancelTicket();
return null; }
public String[] storageTypes() { return new String[] {"OrderRequest", "TraderContract", "Position", "Settlement", "MarketAccount", "BookQueue", "QueueItem", "MatchReport", "Fill", "Remainder", "Market", "CancelRequest", "CancelTicket"}; }
public boolean acyclicStorage() { return true; }
public boolean fastStorage() { return true; }
private static final class Row_OrderRequest extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "OrderRequest"; }
private static final String[] FIELDS = {"orderId", "acceptNo", "acceptTs", "price", "quantity", "tif", "orderType", "defaultMarketPrice", "budget"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private Long field_acceptNo;
private Long field_acceptTs;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_price); field_price = value; }
private PushDecimal.Int128 field_quantity;
private String field_tif;
private String field_orderType;
private Boolean field_defaultMarketPrice;
private PushDecimal.Int128 field_budget;
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_price, 10);
case 4: return HostedPushNumbers.decimal(field_quantity, 14);
case 5: return field_tif;
case 6: return field_orderType;
case 7: return field_defaultMarketPrice;
case 8: return HostedPushNumbers.decimal(field_budget, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_quantity = HostedPushNumbers.wideValue(value, 32, 14); return;
case 5: field_tif = (String) value; return;
case 6: field_orderType = (String) value; return;
case 7: field_defaultMarketPrice = (Boolean) value; return;
case 8: field_budget = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 18;
case 4: return 32;
case 8: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 3: return 10;
case 4: return 14;
case 8: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_TraderContract extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "TraderContract"; }
private static final String[] FIELDS = {"makerRate", "takerRate"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private long field_makerRate = HostedPushNumbers.ABSENT;
private void write_field_makerRate(HostedPushInvocation call, long value) { if (field_makerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 0, field_makerRate); field_makerRate = value; }
private long field_takerRate = HostedPushNumbers.ABSENT;
private void write_field_takerRate(HostedPushInvocation call, long value) { if (field_takerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 1, field_takerRate); field_takerRate = value; }
public Object field(int slot) { switch (slot) {
case 0: return HostedPushNumbers.decimal(field_makerRate, 6);
case 1: return HostedPushNumbers.decimal(field_takerRate, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 1: field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 0: field_makerRate = value; return;
case 1: field_takerRate = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 0: return 8;
case 1: return 8;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 0: return 6;
case 1: return 6;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Position extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "Position"; }
private static final String[] FIELDS = {"account", "trader", "balance"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_account;
private String field_trader;
private PushDecimal.Int128 field_balance;
public Object field(int slot) { switch (slot) {
case 0: return field_account;
case 1: return field_trader;
case 2: return HostedPushNumbers.decimal(field_balance, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_account = (String) value; return;
case 1: field_trader = (String) value; return;
case 2: field_balance = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 2: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Settlement extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "Settlement"; }
private static final String[] FIELDS = {"receive"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {0};
public int[] storageLinks() { return LINKS; }
private Row_Position field_receive;
public Object field(int slot) { switch (slot) {
case 0: return field_receive;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_receive = (Row_Position) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
default: return 0; } }
public int scale(int slot) { switch (slot) {
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_MarketAccount extends HostedPushRow {
public String storageType() { return "MarketAccount"; }
private static final String[] FIELDS = {"symbol", "cash", "baseFee", "quoteFee", "bids", "asks", "fresh"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {2, 3, 4, 5, 6};
public int[] storageLinks() { return LINKS; }
private String field_symbol;
private PushDecimal.Int128 field_cash;
private Row_Position field_baseFee;
private Row_Position field_quoteFee;
private Array<Row_BookQueue> field_bids;
private Array<Row_BookQueue> field_asks;
private Array<Row_QueueItem> field_fresh;
public Object field(int slot) { switch (slot) {
case 0: return field_symbol;
case 1: return HostedPushNumbers.decimal(field_cash, 14);
case 2: return field_baseFee;
case 3: return field_quoteFee;
case 4: return field_bids;
case 5: return field_asks;
case 6: return field_fresh;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_symbol = (String) value; return;
case 1: field_cash = HostedPushNumbers.wideValue(value, 32, 14); return;
case 2: field_baseFee = (Row_Position) value; return;
case 3: field_quoteFee = (Row_Position) value; return;
case 4: field_bids = (Array<Row_BookQueue>) value; return;
case 5: field_asks = (Array<Row_BookQueue>) value; return;
case 6: field_fresh = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 1: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
case 4: return 0;
case 5: return 0;
default: return -1; } }
}
private static final class Row_BookQueue extends HostedPushRow {
public boolean retirable() { return retirable_BookQueue(this); }
public String storageType() { return "BookQueue"; }
private static final String[] FIELDS = {"price", "items"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {1};
public int[] storageLinks() { return LINKS; }
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 0, field_price); field_price = value; }
private Array<Row_QueueItem> field_items;
public Object field(int slot) { switch (slot) {
case 0: return HostedPushNumbers.decimal(field_price, 10);
case 1: return field_items;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 1: field_items = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 0: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 0: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 0: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
case 1: return 1;
default: return -1; } }
}
private static final class Row_QueueItem extends HostedPushRow {
public boolean retirable() { return retirable_QueueItem(this); }
public String storageType() { return "QueueItem"; }
private static final String[] FIELDS = {"orderId", "acceptNo", "acceptTs", "price", "budget", "side", "tif", "makerRate", "takerRate", "pay", "receive", "qty", "claim", "improvement"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {9, 10};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private Long field_acceptNo;
private Long field_acceptTs;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_price); field_price = value; }
private PushDecimal.Int128 field_budget;
private String field_side;
private String field_tif;
private long field_makerRate = HostedPushNumbers.ABSENT;
private void write_field_makerRate(HostedPushInvocation call, long value) { if (field_makerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_makerRate); field_makerRate = value; }
private long field_takerRate = HostedPushNumbers.ABSENT;
private void write_field_takerRate(HostedPushInvocation call, long value) { if (field_takerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 8, field_takerRate); field_takerRate = value; }
private Row_Position field_pay;
private Row_Position field_receive;
private PushDecimal.Int128 field_qty;
private PushDecimal.Int128 field_claim;
private PushDecimal.Int128 field_improvement;
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_price, 10);
case 4: return HostedPushNumbers.decimal(field_budget, 14);
case 5: return field_side;
case 6: return field_tif;
case 7: return HostedPushNumbers.decimal(field_makerRate, 6);
case 8: return HostedPushNumbers.decimal(field_takerRate, 6);
case 9: return field_pay;
case 10: return field_receive;
case 11: return HostedPushNumbers.decimal(field_qty, 14);
case 12: return HostedPushNumbers.decimal(field_claim, 14);
case 13: return HostedPushNumbers.decimal(field_improvement, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_budget = HostedPushNumbers.wideValue(value, 32, 14); return;
case 5: field_side = (String) value; return;
case 6: field_tif = (String) value; return;
case 7: field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 8: field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 9: field_pay = (Row_Position) value; return;
case 10: field_receive = (Row_Position) value; return;
case 11: field_qty = HostedPushNumbers.wideValue(value, 32, 14); return;
case 12: field_claim = HostedPushNumbers.wideValue(value, 32, 14); return;
case 13: field_improvement = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
case 7: field_makerRate = value; return;
case 8: field_takerRate = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 18;
case 4: return 32;
case 7: return 8;
case 8: return 8;
case 11: return 32;
case 12: return 32;
case 13: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 3: return 10;
case 4: return 14;
case 7: return 6;
case 8: return 6;
case 11: return 14;
case 12: return 14;
case 13: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 11: return true;
case 12: return true;
case 13: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_MatchReport extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "MatchReport"; }
private static final String[] FIELDS = {"fills", "canceled", "killed"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {0, 1, 2};
public int[] storageLinks() { return LINKS; }
private Array<Row_Fill> field_fills;
private Array<Row_Remainder> field_canceled;
private Array<Row_Remainder> field_killed;
public Object field(int slot) { switch (slot) {
case 0: return field_fills;
case 1: return field_canceled;
case 2: return field_killed;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_fills = (Array<Row_Fill>) value; return;
case 1: field_canceled = (Array<Row_Remainder>) value; return;
case 2: field_killed = (Array<Row_Remainder>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
default: return 0; } }
public int scale(int slot) { switch (slot) {
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Fill extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "Fill"; }
private static final String[] FIELDS = {"bidId", "askId", "price", "quantity", "buyerFee", "sellerFee"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_bidId;
private String field_askId;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_price); field_price = value; }
private PushDecimal.Int128 field_quantity;
private PushDecimal.Int128 field_buyerFee;
private PushDecimal.Int128 field_sellerFee;
public Object field(int slot) { switch (slot) {
case 0: return field_bidId;
case 1: return field_askId;
case 2: return HostedPushNumbers.decimal(field_price, 10);
case 3: return HostedPushNumbers.decimal(field_quantity, 14);
case 4: return HostedPushNumbers.decimal(field_buyerFee, 14);
case 5: return HostedPushNumbers.decimal(field_sellerFee, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_bidId = (String) value; return;
case 1: field_askId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_quantity = HostedPushNumbers.wideValue(value, 32, 14); return;
case 4: field_buyerFee = HostedPushNumbers.wideValue(value, 32, 14); return;
case 5: field_sellerFee = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
case 3: return 32;
case 4: return 32;
case 5: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 10;
case 3: return 14;
case 4: return 14;
case 5: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Remainder extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "Remainder"; }
private static final String[] FIELDS = {"orderId", "quantity"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private PushDecimal.Int128 field_quantity;
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return HostedPushNumbers.decimal(field_quantity, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_quantity = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Market extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "Market"; }
private static final String[] FIELDS = {"baseScale", "quoteScale", "available", "limitEnabled", "marketEnabled", "priceTick", "quantityTick", "minOrder", "maxOrder"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private Integer field_baseScale;
private Integer field_quoteScale;
private Boolean field_available;
private Boolean field_limitEnabled;
private Boolean field_marketEnabled;
private long field_priceTick = HostedPushNumbers.ABSENT;
private void write_field_priceTick(HostedPushInvocation call, long value) { if (field_priceTick == value) { call.touchRow(this); return; } call.beforeWord(this, 5, field_priceTick); field_priceTick = value; }
private PushDecimal.Int128 field_quantityTick;
private PushDecimal.Int128 field_minOrder;
private PushDecimal.Int128 field_maxOrder;
public Object field(int slot) { switch (slot) {
case 0: return field_baseScale;
case 1: return field_quoteScale;
case 2: return field_available;
case 3: return field_limitEnabled;
case 4: return field_marketEnabled;
case 5: return HostedPushNumbers.decimal(field_priceTick, 10);
case 6: return HostedPushNumbers.decimal(field_quantityTick, 14);
case 7: return HostedPushNumbers.decimal(field_minOrder, 14);
case 8: return HostedPushNumbers.decimal(field_maxOrder, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_baseScale = HostedPushNumbers.intValue(value); return;
case 1: field_quoteScale = HostedPushNumbers.intValue(value); return;
case 2: field_available = (Boolean) value; return;
case 3: field_limitEnabled = (Boolean) value; return;
case 4: field_marketEnabled = (Boolean) value; return;
case 5: field_priceTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 6: field_quantityTick = HostedPushNumbers.wideValue(value, 32, 14); return;
case 7: field_minOrder = HostedPushNumbers.wideValue(value, 32, 14); return;
case 8: field_maxOrder = HostedPushNumbers.wideValue(value, 32, 14); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 5: field_priceTick = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 5: return 18;
case 6: return 32;
case 7: return 32;
case 8: return 32;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 5: return 10;
case 6: return 14;
case 7: return 14;
case 8: return 14;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_CancelRequest extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "CancelRequest"; }
private static final String[] FIELDS = {"trader", "orderId", "price", "side"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_trader;
private String field_orderId;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_price); field_price = value; }
private String field_side;
public Object field(int slot) { switch (slot) {
case 0: return field_trader;
case 1: return field_orderId;
case 2: return HostedPushNumbers.decimal(field_price, 10);
case 3: return field_side;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_trader = (String) value; return;
case 1: field_orderId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_side = (String) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_CancelTicket extends HostedPushRow {
public boolean tracksRetirement() { return false; }
public String storageType() { return "CancelTicket"; }
private static final String[] FIELDS = {"cancelled"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_cancelled;
public Object field(int slot) { switch (slot) {
case 0: return field_cancelled;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_cancelled = (String) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
default: return 0; } }
public int scale(int slot) { switch (slot) {
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}

    public int parameterCount(String service) {
        if ("recordBuy".equals(service)) return 5;
if ("recordSell".equals(service)) return 5;
if ("reconcile".equals(service)) return 3;
if ("cancelOrder".equals(service)) return 3;

        return -1;
    }
        public int bindingCount(String service) {
        if ("recordBuy".equals(service)) return 6;
if ("recordSell".equals(service)) return 6;

        return parameterCount(service);
    }

    public Object[] bind(String service, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) {
Row_OrderRequest parameter_request = call.create(new Row_OrderRequest());
Row_TraderContract parameter_rates = call.create(new Row_TraderContract());
Row_Position parameter_pay = (Row_Position) call.keyed(1, 2);
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(0, 4);
Row_Position parameter_settlement_receive = (Row_Position) call.keyed(11, 2);
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
parameter_rates.field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(2)), 6, 100000000L, RoundingMode.DOWN);
parameter_rates.field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(3)), 6, 100000000L, RoundingMode.DOWN);
{ Object value = call.input(4); parameter_request.field_acceptNo = HostedPushNumbers.longValue(value); }
{ Object value = call.input(5); parameter_request.field_acceptTs = HostedPushNumbers.longValue(value); }
{ Object value = call.input(6); parameter_request.field_budget = HostedPushNumbers.wideValue(value, 32, 14); }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(8)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(9); parameter_request.field_quantity = HostedPushNumbers.wideValue(value, 32, 14); }
{ Object value = call.input(10); parameter_request.field_tif = (String) value; }
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market, null};
}
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = call.create(new Row_OrderRequest());
Row_TraderContract parameter_rates = call.create(new Row_TraderContract());
Row_Position parameter_pay = (Row_Position) call.keyed(1, 2);
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(0, 4);
Row_Position parameter_settlement_receive = (Row_Position) call.keyed(11, 2);
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
parameter_rates.field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(2)), 6, 100000000L, RoundingMode.DOWN);
parameter_rates.field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(3)), 6, 100000000L, RoundingMode.DOWN);
{ Object value = call.input(4); parameter_request.field_acceptNo = HostedPushNumbers.longValue(value); }
{ Object value = call.input(5); parameter_request.field_acceptTs = HostedPushNumbers.longValue(value); }
{ Object value = call.input(6); parameter_request.field_budget = HostedPushNumbers.wideValue(value, 32, 14); }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(8)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(9); parameter_request.field_quantity = HostedPushNumbers.wideValue(value, 32, 14); }
{ Object value = call.input(10); parameter_request.field_tif = (String) value; }
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market, null};
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = call.create(new Row_Market());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(3, 4);
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
{ Object value = call.input(0); parameter_config.field_baseScale = HostedPushNumbers.intValue(value); }
{ Object value = call.input(1); parameter_config.field_quantityTick = HostedPushNumbers.wideValue(value, 32, 14); }
{ Object value = call.input(2); parameter_config.field_quoteScale = HostedPushNumbers.intValue(value); }
return new Object[] {parameter_config, parameter_market, parameter_report};
}
if ("cancelOrder".equals(service)) {
Row_CancelRequest parameter_cancellation = call.create(new Row_CancelRequest());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(4, 4);
Row_CancelTicket parameter_ticket = call.create(new Row_CancelTicket());
{ Object value = call.input(0); parameter_cancellation.field_orderId = (String) value; }
parameter_cancellation.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(1)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(2); parameter_cancellation.field_side = (String) value; }
{ Object value = call.input(3); parameter_cancellation.field_trader = (String) value; }
return new Object[] {parameter_cancellation, parameter_market, parameter_ticket};
}

        throw new IllegalArgumentException("PUSH_SERVICE_UNKNOWN");
    }
    public void execute(String service, Object[] arguments, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[3];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[4];
run_recordBuy(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
Object parameter_$sppSchedule0_key = parameter_market.field(0);
if (parameter_$sppSchedule0_key == null) throw new CalcRejection("PUSH_PARTICIPANT_NOT_FOUND");
Row_Market parameter_$sppSchedule0 = (Row_Market) call.resident("Market", parameter_$sppSchedule0_key);
Row_MatchReport parameter_$sppSchedule1 = call.create(new Row_MatchReport());
arguments[5] = parameter_$sppSchedule1;
run_reconcile(call, parameter_$sppSchedule0, parameter_market, parameter_$sppSchedule1);
return; }
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[3];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[4];
run_recordSell(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
Object parameter_$sppSchedule0_key = parameter_market.field(0);
if (parameter_$sppSchedule0_key == null) throw new CalcRejection("PUSH_PARTICIPANT_NOT_FOUND");
Row_Market parameter_$sppSchedule0 = (Row_Market) call.resident("Market", parameter_$sppSchedule0_key);
Row_MatchReport parameter_$sppSchedule1 = call.create(new Row_MatchReport());
arguments[5] = parameter_$sppSchedule1;
run_reconcile(call, parameter_$sppSchedule0, parameter_market, parameter_$sppSchedule1);
return; }
if ("reconcile".equals(service)) { run_reconcile(call, (Row_Market) arguments[0], (Row_MarketAccount) arguments[1], (Row_MatchReport) arguments[2]); return; }
if ("cancelOrder".equals(service)) { run_cancelOrder(call, (Row_CancelRequest) arguments[0], (Row_MarketAccount) arguments[1], (Row_CancelTicket) arguments[2]); return; }

        throw new IllegalArgumentException("PUSH_SERVICE_UNKNOWN");
    }
    public void results(String service, Object[] arguments, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[3];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[4];
Row_MatchReport parameter_$sppSchedule1 = (Row_MatchReport) arguments[5];
call.output(0, HostedPushRow.elements(parameter_$sppSchedule1.field_canceled));
call.output(1, HostedPushRow.elements(parameter_$sppSchedule1.field_fills));
call.output(2, HostedPushRow.elements(parameter_$sppSchedule1.field_killed));
return;
}
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[3];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[4];
Row_MatchReport parameter_$sppSchedule1 = (Row_MatchReport) arguments[5];
call.output(0, HostedPushRow.elements(parameter_$sppSchedule1.field_canceled));
call.output(1, HostedPushRow.elements(parameter_$sppSchedule1.field_fills));
call.output(2, HostedPushRow.elements(parameter_$sppSchedule1.field_killed));
return;
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = (Row_Market) arguments[0];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[1];
Row_MatchReport parameter_report = (Row_MatchReport) arguments[2];
call.output(0, HostedPushRow.elements(parameter_report.field_canceled));
call.output(1, HostedPushRow.elements(parameter_report.field_fills));
call.output(2, HostedPushRow.elements(parameter_report.field_killed));
return;
}
if ("cancelOrder".equals(service)) {
Row_CancelRequest parameter_cancellation = (Row_CancelRequest) arguments[0];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[1];
Row_CancelTicket parameter_ticket = (Row_CancelTicket) arguments[2];
call.output(0, parameter_ticket.field_cancelled);
return;
}

        throw new IllegalArgumentException("PUSH_SERVICE_UNKNOWN");
    }
    private static void run_recordBuy(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_0(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.appendWord(parameter_market, 4, local_level, HostedPushNumbers.requiredWord(local_level.field_price), 10, true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 5, "BUY");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptNo)).longValueExact()));
call.writeField(local_item, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptTs)).longValueExact()));
call.writeField(local_item, 6, parameter_request.field_tif);
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.writeField(local_item, 4, HostedPushNumbers.store(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_budget, 14)), 32, 14, RoundingMode.DOWN));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_acceptNo), false, true);
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source2 = parameter_pay; var $target3 = parameter_market;
PushDecimal.Int128 $wideAmount4 = null;
try { $wideAmount4 = HostedPushNumbers.scaleWide(HostedPushNumbers.productWide(Objects.requireNonNull(parameter_request.field_quantity), HostedPushNumbers.widenWord(HostedPushNumbers.requiredWord(parameter_request.field_price))), -10); } catch (ArithmeticException $exact) { }
BigDecimal $amount5 = $wideAmount4 == null ? (HostedPushNumbers.decimal(parameter_request.field_quantity, 14)).multiply(HostedPushNumbers.decimal(parameter_request.field_price, 10)) : null;
if (($wideAmount4 == null ? HostedPushNumbers.transferSign($amount5) : HostedPushNumbers.transferSign($wideAmount4)) != 0) {
if ($wideAmount4 == null) $wideAmount4 = HostedPushNumbers.transferWideAmount($amount5, 14);
var $debit6 = $wideAmount4 == null ? HostedPushNumbers.moveBeyondWide($source2.field_balance, $amount5, 32, 14, true) : HostedPushNumbers.moveWide($source2.field_balance, $wideAmount4, 32, true);
var $credit7 = $wideAmount4 == null ? HostedPushNumbers.moveBeyondWide($target3.field_cash, $amount5, 32, 14, false) : HostedPushNumbers.moveWide($target3.field_cash, $wideAmount4, 32, false);
call.writeWide($source2, 2, $source2.field_balance, $debit6);
call.writeWide($target3, 1, $target3.field_cash, $credit7);
} }
{ var $source8 = local_item; var $target9 = local_item;
PushDecimal.Int128 $wideAmount10 = null;
try { $wideAmount10 = Objects.requireNonNull(parameter_request.field_quantity); } catch (ArithmeticException $exact) { }
BigDecimal $amount11 = $wideAmount10 == null ? HostedPushNumbers.decimal(parameter_request.field_quantity, 14) : null;
if (($wideAmount10 == null ? HostedPushNumbers.transferSign($amount11) : HostedPushNumbers.transferSign($wideAmount10)) != 0) {
if ($wideAmount10 == null) $wideAmount10 = HostedPushNumbers.transferWideAmount($amount11, 14);
var $debit12 = $wideAmount10 == null ? HostedPushNumbers.moveBeyondWide($source8.field_qty, $amount11, 32, 14, true) : HostedPushNumbers.moveWide($source8.field_qty, $wideAmount10, 32, true);
var $credit13 = $wideAmount10 == null ? HostedPushNumbers.moveBeyondWide($target9.field_claim, $amount11, 32, 14, false) : HostedPushNumbers.moveWide($target9.field_claim, $wideAmount10, 32, false);
call.writeWide($source8, 11, $source8.field_qty, $debit12);
call.writeWide($target9, 12, $target9.field_claim, $credit13);
} }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_14(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.appendWord(parameter_market, 5, local_level, HostedPushNumbers.requiredWord(local_level.field_price), 10, true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 5, "SELL");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptNo)).longValueExact()));
call.writeField(local_item, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptTs)).longValueExact()));
call.writeField(local_item, 6, parameter_request.field_tif);
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.writeField(local_item, 4, HostedPushNumbers.store(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_budget, 14)), 32, 14, RoundingMode.DOWN));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_acceptNo), false, true);
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source16 = parameter_pay; var $target17 = local_item;
PushDecimal.Int128 $wideAmount18 = null;
try { $wideAmount18 = Objects.requireNonNull(parameter_request.field_quantity); } catch (ArithmeticException $exact) { }
BigDecimal $amount19 = $wideAmount18 == null ? HostedPushNumbers.decimal(parameter_request.field_quantity, 14) : null;
if (($wideAmount18 == null ? HostedPushNumbers.transferSign($amount19) : HostedPushNumbers.transferSign($wideAmount18)) != 0) {
if ($wideAmount18 == null) $wideAmount18 = HostedPushNumbers.transferWideAmount($amount19, 14);
var $debit20 = $wideAmount18 == null ? HostedPushNumbers.moveBeyondWide($source16.field_balance, $amount19, 32, 14, true) : HostedPushNumbers.moveWide($source16.field_balance, $wideAmount18, 32, true);
var $credit21 = $wideAmount18 == null ? HostedPushNumbers.moveBeyondWide($target17.field_qty, $amount19, 32, 14, false) : HostedPushNumbers.moveWide($target17.field_qty, $wideAmount18, 32, false);
call.writeWide($source16, 2, $source16.field_balance, $debit20);
call.writeWide($target17, 11, $target17.field_qty, $credit21);
} }
{ var $source22 = parameter_market; var $target23 = local_item;
PushDecimal.Int128 $wideAmount24 = null;
try { $wideAmount24 = HostedPushNumbers.scaleWide(HostedPushNumbers.productWide(Objects.requireNonNull(parameter_request.field_quantity), HostedPushNumbers.widenWord(HostedPushNumbers.requiredWord(parameter_request.field_price))), -10); } catch (ArithmeticException $exact) { }
BigDecimal $amount25 = $wideAmount24 == null ? (HostedPushNumbers.decimal(parameter_request.field_quantity, 14)).multiply(HostedPushNumbers.decimal(parameter_request.field_price, 10)) : null;
if (($wideAmount24 == null ? HostedPushNumbers.transferSign($amount25) : HostedPushNumbers.transferSign($wideAmount24)) != 0) {
if ($wideAmount24 == null) $wideAmount24 = HostedPushNumbers.transferWideAmount($amount25, 14);
var $debit26 = $wideAmount24 == null ? HostedPushNumbers.moveBeyondWide($source22.field_cash, $amount25, 32, 14, true) : HostedPushNumbers.moveWide($source22.field_cash, $wideAmount24, 32, true);
var $credit27 = $wideAmount24 == null ? HostedPushNumbers.moveBeyondWide($target23.field_claim, $amount25, 32, 14, false) : HostedPushNumbers.moveWide($target23.field_claim, $wideAmount24, 32, false);
call.writeWide($source22, 1, $source22.field_cash, $debit26);
call.writeWide($target23, 12, $target23.field_claim, $credit27);
} }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report) {
{ var $elements28 = List.<Row_Fill>of();
call.clear(parameter_report, 0);
for (var item : $elements28) { call.append(parameter_report, 0, item, null, false, false); }
}
{ var $elements29 = List.<Row_Remainder>of();
call.clear(parameter_report, 1);
for (var item : $elements29) { call.append(parameter_report, 1, item, null, false, false); }
}
{ var $elements30 = List.<Row_Remainder>of();
call.clear(parameter_report, 2);
for (var item : $elements30) { call.append(parameter_report, 2, item, null, false, false); }
}
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
boolean local_useBudget = Objects.equals(local_incoming.field_tif, "FOK_BUDGET");
BigDecimal local_budgetLeft = HostedPushNumbers.decimal(HostedPushNumbers.decimal(local_incoming.field_budget, 14));
BigDecimal local_avail = HostedPushNumbers.decimal($decimal0);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
for (var $cursor33 = iterate_31(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor33.hasNext();) {
var local_al = $cursor33.next();
{
for (Row_QueueItem local_ask : HostedPushRow.elements(local_al.field_items)) {
{
BigDecimal local_availableQty = HostedPushNumbers.decimal(HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty, 14), 14));
if (local_useBudget) {
{
local_availableQty = HostedPushNumbers.decimal((local_availableQty).min(((local_budgetLeft).divide(((HostedPushNumbers.decimal(local_al.field_price, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))));
local_budgetLeft = HostedPushNumbers.decimal((local_budgetLeft).subtract((local_availableQty).multiply(HostedPushNumbers.decimal(local_al.field_price, 10))));
}
} else {
}
local_avail = HostedPushNumbers.decimal((local_avail).add(local_availableQty));
}
}
}
}
}
} else {
{
for (var $cursor36 = iterate_34(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor36.hasNext();) {
var local_bl = $cursor36.next();
{
for (Row_QueueItem local_bid : HostedPushRow.elements(local_bl.field_items)) {
{
BigDecimal local_availableQty = HostedPushNumbers.decimal((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty, 14), 14)).negate());
if (local_useBudget) {
{
local_availableQty = HostedPushNumbers.decimal((local_availableQty).min(((local_budgetLeft).divide(((HostedPushNumbers.decimal(local_bl.field_price, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))));
local_budgetLeft = HostedPushNumbers.decimal((local_budgetLeft).subtract((local_availableQty).multiply(HostedPushNumbers.decimal(local_bl.field_price, 10))));
}
} else {
}
local_avail = HostedPushNumbers.decimal((local_avail).add(local_availableQty));
}
}
}
}
}
}
BigDecimal local_need = HostedPushNumbers.decimal((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_qty, 14), 14)).abs());
if (((local_avail).compareTo(local_need) < 0)) {
{
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
call.writeField(local_killed, 1, HostedPushNumbers.store(HostedPushNumbers.decimal(local_need), 32, 14, RoundingMode.DOWN));
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source37 = local_incoming; var $target38 = local_incoming;
PushDecimal.Int128 $wideAmount39 = null;
BigDecimal $amount40 = $wideAmount39 == null ? local_need : null;
if (($wideAmount39 == null ? HostedPushNumbers.transferSign($amount40) : HostedPushNumbers.transferSign($wideAmount39)) != 0) {
if ($wideAmount39 == null) $wideAmount39 = HostedPushNumbers.transferWideAmount($amount40, 14);
var $debit41 = $wideAmount39 == null ? HostedPushNumbers.moveBeyondWide($source37.field_claim, $amount40, 32, 14, true) : HostedPushNumbers.moveWide($source37.field_claim, $wideAmount39, 32, true);
var $credit42 = $wideAmount39 == null ? HostedPushNumbers.moveBeyondWide($target38.field_qty, $amount40, 32, 14, false) : HostedPushNumbers.moveWide($target38.field_qty, $wideAmount39, 32, false);
call.writeWide($source37, 12, $source37.field_claim, $debit41);
call.writeWide($target38, 11, $target38.field_qty, $credit42);
} }
{ var $source43 = parameter_market; var $target44 = local_incoming.field_pay;
PushDecimal.Int128 $wideAmount45 = null;
BigDecimal $amount46 = $wideAmount45 == null ? (local_need).multiply(HostedPushNumbers.decimal(local_incoming.field_price, 10)) : null;
if (($wideAmount45 == null ? HostedPushNumbers.transferSign($amount46) : HostedPushNumbers.transferSign($wideAmount45)) != 0) {
if ($wideAmount45 == null) $wideAmount45 = HostedPushNumbers.transferWideAmount($amount46, 14);
var $debit47 = $wideAmount45 == null ? HostedPushNumbers.moveBeyondWide($source43.field_cash, $amount46, 32, 14, true) : HostedPushNumbers.moveWide($source43.field_cash, $wideAmount45, 32, true);
var $credit48 = $wideAmount45 == null ? HostedPushNumbers.moveBeyondWide($target44.field_balance, $amount46, 32, 14, false) : HostedPushNumbers.moveWide($target44.field_balance, $wideAmount45, 32, false);
call.writeWide($source43, 1, $source43.field_cash, $debit47);
call.writeWide($target44, 2, $target44.field_balance, $credit48);
} }
}
} else {
{
{ var $source49 = local_incoming; var $target50 = local_incoming.field_pay;
PushDecimal.Int128 $wideAmount51 = null;
BigDecimal $amount52 = $wideAmount51 == null ? local_need : null;
if (($wideAmount51 == null ? HostedPushNumbers.transferSign($amount52) : HostedPushNumbers.transferSign($wideAmount51)) != 0) {
if ($wideAmount51 == null) $wideAmount51 = HostedPushNumbers.transferWideAmount($amount52, 14);
var $debit53 = $wideAmount51 == null ? HostedPushNumbers.moveBeyondWide($source49.field_qty, $amount52, 32, 14, true) : HostedPushNumbers.moveWide($source49.field_qty, $wideAmount51, 32, true);
var $credit54 = $wideAmount51 == null ? HostedPushNumbers.moveBeyondWide($target50.field_balance, $amount52, 32, 14, false) : HostedPushNumbers.moveWide($target50.field_balance, $wideAmount51, 32, false);
call.writeWide($source49, 11, $source49.field_qty, $debit53);
call.writeWide($target50, 2, $target50.field_balance, $credit54);
} }
{ var $source55 = local_incoming; var $target56 = parameter_market;
PushDecimal.Int128 $wideAmount57 = null;
try { $wideAmount57 = HostedPushNumbers.zeroWide(local_incoming.field_claim); } catch (ArithmeticException $exact) { }
BigDecimal $amount58 = $wideAmount57 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_claim, 14), 14) : null;
if (($wideAmount57 == null ? HostedPushNumbers.transferSign($amount58) : HostedPushNumbers.transferSign($wideAmount57)) != 0) {
if ($wideAmount57 == null) $wideAmount57 = HostedPushNumbers.transferWideAmount($amount58, 14);
var $debit59 = $wideAmount57 == null ? HostedPushNumbers.moveBeyondWide($source55.field_claim, $amount58, 32, 14, true) : HostedPushNumbers.moveWide($source55.field_claim, $wideAmount57, 32, true);
var $credit60 = $wideAmount57 == null ? HostedPushNumbers.moveBeyondWide($target56.field_cash, $amount58, 32, 14, false) : HostedPushNumbers.moveWide($target56.field_cash, $wideAmount57, 32, false);
call.writeWide($source55, 12, $source55.field_claim, $debit59);
call.writeWide($target56, 1, $target56.field_cash, $credit60);
} }
}
}
}
} else {
}
}
} else {
}
}
}
boolean local_done = false;
for (Row_BookQueue local_al : HostedPushRow.elements(parameter_market.field_asks)) {
{
if (local_done) {
{
break;
}
} else {
}
for (Row_QueueItem local_ask : HostedPushRow.elements(local_al.field_items)) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty) == 0)) {
{
continue;
}
} else {
}
boolean local_askBudget = ((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")));
for (var $cursor63 = iterate_61(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget); $cursor63.hasNext();) {
var local_bl = $cursor63.next();
{
for (Row_QueueItem local_bid : HostedPushRow.elements(local_bl.field_items)) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty) == 0)) {
{
break;
}
} else {
}
if ((HostedPushNumbers.signWide(local_bid.field_qty) == 0)) {
{
continue;
}
} else {
}
boolean local_bidFirst = (((HostedPushNumbers.integerWord(local_bid.field_acceptTs) < HostedPushNumbers.integerWord(local_ask.field_acceptTs))) || (((((HostedPushNumbers.integerWord(local_bid.field_acceptTs) == HostedPushNumbers.integerWord(local_ask.field_acceptTs))) && ((HostedPushNumbers.integerWord(local_bid.field_acceptNo) < HostedPushNumbers.integerWord(local_ask.field_acceptNo)))))));
long local_p = HostedPushNumbers.fitWord((local_bidFirst ? local_bl.field_price : local_al.field_price), 1000000000000000000L);
BigDecimal local_q = HostedPushNumbers.decimal(((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty, 14), 14)).negate()).min(HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty, 14), 14)));
boolean local_bidBudget = ((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")));
if (local_bidBudget) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((HostedPushNumbers.decimal(local_bid.field_budget, 14)).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))));
}
} else {
}
if (local_askBudget) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((HostedPushNumbers.decimal(local_ask.field_budget, 14)).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 14))));
}
} else {
}
if (((local_q).compareTo($decimal0) == 0)) {
{
continue;
}
} else {
}
BigDecimal local_buyerFee = HostedPushNumbers.decimal(((local_q).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_bid.field_makerRate, 6) : HostedPushNumbers.decimal(local_bid.field_takerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_baseScale)).intValueExact(), RoundingMode.UP));
BigDecimal local_sellerFee = HostedPushNumbers.decimal((((local_q).multiply(HostedPushNumbers.decimal(local_p, 10))).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_ask.field_takerRate, 6) : HostedPushNumbers.decimal(local_ask.field_makerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_quoteScale)).intValueExact(), RoundingMode.UP));
{ var $source64 = local_ask; var $target65 = local_bid;
PushDecimal.Int128 $wideAmount66 = null;
BigDecimal $amount67 = $wideAmount66 == null ? local_q : null;
if (($wideAmount66 == null ? HostedPushNumbers.transferSign($amount67) : HostedPushNumbers.transferSign($wideAmount66)) != 0 && $source64 != $target65) {
if ($wideAmount66 == null) $wideAmount66 = HostedPushNumbers.transferWideAmount($amount67, 14);
var $debit68 = $wideAmount66 == null ? HostedPushNumbers.moveBeyondWide($source64.field_qty, $amount67, 32, 14, true) : HostedPushNumbers.moveWide($source64.field_qty, $wideAmount66, 32, true);
var $credit69 = $wideAmount66 == null ? HostedPushNumbers.moveBeyondWide($target65.field_qty, $amount67, 32, 14, false) : HostedPushNumbers.moveWide($target65.field_qty, $wideAmount66, 32, false);
call.writeWide($source64, 11, $source64.field_qty, $debit68);
call.writeWide($target65, 11, $target65.field_qty, $credit69);
} }
{ var $source70 = local_bid; var $target71 = local_bid.field_receive;
PushDecimal.Int128 $wideAmount72 = null;
BigDecimal $amount73 = $wideAmount72 == null ? (local_q).subtract(local_buyerFee) : null;
if (($wideAmount72 == null ? HostedPushNumbers.transferSign($amount73) : HostedPushNumbers.transferSign($wideAmount72)) != 0) {
if ($wideAmount72 == null) $wideAmount72 = HostedPushNumbers.transferWideAmount($amount73, 14);
var $debit74 = $wideAmount72 == null ? HostedPushNumbers.moveBeyondWide($source70.field_claim, $amount73, 32, 14, true) : HostedPushNumbers.moveWide($source70.field_claim, $wideAmount72, 32, true);
var $credit75 = $wideAmount72 == null ? HostedPushNumbers.moveBeyondWide($target71.field_balance, $amount73, 32, 14, false) : HostedPushNumbers.moveWide($target71.field_balance, $wideAmount72, 32, false);
call.writeWide($source70, 12, $source70.field_claim, $debit74);
call.writeWide($target71, 2, $target71.field_balance, $credit75);
} }
{ var $source76 = local_bid; var $target77 = parameter_market.field_baseFee;
PushDecimal.Int128 $wideAmount78 = null;
BigDecimal $amount79 = $wideAmount78 == null ? local_buyerFee : null;
if (($wideAmount78 == null ? HostedPushNumbers.transferSign($amount79) : HostedPushNumbers.transferSign($wideAmount78)) != 0) {
if ($wideAmount78 == null) $wideAmount78 = HostedPushNumbers.transferWideAmount($amount79, 14);
var $debit80 = $wideAmount78 == null ? HostedPushNumbers.moveBeyondWide($source76.field_claim, $amount79, 32, 14, true) : HostedPushNumbers.moveWide($source76.field_claim, $wideAmount78, 32, true);
var $credit81 = $wideAmount78 == null ? HostedPushNumbers.moveBeyondWide($target77.field_balance, $amount79, 32, 14, false) : HostedPushNumbers.moveWide($target77.field_balance, $wideAmount78, 32, false);
call.writeWide($source76, 12, $source76.field_claim, $debit80);
call.writeWide($target77, 2, $target77.field_balance, $credit81);
} }
BigDecimal local_askNotional = HostedPushNumbers.decimal((local_q).multiply(HostedPushNumbers.decimal(local_al.field_price, 10)));
BigDecimal local_feeFromClaim = HostedPushNumbers.decimal((local_sellerFee).min(local_askNotional));
{ var $source82 = local_ask; var $target83 = local_ask.field_receive;
PushDecimal.Int128 $wideAmount84 = null;
BigDecimal $amount85 = $wideAmount84 == null ? (local_askNotional).subtract(local_feeFromClaim) : null;
if (($wideAmount84 == null ? HostedPushNumbers.transferSign($amount85) : HostedPushNumbers.transferSign($wideAmount84)) != 0) {
if ($wideAmount84 == null) $wideAmount84 = HostedPushNumbers.transferWideAmount($amount85, 14);
var $debit86 = $wideAmount84 == null ? HostedPushNumbers.moveBeyondWide($source82.field_claim, $amount85, 32, 14, true) : HostedPushNumbers.moveWide($source82.field_claim, $wideAmount84, 32, true);
var $credit87 = $wideAmount84 == null ? HostedPushNumbers.moveBeyondWide($target83.field_balance, $amount85, 32, 14, false) : HostedPushNumbers.moveWide($target83.field_balance, $wideAmount84, 32, false);
call.writeWide($source82, 12, $source82.field_claim, $debit86);
call.writeWide($target83, 2, $target83.field_balance, $credit87);
} }
{ var $source88 = local_ask; var $target89 = parameter_market.field_quoteFee;
PushDecimal.Int128 $wideAmount90 = null;
BigDecimal $amount91 = $wideAmount90 == null ? local_feeFromClaim : null;
if (($wideAmount90 == null ? HostedPushNumbers.transferSign($amount91) : HostedPushNumbers.transferSign($wideAmount90)) != 0) {
if ($wideAmount90 == null) $wideAmount90 = HostedPushNumbers.transferWideAmount($amount91, 14);
var $debit92 = $wideAmount90 == null ? HostedPushNumbers.moveBeyondWide($source88.field_claim, $amount91, 32, 14, true) : HostedPushNumbers.moveWide($source88.field_claim, $wideAmount90, 32, true);
var $credit93 = $wideAmount90 == null ? HostedPushNumbers.moveBeyondWide($target89.field_balance, $amount91, 32, 14, false) : HostedPushNumbers.moveWide($target89.field_balance, $wideAmount90, 32, false);
call.writeWide($source88, 12, $source88.field_claim, $debit92);
call.writeWide($target89, 2, $target89.field_balance, $credit93);
} }
if ((HostedPushNumbers.requiredWord(local_p) < HostedPushNumbers.requiredWord(local_bl.field_price))) {
{
{ var $source94 = parameter_market; var $target95 = local_bid;
PushDecimal.Int128 $wideAmount96 = null;
BigDecimal $amount97 = $wideAmount96 == null ? (local_q).multiply(((HostedPushNumbers.decimal(local_bl.field_price, 10)).subtract(HostedPushNumbers.decimal(local_p, 10)))) : null;
if (($wideAmount96 == null ? HostedPushNumbers.transferSign($amount97) : HostedPushNumbers.transferSign($wideAmount96)) != 0) {
if ($wideAmount96 == null) $wideAmount96 = HostedPushNumbers.transferWideAmount($amount97, 14);
var $debit98 = $wideAmount96 == null ? HostedPushNumbers.moveBeyondWide($source94.field_cash, $amount97, 32, 14, true) : HostedPushNumbers.moveWide($source94.field_cash, $wideAmount96, 32, true);
var $credit99 = $wideAmount96 == null ? HostedPushNumbers.moveBeyondWide($target95.field_improvement, $amount97, 32, 14, false) : HostedPushNumbers.moveWide($target95.field_improvement, $wideAmount96, 32, false);
call.writeWide($source94, 1, $source94.field_cash, $debit98);
call.writeWide($target95, 13, $target95.field_improvement, $credit99);
} }
}
} else {
}
if ((((HostedPushNumbers.signWide(local_bid.field_qty) == 0)) && ((HostedPushNumbers.signWide(local_bid.field_improvement) > 0)))) {
{
{ var $source100 = local_bid; var $target101 = local_bid.field_pay;
PushDecimal.Int128 $wideAmount102 = null;
try { $wideAmount102 = HostedPushNumbers.zeroWide(local_bid.field_improvement); } catch (ArithmeticException $exact) { }
BigDecimal $amount103 = $wideAmount102 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_improvement, 14), 14) : null;
if (($wideAmount102 == null ? HostedPushNumbers.transferSign($amount103) : HostedPushNumbers.transferSign($wideAmount102)) != 0) {
if ($wideAmount102 == null) $wideAmount102 = HostedPushNumbers.transferWideAmount($amount103, 14);
var $debit104 = $wideAmount102 == null ? HostedPushNumbers.moveBeyondWide($source100.field_improvement, $amount103, 32, 14, true) : HostedPushNumbers.moveWide($source100.field_improvement, $wideAmount102, 32, true);
var $credit105 = $wideAmount102 == null ? HostedPushNumbers.moveBeyondWide($target101.field_balance, $amount103, 32, 14, false) : HostedPushNumbers.moveWide($target101.field_balance, $wideAmount102, 32, false);
call.writeWide($source100, 13, $source100.field_improvement, $debit104);
call.writeWide($target101, 2, $target101.field_balance, $credit105);
} }
}
} else {
}
if ((HostedPushNumbers.requiredWord(local_p) > HostedPushNumbers.requiredWord(local_al.field_price))) {
{
BigDecimal local_feeFromCash = HostedPushNumbers.decimal((local_sellerFee).subtract(local_feeFromClaim));
{ var $source106 = parameter_market; var $target107 = local_ask.field_receive;
PushDecimal.Int128 $wideAmount108 = null;
BigDecimal $amount109 = $wideAmount108 == null ? ((local_q).multiply(((HostedPushNumbers.decimal(local_p, 10)).subtract(HostedPushNumbers.decimal(local_al.field_price, 10))))).subtract(local_feeFromCash) : null;
if (($wideAmount108 == null ? HostedPushNumbers.transferSign($amount109) : HostedPushNumbers.transferSign($wideAmount108)) != 0) {
if ($wideAmount108 == null) $wideAmount108 = HostedPushNumbers.transferWideAmount($amount109, 14);
var $debit110 = $wideAmount108 == null ? HostedPushNumbers.moveBeyondWide($source106.field_cash, $amount109, 32, 14, true) : HostedPushNumbers.moveWide($source106.field_cash, $wideAmount108, 32, true);
var $credit111 = $wideAmount108 == null ? HostedPushNumbers.moveBeyondWide($target107.field_balance, $amount109, 32, 14, false) : HostedPushNumbers.moveWide($target107.field_balance, $wideAmount108, 32, false);
call.writeWide($source106, 1, $source106.field_cash, $debit110);
call.writeWide($target107, 2, $target107.field_balance, $credit111);
} }
if (((local_feeFromCash).compareTo($decimal0) > 0)) {
{
{ var $source112 = parameter_market; var $target113 = parameter_market.field_quoteFee;
PushDecimal.Int128 $wideAmount114 = null;
BigDecimal $amount115 = $wideAmount114 == null ? local_feeFromCash : null;
if (($wideAmount114 == null ? HostedPushNumbers.transferSign($amount115) : HostedPushNumbers.transferSign($wideAmount114)) != 0) {
if ($wideAmount114 == null) $wideAmount114 = HostedPushNumbers.transferWideAmount($amount115, 14);
var $debit116 = $wideAmount114 == null ? HostedPushNumbers.moveBeyondWide($source112.field_cash, $amount115, 32, 14, true) : HostedPushNumbers.moveWide($source112.field_cash, $wideAmount114, 32, true);
var $credit117 = $wideAmount114 == null ? HostedPushNumbers.moveBeyondWide($target113.field_balance, $amount115, 32, 14, false) : HostedPushNumbers.moveWide($target113.field_balance, $wideAmount114, 32, false);
call.writeWide($source112, 1, $source112.field_cash, $debit116);
call.writeWide($target113, 2, $target113.field_balance, $credit117);
} }
}
} else {
}
}
} else {
}
if (local_bidBudget) {
{
call.writeField(local_bid, 4, HostedPushNumbers.store(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_budget, 14)).subtract((local_q).multiply(HostedPushNumbers.decimal(local_p, 10)))), 32, 14, RoundingMode.DOWN));
}
} else {
}
if (local_askBudget) {
{
call.writeField(local_ask, 4, HostedPushNumbers.store(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_ask.field_budget, 14)).subtract((local_q).multiply(HostedPushNumbers.decimal(local_p, 10)))), 32, 14, RoundingMode.DOWN));
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_bid.field_orderId);
call.writeField(local_fill, 1, local_ask.field_orderId);
local_fill.write_field_price(call, HostedPushNumbers.fitWord(local_p, 1000000000000000000L));
call.writeField(local_fill, 3, HostedPushNumbers.store(HostedPushNumbers.decimal(local_q), 32, 14, RoundingMode.DOWN));
call.writeField(local_fill, 4, HostedPushNumbers.store(HostedPushNumbers.decimal(local_buyerFee), 32, 14, RoundingMode.DOWN));
call.writeField(local_fill, 5, HostedPushNumbers.store(HostedPushNumbers.decimal(local_sellerFee), 32, 14, RoundingMode.DOWN));
call.append(parameter_report, 0, local_fill, null, false, false);
}
}
if ((HostedPushNumbers.signWide(local_ask.field_qty) == 0)) {
{
break;
}
} else {
}
}
}
if ((((HostedPushNumbers.signWide(local_ask.field_qty) > 0)) && (!(local_askBudget)))) {
{
local_done = true;
break;
}
} else {
}
}
}
}
}
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
boolean local_ioc = ((Objects.equals(local_incoming.field_tif, "IOC")) || (Objects.equals(local_incoming.field_tif, "IOC_BUDGET")));
boolean local_fok = ((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")));
if ((((((local_ioc) || (local_fok)))) && ((HostedPushNumbers.signWide(local_incoming.field_qty) != 0)))) {
{
Row_Remainder local_rest = call.create(new Row_Remainder());
call.writeField(local_rest, 0, local_incoming.field_orderId);
call.writeField(local_rest, 1, HostedPushNumbers.store(HostedPushNumbers.decimal((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_qty, 14), 14)).abs()), 32, 14, RoundingMode.DOWN));
if (local_ioc) {
{
call.append(parameter_report, 1, local_rest, null, false, false);
}
} else {
{
call.append(parameter_report, 2, local_rest, null, false, false);
}
}
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source118 = local_incoming; var $target119 = local_incoming;
PushDecimal.Int128 $wideAmount120 = null;
try { $wideAmount120 = Objects.requireNonNull(local_rest.field_quantity); } catch (ArithmeticException $exact) { }
BigDecimal $amount121 = $wideAmount120 == null ? HostedPushNumbers.decimal(local_rest.field_quantity, 14) : null;
if (($wideAmount120 == null ? HostedPushNumbers.transferSign($amount121) : HostedPushNumbers.transferSign($wideAmount120)) != 0) {
if ($wideAmount120 == null) $wideAmount120 = HostedPushNumbers.transferWideAmount($amount121, 14);
var $debit122 = $wideAmount120 == null ? HostedPushNumbers.moveBeyondWide($source118.field_claim, $amount121, 32, 14, true) : HostedPushNumbers.moveWide($source118.field_claim, $wideAmount120, 32, true);
var $credit123 = $wideAmount120 == null ? HostedPushNumbers.moveBeyondWide($target119.field_qty, $amount121, 32, 14, false) : HostedPushNumbers.moveWide($target119.field_qty, $wideAmount120, 32, false);
call.writeWide($source118, 12, $source118.field_claim, $debit122);
call.writeWide($target119, 11, $target119.field_qty, $credit123);
} }
{ var $source124 = parameter_market; var $target125 = local_incoming.field_pay;
PushDecimal.Int128 $wideAmount126 = null;
try { $wideAmount126 = HostedPushNumbers.scaleWide(HostedPushNumbers.productWide(Objects.requireNonNull(local_rest.field_quantity), HostedPushNumbers.widenWord(HostedPushNumbers.requiredWord(local_incoming.field_price))), -10); } catch (ArithmeticException $exact) { }
BigDecimal $amount127 = $wideAmount126 == null ? (HostedPushNumbers.decimal(local_rest.field_quantity, 14)).multiply(HostedPushNumbers.decimal(local_incoming.field_price, 10)) : null;
if (($wideAmount126 == null ? HostedPushNumbers.transferSign($amount127) : HostedPushNumbers.transferSign($wideAmount126)) != 0) {
if ($wideAmount126 == null) $wideAmount126 = HostedPushNumbers.transferWideAmount($amount127, 14);
var $debit128 = $wideAmount126 == null ? HostedPushNumbers.moveBeyondWide($source124.field_cash, $amount127, 32, 14, true) : HostedPushNumbers.moveWide($source124.field_cash, $wideAmount126, 32, true);
var $credit129 = $wideAmount126 == null ? HostedPushNumbers.moveBeyondWide($target125.field_balance, $amount127, 32, 14, false) : HostedPushNumbers.moveWide($target125.field_balance, $wideAmount126, 32, false);
call.writeWide($source124, 1, $source124.field_cash, $debit128);
call.writeWide($target125, 2, $target125.field_balance, $credit129);
} }
if ((HostedPushNumbers.signWide(local_incoming.field_improvement) > 0)) {
{
{ var $source130 = local_incoming; var $target131 = local_incoming.field_pay;
PushDecimal.Int128 $wideAmount132 = null;
try { $wideAmount132 = HostedPushNumbers.zeroWide(local_incoming.field_improvement); } catch (ArithmeticException $exact) { }
BigDecimal $amount133 = $wideAmount132 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_improvement, 14), 14) : null;
if (($wideAmount132 == null ? HostedPushNumbers.transferSign($amount133) : HostedPushNumbers.transferSign($wideAmount132)) != 0) {
if ($wideAmount132 == null) $wideAmount132 = HostedPushNumbers.transferWideAmount($amount133, 14);
var $debit134 = $wideAmount132 == null ? HostedPushNumbers.moveBeyondWide($source130.field_improvement, $amount133, 32, 14, true) : HostedPushNumbers.moveWide($source130.field_improvement, $wideAmount132, 32, true);
var $credit135 = $wideAmount132 == null ? HostedPushNumbers.moveBeyondWide($target131.field_balance, $amount133, 32, 14, false) : HostedPushNumbers.moveWide($target131.field_balance, $wideAmount132, 32, false);
call.writeWide($source130, 13, $source130.field_improvement, $debit134);
call.writeWide($target131, 2, $target131.field_balance, $credit135);
} }
}
} else {
}
}
} else {
{
{ var $source136 = local_incoming; var $target137 = local_incoming.field_pay;
PushDecimal.Int128 $wideAmount138 = null;
try { $wideAmount138 = Objects.requireNonNull(local_rest.field_quantity); } catch (ArithmeticException $exact) { }
BigDecimal $amount139 = $wideAmount138 == null ? HostedPushNumbers.decimal(local_rest.field_quantity, 14) : null;
if (($wideAmount138 == null ? HostedPushNumbers.transferSign($amount139) : HostedPushNumbers.transferSign($wideAmount138)) != 0) {
if ($wideAmount138 == null) $wideAmount138 = HostedPushNumbers.transferWideAmount($amount139, 14);
var $debit140 = $wideAmount138 == null ? HostedPushNumbers.moveBeyondWide($source136.field_qty, $amount139, 32, 14, true) : HostedPushNumbers.moveWide($source136.field_qty, $wideAmount138, 32, true);
var $credit141 = $wideAmount138 == null ? HostedPushNumbers.moveBeyondWide($target137.field_balance, $amount139, 32, 14, false) : HostedPushNumbers.moveWide($target137.field_balance, $wideAmount138, 32, false);
call.writeWide($source136, 11, $source136.field_qty, $debit140);
call.writeWide($target137, 2, $target137.field_balance, $credit141);
} }
{ var $source142 = local_incoming; var $target143 = parameter_market;
PushDecimal.Int128 $wideAmount144 = null;
try { $wideAmount144 = HostedPushNumbers.zeroWide(local_incoming.field_claim); } catch (ArithmeticException $exact) { }
BigDecimal $amount145 = $wideAmount144 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_claim, 14), 14) : null;
if (($wideAmount144 == null ? HostedPushNumbers.transferSign($amount145) : HostedPushNumbers.transferSign($wideAmount144)) != 0) {
if ($wideAmount144 == null) $wideAmount144 = HostedPushNumbers.transferWideAmount($amount145, 14);
var $debit146 = $wideAmount144 == null ? HostedPushNumbers.moveBeyondWide($source142.field_claim, $amount145, 32, 14, true) : HostedPushNumbers.moveWide($source142.field_claim, $wideAmount144, 32, true);
var $credit147 = $wideAmount144 == null ? HostedPushNumbers.moveBeyondWide($target143.field_cash, $amount145, 32, 14, false) : HostedPushNumbers.moveWide($target143.field_cash, $wideAmount144, 32, false);
call.writeWide($source142, 12, $source142.field_claim, $debit146);
call.writeWide($target143, 1, $target143.field_cash, $credit147);
} }
}
}
}
} else {
}
}
}
{ var $elements148 = List.<Row_QueueItem>of();
call.clear(parameter_market, 6);
for (var item : $elements148) { call.append(parameter_market, 6, item, null, false, true); }
}
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_cancelOrder(HostedPushInvocation call, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
call.writeField(parameter_ticket, 0, null);
Row_BookQueue local_level = first(filter_149(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_150(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
BigDecimal local_remaining = HostedPushNumbers.decimal((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_qty, 14), 14)).negate());
{ var $source151 = local_item; var $target152 = local_item;
PushDecimal.Int128 $wideAmount153 = null;
BigDecimal $amount154 = $wideAmount153 == null ? local_remaining : null;
if (($wideAmount153 == null ? HostedPushNumbers.transferSign($amount154) : HostedPushNumbers.transferSign($wideAmount153)) != 0) {
if ($wideAmount153 == null) $wideAmount153 = HostedPushNumbers.transferWideAmount($amount154, 14);
var $debit155 = $wideAmount153 == null ? HostedPushNumbers.moveBeyondWide($source151.field_claim, $amount154, 32, 14, true) : HostedPushNumbers.moveWide($source151.field_claim, $wideAmount153, 32, true);
var $credit156 = $wideAmount153 == null ? HostedPushNumbers.moveBeyondWide($target152.field_qty, $amount154, 32, 14, false) : HostedPushNumbers.moveWide($target152.field_qty, $wideAmount153, 32, false);
call.writeWide($source151, 12, $source151.field_claim, $debit155);
call.writeWide($target152, 11, $target152.field_qty, $credit156);
} }
{ var $source157 = parameter_market; var $target158 = local_item.field_pay;
PushDecimal.Int128 $wideAmount159 = null;
BigDecimal $amount160 = $wideAmount159 == null ? (local_remaining).multiply(HostedPushNumbers.decimal(local_level.field_price, 10)) : null;
if (($wideAmount159 == null ? HostedPushNumbers.transferSign($amount160) : HostedPushNumbers.transferSign($wideAmount159)) != 0) {
if ($wideAmount159 == null) $wideAmount159 = HostedPushNumbers.transferWideAmount($amount160, 14);
var $debit161 = $wideAmount159 == null ? HostedPushNumbers.moveBeyondWide($source157.field_cash, $amount160, 32, 14, true) : HostedPushNumbers.moveWide($source157.field_cash, $wideAmount159, 32, true);
var $credit162 = $wideAmount159 == null ? HostedPushNumbers.moveBeyondWide($target158.field_balance, $amount160, 32, 14, false) : HostedPushNumbers.moveWide($target158.field_balance, $wideAmount159, 32, false);
call.writeWide($source157, 1, $source157.field_cash, $debit161);
call.writeWide($target158, 2, $target158.field_balance, $credit162);
} }
if ((HostedPushNumbers.signWide(local_item.field_improvement) > 0)) {
{
{ var $source163 = local_item; var $target164 = local_item.field_pay;
PushDecimal.Int128 $wideAmount165 = null;
try { $wideAmount165 = HostedPushNumbers.zeroWide(local_item.field_improvement); } catch (ArithmeticException $exact) { }
BigDecimal $amount166 = $wideAmount165 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_improvement, 14), 14) : null;
if (($wideAmount165 == null ? HostedPushNumbers.transferSign($amount166) : HostedPushNumbers.transferSign($wideAmount165)) != 0) {
if ($wideAmount165 == null) $wideAmount165 = HostedPushNumbers.transferWideAmount($amount166, 14);
var $debit167 = $wideAmount165 == null ? HostedPushNumbers.moveBeyondWide($source163.field_improvement, $amount166, 32, 14, true) : HostedPushNumbers.moveWide($source163.field_improvement, $wideAmount165, 32, true);
var $credit168 = $wideAmount165 == null ? HostedPushNumbers.moveBeyondWide($target164.field_balance, $amount166, 32, 14, false) : HostedPushNumbers.moveWide($target164.field_balance, $wideAmount165, 32, false);
call.writeWide($source163, 13, $source163.field_improvement, $debit167);
call.writeWide($target164, 2, $target164.field_balance, $credit168);
} }
}
} else {
}
}
} else {
{
{ var $source169 = local_item; var $target170 = local_item.field_pay;
PushDecimal.Int128 $wideAmount171 = null;
try { $wideAmount171 = HostedPushNumbers.zeroWide(local_item.field_qty); } catch (ArithmeticException $exact) { }
BigDecimal $amount172 = $wideAmount171 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_qty, 14), 14) : null;
if (($wideAmount171 == null ? HostedPushNumbers.transferSign($amount172) : HostedPushNumbers.transferSign($wideAmount171)) != 0) {
if ($wideAmount171 == null) $wideAmount171 = HostedPushNumbers.transferWideAmount($amount172, 14);
var $debit173 = $wideAmount171 == null ? HostedPushNumbers.moveBeyondWide($source169.field_qty, $amount172, 32, 14, true) : HostedPushNumbers.moveWide($source169.field_qty, $wideAmount171, 32, true);
var $credit174 = $wideAmount171 == null ? HostedPushNumbers.moveBeyondWide($target170.field_balance, $amount172, 32, 14, false) : HostedPushNumbers.moveWide($target170.field_balance, $wideAmount171, 32, false);
call.writeWide($source169, 11, $source169.field_qty, $debit173);
call.writeWide($target170, 2, $target170.field_balance, $credit174);
} }
{ var $source175 = local_item; var $target176 = parameter_market;
PushDecimal.Int128 $wideAmount177 = null;
try { $wideAmount177 = HostedPushNumbers.zeroWide(local_item.field_claim); } catch (ArithmeticException $exact) { }
BigDecimal $amount178 = $wideAmount177 == null ? HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_claim, 14), 14) : null;
if (($wideAmount177 == null ? HostedPushNumbers.transferSign($amount178) : HostedPushNumbers.transferSign($wideAmount177)) != 0) {
if ($wideAmount177 == null) $wideAmount177 = HostedPushNumbers.transferWideAmount($amount178, 14);
var $debit179 = $wideAmount177 == null ? HostedPushNumbers.moveBeyondWide($source175.field_claim, $amount178, 32, 14, true) : HostedPushNumbers.moveWide($source175.field_claim, $wideAmount177, 32, true);
var $credit180 = $wideAmount177 == null ? HostedPushNumbers.moveBeyondWide($target176.field_cash, $amount178, 32, 14, false) : HostedPushNumbers.moveWide($target176.field_cash, $wideAmount177, 32, false);
call.writeWide($source175, 12, $source175.field_claim, $debit179);
call.writeWide($target176, 1, $target176.field_cash, $credit180);
} }
}
}
call.writeField(parameter_ticket, 0, local_item.field_orderId);
}
} else {
}
}
} else {
}
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}

    private static boolean retire_OrderRequest(HostedPushInvocation call, Row_OrderRequest parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_TraderContract(HostedPushInvocation call, Row_TraderContract parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_Position(HostedPushInvocation call, Row_Position parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_Settlement(HostedPushInvocation call, Row_Settlement parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_MarketAccount(HostedPushInvocation call, Row_MarketAccount parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 4); index < count; index++) {
Row_BookQueue item = (Row_BookQueue) call.retirementCandidate(parameter_$sppRetire, 4, index);
if (retire_BookQueue(call, item)) call.remove(parameter_$sppRetire, 4, item);
}
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 5); index < count; index++) {
Row_BookQueue item = (Row_BookQueue) call.retirementCandidate(parameter_$sppRetire, 5, index);
if (retire_BookQueue(call, item)) call.remove(parameter_$sppRetire, 5, item);
}
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 6); index < count; index++) {
Row_QueueItem item = (Row_QueueItem) call.retirementCandidate(parameter_$sppRetire, 6, index);
if (retire_QueueItem(call, item)) call.remove(parameter_$sppRetire, 6, item);
}
}
return false;
}
private static boolean retire_BookQueue(HostedPushInvocation call, Row_BookQueue parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 1); index < count; index++) {
Row_QueueItem item = (Row_QueueItem) call.retirementCandidate(parameter_$sppRetire, 1, index);
if (retire_QueueItem(call, item)) call.remove(parameter_$sppRetire, 1, item);
}
}
if (!(((long) (HostedPushRow.elements(parameter_$sppRetire.field_items).size()) == 0L))) return false;
return true;
}
private static boolean retirable_BookQueue(Row_BookQueue parameter_$sppRetire) {
if (!(((long) (HostedPushRow.elements(parameter_$sppRetire.field_items).size()) == 0L))) return false;
return true;
}
private static boolean retire_QueueItem(HostedPushInvocation call, Row_QueueItem parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
if (!((((((HostedPushNumbers.signWide(parameter_$sppRetire.field_qty) == 0)) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_claim) == 0)))) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement) == 0))))) return false;
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_qty) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_claim) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
return true;
}
private static boolean retirable_QueueItem(Row_QueueItem parameter_$sppRetire) {
if (!((((((HostedPushNumbers.signWide(parameter_$sppRetire.field_qty) == 0)) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_claim) == 0)))) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement) == 0))))) return false;
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_qty) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_claim) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
return true;
}
private static boolean retire_MatchReport(HostedPushInvocation call, Row_MatchReport parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_Fill(HostedPushInvocation call, Row_Fill parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_Remainder(HostedPushInvocation call, Row_Remainder parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_Market(HostedPushInvocation call, Row_Market parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_CancelRequest(HostedPushInvocation call, Row_CancelRequest parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_CancelTicket(HostedPushInvocation call, Row_CancelTicket parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}

    private static List<Row_BookQueue> filter_1(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_3494 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_3494.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_3494); } return filtered; }
private static <E extends HostedPushRow> E first(List<E> values) { return values.isEmpty() ? null : values.getFirst(); }
private static Row_BookQueue lookup_0(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_1(call, HostedPushRow.elements(parameter_market.field_bids), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static List<Row_BookQueue> filter_15(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4435 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4435.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4435); } return filtered; }
private static Row_BookQueue lookup_14(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.elements().isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_15(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static List<Row_BookQueue> filter_32(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("<=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_6973 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_6973.field_price) <= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_6973); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_31(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator("<=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, false);
return cursor == null ? filter_32(call, HostedPushRow.elements(parameter_market.field_asks), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).iterator() : cursor; }
private static List<Row_BookQueue> filter_35(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7549 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7549.field_price) >= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_7549); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_34(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, true);
return cursor == null ? filter_35(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).reversed().iterator() : cursor; }
private static List<Row_BookQueue> filter_62(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_9148 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_9148.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_9148); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_61(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_al.field_price), 10, true);
return cursor == null ? filter_62(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget).reversed().iterator() : cursor; }
private static List<Row_BookQueue> filter_149(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5385 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5385.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5385); } return filtered; }
private static List<Row_QueueItem> filter_150(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5535 : values) { if (Objects.equals(parameter_$sppFilter_5535.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5535); } return filtered; }

}
