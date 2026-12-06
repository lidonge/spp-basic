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
    private static final BigDecimal $decimal0 = HostedPushNumbers.literal("10000000000000000000");
private static final BigDecimal $decimal1 = HostedPushNumbers.literal("0");

    public boolean typedStorage() { return true; }
public HostedPushRow newRow(String type) {
if ("OrderRequest".equals(type)) return new Row_OrderRequest();
if ("TraderContract".equals(type)) return new Row_TraderContract();
if ("Position".equals(type)) return new Row_Position();
if ("MarketAccount".equals(type)) return new Row_MarketAccount();
if ("BookQueue".equals(type)) return new Row_BookQueue();
if ("QueueItem".equals(type)) return new Row_QueueItem();
if ("Market".equals(type)) return new Row_Market();
if ("Settlement".equals(type)) return new Row_Settlement();
if ("MatchReport".equals(type)) return new Row_MatchReport();
if ("Fill".equals(type)) return new Row_Fill();
if ("Remainder".equals(type)) return new Row_Remainder();
if ("CancelRequest".equals(type)) return new Row_CancelRequest();
if ("CancelTicket".equals(type)) return new Row_CancelTicket();
if ("MatchPass".equals(type)) return new Row_MatchPass();
if ("MatchPlan".equals(type)) return new Row_MatchPlan();
if ("PlannedFill".equals(type)) return new Row_PlannedFill();
return null; }
public boolean acyclicStorage() { return true; }
private static final class Row_OrderRequest extends HostedPushRow {
public String storageType() { return "OrderRequest"; }
private static final String[] FIELDS = {"orderId", "acceptNo", "acceptTs", "price", "quantity", "tif", "orderType", "budget"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private Long field_acceptNo;
private Long field_acceptTs;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_price); field_price = value; }
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_quantity); field_quantity = value; }
private String field_tif;
private String field_orderType;
private long field_budget = HostedPushNumbers.ABSENT;
private void write_field_budget(HostedPushInvocation call, long value) { if (field_budget == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_budget); field_budget = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_price, 10);
case 4: return HostedPushNumbers.decimal(field_quantity, 10);
case 5: return field_tif;
case 6: return field_orderType;
case 7: return HostedPushNumbers.decimal(field_budget, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_tif = (String) value; return;
case 6: field_orderType = (String) value; return;
case 7: field_budget = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
case 4: field_quantity = value; return;
case 7: field_budget = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 18;
case 4: return 18;
case 7: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 3: return 10;
case 4: return 10;
case 7: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_TraderContract extends HostedPushRow {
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
public String storageType() { return "Position"; }
private static final String[] FIELDS = {"account", "trader", "balance"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_account;
private String field_trader;
private long field_balance = HostedPushNumbers.ABSENT;
private void write_field_balance(HostedPushInvocation call, long value) { if (field_balance == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_balance); field_balance = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_account;
case 1: return field_trader;
case 2: return HostedPushNumbers.decimal(field_balance, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_account = (String) value; return;
case 1: field_trader = (String) value; return;
case 2: field_balance = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_balance = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 2: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_MarketAccount extends HostedPushRow {
public String storageType() { return "MarketAccount"; }
private static final String[] FIELDS = {"symbol", "cash", "bids", "asks", "fresh"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {2, 3, 4};
public int[] storageLinks() { return LINKS; }
private String field_symbol;
private long field_cash = HostedPushNumbers.ABSENT;
private void write_field_cash(HostedPushInvocation call, long value) { if (field_cash == value) { call.touchRow(this); return; } call.beforeWord(this, 1, field_cash); field_cash = value; }
private Array<Row_BookQueue> field_bids;
private Array<Row_BookQueue> field_asks;
private Array<Row_QueueItem> field_fresh;
public Object field(int slot) { switch (slot) {
case 0: return field_symbol;
case 1: return HostedPushNumbers.decimal(field_cash, 10);
case 2: return field_bids;
case 3: return field_asks;
case 4: return field_fresh;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_symbol = (String) value; return;
case 1: field_cash = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 2: field_bids = (Array<Row_BookQueue>) value; return;
case 3: field_asks = (Array<Row_BookQueue>) value; return;
case 4: field_fresh = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 1: field_cash = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 1: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
case 2: return 0;
case 3: return 0;
default: return -1; } }
}
private static final class Row_BookQueue extends HostedPushRow {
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
case 1: return 3;
default: return -1; } }
}
private static final class Row_QueueItem extends HostedPushRow {
public String storageType() { return "QueueItem"; }
private static final String[] FIELDS = {"orderId", "acceptNo", "acceptTs", "priority", "price", "budget", "roundQuantity", "roundValue", "side", "tif", "makerRate", "takerRate", "pay", "receive", "qty", "claim"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {12, 13};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private Long field_acceptNo;
private Long field_acceptTs;
private PushDecimal.Int128 field_priority;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_price); field_price = value; }
private long field_budget = HostedPushNumbers.ABSENT;
private void write_field_budget(HostedPushInvocation call, long value) { if (field_budget == value) { call.touchRow(this); return; } call.beforeWord(this, 5, field_budget); field_budget = value; }
private long field_roundQuantity = HostedPushNumbers.ABSENT;
private void write_field_roundQuantity(HostedPushInvocation call, long value) { if (field_roundQuantity == value) { call.touchRow(this); return; } call.beforeWord(this, 6, field_roundQuantity); field_roundQuantity = value; }
private long field_roundValue = HostedPushNumbers.ABSENT;
private void write_field_roundValue(HostedPushInvocation call, long value) { if (field_roundValue == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_roundValue); field_roundValue = value; }
private String field_side;
private String field_tif;
private long field_makerRate = HostedPushNumbers.ABSENT;
private void write_field_makerRate(HostedPushInvocation call, long value) { if (field_makerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 10, field_makerRate); field_makerRate = value; }
private long field_takerRate = HostedPushNumbers.ABSENT;
private void write_field_takerRate(HostedPushInvocation call, long value) { if (field_takerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 11, field_takerRate); field_takerRate = value; }
private Row_Position field_pay;
private Row_Position field_receive;
private long field_qty = HostedPushNumbers.ABSENT;
private void write_field_qty(HostedPushInvocation call, long value) { if (field_qty == value) { call.touchRow(this); return; } call.beforeWord(this, 14, field_qty); field_qty = value; }
private long field_claim = HostedPushNumbers.ABSENT;
private void write_field_claim(HostedPushInvocation call, long value) { if (field_claim == value) { call.touchRow(this); return; } call.beforeWord(this, 15, field_claim); field_claim = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_priority, 0);
case 4: return HostedPushNumbers.decimal(field_price, 10);
case 5: return HostedPushNumbers.decimal(field_budget, 10);
case 6: return HostedPushNumbers.decimal(field_roundQuantity, 10);
case 7: return HostedPushNumbers.decimal(field_roundValue, 10);
case 8: return field_side;
case 9: return field_tif;
case 10: return HostedPushNumbers.decimal(field_makerRate, 6);
case 11: return HostedPushNumbers.decimal(field_takerRate, 6);
case 12: return field_pay;
case 13: return field_receive;
case 14: return HostedPushNumbers.decimal(field_qty, 10);
case 15: return HostedPushNumbers.decimal(field_claim, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_priority = HostedPushNumbers.wide(HostedPushNumbers.decimal(value), 38, 0); return;
case 4: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_budget = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 6: field_roundQuantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 7: field_roundValue = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 8: field_side = (String) value; return;
case 9: field_tif = (String) value; return;
case 10: field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 11: field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 12: field_pay = (Row_Position) value; return;
case 13: field_receive = (Row_Position) value; return;
case 14: field_qty = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 15: field_claim = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 4: field_price = value; return;
case 5: field_budget = value; return;
case 6: field_roundQuantity = value; return;
case 7: field_roundValue = value; return;
case 10: field_makerRate = value; return;
case 11: field_takerRate = value; return;
case 14: field_qty = value; return;
case 15: field_claim = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 38;
case 4: return 18;
case 5: return 18;
case 6: return 18;
case 7: return 18;
case 10: return 8;
case 11: return 8;
case 14: return 18;
case 15: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 4: return 10;
case 5: return 10;
case 6: return 10;
case 7: return 10;
case 10: return 6;
case 11: return 6;
case 14: return 10;
case 15: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
case 14: return true;
case 15: return true;
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Market extends HostedPushRow {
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
private long field_quantityTick = HostedPushNumbers.ABSENT;
private void write_field_quantityTick(HostedPushInvocation call, long value) { if (field_quantityTick == value) { call.touchRow(this); return; } call.beforeWord(this, 6, field_quantityTick); field_quantityTick = value; }
private long field_minOrder = HostedPushNumbers.ABSENT;
private void write_field_minOrder(HostedPushInvocation call, long value) { if (field_minOrder == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_minOrder); field_minOrder = value; }
private long field_maxOrder = HostedPushNumbers.ABSENT;
private void write_field_maxOrder(HostedPushInvocation call, long value) { if (field_maxOrder == value) { call.touchRow(this); return; } call.beforeWord(this, 8, field_maxOrder); field_maxOrder = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_baseScale;
case 1: return field_quoteScale;
case 2: return field_available;
case 3: return field_limitEnabled;
case 4: return field_marketEnabled;
case 5: return HostedPushNumbers.decimal(field_priceTick, 10);
case 6: return HostedPushNumbers.decimal(field_quantityTick, 10);
case 7: return HostedPushNumbers.decimal(field_minOrder, 10);
case 8: return HostedPushNumbers.decimal(field_maxOrder, 4);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_baseScale = HostedPushNumbers.intValue(value); return;
case 1: field_quoteScale = HostedPushNumbers.intValue(value); return;
case 2: field_available = (Boolean) value; return;
case 3: field_limitEnabled = (Boolean) value; return;
case 4: field_marketEnabled = (Boolean) value; return;
case 5: field_priceTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 6: field_quantityTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 7: field_minOrder = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 8: field_maxOrder = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 4, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 5: field_priceTick = value; return;
case 6: field_quantityTick = value; return;
case 7: field_minOrder = value; return;
case 8: field_maxOrder = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 5: return 18;
case 6: return 18;
case 7: return 18;
case 8: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 5: return 10;
case 6: return 10;
case 7: return 10;
case 8: return 4;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Settlement extends HostedPushRow {
public String storageType() { return "Settlement"; }
private static final String[] FIELDS = {"receive", "baseFee", "quoteFee"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {0, 1, 2};
public int[] storageLinks() { return LINKS; }
private Row_Position field_receive;
private Row_Position field_baseFee;
private Row_Position field_quoteFee;
public Object field(int slot) { switch (slot) {
case 0: return field_receive;
case 1: return field_baseFee;
case 2: return field_quoteFee;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_receive = (Row_Position) value; return;
case 1: field_baseFee = (Row_Position) value; return;
case 2: field_quoteFee = (Row_Position) value; return;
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
private static final class Row_MatchReport extends HostedPushRow {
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
public String storageType() { return "Fill"; }
private static final String[] FIELDS = {"bidId", "askId", "price", "quantity", "buyerFee", "sellerFee"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_bidId;
private String field_askId;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_price); field_price = value; }
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_quantity); field_quantity = value; }
private long field_buyerFee = HostedPushNumbers.ABSENT;
private void write_field_buyerFee(HostedPushInvocation call, long value) { if (field_buyerFee == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_buyerFee); field_buyerFee = value; }
private long field_sellerFee = HostedPushNumbers.ABSENT;
private void write_field_sellerFee(HostedPushInvocation call, long value) { if (field_sellerFee == value) { call.touchRow(this); return; } call.beforeWord(this, 5, field_sellerFee); field_sellerFee = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_bidId;
case 1: return field_askId;
case 2: return HostedPushNumbers.decimal(field_price, 10);
case 3: return HostedPushNumbers.decimal(field_quantity, 10);
case 4: return HostedPushNumbers.decimal(field_buyerFee, 10);
case 5: return HostedPushNumbers.decimal(field_sellerFee, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_bidId = (String) value; return;
case 1: field_askId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_buyerFee = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_sellerFee = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
case 3: field_quantity = value; return;
case 4: field_buyerFee = value; return;
case 5: field_sellerFee = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
case 3: return 18;
case 4: return 18;
case 5: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 10;
case 3: return 10;
case 4: return 10;
case 5: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_Remainder extends HostedPushRow {
public String storageType() { return "Remainder"; }
private static final String[] FIELDS = {"orderId", "quantity"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private String field_orderId;
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 1, field_quantity); field_quantity = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return HostedPushNumbers.decimal(field_quantity, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 1: field_quantity = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}
private static final class Row_CancelRequest extends HostedPushRow {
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
private static final class Row_MatchPass extends HostedPushRow {
public String storageType() { return "MatchPass"; }
private static final String[] FIELDS = {"checkFok"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {};
public int[] storageLinks() { return LINKS; }
private Boolean field_checkFok;
public Object field(int slot) { switch (slot) {
case 0: return field_checkFok;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_checkFok = (Boolean) value; return;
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
private static final class Row_MatchPlan extends HostedPushRow {
public String storageType() { return "MatchPlan"; }
private static final String[] FIELDS = {"trades"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {0};
public int[] storageLinks() { return LINKS; }
private Array<Row_PlannedFill> field_trades;
public Object field(int slot) { switch (slot) {
case 0: return field_trades;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_trades = (Array<Row_PlannedFill>) value; return;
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
private static final class Row_PlannedFill extends HostedPushRow {
public String storageType() { return "PlannedFill"; }
private static final String[] FIELDS = {"bid", "ask", "price", "quantity"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {0, 1};
public int[] storageLinks() { return LINKS; }
private Row_QueueItem field_bid;
private Row_QueueItem field_ask;
private long field_price = HostedPushNumbers.ABSENT;
private void write_field_price(HostedPushInvocation call, long value) { if (field_price == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_price); field_price = value; }
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_quantity); field_quantity = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_bid;
case 1: return field_ask;
case 2: return HostedPushNumbers.decimal(field_price, 10);
case 3: return HostedPushNumbers.decimal(field_quantity, 10);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_bid = (Row_QueueItem) value; return;
case 1: field_ask = (Row_QueueItem) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
case 3: field_quantity = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
case 3: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 10;
case 3: return 10;
default: return 0; } }
public boolean quantum(int slot) { switch (slot) {
default: return false; } }
public int arrayOrderSlot(int slot) { switch (slot) {
default: return -1; } }
}

    public int parameterCount(String service) {
        if ("recordBuy".equals(service)) return 7;
if ("recordSell".equals(service)) return 7;
if ("reconcile".equals(service)) return 4;
if ("cancelOrder".equals(service)) return 3;

        return -1;
    }
    public Object[] bind(String service, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) {
Row_OrderRequest parameter_request = call.create(new Row_OrderRequest());
Row_TraderContract parameter_rates = call.create(new Row_TraderContract());
Row_Position parameter_pay = (Row_Position) call.keyed("pay.account");
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_Market parameter_config = call.create(new Row_Market());
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
Row_Position parameter_settlement_baseFee = (Row_Position) call.keyed("settlement.baseFee.account");
call.writeField(parameter_settlement, 1, parameter_settlement_baseFee);
Row_Position parameter_settlement_quoteFee = (Row_Position) call.keyed("settlement.quoteFee.account");
call.writeField(parameter_settlement, 2, parameter_settlement_quoteFee);
Row_Position parameter_settlement_receive = (Row_Position) call.keyed("settlement.receive.account");
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
call.writeField(parameter_config, 0, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.baseScale")).intValueExact()));
parameter_config.write_field_quantityTick(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("config.quantityTick")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_config, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.quoteScale")).intValueExact()));
parameter_rates.write_field_makerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.makerRate")), 6, 100000000L, RoundingMode.DOWN));
parameter_rates.write_field_takerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.takerRate")), 6, 100000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptNo")).longValueExact()));
call.writeField(parameter_request, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptTs")).longValueExact()));
parameter_request.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.budget")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 0, call.input("request.orderId"));
parameter_request.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.price")), 10, 1000000000000000000L, RoundingMode.DOWN));
parameter_request.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.quantity")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 5, call.input("request.tif"));
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_market, parameter_config, parameter_settlement, parameter_report};
}
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = call.create(new Row_OrderRequest());
Row_TraderContract parameter_rates = call.create(new Row_TraderContract());
Row_Position parameter_pay = (Row_Position) call.keyed("pay.account");
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_Market parameter_config = call.create(new Row_Market());
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
Row_Position parameter_settlement_baseFee = (Row_Position) call.keyed("settlement.baseFee.account");
call.writeField(parameter_settlement, 1, parameter_settlement_baseFee);
Row_Position parameter_settlement_quoteFee = (Row_Position) call.keyed("settlement.quoteFee.account");
call.writeField(parameter_settlement, 2, parameter_settlement_quoteFee);
Row_Position parameter_settlement_receive = (Row_Position) call.keyed("settlement.receive.account");
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
call.writeField(parameter_config, 0, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.baseScale")).intValueExact()));
parameter_config.write_field_quantityTick(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("config.quantityTick")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_config, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.quoteScale")).intValueExact()));
parameter_rates.write_field_makerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.makerRate")), 6, 100000000L, RoundingMode.DOWN));
parameter_rates.write_field_takerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.takerRate")), 6, 100000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptNo")).longValueExact()));
call.writeField(parameter_request, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptTs")).longValueExact()));
parameter_request.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.budget")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 0, call.input("request.orderId"));
parameter_request.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.price")), 10, 1000000000000000000L, RoundingMode.DOWN));
parameter_request.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.quantity")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 5, call.input("request.tif"));
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_market, parameter_config, parameter_settlement, parameter_report};
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = call.create(new Row_Market());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
Row_Position parameter_settlement_baseFee = (Row_Position) call.keyed("settlement.baseFee.account");
call.writeField(parameter_settlement, 1, parameter_settlement_baseFee);
Row_Position parameter_settlement_quoteFee = (Row_Position) call.keyed("settlement.quoteFee.account");
call.writeField(parameter_settlement, 2, parameter_settlement_quoteFee);
call.writeField(parameter_config, 0, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.baseScale")).intValueExact()));
parameter_config.write_field_quantityTick(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("config.quantityTick")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_config, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.quoteScale")).intValueExact()));
return new Object[] {parameter_config, parameter_market, parameter_settlement, parameter_report};
}
if ("cancelOrder".equals(service)) {
Row_CancelRequest parameter_cancellation = call.create(new Row_CancelRequest());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_CancelTicket parameter_ticket = call.create(new Row_CancelTicket());
call.writeField(parameter_cancellation, 1, call.input("cancellation.orderId"));
parameter_cancellation.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("cancellation.price")), 10, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_cancellation, 3, call.input("cancellation.side"));
call.writeField(parameter_cancellation, 0, call.input("cancellation.trader"));
return new Object[] {parameter_cancellation, parameter_market, parameter_ticket};
}

        throw new IllegalArgumentException("PUSH_SERVICE_UNKNOWN");
    }
    public void execute(String service, Object[] arguments, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) { run_recordBuy(call, (Row_OrderRequest) arguments[0], (Row_TraderContract) arguments[1], (Row_Position) arguments[2], (Row_MarketAccount) arguments[3], (Row_Market) arguments[4], (Row_Settlement) arguments[5], (Row_MatchReport) arguments[6]); return; }
if ("recordSell".equals(service)) { run_recordSell(call, (Row_OrderRequest) arguments[0], (Row_TraderContract) arguments[1], (Row_Position) arguments[2], (Row_MarketAccount) arguments[3], (Row_Market) arguments[4], (Row_Settlement) arguments[5], (Row_MatchReport) arguments[6]); return; }
if ("reconcile".equals(service)) { run_reconcile(call, (Row_Market) arguments[0], (Row_MarketAccount) arguments[1], (Row_Settlement) arguments[2], (Row_MatchReport) arguments[3]); return; }
if ("cancelOrder".equals(service)) { run_cancelOrder(call, (Row_CancelRequest) arguments[0], (Row_MarketAccount) arguments[1], (Row_CancelTicket) arguments[2]); return; }

        throw new IllegalArgumentException("PUSH_SERVICE_UNKNOWN");
    }
    public void results(String service, Object[] arguments, HostedPushInvocation call) {
        if ("recordBuy".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[3];
Row_Market parameter_config = (Row_Market) arguments[4];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[5];
Row_MatchReport parameter_report = (Row_MatchReport) arguments[6];
call.output(0, HostedPushRow.elements(parameter_report.field_canceled));
call.output(1, HostedPushRow.elements(parameter_report.field_fills));
call.output(2, HostedPushRow.elements(parameter_report.field_killed));
return;
}
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = (Row_OrderRequest) arguments[0];
Row_TraderContract parameter_rates = (Row_TraderContract) arguments[1];
Row_Position parameter_pay = (Row_Position) arguments[2];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[3];
Row_Market parameter_config = (Row_Market) arguments[4];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[5];
Row_MatchReport parameter_report = (Row_MatchReport) arguments[6];
call.output(0, HostedPushRow.elements(parameter_report.field_canceled));
call.output(1, HostedPushRow.elements(parameter_report.field_fills));
call.output(2, HostedPushRow.elements(parameter_report.field_killed));
return;
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = (Row_Market) arguments[0];
Row_MarketAccount parameter_market = (Row_MarketAccount) arguments[1];
Row_Settlement parameter_settlement = (Row_Settlement) arguments[2];
Row_MatchReport parameter_report = (Row_MatchReport) arguments[3];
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
    private static void run_recordBuy(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_MarketAccount parameter_market, Row_Market parameter_config, Row_Settlement parameter_settlement, Row_MatchReport parameter_report) {
Row_BookQueue local_level = first(filter_0(call, HostedPushRow.elements(parameter_market.field_bids), parameter_request, parameter_rates, parameter_pay, parameter_market, parameter_config, parameter_settlement, parameter_report));
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.append(parameter_market, 2, local_level, HostedPushNumbers.decimal(local_level.field_price, 10), true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 8, "BUY");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptNo)).longValueExact()));
call.writeField(local_item, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptTs)).longValueExact()));
call.writeField(local_item, 9, parameter_request.field_tif);
call.writeField(local_item, 3, HostedPushNumbers.store(HostedPushNumbers.decimal(((HostedPushNumbers.decimal(parameter_request.field_acceptTs)).multiply($decimal0)).add(HostedPushNumbers.decimal(parameter_request.field_acceptNo))), 38, 0, RoundingMode.DOWN));
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
local_item.write_field_budget(call, HostedPushNumbers.fitWord(parameter_request.field_budget, 1000000000000000000L));
call.writeField(local_item, 12, parameter_pay);
call.writeField(local_item, 13, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_priority, 0), false, true);
call.append(parameter_market, 4, local_item, null, false, true);
{ var $source1 = parameter_pay; var $target2 = parameter_market; var $amount3 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(parameter_request.field_quantity), 10, HostedPushNumbers.requiredWord(parameter_request.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount3) != 0) {
var $debit4 = HostedPushNumbers.moveWord($source1.field_balance, $amount3, 10, 1000000000000000000L, true);
var $credit5 = HostedPushNumbers.moveWord($target2.field_cash, $amount3, 10, 1000000000000000000L, false);
call.beforeTransfer($source1, 2, $source1.field_balance, $target2, 1, $target2.field_cash);
$source1.field_balance = $debit4;
$target2.field_cash = $credit5;
} }
{ var $source6 = local_item; var $target7 = local_item; var $amount8 = HostedPushNumbers.requiredWord(parameter_request.field_quantity);
if (HostedPushNumbers.transferSign($amount8) != 0) {
var $debit9 = HostedPushNumbers.moveWord($source6.field_qty, $amount8, 10, 1000000000000000000L, true);
var $credit10 = HostedPushNumbers.moveWord($target7.field_claim, $amount8, 10, 1000000000000000000L, false);
call.beforeTransfer($source6, 14, $source6.field_qty, $target7, 15, $target7.field_claim);
$source6.field_qty = $debit9;
$target7.field_claim = $credit10;
} }
call.beginRetirement();
retire_OrderRequest(call, parameter_request);
retire_TraderContract(call, parameter_rates);
retire_Position(call, parameter_pay);
retire_MarketAccount(call, parameter_market);
retire_Market(call, parameter_config);
retire_Settlement(call, parameter_settlement);
retire_MatchReport(call, parameter_report);
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_MarketAccount parameter_market, Row_Market parameter_config, Row_Settlement parameter_settlement, Row_MatchReport parameter_report) {
Row_BookQueue local_level = first(filter_11(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_market, parameter_config, parameter_settlement, parameter_report));
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.append(parameter_market, 3, local_level, HostedPushNumbers.decimal(local_level.field_price, 10), true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 8, "SELL");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptNo)).longValueExact()));
call.writeField(local_item, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(HostedPushNumbers.decimal(parameter_request.field_acceptTs)).longValueExact()));
call.writeField(local_item, 9, parameter_request.field_tif);
call.writeField(local_item, 3, HostedPushNumbers.store(HostedPushNumbers.decimal(((HostedPushNumbers.decimal(parameter_request.field_acceptTs)).multiply($decimal0)).add(HostedPushNumbers.decimal(parameter_request.field_acceptNo))), 38, 0, RoundingMode.DOWN));
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
local_item.write_field_budget(call, HostedPushNumbers.fitWord(parameter_request.field_budget, 1000000000000000000L));
call.writeField(local_item, 12, parameter_pay);
call.writeField(local_item, 13, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_priority, 0), false, true);
call.append(parameter_market, 4, local_item, null, false, true);
{ var $source12 = parameter_pay; var $target13 = local_item; var $amount14 = HostedPushNumbers.requiredWord(parameter_request.field_quantity);
if (HostedPushNumbers.transferSign($amount14) != 0) {
var $debit15 = HostedPushNumbers.moveWord($source12.field_balance, $amount14, 10, 1000000000000000000L, true);
var $credit16 = HostedPushNumbers.moveWord($target13.field_qty, $amount14, 10, 1000000000000000000L, false);
call.beforeTransfer($source12, 2, $source12.field_balance, $target13, 14, $target13.field_qty);
$source12.field_balance = $debit15;
$target13.field_qty = $credit16;
} }
{ var $source17 = parameter_market; var $target18 = local_item; var $amount19 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(parameter_request.field_quantity), 10, HostedPushNumbers.requiredWord(parameter_request.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount19) != 0) {
var $debit20 = HostedPushNumbers.moveWord($source17.field_cash, $amount19, 10, 1000000000000000000L, true);
var $credit21 = HostedPushNumbers.moveWord($target18.field_claim, $amount19, 10, 1000000000000000000L, false);
call.beforeTransfer($source17, 1, $source17.field_cash, $target18, 15, $target18.field_claim);
$source17.field_cash = $debit20;
$target18.field_claim = $credit21;
} }
call.beginRetirement();
retire_OrderRequest(call, parameter_request);
retire_TraderContract(call, parameter_rates);
retire_Position(call, parameter_pay);
retire_MarketAccount(call, parameter_market);
retire_Market(call, parameter_config);
retire_Settlement(call, parameter_settlement);
retire_MatchReport(call, parameter_report);
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_Settlement parameter_settlement, Row_MatchReport parameter_report) {
{ var $elements22 = List.<Row_Fill>of();
call.clear(parameter_report, 0);
for (var item : $elements22) { call.append(parameter_report, 0, item, null, false, false); }
}
{ var $elements23 = List.<Row_Remainder>of();
call.clear(parameter_report, 1);
for (var item : $elements23) { call.append(parameter_report, 1, item, null, false, false); }
}
{ var $elements24 = List.<Row_Remainder>of();
call.clear(parameter_report, 2);
for (var item : $elements24) { call.append(parameter_report, 2, item, null, false, false); }
}
LocalArray<Row_MatchPass> local_passes = call.localArray();
local_passes.replace(List.<Row_MatchPass>of());
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
Row_MatchPass local_preflight = call.create(new Row_MatchPass());
call.writeField(local_preflight, 0, true);
local_passes.append(local_preflight);
}
} else {
}
}
}
Row_MatchPass local_finalPass = call.create(new Row_MatchPass());
local_passes.append(local_finalPass);
Row_MatchPlan local_plan = call.create(new Row_MatchPlan());
for (Row_MatchPass local_pass : local_passes.elements()) {
{
{ var $elements25 = List.<Row_PlannedFill>of();
call.clear(local_plan, 0);
for (var item : $elements25) { call.append(local_plan, 0, item, null, false, false); }
}
for (Row_BookQueue local_level : HostedPushRow.elements(parameter_market.field_bids)) {
{
for (Row_QueueItem local_item : HostedPushRow.elements(local_level.field_items)) {
{
local_item.write_field_roundQuantity(call, HostedPushNumbers.fitWord((-HostedPushNumbers.zeroWord(local_item.field_qty)), 1000000000000000000L));
local_item.write_field_roundValue(call, HostedPushNumbers.fitWord(0L, 1000000000000000000L));
}
}
}
}
for (Row_BookQueue local_level : HostedPushRow.elements(parameter_market.field_asks)) {
{
for (Row_QueueItem local_item : HostedPushRow.elements(local_level.field_items)) {
{
local_item.write_field_roundQuantity(call, HostedPushNumbers.fitWord(HostedPushNumbers.zeroWord(local_item.field_qty), 1000000000000000000L));
local_item.write_field_roundValue(call, HostedPushNumbers.fitWord(0L, 1000000000000000000L));
}
}
}
}
for (Row_BookQueue local_al : HostedPushRow.elements(parameter_market.field_asks)) {
{
for (Row_QueueItem local_ask : HostedPushRow.elements(local_al.field_items)) {
{
if ((HostedPushNumbers.requiredWord(local_ask.field_roundQuantity) == 0L)) {
{
continue;
}
} else {
}
for (Row_BookQueue local_bl : (filter_26(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_settlement, parameter_report, local_passes, local_finalPass, local_plan, local_pass, local_al, local_ask)).reversed()) {
{
for (Row_QueueItem local_bid : HostedPushRow.elements(local_bl.field_items)) {
{
if ((HostedPushNumbers.requiredWord(local_ask.field_roundQuantity) == 0L)) {
{
break;
}
} else {
}
if ((HostedPushNumbers.requiredWord(local_bid.field_roundQuantity) == 0L)) {
{
continue;
}
} else {
}
boolean local_bidFirst = (((HostedPushNumbers.integerWord(local_bid.field_acceptTs) < HostedPushNumbers.integerWord(local_ask.field_acceptTs))) || (((((HostedPushNumbers.integerWord(local_bid.field_acceptTs) == HostedPushNumbers.integerWord(local_ask.field_acceptTs))) && ((HostedPushNumbers.integerWord(local_bid.field_acceptNo) < HostedPushNumbers.integerWord(local_ask.field_acceptNo)))))));
long local_p = HostedPushNumbers.fitWord((local_bidFirst ? local_bl.field_price : local_al.field_price), 1000000000000000000L);
BigDecimal local_q = HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_roundQuantity, 10)).min(HostedPushNumbers.decimal(local_ask.field_roundQuantity, 10)));
if (((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")))) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((((HostedPushNumbers.decimal(local_bid.field_budget, 10)).subtract(HostedPushNumbers.decimal(local_bid.field_roundValue, 10)))).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 10))), ($decimal1).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 10))));
}
} else {
}
if (((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")))) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((((HostedPushNumbers.decimal(local_ask.field_budget, 10)).subtract(HostedPushNumbers.decimal(local_ask.field_roundValue, 10)))).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 10))), ($decimal1).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 10))));
}
} else {
}
if (((local_q).compareTo($decimal1) == 0)) {
{
continue;
}
} else {
}
local_bid.write_field_roundQuantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_roundQuantity, 10)).subtract(local_q)), 10, 1000000000000000000L, RoundingMode.DOWN));
local_ask.write_field_roundQuantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_ask.field_roundQuantity, 10)).subtract(local_q)), 10, 1000000000000000000L, RoundingMode.DOWN));
local_bid.write_field_roundValue(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_roundValue, 10)).add((local_q).multiply(HostedPushNumbers.decimal(local_p, 10)))), 10, 1000000000000000000L, RoundingMode.DOWN));
local_ask.write_field_roundValue(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_ask.field_roundValue, 10)).add((local_q).multiply(HostedPushNumbers.decimal(local_p, 10)))), 10, 1000000000000000000L, RoundingMode.DOWN));
Row_PlannedFill local_trade = call.create(new Row_PlannedFill());
call.writeField(local_trade, 0, local_bid);
call.writeField(local_trade, 1, local_ask);
local_trade.write_field_price(call, HostedPushNumbers.fitWord(local_p, 1000000000000000000L));
local_trade.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_q), 10, 1000000000000000000L, RoundingMode.DOWN));
call.append(local_plan, 0, local_trade, null, false, false);
}
}
if ((HostedPushNumbers.requiredWord(local_ask.field_roundQuantity) == 0L)) {
{
break;
}
} else {
}
}
}
}
}
}
}
if (!(HostedPushNumbers.flag(local_pass.field_checkFok))) {
{
break;
}
} else {
}
boolean local_retry = false;
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
if ((((HostedPushNumbers.requiredWord(local_incoming.field_roundQuantity) == 0L)) || ((((!Objects.equals(local_incoming.field_tif, "FOK")) && (!Objects.equals(local_incoming.field_tif, "FOK_BUDGET"))))))) {
{
continue;
}
} else {
}
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
local_killed.write_field_quantity(call, HostedPushNumbers.fitWord(HostedPushNumbers.absWord(HostedPushNumbers.zeroWord(local_incoming.field_qty)), 1000000000000000000L));
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source27 = local_incoming; var $target28 = local_incoming; var $amount29 = HostedPushNumbers.requiredWord(local_killed.field_quantity);
if (HostedPushNumbers.transferSign($amount29) != 0) {
var $debit30 = HostedPushNumbers.moveWord($source27.field_claim, $amount29, 10, 1000000000000000000L, true);
var $credit31 = HostedPushNumbers.moveWord($target28.field_qty, $amount29, 10, 1000000000000000000L, false);
call.beforeTransfer($source27, 15, $source27.field_claim, $target28, 14, $target28.field_qty);
$source27.field_claim = $debit30;
$target28.field_qty = $credit31;
} }
{ var $source32 = parameter_market; var $target33 = local_incoming.field_pay; var $amount34 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_killed.field_quantity), 10, HostedPushNumbers.requiredWord(local_incoming.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount34) != 0) {
var $debit35 = HostedPushNumbers.moveWord($source32.field_cash, $amount34, 10, 1000000000000000000L, true);
var $credit36 = HostedPushNumbers.moveWord($target33.field_balance, $amount34, 10, 1000000000000000000L, false);
call.beforeTransfer($source32, 1, $source32.field_cash, $target33, 2, $target33.field_balance);
$source32.field_cash = $debit35;
$target33.field_balance = $credit36;
} }
}
} else {
{
{ var $source37 = local_incoming; var $target38 = local_incoming.field_pay; var $amount39 = HostedPushNumbers.requiredWord(local_killed.field_quantity);
if (HostedPushNumbers.transferSign($amount39) != 0) {
var $debit40 = HostedPushNumbers.moveWord($source37.field_qty, $amount39, 10, 1000000000000000000L, true);
var $credit41 = HostedPushNumbers.moveWord($target38.field_balance, $amount39, 10, 1000000000000000000L, false);
call.beforeTransfer($source37, 14, $source37.field_qty, $target38, 2, $target38.field_balance);
$source37.field_qty = $debit40;
$target38.field_balance = $credit41;
} }
{ var $source42 = local_incoming; var $target43 = parameter_market; var $amount44 = HostedPushNumbers.zeroWord(local_incoming.field_claim);
if (HostedPushNumbers.transferSign($amount44) != 0) {
var $debit45 = HostedPushNumbers.moveWord($source42.field_claim, $amount44, 10, 1000000000000000000L, true);
var $credit46 = HostedPushNumbers.moveWord($target43.field_cash, $amount44, 10, 1000000000000000000L, false);
call.beforeTransfer($source42, 15, $source42.field_claim, $target43, 1, $target43.field_cash);
$source42.field_claim = $debit45;
$target43.field_cash = $credit46;
} }
}
}
local_retry = true;
break;
}
}
if (!(local_retry)) {
{
break;
}
} else {
}
}
}
for (Row_PlannedFill local_trade : HostedPushRow.elements(local_plan.field_trades)) {
{
long local_p = HostedPushNumbers.fitWord(local_trade.field_price, 1000000000000000000L);
long local_q = HostedPushNumbers.fitWord(local_trade.field_quantity, 1000000000000000000L);
boolean local_bidFirst = (HostedPushNumbers.compareWide(local_trade.field_bid.field_priority, false, local_trade.field_ask.field_priority, false) < 0);
BigDecimal local_buyerFee = HostedPushNumbers.decimal(((HostedPushNumbers.decimal(local_q, 10)).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_trade.field_bid.field_makerRate, 6) : HostedPushNumbers.decimal(local_trade.field_bid.field_takerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_baseScale)).intValueExact(), RoundingMode.UP));
BigDecimal local_sellerFee = HostedPushNumbers.decimal((((HostedPushNumbers.decimal(local_q, 10)).multiply(HostedPushNumbers.decimal(local_p, 10))).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_trade.field_ask.field_takerRate, 6) : HostedPushNumbers.decimal(local_trade.field_ask.field_makerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_quoteScale)).intValueExact(), RoundingMode.UP));
{ var $source47 = local_trade.field_ask; var $target48 = local_trade.field_bid; var $amount49 = HostedPushNumbers.requiredWord(local_q);
if (HostedPushNumbers.transferSign($amount49) != 0 && $source47 != $target48) {
var $debit50 = HostedPushNumbers.moveWord($source47.field_qty, $amount49, 10, 1000000000000000000L, true);
var $credit51 = HostedPushNumbers.moveWord($target48.field_qty, $amount49, 10, 1000000000000000000L, false);
call.beforeTransfer($source47, 14, $source47.field_qty, $target48, 14, $target48.field_qty);
$source47.field_qty = $debit50;
$target48.field_qty = $credit51;
} }
{ var $source52 = local_trade.field_bid; var $target53 = local_trade.field_bid.field_receive; var $amount54 = (HostedPushNumbers.decimal(local_q, 10)).subtract(local_buyerFee);
if (HostedPushNumbers.transferSign($amount54) != 0) {
var $debit55 = HostedPushNumbers.moveWord($source52.field_claim, $amount54, 10, 1000000000000000000L, true);
var $credit56 = HostedPushNumbers.moveWord($target53.field_balance, $amount54, 10, 1000000000000000000L, false);
call.beforeTransfer($source52, 15, $source52.field_claim, $target53, 2, $target53.field_balance);
$source52.field_claim = $debit55;
$target53.field_balance = $credit56;
} }
{ var $source57 = local_trade.field_bid; var $target58 = parameter_settlement.field_baseFee; var $amount59 = local_buyerFee;
if (HostedPushNumbers.transferSign($amount59) != 0) {
var $debit60 = HostedPushNumbers.moveWord($source57.field_claim, $amount59, 10, 1000000000000000000L, true);
var $credit61 = HostedPushNumbers.moveWord($target58.field_balance, $amount59, 10, 1000000000000000000L, false);
call.beforeTransfer($source57, 15, $source57.field_claim, $target58, 2, $target58.field_balance);
$source57.field_claim = $debit60;
$target58.field_balance = $credit61;
} }
{ var $source62 = local_trade.field_ask; var $target63 = parameter_market; var $amount64 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_q), 10, HostedPushNumbers.requiredWord(local_trade.field_ask.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount64) != 0) {
var $debit65 = HostedPushNumbers.moveWord($source62.field_claim, $amount64, 10, 1000000000000000000L, true);
var $credit66 = HostedPushNumbers.moveWord($target63.field_cash, $amount64, 10, 1000000000000000000L, false);
call.beforeTransfer($source62, 15, $source62.field_claim, $target63, 1, $target63.field_cash);
$source62.field_claim = $debit65;
$target63.field_cash = $credit66;
} }
{ var $source67 = parameter_market; var $target68 = local_trade.field_ask.field_receive; var $amount69 = ((HostedPushNumbers.decimal(local_q, 10)).multiply(HostedPushNumbers.decimal(local_p, 10))).subtract(local_sellerFee);
if (HostedPushNumbers.transferSign($amount69) != 0) {
var $debit70 = HostedPushNumbers.moveWord($source67.field_cash, $amount69, 10, 1000000000000000000L, true);
var $credit71 = HostedPushNumbers.moveWord($target68.field_balance, $amount69, 10, 1000000000000000000L, false);
call.beforeTransfer($source67, 1, $source67.field_cash, $target68, 2, $target68.field_balance);
$source67.field_cash = $debit70;
$target68.field_balance = $credit71;
} }
{ var $source72 = parameter_market; var $target73 = parameter_settlement.field_quoteFee; var $amount74 = local_sellerFee;
if (HostedPushNumbers.transferSign($amount74) != 0) {
var $debit75 = HostedPushNumbers.moveWord($source72.field_cash, $amount74, 10, 1000000000000000000L, true);
var $credit76 = HostedPushNumbers.moveWord($target73.field_balance, $amount74, 10, 1000000000000000000L, false);
call.beforeTransfer($source72, 1, $source72.field_cash, $target73, 2, $target73.field_balance);
$source72.field_cash = $debit75;
$target73.field_balance = $credit76;
} }
if ((HostedPushNumbers.requiredWord(local_p) < HostedPushNumbers.requiredWord(local_trade.field_bid.field_price))) {
{
{ var $source77 = parameter_market; var $target78 = local_trade.field_bid.field_pay; var $amount79 = (HostedPushNumbers.decimal(local_q, 10)).multiply(((HostedPushNumbers.decimal(local_trade.field_bid.field_price, 10)).subtract(HostedPushNumbers.decimal(local_p, 10))));
if (HostedPushNumbers.transferSign($amount79) != 0) {
var $debit80 = HostedPushNumbers.moveWord($source77.field_cash, $amount79, 10, 1000000000000000000L, true);
var $credit81 = HostedPushNumbers.moveWord($target78.field_balance, $amount79, 10, 1000000000000000000L, false);
call.beforeTransfer($source77, 1, $source77.field_cash, $target78, 2, $target78.field_balance);
$source77.field_cash = $debit80;
$target78.field_balance = $credit81;
} }
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_trade.field_bid.field_orderId);
call.writeField(local_fill, 1, local_trade.field_ask.field_orderId);
local_fill.write_field_price(call, HostedPushNumbers.fitWord(local_p, 1000000000000000000L));
local_fill.write_field_quantity(call, HostedPushNumbers.fitWord(local_q, 1000000000000000000L));
local_fill.write_field_buyerFee(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_buyerFee), 10, 1000000000000000000L, RoundingMode.DOWN));
local_fill.write_field_sellerFee(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_sellerFee), 10, 1000000000000000000L, RoundingMode.DOWN));
call.append(parameter_report, 0, local_fill, null, false, false);
}
}
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
if ((((((Objects.equals(local_incoming.field_tif, "IOC")) || (Objects.equals(local_incoming.field_tif, "IOC_BUDGET"))))) && ((HostedPushNumbers.zeroWord(local_incoming.field_qty) != 0L)))) {
{
Row_Remainder local_canceled = call.create(new Row_Remainder());
call.writeField(local_canceled, 0, local_incoming.field_orderId);
local_canceled.write_field_quantity(call, HostedPushNumbers.fitWord(HostedPushNumbers.absWord(HostedPushNumbers.zeroWord(local_incoming.field_qty)), 1000000000000000000L));
call.append(parameter_report, 1, local_canceled, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source82 = local_incoming; var $target83 = local_incoming; var $amount84 = HostedPushNumbers.requiredWord(local_canceled.field_quantity);
if (HostedPushNumbers.transferSign($amount84) != 0) {
var $debit85 = HostedPushNumbers.moveWord($source82.field_claim, $amount84, 10, 1000000000000000000L, true);
var $credit86 = HostedPushNumbers.moveWord($target83.field_qty, $amount84, 10, 1000000000000000000L, false);
call.beforeTransfer($source82, 15, $source82.field_claim, $target83, 14, $target83.field_qty);
$source82.field_claim = $debit85;
$target83.field_qty = $credit86;
} }
{ var $source87 = parameter_market; var $target88 = local_incoming.field_pay; var $amount89 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_canceled.field_quantity), 10, HostedPushNumbers.requiredWord(local_incoming.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount89) != 0) {
var $debit90 = HostedPushNumbers.moveWord($source87.field_cash, $amount89, 10, 1000000000000000000L, true);
var $credit91 = HostedPushNumbers.moveWord($target88.field_balance, $amount89, 10, 1000000000000000000L, false);
call.beforeTransfer($source87, 1, $source87.field_cash, $target88, 2, $target88.field_balance);
$source87.field_cash = $debit90;
$target88.field_balance = $credit91;
} }
}
} else {
{
{ var $source92 = local_incoming; var $target93 = local_incoming.field_pay; var $amount94 = HostedPushNumbers.requiredWord(local_canceled.field_quantity);
if (HostedPushNumbers.transferSign($amount94) != 0) {
var $debit95 = HostedPushNumbers.moveWord($source92.field_qty, $amount94, 10, 1000000000000000000L, true);
var $credit96 = HostedPushNumbers.moveWord($target93.field_balance, $amount94, 10, 1000000000000000000L, false);
call.beforeTransfer($source92, 14, $source92.field_qty, $target93, 2, $target93.field_balance);
$source92.field_qty = $debit95;
$target93.field_balance = $credit96;
} }
{ var $source97 = local_incoming; var $target98 = parameter_market; var $amount99 = HostedPushNumbers.zeroWord(local_incoming.field_claim);
if (HostedPushNumbers.transferSign($amount99) != 0) {
var $debit100 = HostedPushNumbers.moveWord($source97.field_claim, $amount99, 10, 1000000000000000000L, true);
var $credit101 = HostedPushNumbers.moveWord($target98.field_cash, $amount99, 10, 1000000000000000000L, false);
call.beforeTransfer($source97, 15, $source97.field_claim, $target98, 1, $target98.field_cash);
$source97.field_claim = $debit100;
$target98.field_cash = $credit101;
} }
}
}
}
} else {
}
}
}
{ var $elements102 = List.<Row_QueueItem>of();
call.clear(parameter_market, 4);
for (var item : $elements102) { call.append(parameter_market, 4, item, null, false, true); }
}
call.beginRetirement();
retire_Market(call, parameter_config);
retire_MarketAccount(call, parameter_market);
retire_Settlement(call, parameter_settlement);
retire_MatchReport(call, parameter_report);
try { run_checkReconciled(call, parameter_report); } catch (CalcRejection rejection) { call.rollback(); }
}
private static void run_cancelOrder(HostedPushInvocation call, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
call.writeField(parameter_ticket, 0, null);
Row_BookQueue local_level = first(filter_103(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_104(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
long local_remaining = HostedPushNumbers.fitWord((-HostedPushNumbers.zeroWord(local_item.field_qty)), 1000000000000000000L);
{ var $source105 = local_item; var $target106 = local_item; var $amount107 = HostedPushNumbers.requiredWord(local_remaining);
if (HostedPushNumbers.transferSign($amount107) != 0) {
var $debit108 = HostedPushNumbers.moveWord($source105.field_claim, $amount107, 10, 1000000000000000000L, true);
var $credit109 = HostedPushNumbers.moveWord($target106.field_qty, $amount107, 10, 1000000000000000000L, false);
call.beforeTransfer($source105, 15, $source105.field_claim, $target106, 14, $target106.field_qty);
$source105.field_claim = $debit108;
$target106.field_qty = $credit109;
} }
{ var $source110 = parameter_market; var $target111 = local_item.field_pay; var $amount112 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_remaining), 10, HostedPushNumbers.requiredWord(local_level.field_price), 10, 10);
if (HostedPushNumbers.transferSign($amount112) != 0) {
var $debit113 = HostedPushNumbers.moveWord($source110.field_cash, $amount112, 10, 1000000000000000000L, true);
var $credit114 = HostedPushNumbers.moveWord($target111.field_balance, $amount112, 10, 1000000000000000000L, false);
call.beforeTransfer($source110, 1, $source110.field_cash, $target111, 2, $target111.field_balance);
$source110.field_cash = $debit113;
$target111.field_balance = $credit114;
} }
}
} else {
{
{ var $source115 = local_item; var $target116 = local_item.field_pay; var $amount117 = HostedPushNumbers.zeroWord(local_item.field_qty);
if (HostedPushNumbers.transferSign($amount117) != 0) {
var $debit118 = HostedPushNumbers.moveWord($source115.field_qty, $amount117, 10, 1000000000000000000L, true);
var $credit119 = HostedPushNumbers.moveWord($target116.field_balance, $amount117, 10, 1000000000000000000L, false);
call.beforeTransfer($source115, 14, $source115.field_qty, $target116, 2, $target116.field_balance);
$source115.field_qty = $debit118;
$target116.field_balance = $credit119;
} }
{ var $source120 = local_item; var $target121 = parameter_market; var $amount122 = HostedPushNumbers.zeroWord(local_item.field_claim);
if (HostedPushNumbers.transferSign($amount122) != 0) {
var $debit123 = HostedPushNumbers.moveWord($source120.field_claim, $amount122, 10, 1000000000000000000L, true);
var $credit124 = HostedPushNumbers.moveWord($target121.field_cash, $amount122, 10, 1000000000000000000L, false);
call.beforeTransfer($source120, 15, $source120.field_claim, $target121, 1, $target121.field_cash);
$source120.field_claim = $debit123;
$target121.field_cash = $credit124;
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
call.beginRetirement();
retire_CancelRequest(call, parameter_cancellation);
retire_MarketAccount(call, parameter_market);
retire_CancelTicket(call, parameter_ticket);
}
private static void run_checkReconciled(HostedPushInvocation call, Row_MatchReport parameter_report) {
if (!(((long) (HostedPushRow.elements(parameter_report.field_killed).size()) == 0L))) throw new CalcRejection("FOK_SHORT");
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
private static boolean retire_MarketAccount(HostedPushInvocation call, Row_MarketAccount parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 2); index < count; index++) {
Row_BookQueue item = (Row_BookQueue) call.retirementCandidate(parameter_$sppRetire, 2, index);
if (retire_BookQueue(call, item)) call.remove(parameter_$sppRetire, 2, item);
}
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 3); index < count; index++) {
Row_BookQueue item = (Row_BookQueue) call.retirementCandidate(parameter_$sppRetire, 3, index);
if (retire_BookQueue(call, item)) call.remove(parameter_$sppRetire, 3, item);
}
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 4); index < count; index++) {
Row_QueueItem item = (Row_QueueItem) call.retirementCandidate(parameter_$sppRetire, 4, index);
if (retire_QueueItem(call, item)) call.remove(parameter_$sppRetire, 4, item);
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
private static boolean retire_QueueItem(HostedPushInvocation call, Row_QueueItem parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
if (!((((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) == 0L)) && ((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) == 0L))))) return false;
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
return true;
}
private static boolean retire_Market(HostedPushInvocation call, Row_Market parameter_$sppRetire) {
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
private static boolean retire_MatchPass(HostedPushInvocation call, Row_MatchPass parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
}
return false;
}
private static boolean retire_MatchPlan(HostedPushInvocation call, Row_MatchPlan parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
for (int index = 0, count = call.retirementCount(parameter_$sppRetire, 0); index < count; index++) {
Row_PlannedFill item = (Row_PlannedFill) call.retirementCandidate(parameter_$sppRetire, 0, index);
if (retire_PlannedFill(call, item)) call.remove(parameter_$sppRetire, 0, item);
}
}
return false;
}
private static boolean retire_PlannedFill(HostedPushInvocation call, Row_PlannedFill parameter_$sppRetire) {
if (parameter_$sppRetire == null) return false;
if (call.visitRetirement(parameter_$sppRetire)) {
retire_QueueItem(call, parameter_$sppRetire.field_bid);
retire_QueueItem(call, parameter_$sppRetire.field_ask);
}
return false;
}

    private static List<Row_BookQueue> filter_0(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_MarketAccount parameter_market, Row_Market parameter_config, Row_Settlement parameter_settlement, Row_MatchReport parameter_report) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_3302 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_3302.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_3302); } return filtered; }
private static <E extends HostedPushRow> E first(List<E> values) { return values.isEmpty() ? null : values.getFirst(); }
private static List<Row_BookQueue> filter_11(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_MarketAccount parameter_market, Row_Market parameter_config, Row_Settlement parameter_settlement, Row_MatchReport parameter_report) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4277 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4277.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4277); } return filtered; }
private static List<Row_BookQueue> filter_26(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_Settlement parameter_settlement, Row_MatchReport parameter_report, LocalArray<Row_MatchPass> local_passes, Row_MatchPass local_finalPass, Row_MatchPlan local_plan, Row_MatchPass local_pass, Row_BookQueue local_al, Row_QueueItem local_ask) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7388 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7388.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_7388); } return filtered; }
private static List<Row_BookQueue> filter_103(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5231 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5231.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5231); } return filtered; }
private static List<Row_QueueItem> filter_104(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5381 : values) { if (Objects.equals(parameter_$sppFilter_5381.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5381); } return filtered; }

}
