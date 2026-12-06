package spp.gen.opexv11;

import com.servpp.calc.CalcRejection;
import com.servpp.hosted.spi.HostedPushInvocation;
import com.servpp.hosted.spi.HostedPushRow;
import com.servpp.hosted.spi.HostedPushRow.LocalArray;
import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.HostedPushNumbers;
import com.servpp.hosted.spi.HostedPushUnit;
import com.servpp.hosted.spi.HostedPushFixed;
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
private long field_quantity_hi = HostedPushNumbers.ABSENT_HIGH, field_quantity_lo;
private void set_field_quantity(PushDecimal.Int128 value) { field_quantity_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_quantity_lo = value == null ? 0 : value.low(); }
private void write_field_quantity(HostedPushInvocation call, long high, long low) { if (field_quantity_hi == high && field_quantity_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 4, field_quantity_hi, field_quantity_lo); field_quantity_hi = high; field_quantity_lo = low; }
private void write_field_quantity(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_quantity(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private String field_tif;
private String field_orderType;
private Boolean field_defaultMarketPrice;
private long field_budget_hi = HostedPushNumbers.ABSENT_HIGH, field_budget_lo;
private void set_field_budget(PushDecimal.Int128 value) { field_budget_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_budget_lo = value == null ? 0 : value.low(); }
private void write_field_budget(HostedPushInvocation call, long high, long low) { if (field_budget_hi == high && field_budget_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 8, field_budget_hi, field_budget_lo); field_budget_hi = high; field_budget_lo = low; }
private void write_field_budget(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_budget(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(this.field_price, 10);
case 4: return HostedPushNumbers.decimal(this.field_quantity_hi, this.field_quantity_lo, 14);
case 5: return field_tif;
case 6: return field_orderType;
case 7: return field_defaultMarketPrice;
case 8: return HostedPushNumbers.decimal(this.field_budget_hi, this.field_budget_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 5: field_tif = (String) value; return;
case 6: field_orderType = (String) value; return;
case 7: field_defaultMarketPrice = (Boolean) value; return;
case 8: set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 4: field_quantity_hi = high; field_quantity_lo = low; return;
case 8: field_budget_hi = high; field_budget_lo = low; return;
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
case 0: return HostedPushNumbers.decimal(this.field_makerRate, 6);
case 1: return HostedPushNumbers.decimal(this.field_takerRate, 6);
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
private long field_balance_hi = HostedPushNumbers.ABSENT_HIGH, field_balance_lo;
private void set_field_balance(PushDecimal.Int128 value) { field_balance_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_balance_lo = value == null ? 0 : value.low(); }
private void write_field_balance(HostedPushInvocation call, long high, long low) { if (field_balance_hi == high && field_balance_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 2, field_balance_hi, field_balance_lo); field_balance_hi = high; field_balance_lo = low; }
private void write_field_balance(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_balance(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_account;
case 1: return field_trader;
case 2: return HostedPushNumbers.decimal(this.field_balance_hi, this.field_balance_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_account = (String) value; return;
case 1: field_trader = (String) value; return;
case 2: set_field_balance(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 2: field_balance_hi = high; field_balance_lo = low; return;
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
public boolean hasLocalRetirement() { return false; }
public String storageType() { return "MarketAccount"; }
private static final String[] FIELDS = {"symbol", "cash", "baseFee", "quoteFee", "bids", "asks", "fresh"};
public String[] fieldNames() { return FIELDS; }
private static final int[] LINKS = {2, 3, 4, 5, 6};
public int[] storageLinks() { return LINKS; }
private String field_symbol;
private long field_cash_hi = HostedPushNumbers.ABSENT_HIGH, field_cash_lo;
private void set_field_cash(PushDecimal.Int128 value) { field_cash_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_cash_lo = value == null ? 0 : value.low(); }
private void write_field_cash(HostedPushInvocation call, long high, long low) { if (field_cash_hi == high && field_cash_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 1, field_cash_hi, field_cash_lo); field_cash_hi = high; field_cash_lo = low; }
private void write_field_cash(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_cash(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private Row_Position field_baseFee;
private Row_Position field_quoteFee;
private Array<Row_BookQueue> field_bids;
private Array<Row_BookQueue> field_asks;
private Array<Row_QueueItem> field_fresh;
public Object field(int slot) { switch (slot) {
case 0: return field_symbol;
case 1: return HostedPushNumbers.decimal(this.field_cash_hi, this.field_cash_lo, 14);
case 2: return field_baseFee;
case 3: return field_quoteFee;
case 4: return field_bids;
case 5: return field_asks;
case 6: return field_fresh;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_symbol = (String) value; return;
case 1: set_field_cash(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 2: field_baseFee = (Row_Position) value; return;
case 3: field_quoteFee = (Row_Position) value; return;
case 4: field_bids = (Array<Row_BookQueue>) value; return;
case 5: field_asks = (Array<Row_BookQueue>) value; return;
case 6: field_fresh = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 1: field_cash_hi = high; field_cash_lo = low; return;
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
case 0: return HostedPushNumbers.decimal(this.field_price, 10);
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
private long field_budget_hi = HostedPushNumbers.ABSENT_HIGH, field_budget_lo;
private void set_field_budget(PushDecimal.Int128 value) { field_budget_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_budget_lo = value == null ? 0 : value.low(); }
private void write_field_budget(HostedPushInvocation call, long high, long low) { if (field_budget_hi == high && field_budget_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 4, field_budget_hi, field_budget_lo); field_budget_hi = high; field_budget_lo = low; }
private void write_field_budget(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_budget(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private String field_side;
private String field_tif;
private long field_makerRate = HostedPushNumbers.ABSENT;
private void write_field_makerRate(HostedPushInvocation call, long value) { if (field_makerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_makerRate); field_makerRate = value; }
private long field_takerRate = HostedPushNumbers.ABSENT;
private void write_field_takerRate(HostedPushInvocation call, long value) { if (field_takerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 8, field_takerRate); field_takerRate = value; }
private Row_Position field_pay;
private Row_Position field_receive;
private long field_qty_hi = HostedPushNumbers.ABSENT_HIGH, field_qty_lo;
private void set_field_qty(PushDecimal.Int128 value) { field_qty_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_qty_lo = value == null ? 0 : value.low(); }
private void write_field_qty(HostedPushInvocation call, long high, long low) { if (field_qty_hi == high && field_qty_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 11, field_qty_hi, field_qty_lo); field_qty_hi = high; field_qty_lo = low; }
private void write_field_qty(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_qty(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_claim_hi = HostedPushNumbers.ABSENT_HIGH, field_claim_lo;
private void set_field_claim(PushDecimal.Int128 value) { field_claim_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_claim_lo = value == null ? 0 : value.low(); }
private void write_field_claim(HostedPushInvocation call, long high, long low) { if (field_claim_hi == high && field_claim_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 12, field_claim_hi, field_claim_lo); field_claim_hi = high; field_claim_lo = low; }
private void write_field_claim(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_claim(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_improvement_hi = HostedPushNumbers.ABSENT_HIGH, field_improvement_lo;
private void set_field_improvement(PushDecimal.Int128 value) { field_improvement_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_improvement_lo = value == null ? 0 : value.low(); }
private void write_field_improvement(HostedPushInvocation call, long high, long low) { if (field_improvement_hi == high && field_improvement_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 13, field_improvement_hi, field_improvement_lo); field_improvement_hi = high; field_improvement_lo = low; }
private void write_field_improvement(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_improvement(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(this.field_price, 10);
case 4: return HostedPushNumbers.decimal(this.field_budget_hi, this.field_budget_lo, 14);
case 5: return field_side;
case 6: return field_tif;
case 7: return HostedPushNumbers.decimal(this.field_makerRate, 6);
case 8: return HostedPushNumbers.decimal(this.field_takerRate, 6);
case 9: return field_pay;
case 10: return field_receive;
case 11: return HostedPushNumbers.decimal(this.field_qty_hi, this.field_qty_lo, 14);
case 12: return HostedPushNumbers.decimal(this.field_claim_hi, this.field_claim_lo, 14);
case 13: return HostedPushNumbers.decimal(this.field_improvement_hi, this.field_improvement_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 5: field_side = (String) value; return;
case 6: field_tif = (String) value; return;
case 7: field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 8: field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 9: field_pay = (Row_Position) value; return;
case 10: field_receive = (Row_Position) value; return;
case 11: set_field_qty(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 12: set_field_claim(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 13: set_field_improvement(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
case 7: field_makerRate = value; return;
case 8: field_takerRate = value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 4: field_budget_hi = high; field_budget_lo = low; return;
case 11: field_qty_hi = high; field_qty_lo = low; return;
case 12: field_claim_hi = high; field_claim_lo = low; return;
case 13: field_improvement_hi = high; field_improvement_lo = low; return;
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
private long field_quantity_hi = HostedPushNumbers.ABSENT_HIGH, field_quantity_lo;
private void set_field_quantity(PushDecimal.Int128 value) { field_quantity_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_quantity_lo = value == null ? 0 : value.low(); }
private void write_field_quantity(HostedPushInvocation call, long high, long low) { if (field_quantity_hi == high && field_quantity_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 3, field_quantity_hi, field_quantity_lo); field_quantity_hi = high; field_quantity_lo = low; }
private void write_field_quantity(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_quantity(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_buyerFee_hi = HostedPushNumbers.ABSENT_HIGH, field_buyerFee_lo;
private void set_field_buyerFee(PushDecimal.Int128 value) { field_buyerFee_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_buyerFee_lo = value == null ? 0 : value.low(); }
private void write_field_buyerFee(HostedPushInvocation call, long high, long low) { if (field_buyerFee_hi == high && field_buyerFee_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 4, field_buyerFee_hi, field_buyerFee_lo); field_buyerFee_hi = high; field_buyerFee_lo = low; }
private void write_field_buyerFee(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_buyerFee(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_sellerFee_hi = HostedPushNumbers.ABSENT_HIGH, field_sellerFee_lo;
private void set_field_sellerFee(PushDecimal.Int128 value) { field_sellerFee_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_sellerFee_lo = value == null ? 0 : value.low(); }
private void write_field_sellerFee(HostedPushInvocation call, long high, long low) { if (field_sellerFee_hi == high && field_sellerFee_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 5, field_sellerFee_hi, field_sellerFee_lo); field_sellerFee_hi = high; field_sellerFee_lo = low; }
private void write_field_sellerFee(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_sellerFee(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_bidId;
case 1: return field_askId;
case 2: return HostedPushNumbers.decimal(this.field_price, 10);
case 3: return HostedPushNumbers.decimal(this.field_quantity_hi, this.field_quantity_lo, 14);
case 4: return HostedPushNumbers.decimal(this.field_buyerFee_hi, this.field_buyerFee_lo, 14);
case 5: return HostedPushNumbers.decimal(this.field_sellerFee_hi, this.field_sellerFee_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_bidId = (String) value; return;
case 1: field_askId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 4: set_field_buyerFee(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 5: set_field_sellerFee(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 3: field_quantity_hi = high; field_quantity_lo = low; return;
case 4: field_buyerFee_hi = high; field_buyerFee_lo = low; return;
case 5: field_sellerFee_hi = high; field_sellerFee_lo = low; return;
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
private long field_quantity_hi = HostedPushNumbers.ABSENT_HIGH, field_quantity_lo;
private void set_field_quantity(PushDecimal.Int128 value) { field_quantity_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_quantity_lo = value == null ? 0 : value.low(); }
private void write_field_quantity(HostedPushInvocation call, long high, long low) { if (field_quantity_hi == high && field_quantity_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 1, field_quantity_hi, field_quantity_lo); field_quantity_hi = high; field_quantity_lo = low; }
private void write_field_quantity(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_quantity(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return HostedPushNumbers.decimal(this.field_quantity_hi, this.field_quantity_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 1: field_quantity_hi = high; field_quantity_lo = low; return;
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
private long field_quantityTick_hi = HostedPushNumbers.ABSENT_HIGH, field_quantityTick_lo;
private void set_field_quantityTick(PushDecimal.Int128 value) { field_quantityTick_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_quantityTick_lo = value == null ? 0 : value.low(); }
private void write_field_quantityTick(HostedPushInvocation call, long high, long low) { if (field_quantityTick_hi == high && field_quantityTick_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 6, field_quantityTick_hi, field_quantityTick_lo); field_quantityTick_hi = high; field_quantityTick_lo = low; }
private void write_field_quantityTick(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_quantityTick(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_minOrder_hi = HostedPushNumbers.ABSENT_HIGH, field_minOrder_lo;
private void set_field_minOrder(PushDecimal.Int128 value) { field_minOrder_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_minOrder_lo = value == null ? 0 : value.low(); }
private void write_field_minOrder(HostedPushInvocation call, long high, long low) { if (field_minOrder_hi == high && field_minOrder_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 7, field_minOrder_hi, field_minOrder_lo); field_minOrder_hi = high; field_minOrder_lo = low; }
private void write_field_minOrder(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_minOrder(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
private long field_maxOrder_hi = HostedPushNumbers.ABSENT_HIGH, field_maxOrder_lo;
private void set_field_maxOrder(PushDecimal.Int128 value) { field_maxOrder_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); field_maxOrder_lo = value == null ? 0 : value.low(); }
private void write_field_maxOrder(HostedPushInvocation call, long high, long low) { if (field_maxOrder_hi == high && field_maxOrder_lo == low) { call.touchRow(this); return; } call.beforeWide(this, 8, field_maxOrder_hi, field_maxOrder_lo); field_maxOrder_hi = high; field_maxOrder_lo = low; }
private void write_field_maxOrder(HostedPushInvocation call, PushDecimal.Int128 value) { write_field_maxOrder(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }
public Object field(int slot) { switch (slot) {
case 0: return field_baseScale;
case 1: return field_quoteScale;
case 2: return field_available;
case 3: return field_limitEnabled;
case 4: return field_marketEnabled;
case 5: return HostedPushNumbers.decimal(this.field_priceTick, 10);
case 6: return HostedPushNumbers.decimal(this.field_quantityTick_hi, this.field_quantityTick_lo, 14);
case 7: return HostedPushNumbers.decimal(this.field_minOrder_hi, this.field_minOrder_lo, 14);
case 8: return HostedPushNumbers.decimal(this.field_maxOrder_hi, this.field_maxOrder_lo, 14);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_baseScale = HostedPushNumbers.intValue(value); return;
case 1: field_quoteScale = HostedPushNumbers.intValue(value); return;
case 2: field_available = (Boolean) value; return;
case 3: field_limitEnabled = (Boolean) value; return;
case 4: field_marketEnabled = (Boolean) value; return;
case 5: field_priceTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 10, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 6: set_field_quantityTick(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 7: set_field_minOrder(HostedPushNumbers.wideValue(value, 32, 14)); return;
case 8: set_field_maxOrder(HostedPushNumbers.wideValue(value, 32, 14)); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 5: field_priceTick = value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWide(int slot, long high, long low) { switch (slot) {
case 6: field_quantityTick_hi = high; field_quantityTick_lo = low; return;
case 7: field_minOrder_hi = high; field_minOrder_lo = low; return;
case 8: field_maxOrder_hi = high; field_maxOrder_lo = low; return;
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
case 2: return HostedPushNumbers.decimal(this.field_price, 10);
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
{ Object value = call.input(6); if (value != null) { long word = HostedPushNumbers.compactWideInput(value, 32, 14); if (word == HostedPushNumbers.ABSENT) parameter_request.set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); else { parameter_request.field_budget_hi = word >> 63; parameter_request.field_budget_lo = word; } } }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(8)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(9); if (value != null) { long word = HostedPushNumbers.compactWideInput(value, 32, 14); if (word == HostedPushNumbers.ABSENT) parameter_request.set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); else { parameter_request.field_quantity_hi = word >> 63; parameter_request.field_quantity_lo = word; } } }
{ Object value = call.input(10); parameter_request.field_tif = (String) value; }
Object[] arguments = call.argumentSlots(6);
arguments[0] = parameter_request;
arguments[1] = parameter_rates;
arguments[2] = parameter_pay;
arguments[3] = parameter_settlement;
arguments[4] = parameter_market;
return arguments;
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
{ Object value = call.input(6); if (value != null) { long word = HostedPushNumbers.compactWideInput(value, 32, 14); if (word == HostedPushNumbers.ABSENT) parameter_request.set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); else { parameter_request.field_budget_hi = word >> 63; parameter_request.field_budget_lo = word; } } }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(8)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(9); if (value != null) { long word = HostedPushNumbers.compactWideInput(value, 32, 14); if (word == HostedPushNumbers.ABSENT) parameter_request.set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); else { parameter_request.field_quantity_hi = word >> 63; parameter_request.field_quantity_lo = word; } } }
{ Object value = call.input(10); parameter_request.field_tif = (String) value; }
Object[] arguments = call.argumentSlots(6);
arguments[0] = parameter_request;
arguments[1] = parameter_rates;
arguments[2] = parameter_pay;
arguments[3] = parameter_settlement;
arguments[4] = parameter_market;
return arguments;
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = call.create(new Row_Market());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(3, 4);
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
{ Object value = call.input(0); parameter_config.field_baseScale = HostedPushNumbers.intValue(value); }
{ Object value = call.input(1); if (value != null) { long word = HostedPushNumbers.compactWideInput(value, 32, 14); if (word == HostedPushNumbers.ABSENT) parameter_config.set_field_quantityTick(HostedPushNumbers.wideValue(value, 32, 14)); else { parameter_config.field_quantityTick_hi = word >> 63; parameter_config.field_quantityTick_lo = word; } } }
{ Object value = call.input(2); parameter_config.field_quoteScale = HostedPushNumbers.intValue(value); }
Object[] arguments = call.argumentSlots(3);
arguments[0] = parameter_config;
arguments[1] = parameter_market;
arguments[2] = parameter_report;
return arguments;
}
if ("cancelOrder".equals(service)) {
Row_CancelRequest parameter_cancellation = call.create(new Row_CancelRequest());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed(4, 4);
Row_CancelTicket parameter_ticket = call.create(new Row_CancelTicket());
{ Object value = call.input(0); parameter_cancellation.field_orderId = (String) value; }
parameter_cancellation.field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(call.input(1)), 10, 1000000000000000000L, RoundingMode.DOWN);
{ Object value = call.input(2); parameter_cancellation.field_side = (String) value; }
{ Object value = call.input(3); parameter_cancellation.field_trader = (String) value; }
Object[] arguments = call.argumentSlots(3);
arguments[0] = parameter_cancellation;
arguments[1] = parameter_market;
arguments[2] = parameter_ticket;
return arguments;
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
Row_Market parameter_$sppSchedule0 = (Row_Market) call.resident("Market", 10, parameter_$sppSchedule0_key);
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
Row_Market parameter_$sppSchedule0 = (Row_Market) call.resident("Market", 10, parameter_$sppSchedule0_key);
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
local_level.write_field_price(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_request.field_price), 1000000000000000000L));
call.appendWord(parameter_market, 4, local_level, HostedPushNumbers.requiredWord(local_level.field_price), 10, true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 5, "BUY");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, Objects.requireNonNull(parameter_request.field_acceptNo));
call.writeField(local_item, 2, Objects.requireNonNull(parameter_request.field_acceptTs));
call.writeField(local_item, 6, parameter_request.field_tif);
local_item.write_field_price(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_request.field_price), 1000000000000000000L));
local_item.write_field_budget(call, HostedPushFixed.checked(HostedPushFixed.words(parameter_request.field_budget_hi, parameter_request.field_budget_lo), 32));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_rates.field_makerRate), 100000000L));
local_item.write_field_takerRate(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_rates.field_takerRate), 100000000L));
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source2 = parameter_pay; var $target3 = parameter_market;
var $amount8 = HostedPushFixed.multiply(HostedPushFixed.words(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo), HostedPushFixed.word(parameter_request.field_price), -10, RoundingMode.UNNECESSARY);
transfer_Row_Position_2_Row_MarketAccount_1(call, $source2, $target3, $amount8.high(), $amount8.low()); }
{ var $source9 = local_item; var $target10 = local_item;
var $amount15 = HostedPushFixed.words(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo);
transfer_Row_QueueItem_11_Row_QueueItem_12(call, $source9, $target10, $amount15.high(), $amount15.low()); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_16(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_request.field_price), 1000000000000000000L));
call.appendWord(parameter_market, 5, local_level, HostedPushNumbers.requiredWord(local_level.field_price), 10, true, true);
}
} else {
}
Row_QueueItem local_item = call.create(new Row_QueueItem());
call.writeField(local_item, 5, "SELL");
call.writeField(local_item, 0, parameter_request.field_orderId);
call.writeField(local_item, 1, Objects.requireNonNull(parameter_request.field_acceptNo));
call.writeField(local_item, 2, Objects.requireNonNull(parameter_request.field_acceptTs));
call.writeField(local_item, 6, parameter_request.field_tif);
local_item.write_field_price(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_request.field_price), 1000000000000000000L));
local_item.write_field_budget(call, HostedPushFixed.checked(HostedPushFixed.words(parameter_request.field_budget_hi, parameter_request.field_budget_lo), 32));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_rates.field_makerRate), 100000000L));
local_item.write_field_takerRate(call, HostedPushFixed.narrow(HostedPushFixed.word(parameter_rates.field_takerRate), 100000000L));
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source18 = parameter_pay; var $target19 = local_item;
var $amount24 = HostedPushFixed.words(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo);
transfer_Row_Position_2_Row_QueueItem_11(call, $source18, $target19, $amount24.high(), $amount24.low()); }
{ var $source25 = parameter_market; var $target26 = local_item;
var $amount31 = HostedPushFixed.multiply(HostedPushFixed.words(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo), HostedPushFixed.word(parameter_request.field_price), -10, RoundingMode.UNNECESSARY);
transfer_Row_MarketAccount_1_Row_QueueItem_12(call, $source25, $target26, $amount31.high(), $amount31.low()); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report) {
call.clear(parameter_report, 0);
call.clear(parameter_report, 1);
call.clear(parameter_report, 2);
{ var $items32 = HostedPushRow.elements(parameter_market.field_fresh); if (!$items32.isEmpty()) for (Row_QueueItem local_incoming : $items32) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
boolean local_useBudget = Objects.equals(local_incoming.field_tif, "FOK_BUDGET");
PushDecimal.Int128 local_budgetLeft = HostedPushFixed.checked(HostedPushFixed.words(local_incoming.field_budget_hi, local_incoming.field_budget_lo), 32);
PushDecimal.Int128 local_avail = HostedPushFixed.checked(HostedPushFixed.scale(new PushDecimal.Int128(0L, 0L), 14, RoundingMode.UNNECESSARY), 32);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
for (var $cursor35 = iterate_33(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor35.hasNext();) {
var local_al = $cursor35.next();
{
{ var $items36 = HostedPushRow.elements(local_al.field_items); if (!$items36.isEmpty()) for (Row_QueueItem local_ask : $items36) {
{
PushDecimal.Int128 local_availableQty = HostedPushFixed.checked(HostedPushFixed.quantum(local_ask.field_qty_hi, local_ask.field_qty_lo), 32);
if (local_useBudget) {
{
local_availableQty = HostedPushFixed.checked(HostedPushFixed.min(local_availableQty, HostedPushFixed.multiply(HostedPushFixed.roundedDivision(local_budgetLeft, HostedPushFixed.multiply(HostedPushFixed.word(local_al.field_price), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -10, RoundingMode.UNNECESSARY), 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY)), 32);
local_budgetLeft = HostedPushFixed.checked(HostedPushFixed.subtract(local_budgetLeft, HostedPushFixed.multiply(local_availableQty, HostedPushFixed.word(local_al.field_price), -10, RoundingMode.UNNECESSARY)), 32);
}
} else {
}
local_avail = HostedPushFixed.checked(HostedPushFixed.add(local_avail, local_availableQty), 32);
}
} }
}
}
}
} else {
{
for (var $cursor39 = iterate_37(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor39.hasNext();) {
var local_bl = $cursor39.next();
{
{ var $items40 = HostedPushRow.elements(local_bl.field_items); if (!$items40.isEmpty()) for (Row_QueueItem local_bid : $items40) {
{
PushDecimal.Int128 local_availableQty = HostedPushFixed.checked(HostedPushFixed.negate(HostedPushFixed.quantum(local_bid.field_qty_hi, local_bid.field_qty_lo)), 32);
if (local_useBudget) {
{
local_availableQty = HostedPushFixed.checked(HostedPushFixed.min(local_availableQty, HostedPushFixed.multiply(HostedPushFixed.roundedDivision(local_budgetLeft, HostedPushFixed.multiply(HostedPushFixed.word(local_bl.field_price), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -10, RoundingMode.UNNECESSARY), 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY)), 32);
local_budgetLeft = HostedPushFixed.checked(HostedPushFixed.subtract(local_budgetLeft, HostedPushFixed.multiply(local_availableQty, HostedPushFixed.word(local_bl.field_price), -10, RoundingMode.UNNECESSARY)), 32);
}
} else {
}
local_avail = HostedPushFixed.checked(HostedPushFixed.add(local_avail, local_availableQty), 32);
}
} }
}
}
}
}
PushDecimal.Int128 local_need = HostedPushFixed.checked(HostedPushFixed.abs(HostedPushFixed.quantum(local_incoming.field_qty_hi, local_incoming.field_qty_lo)), 32);
if ((HostedPushFixed.compare(local_avail, local_need) < 0)) {
{
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
local_killed.write_field_quantity(call, HostedPushFixed.checked(local_need, 32));
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source41 = local_incoming; var $target42 = local_incoming;
var $amount47 = local_need;
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source41, $target42, $amount47.high(), $amount47.low()); }
{ var $source48 = parameter_market; var $target49 = local_incoming.field_pay;
var $amount54 = HostedPushFixed.multiply(local_need, HostedPushFixed.word(local_incoming.field_price), -10, RoundingMode.UNNECESSARY);
transfer_Row_MarketAccount_1_Row_Position_2(call, $source48, $target49, $amount54.high(), $amount54.low()); }
}
} else {
{
{ var $source55 = local_incoming; var $target56 = local_incoming.field_pay;
var $amount61 = local_need;
transfer_Row_QueueItem_11_Row_Position_2(call, $source55, $target56, $amount61.high(), $amount61.low()); }
{ var $source62 = local_incoming; var $target63 = parameter_market;
var $amount68 = HostedPushFixed.quantum(local_incoming.field_claim_hi, local_incoming.field_claim_lo);
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source62, $target63, $amount68.high(), $amount68.low()); }
}
}
}
} else {
}
}
} else {
}
}
} }
boolean local_done = false;
{ var $items69 = HostedPushRow.elements(parameter_market.field_asks); if (!$items69.isEmpty()) for (Row_BookQueue local_al : $items69) {
{
if (local_done) {
{
break;
}
} else {
}
{ var $items70 = HostedPushRow.elements(local_al.field_items); if (!$items70.isEmpty()) for (Row_QueueItem local_ask : $items70) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
continue;
}
} else {
}
boolean local_askBudget = ((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")));
for (var $cursor73 = iterate_71(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget); $cursor73.hasNext();) {
var local_bl = $cursor73.next();
{
{ var $items74 = HostedPushRow.elements(local_bl.field_items); if (!$items74.isEmpty()) for (Row_QueueItem local_bid : $items74) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
break;
}
} else {
}
if ((HostedPushNumbers.signWide(local_bid.field_qty_hi, local_bid.field_qty_lo) == 0)) {
{
continue;
}
} else {
}
boolean local_bidFirst = (((HostedPushNumbers.integerWord(local_bid.field_acceptTs) < HostedPushNumbers.integerWord(local_ask.field_acceptTs))) || (((((HostedPushNumbers.integerWord(local_bid.field_acceptTs) == HostedPushNumbers.integerWord(local_ask.field_acceptTs))) && ((HostedPushNumbers.integerWord(local_bid.field_acceptNo) < HostedPushNumbers.integerWord(local_ask.field_acceptNo)))))));
PushDecimal.Int128 local_p = HostedPushFixed.checked(HostedPushFixed.scale((local_bidFirst ? HostedPushFixed.word(local_bl.field_price) : HostedPushFixed.word(local_al.field_price)), 4, RoundingMode.UNNECESSARY), 32);
PushDecimal.Int128 local_q = HostedPushFixed.checked(HostedPushFixed.min(HostedPushFixed.negate(HostedPushFixed.quantum(local_bid.field_qty_hi, local_bid.field_qty_lo)), HostedPushFixed.quantum(local_ask.field_qty_hi, local_ask.field_qty_lo)), 32);
boolean local_bidBudget = ((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")));
if (local_bidBudget) {
{
local_q = HostedPushFixed.checked(HostedPushFixed.min(local_q, HostedPushFixed.multiply(HostedPushFixed.roundedDivision(HostedPushFixed.words(local_bid.field_budget_hi, local_bid.field_budget_lo), HostedPushFixed.multiply(local_p, HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY), 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY)), 32);
}
} else {
}
if (local_askBudget) {
{
local_q = HostedPushFixed.checked(HostedPushFixed.min(local_q, HostedPushFixed.multiply(HostedPushFixed.roundedDivision(HostedPushFixed.words(local_ask.field_budget_hi, local_ask.field_budget_lo), HostedPushFixed.multiply(local_p, HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY), 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN), HostedPushFixed.words(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo), -14, RoundingMode.UNNECESSARY)), 32);
}
} else {
}
if ((HostedPushFixed.sign(local_q) == 0)) {
{
continue;
}
} else {
}
PushDecimal.Int128 local_buyerFee = HostedPushFixed.checked(HostedPushFixed.roundedProduct(local_q, (local_bidFirst ? HostedPushFixed.word(local_bid.field_makerRate) : HostedPushFixed.word(local_bid.field_takerRate)), 20, parameter_config.field_baseScale.intValue(), 14, RoundingMode.UP), 32);
PushDecimal.Int128 local_sellerFee = HostedPushFixed.checked(HostedPushFixed.roundedProduct(HostedPushFixed.multiply(local_q, local_p, -14, RoundingMode.UNNECESSARY), (local_bidFirst ? HostedPushFixed.word(local_ask.field_takerRate) : HostedPushFixed.word(local_ask.field_makerRate)), 20, parameter_config.field_quoteScale.intValue(), 14, RoundingMode.UP), 32);
{ var $source75 = local_ask; var $target76 = local_bid;
var $amount81 = local_q;
transfer_Row_QueueItem_11_Row_QueueItem_11(call, $source75, $target76, $amount81.high(), $amount81.low()); }
{ var $source82 = local_bid; var $target83 = local_bid.field_receive;
var $amount88 = HostedPushFixed.subtract(local_q, local_buyerFee);
transfer_Row_QueueItem_12_Row_Position_2(call, $source82, $target83, $amount88.high(), $amount88.low()); }
{ var $source89 = local_bid; var $target90 = parameter_market.field_baseFee;
var $amount91 = local_buyerFee;
transfer_Row_QueueItem_12_Row_Position_2(call, $source89, $target90, $amount91.high(), $amount91.low()); }
PushDecimal.Int128 local_askNotional = HostedPushFixed.checked(HostedPushFixed.multiply(local_q, HostedPushFixed.word(local_al.field_price), -10, RoundingMode.UNNECESSARY), 32);
PushDecimal.Int128 local_feeFromClaim = HostedPushFixed.checked(HostedPushFixed.min(local_sellerFee, local_askNotional), 32);
{ var $source92 = local_ask; var $target93 = local_ask.field_receive;
var $amount94 = HostedPushFixed.subtract(local_askNotional, local_feeFromClaim);
transfer_Row_QueueItem_12_Row_Position_2(call, $source92, $target93, $amount94.high(), $amount94.low()); }
{ var $source95 = local_ask; var $target96 = parameter_market.field_quoteFee;
var $amount97 = local_feeFromClaim;
transfer_Row_QueueItem_12_Row_Position_2(call, $source95, $target96, $amount97.high(), $amount97.low()); }
if ((HostedPushFixed.compare(local_p, HostedPushFixed.scale(HostedPushFixed.word(local_bl.field_price), 4, RoundingMode.UNNECESSARY)) < 0)) {
{
{ var $source98 = parameter_market; var $target99 = local_bid;
var $amount104 = HostedPushFixed.multiply(local_q, HostedPushFixed.subtract(HostedPushFixed.scale(HostedPushFixed.word(local_bl.field_price), 4, RoundingMode.UNNECESSARY), local_p), -14, RoundingMode.UNNECESSARY);
transfer_Row_MarketAccount_1_Row_QueueItem_13(call, $source98, $target99, $amount104.high(), $amount104.low()); }
}
} else {
}
if ((((HostedPushNumbers.signWide(local_bid.field_qty_hi, local_bid.field_qty_lo) == 0)) && ((HostedPushNumbers.signWide(local_bid.field_improvement_hi, local_bid.field_improvement_lo) > 0)))) {
{
{ var $source105 = local_bid; var $target106 = local_bid.field_pay;
var $amount111 = HostedPushFixed.quantum(local_bid.field_improvement_hi, local_bid.field_improvement_lo);
transfer_Row_QueueItem_13_Row_Position_2(call, $source105, $target106, $amount111.high(), $amount111.low()); }
}
} else {
}
if ((HostedPushFixed.compare(local_p, HostedPushFixed.scale(HostedPushFixed.word(local_al.field_price), 4, RoundingMode.UNNECESSARY)) > 0)) {
{
PushDecimal.Int128 local_feeFromCash = HostedPushFixed.checked(HostedPushFixed.subtract(local_sellerFee, local_feeFromClaim), 32);
{ var $source112 = parameter_market; var $target113 = local_ask.field_receive;
var $amount114 = HostedPushFixed.subtract(HostedPushFixed.multiply(local_q, HostedPushFixed.subtract(local_p, HostedPushFixed.scale(HostedPushFixed.word(local_al.field_price), 4, RoundingMode.UNNECESSARY)), -14, RoundingMode.UNNECESSARY), local_feeFromCash);
transfer_Row_MarketAccount_1_Row_Position_2(call, $source112, $target113, $amount114.high(), $amount114.low()); }
if ((HostedPushFixed.sign(local_feeFromCash) > 0)) {
{
{ var $source115 = parameter_market; var $target116 = parameter_market.field_quoteFee;
var $amount117 = local_feeFromCash;
transfer_Row_MarketAccount_1_Row_Position_2(call, $source115, $target116, $amount117.high(), $amount117.low()); }
}
} else {
}
}
} else {
}
if (local_bidBudget) {
{
local_bid.write_field_budget(call, HostedPushFixed.checked(HostedPushFixed.subtract(HostedPushFixed.words(local_bid.field_budget_hi, local_bid.field_budget_lo), HostedPushFixed.multiply(local_q, local_p, -14, RoundingMode.UNNECESSARY)), 32));
}
} else {
}
if (local_askBudget) {
{
local_ask.write_field_budget(call, HostedPushFixed.checked(HostedPushFixed.subtract(HostedPushFixed.words(local_ask.field_budget_hi, local_ask.field_budget_lo), HostedPushFixed.multiply(local_q, local_p, -14, RoundingMode.UNNECESSARY)), 32));
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_bid.field_orderId);
call.writeField(local_fill, 1, local_ask.field_orderId);
local_fill.write_field_price(call, HostedPushFixed.narrow(HostedPushFixed.scale(local_p, -4, RoundingMode.UNNECESSARY), 1000000000000000000L));
local_fill.write_field_quantity(call, HostedPushFixed.checked(local_q, 32));
local_fill.write_field_buyerFee(call, HostedPushFixed.checked(local_buyerFee, 32));
local_fill.write_field_sellerFee(call, HostedPushFixed.checked(local_sellerFee, 32));
call.append(parameter_report, 0, local_fill, null, false, false);
}
} }
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
break;
}
} else {
}
}
}
if ((((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) > 0)) && (!(local_askBudget)))) {
{
local_done = true;
break;
}
} else {
}
}
} }
}
} }
{ var $items118 = HostedPushRow.elements(parameter_market.field_fresh); if (!$items118.isEmpty()) for (Row_QueueItem local_incoming : $items118) {
{
boolean local_ioc = ((Objects.equals(local_incoming.field_tif, "IOC")) || (Objects.equals(local_incoming.field_tif, "IOC_BUDGET")));
boolean local_fok = ((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")));
if ((((((local_ioc) || (local_fok)))) && ((HostedPushNumbers.signWide(local_incoming.field_qty_hi, local_incoming.field_qty_lo) != 0)))) {
{
Row_Remainder local_rest = call.create(new Row_Remainder());
call.writeField(local_rest, 0, local_incoming.field_orderId);
local_rest.write_field_quantity(call, HostedPushFixed.checked(HostedPushFixed.abs(HostedPushFixed.quantum(local_incoming.field_qty_hi, local_incoming.field_qty_lo)), 32));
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
{ var $source119 = local_incoming; var $target120 = local_incoming;
var $amount121 = HostedPushFixed.words(local_rest.field_quantity_hi, local_rest.field_quantity_lo);
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source119, $target120, $amount121.high(), $amount121.low()); }
{ var $source122 = parameter_market; var $target123 = local_incoming.field_pay;
var $amount124 = HostedPushFixed.multiply(HostedPushFixed.words(local_rest.field_quantity_hi, local_rest.field_quantity_lo), HostedPushFixed.word(local_incoming.field_price), -10, RoundingMode.UNNECESSARY);
transfer_Row_MarketAccount_1_Row_Position_2(call, $source122, $target123, $amount124.high(), $amount124.low()); }
if ((HostedPushNumbers.signWide(local_incoming.field_improvement_hi, local_incoming.field_improvement_lo) > 0)) {
{
{ var $source125 = local_incoming; var $target126 = local_incoming.field_pay;
var $amount127 = HostedPushFixed.quantum(local_incoming.field_improvement_hi, local_incoming.field_improvement_lo);
transfer_Row_QueueItem_13_Row_Position_2(call, $source125, $target126, $amount127.high(), $amount127.low()); }
}
} else {
}
}
} else {
{
{ var $source128 = local_incoming; var $target129 = local_incoming.field_pay;
var $amount130 = HostedPushFixed.words(local_rest.field_quantity_hi, local_rest.field_quantity_lo);
transfer_Row_QueueItem_11_Row_Position_2(call, $source128, $target129, $amount130.high(), $amount130.low()); }
{ var $source131 = local_incoming; var $target132 = parameter_market;
var $amount133 = HostedPushFixed.quantum(local_incoming.field_claim_hi, local_incoming.field_claim_lo);
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source131, $target132, $amount133.high(), $amount133.low()); }
}
}
}
} else {
}
}
} }
call.clear(parameter_market, 6);
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_cancelOrder(HostedPushInvocation call, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
call.writeField(parameter_ticket, 0, null);
Row_BookQueue local_level = first(filter_134(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_135(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
PushDecimal.Int128 local_remaining = HostedPushFixed.checked(HostedPushFixed.negate(HostedPushFixed.quantum(local_item.field_qty_hi, local_item.field_qty_lo)), 32);
{ var $source136 = local_item; var $target137 = local_item;
var $amount138 = local_remaining;
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source136, $target137, $amount138.high(), $amount138.low()); }
{ var $source139 = parameter_market; var $target140 = local_item.field_pay;
var $amount141 = HostedPushFixed.multiply(local_remaining, HostedPushFixed.word(local_level.field_price), -10, RoundingMode.UNNECESSARY);
transfer_Row_MarketAccount_1_Row_Position_2(call, $source139, $target140, $amount141.high(), $amount141.low()); }
if ((HostedPushNumbers.signWide(local_item.field_improvement_hi, local_item.field_improvement_lo) > 0)) {
{
{ var $source142 = local_item; var $target143 = local_item.field_pay;
var $amount144 = HostedPushFixed.quantum(local_item.field_improvement_hi, local_item.field_improvement_lo);
transfer_Row_QueueItem_13_Row_Position_2(call, $source142, $target143, $amount144.high(), $amount144.low()); }
}
} else {
}
}
} else {
{
{ var $source145 = local_item; var $target146 = local_item.field_pay;
var $amount147 = HostedPushFixed.quantum(local_item.field_qty_hi, local_item.field_qty_lo);
transfer_Row_QueueItem_11_Row_Position_2(call, $source145, $target146, $amount147.high(), $amount147.low()); }
{ var $source148 = local_item; var $target149 = parameter_market;
var $amount150 = HostedPushFixed.quantum(local_item.field_claim_hi, local_item.field_claim_lo);
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source148, $target149, $amount150.high(), $amount150.low()); }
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
if (!((((((HostedPushNumbers.signWide(parameter_$sppRetire.field_qty_hi, parameter_$sppRetire.field_qty_lo) == 0)) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_claim_hi, parameter_$sppRetire.field_claim_lo) == 0)))) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement_hi, parameter_$sppRetire.field_improvement_lo) == 0))))) return false;
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_qty_hi, parameter_$sppRetire.field_qty_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_claim_hi, parameter_$sppRetire.field_claim_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement_hi, parameter_$sppRetire.field_improvement_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
return true;
}
private static boolean retirable_QueueItem(Row_QueueItem parameter_$sppRetire) {
if (!((((((HostedPushNumbers.signWide(parameter_$sppRetire.field_qty_hi, parameter_$sppRetire.field_qty_lo) == 0)) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_claim_hi, parameter_$sppRetire.field_claim_lo) == 0)))) && ((HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement_hi, parameter_$sppRetire.field_improvement_lo) == 0))))) return false;
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_qty_hi, parameter_$sppRetire.field_qty_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_claim_hi, parameter_$sppRetire.field_claim_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.signWide(parameter_$sppRetire.field_improvement_hi, parameter_$sppRetire.field_improvement_lo) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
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
for (Row_BookQueue parameter_$sppFilter_3517 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_3517.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_3517); } return filtered; }
private static <E extends HostedPushRow> E first(List<E> values) { return values.isEmpty() ? null : values.getFirst(); }
private static Row_BookQueue lookup_0(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_1(call, HostedPushRow.elements(parameter_market.field_bids), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static void transfer_Row_Position_2_Row_MarketAccount_1(HostedPushInvocation call, Row_Position source, Row_MarketAccount target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word4 = source.field_balance_lo - low;
long $word5 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_balance_hi), source.field_balance_lo, high, low), $word4, 32);
long $word6 = target.field_cash_lo + low;
long $word7 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_cash_hi), target.field_cash_lo, high, $word6), $word6, 32);
source.write_field_balance(call, $word5, $word4);
target.write_field_cash(call, $word7, $word6);
}
}
private static void transfer_Row_QueueItem_11_Row_QueueItem_12(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word11 = source.field_qty_lo - low;
long $word12 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word11, 32);
long $word13 = target.field_claim_lo + low;
long $word14 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word13), $word13, 32);
source.write_field_qty(call, $word12, $word11);
target.write_field_claim(call, $word14, $word13);
}
}
private static List<Row_BookQueue> filter_17(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4458 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4458.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4458); } return filtered; }
private static Row_BookQueue lookup_16(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_17(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static void transfer_Row_Position_2_Row_QueueItem_11(HostedPushInvocation call, Row_Position source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word20 = source.field_balance_lo - low;
long $word21 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_balance_hi), source.field_balance_lo, high, low), $word20, 32);
long $word22 = target.field_qty_lo + low;
long $word23 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word22), $word22, 32);
source.write_field_balance(call, $word21, $word20);
target.write_field_qty(call, $word23, $word22);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_12(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word27 = source.field_cash_lo - low;
long $word28 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word27, 32);
long $word29 = target.field_claim_lo + low;
long $word30 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word29), $word29, 32);
source.write_field_cash(call, $word28, $word27);
target.write_field_claim(call, $word30, $word29);
}
}
private static List<Row_BookQueue> filter_34(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, PushDecimal.Int128 local_budgetLeft, PushDecimal.Int128 local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("<=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_6996 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_6996.field_price) <= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_6996); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_33(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, PushDecimal.Int128 local_budgetLeft, PushDecimal.Int128 local_avail) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator("<=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, false);
return cursor == null ? filter_34(call, HostedPushRow.elements(parameter_market.field_asks), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).iterator() : cursor; }
private static List<Row_BookQueue> filter_38(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, PushDecimal.Int128 local_budgetLeft, PushDecimal.Int128 local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7572 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7572.field_price) >= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_7572); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_37(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, PushDecimal.Int128 local_budgetLeft, PushDecimal.Int128 local_avail) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, true);
return cursor == null ? filter_38(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_12_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word43 = source.field_claim_lo - low;
long $word44 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word43, 32);
long $word45 = target.field_qty_lo + low;
long $word46 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word45), $word45, 32);
source.write_field_claim(call, $word44, $word43);
target.write_field_qty(call, $word46, $word45);
}
}
private static void transfer_Row_MarketAccount_1_Row_Position_2(HostedPushInvocation call, Row_MarketAccount source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word50 = source.field_cash_lo - low;
long $word51 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word50, 32);
long $word52 = target.field_balance_lo + low;
long $word53 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word52), $word52, 32);
source.write_field_cash(call, $word51, $word50);
target.write_field_balance(call, $word53, $word52);
}
}
private static void transfer_Row_QueueItem_11_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word57 = source.field_qty_lo - low;
long $word58 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word57, 32);
long $word59 = target.field_balance_lo + low;
long $word60 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word59), $word59, 32);
source.write_field_qty(call, $word58, $word57);
target.write_field_balance(call, $word60, $word59);
}
}
private static void transfer_Row_QueueItem_12_Row_MarketAccount_1(HostedPushInvocation call, Row_QueueItem source, Row_MarketAccount target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word64 = source.field_claim_lo - low;
long $word65 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word64, 32);
long $word66 = target.field_cash_lo + low;
long $word67 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_cash_hi), target.field_cash_lo, high, $word66), $word66, 32);
source.write_field_claim(call, $word65, $word64);
target.write_field_cash(call, $word67, $word66);
}
}
private static List<Row_BookQueue> filter_72(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_9171 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_9171.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_9171); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_71(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_al.field_price), 10, true);
return cursor == null ? filter_72(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_11_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0 && source != target) {
long $word77 = source.field_qty_lo - low;
long $word78 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word77, 32);
long $word79 = target.field_qty_lo + low;
long $word80 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word79), $word79, 32);
source.write_field_qty(call, $word78, $word77);
target.write_field_qty(call, $word80, $word79);
}
}
private static void transfer_Row_QueueItem_12_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word84 = source.field_claim_lo - low;
long $word85 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word84, 32);
long $word86 = target.field_balance_lo + low;
long $word87 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word86), $word86, 32);
source.write_field_claim(call, $word85, $word84);
target.write_field_balance(call, $word87, $word86);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_13(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word100 = source.field_cash_lo - low;
long $word101 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word100, 32);
long $word102 = target.field_improvement_lo + low;
long $word103 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_improvement_hi), target.field_improvement_lo, high, $word102), $word102, 32);
source.write_field_cash(call, $word101, $word100);
target.write_field_improvement(call, $word103, $word102);
}
}
private static void transfer_Row_QueueItem_13_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word107 = source.field_improvement_lo - low;
long $word108 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_improvement_hi), source.field_improvement_lo, high, low), $word107, 32);
long $word109 = target.field_balance_lo + low;
long $word110 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word109), $word109, 32);
source.write_field_improvement(call, $word108, $word107);
target.write_field_balance(call, $word110, $word109);
}
}
private static List<Row_BookQueue> filter_134(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5408 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5408.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5408); } return filtered; }
private static List<Row_QueueItem> filter_135(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5558 : values) { if (Objects.equals(parameter_$sppFilter_5558.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5558); } return filtered; }

}
