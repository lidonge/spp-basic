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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 3: if (field_price == HostedPushNumbers.ABSENT) return 1; out[0] = field_price >> 63; out[1] = field_price; return 2;
case 4: if (field_quantity_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_quantity_hi; out[1] = field_quantity_lo; return 2;
case 8: if (field_budget_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_budget_hi; out[1] = field_budget_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 0: if (field_makerRate == HostedPushNumbers.ABSENT) return 1; out[0] = field_makerRate >> 63; out[1] = field_makerRate; return 2;
case 1: if (field_takerRate == HostedPushNumbers.ABSENT) return 1; out[0] = field_takerRate >> 63; out[1] = field_takerRate; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 2: if (field_balance_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_balance_hi; out[1] = field_balance_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 1: if (field_cash_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_cash_hi; out[1] = field_cash_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 0: if (field_price == HostedPushNumbers.ABSENT) return 1; out[0] = field_price >> 63; out[1] = field_price; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 3: if (field_price == HostedPushNumbers.ABSENT) return 1; out[0] = field_price >> 63; out[1] = field_price; return 2;
case 4: if (field_budget_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_budget_hi; out[1] = field_budget_lo; return 2;
case 7: if (field_makerRate == HostedPushNumbers.ABSENT) return 1; out[0] = field_makerRate >> 63; out[1] = field_makerRate; return 2;
case 8: if (field_takerRate == HostedPushNumbers.ABSENT) return 1; out[0] = field_takerRate >> 63; out[1] = field_takerRate; return 2;
case 11: if (field_qty_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_qty_hi; out[1] = field_qty_lo; return 2;
case 12: if (field_claim_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_claim_hi; out[1] = field_claim_lo; return 2;
case 13: if (field_improvement_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_improvement_hi; out[1] = field_improvement_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 2: if (field_price == HostedPushNumbers.ABSENT) return 1; out[0] = field_price >> 63; out[1] = field_price; return 2;
case 3: if (field_quantity_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_quantity_hi; out[1] = field_quantity_lo; return 2;
case 4: if (field_buyerFee_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_buyerFee_hi; out[1] = field_buyerFee_lo; return 2;
case 5: if (field_sellerFee_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_sellerFee_hi; out[1] = field_sellerFee_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 1: if (field_quantity_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_quantity_hi; out[1] = field_quantity_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 5: if (field_priceTick == HostedPushNumbers.ABSENT) return 1; out[0] = field_priceTick >> 63; out[1] = field_priceTick; return 2;
case 6: if (field_quantityTick_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_quantityTick_hi; out[1] = field_quantityTick_lo; return 2;
case 7: if (field_minOrder_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_minOrder_hi; out[1] = field_minOrder_lo; return 2;
case 8: if (field_maxOrder_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = field_maxOrder_hi; out[1] = field_maxOrder_lo; return 2;
default: return 0; } }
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
public int decimalWord(int slot, long[] out) { switch (slot) {
case 2: if (field_price == HostedPushNumbers.ABSENT) return 1; out[0] = field_price >> 63; out[1] = field_price; return 2;
default: return 0; } }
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
parameter_rates.field_makerRate = call.inputWord(2, 6, 100000000L, RoundingMode.DOWN);
parameter_rates.field_takerRate = call.inputWord(3, 6, 100000000L, RoundingMode.DOWN);
{ Object value = call.input(4); parameter_request.field_acceptNo = HostedPushNumbers.longValue(value); }
{ Object value = call.input(5); parameter_request.field_acceptTs = HostedPushNumbers.longValue(value); }
if (call.inputPresent(6)) { Object value = null; long word = call.inputCompactWide(6, 32, 14); if (word == HostedPushNumbers.ABSENT) { value = call.input(6); parameter_request.set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); } else { parameter_request.field_budget_hi = word >> 63; parameter_request.field_budget_lo = word; } }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = call.inputWord(8, 10, 1000000000000000000L, RoundingMode.DOWN);
if (call.inputPresent(9)) { Object value = null; long word = call.inputCompactWide(9, 32, 14); if (word == HostedPushNumbers.ABSENT) { value = call.input(9); parameter_request.set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); } else { parameter_request.field_quantity_hi = word >> 63; parameter_request.field_quantity_lo = word; } }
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
parameter_rates.field_makerRate = call.inputWord(2, 6, 100000000L, RoundingMode.DOWN);
parameter_rates.field_takerRate = call.inputWord(3, 6, 100000000L, RoundingMode.DOWN);
{ Object value = call.input(4); parameter_request.field_acceptNo = HostedPushNumbers.longValue(value); }
{ Object value = call.input(5); parameter_request.field_acceptTs = HostedPushNumbers.longValue(value); }
if (call.inputPresent(6)) { Object value = null; long word = call.inputCompactWide(6, 32, 14); if (word == HostedPushNumbers.ABSENT) { value = call.input(6); parameter_request.set_field_budget(HostedPushNumbers.wideValue(value, 32, 14)); } else { parameter_request.field_budget_hi = word >> 63; parameter_request.field_budget_lo = word; } }
{ Object value = call.input(7); parameter_request.field_orderId = (String) value; }
parameter_request.field_price = call.inputWord(8, 10, 1000000000000000000L, RoundingMode.DOWN);
if (call.inputPresent(9)) { Object value = null; long word = call.inputCompactWide(9, 32, 14); if (word == HostedPushNumbers.ABSENT) { value = call.input(9); parameter_request.set_field_quantity(HostedPushNumbers.wideValue(value, 32, 14)); } else { parameter_request.field_quantity_hi = word >> 63; parameter_request.field_quantity_lo = word; } }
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
if (call.inputPresent(1)) { Object value = null; long word = call.inputCompactWide(1, 32, 14); if (word == HostedPushNumbers.ABSENT) { value = call.input(1); parameter_config.set_field_quantityTick(HostedPushNumbers.wideValue(value, 32, 14)); } else { parameter_config.field_quantityTick_hi = word >> 63; parameter_config.field_quantityTick_lo = word; } }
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
parameter_cancellation.field_price = call.inputWord(1, 10, 1000000000000000000L, RoundingMode.DOWN);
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
{
long $w2 = parameter_request.field_price;
long $h3 = $w2 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w2 >> 63; long $l4 = $w2;
local_level.write_field_price(call, HostedPushNumbers.narrowWord($h3, $l4, 1000000000000000000L));
}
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
{
long $w5 = parameter_request.field_price;
long $h6 = $w5 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w5 >> 63; long $l7 = $w5;
local_item.write_field_price(call, HostedPushNumbers.narrowWord($h6, $l7, 1000000000000000000L));
}
{
long $h8 = parameter_request.field_budget_hi; long $l9 = parameter_request.field_budget_lo;
if ($h8 != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh($h8, $l9, 32);
local_item.write_field_budget(call, $h8, $h8 == HostedPushNumbers.ABSENT_HIGH ? 0 : $l9);
}
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
{
long $w10 = parameter_rates.field_makerRate;
long $h11 = $w10 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w10 >> 63; long $l12 = $w10;
local_item.write_field_makerRate(call, HostedPushNumbers.narrowWord($h11, $l12, 100000000L));
}
{
long $w13 = parameter_rates.field_takerRate;
long $h14 = $w13 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w13 >> 63; long $l15 = $w13;
local_item.write_field_takerRate(call, HostedPushNumbers.narrowWord($h14, $l15, 100000000L));
}
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source16 = parameter_pay; var $target17 = parameter_market;
long $h22 = parameter_request.field_quantity_hi; long $l23 = parameter_request.field_quantity_lo;
long $w24 = parameter_request.field_price;
long $h25 = $w24 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w24 >> 63; long $l26 = $w24;
if ($h22 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h25 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h22 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h25 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h27 = HostedPushNumbers.ABSENT_HIGH, $l28 = 0;
{ long[] $s29 = call.wideScratch(); HostedPushFixed.multiplyW($h22, $l23, $h25, $l26, -10, RoundingMode.UNNECESSARY, $s29); $h27 = $s29[0]; $l28 = $s29[1]; }
transfer_Row_Position_2_Row_MarketAccount_1(call, $source16, $target17, $h27, $l28); }
{ var $source30 = local_item; var $target31 = local_item;
long $h36 = parameter_request.field_quantity_hi; long $l37 = parameter_request.field_quantity_lo;
if ($h36 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_11_Row_QueueItem_12(call, $source30, $target31, $h36, $l37); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_38(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
{
long $w40 = parameter_request.field_price;
long $h41 = $w40 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w40 >> 63; long $l42 = $w40;
local_level.write_field_price(call, HostedPushNumbers.narrowWord($h41, $l42, 1000000000000000000L));
}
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
{
long $w43 = parameter_request.field_price;
long $h44 = $w43 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w43 >> 63; long $l45 = $w43;
local_item.write_field_price(call, HostedPushNumbers.narrowWord($h44, $l45, 1000000000000000000L));
}
{
long $h46 = parameter_request.field_budget_hi; long $l47 = parameter_request.field_budget_lo;
if ($h46 != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh($h46, $l47, 32);
local_item.write_field_budget(call, $h46, $h46 == HostedPushNumbers.ABSENT_HIGH ? 0 : $l47);
}
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
{
long $w48 = parameter_rates.field_makerRate;
long $h49 = $w48 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w48 >> 63; long $l50 = $w48;
local_item.write_field_makerRate(call, HostedPushNumbers.narrowWord($h49, $l50, 100000000L));
}
{
long $w51 = parameter_rates.field_takerRate;
long $h52 = $w51 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w51 >> 63; long $l53 = $w51;
local_item.write_field_takerRate(call, HostedPushNumbers.narrowWord($h52, $l53, 100000000L));
}
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source54 = parameter_pay; var $target55 = local_item;
long $h60 = parameter_request.field_quantity_hi; long $l61 = parameter_request.field_quantity_lo;
if ($h60 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_Position_2_Row_QueueItem_11(call, $source54, $target55, $h60, $l61); }
{ var $source62 = parameter_market; var $target63 = local_item;
long $h68 = parameter_request.field_quantity_hi; long $l69 = parameter_request.field_quantity_lo;
long $w70 = parameter_request.field_price;
long $h71 = $w70 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w70 >> 63; long $l72 = $w70;
if ($h68 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h71 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h68 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h71 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h73 = HostedPushNumbers.ABSENT_HIGH, $l74 = 0;
{ long[] $s75 = call.wideScratch(); HostedPushFixed.multiplyW($h68, $l69, $h71, $l72, -10, RoundingMode.UNNECESSARY, $s75); $h73 = $s75[0]; $l74 = $s75[1]; }
transfer_Row_MarketAccount_1_Row_QueueItem_12(call, $source62, $target63, $h73, $l74); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report) {
call.clear(parameter_report, 0);
call.clear(parameter_report, 1);
call.clear(parameter_report, 2);
{ var $array76 = parameter_market.field_fresh; if ($array76 != null) for (var $at77 = $array76.first(); $at77 != null; $at77 = $array76.following($at77)) {
Row_QueueItem local_incoming = $array76.value($at77);
int $r194 = body_193(call, parameter_config, parameter_market, parameter_report, local_incoming);
if (($r194 & 1) != 0) break;
} }
boolean local_done = false;
{ var $array195 = parameter_market.field_asks; if ($array195 != null) for (var $at196 = $array195.first(); $at196 != null; $at196 = $array195.following($at196)) {
Row_BookQueue local_al = $array195.value($at196);
int $r375 = body_374(call, parameter_config, parameter_market, parameter_report, local_done, local_al);
local_done = ($r375 & 2) != 0;
if (($r375 & 1) != 0) break;
} }
{ var $array376 = parameter_market.field_fresh; if ($array376 != null) for (var $at377 = $array376.first(); $at377 != null; $at377 = $array376.following($at377)) {
Row_QueueItem local_incoming = $array376.value($at377);
int $r413 = body_412(call, parameter_config, parameter_market, parameter_report, local_done, local_incoming);
if (($r413 & 1) != 0) break;
} }
call.clear(parameter_market, 6);
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_cancelOrder(HostedPushInvocation call, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
call.writeField(parameter_ticket, 0, null);
Row_BookQueue local_level = first(filter_414(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_415(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
long local_remaining_hi, local_remaining_lo;
{
long $q416 = local_item.field_qty_hi;
long $h417 = $q416 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q416; long $l418 = $q416 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_item.field_qty_lo;
long $h419 = HostedPushNumbers.negateHighChecked($h417, $l418); long $l420 = -$l418;
HostedPushNumbers.checkWideHigh($h419, $l420, 32);
local_remaining_hi = $h419; local_remaining_lo = $l420;
}
{ var $source421 = local_item; var $target422 = local_item;
if (local_remaining_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source421, $target422, local_remaining_hi, local_remaining_lo); }
{ var $source423 = parameter_market; var $target424 = local_item.field_pay;
long $w425 = local_level.field_price;
long $h426 = $w425 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w425 >> 63; long $l427 = $w425;
if (local_remaining_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h426 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_remaining_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h426 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h428 = HostedPushNumbers.ABSENT_HIGH, $l429 = 0;
{ long[] $s430 = call.wideScratch(); HostedPushFixed.multiplyW(local_remaining_hi, local_remaining_lo, $h426, $l427, -10, RoundingMode.UNNECESSARY, $s430); $h428 = $s430[0]; $l429 = $s430[1]; }
transfer_Row_MarketAccount_1_Row_Position_2(call, $source423, $target424, $h428, $l429); }
if ((HostedPushNumbers.signWide(local_item.field_improvement_hi, local_item.field_improvement_lo) > 0)) {
{
{ var $source431 = local_item; var $target432 = local_item.field_pay;
long $q433 = local_item.field_improvement_hi;
long $h434 = $q433 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q433; long $l435 = $q433 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_item.field_improvement_lo;
transfer_Row_QueueItem_13_Row_Position_2(call, $source431, $target432, $h434, $l435); }
}
} else {
}
}
} else {
{
{ var $source436 = local_item; var $target437 = local_item.field_pay;
long $q438 = local_item.field_qty_hi;
long $h439 = $q438 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q438; long $l440 = $q438 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_item.field_qty_lo;
transfer_Row_QueueItem_11_Row_Position_2(call, $source436, $target437, $h439, $l440); }
{ var $source441 = local_item; var $target442 = parameter_market;
long $q443 = local_item.field_claim_hi;
long $h444 = $q443 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q443; long $l445 = $q443 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_item.field_claim_lo;
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source441, $target442, $h444, $l445); }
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
call.claim(source);
long $word18 = source.field_balance_lo - low;
long $word19 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_balance_hi), source.field_balance_lo, high, low), $word18, 32);
long $word20 = target.field_cash_lo + low;
long $word21 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_cash_hi), target.field_cash_lo, high, $word20), $word20, 32);
source.write_field_balance(call, $word19, $word18);
target.write_field_cash(call, $word21, $word20);
}
}
private static void transfer_Row_QueueItem_11_Row_QueueItem_12(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word32 = source.field_qty_lo - low;
long $word33 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word32, 32);
long $word34 = target.field_claim_lo + low;
long $word35 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word34), $word34, 32);
source.write_field_qty(call, $word33, $word32);
target.write_field_claim(call, $word35, $word34);
}
}
private static List<Row_BookQueue> filter_39(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4458 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4458.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4458); } return filtered; }
private static Row_BookQueue lookup_38(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_39(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static void transfer_Row_Position_2_Row_QueueItem_11(HostedPushInvocation call, Row_Position source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
call.claim(source);
long $word56 = source.field_balance_lo - low;
long $word57 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_balance_hi), source.field_balance_lo, high, low), $word56, 32);
long $word58 = target.field_qty_lo + low;
long $word59 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word58), $word58, 32);
source.write_field_balance(call, $word57, $word56);
target.write_field_qty(call, $word59, $word58);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_12(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word64 = source.field_cash_lo - low;
long $word65 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word64, 32);
long $word66 = target.field_claim_lo + low;
long $word67 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word66), $word66, 32);
source.write_field_cash(call, $word65, $word64);
target.write_field_claim(call, $word67, $word66);
}
}
private static List<Row_BookQueue> filter_83(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, long local_budgetLeft_hi, long local_budgetLeft_lo, long local_avail_hi, long local_avail_lo) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("<=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_6996 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_6996.field_price) <= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_6996); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_82(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, long local_budgetLeft_hi, long local_budgetLeft_lo, long local_avail_hi, long local_avail_lo) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator("<=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, false);
return cursor == null ? filter_83(call, HostedPushRow.elements(parameter_market.field_asks), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft_hi, local_budgetLeft_lo, local_avail_hi, local_avail_lo).iterator() : cursor; }
private static List<Row_BookQueue> filter_120(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, long local_budgetLeft_hi, long local_budgetLeft_lo, long local_avail_hi, long local_avail_lo) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7572 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7572.field_price) >= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_7572); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_119(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, long local_budgetLeft_hi, long local_budgetLeft_lo, long local_avail_hi, long local_avail_lo) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, true);
return cursor == null ? filter_120(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft_hi, local_budgetLeft_lo, local_avail_hi, local_avail_lo).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_12_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word166 = source.field_claim_lo - low;
long $word167 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word166, 32);
long $word168 = target.field_qty_lo + low;
long $word169 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word168), $word168, 32);
source.write_field_claim(call, $word167, $word166);
target.write_field_qty(call, $word169, $word168);
}
}
private static void transfer_Row_MarketAccount_1_Row_Position_2(HostedPushInvocation call, Row_MarketAccount source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word172 = source.field_cash_lo - low;
long $word173 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word172, 32);
source.write_field_cash(call, $word173, $word172);
call.credit(target, 2, high, low, 32);
}
}
private static void transfer_Row_QueueItem_11_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word182 = source.field_qty_lo - low;
long $word183 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word182, 32);
source.write_field_qty(call, $word183, $word182);
call.credit(target, 2, high, low, 32);
}
}
private static void transfer_Row_QueueItem_12_Row_MarketAccount_1(HostedPushInvocation call, Row_QueueItem source, Row_MarketAccount target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word186 = source.field_claim_lo - low;
long $word187 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word186, 32);
long $word188 = target.field_cash_lo + low;
long $word189 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_cash_hi), target.field_cash_lo, high, $word188), $word188, 32);
source.write_field_claim(call, $word187, $word186);
target.write_field_cash(call, $word189, $word188);
}
}
private static int body_193(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
boolean local_useBudget = Objects.equals(local_incoming.field_tif, "FOK_BUDGET");
long local_budgetLeft_hi, local_budgetLeft_lo;
{
long $h78 = local_incoming.field_budget_hi; long $l79 = local_incoming.field_budget_lo;
if ($h78 != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh($h78, $l79, 32);
local_budgetLeft_hi = $h78; local_budgetLeft_lo = $h78 == HostedPushNumbers.ABSENT_HIGH ? 0 : $l79;
}
long local_avail_hi, local_avail_lo;
{
long $h80 = 0L, $l81 = 0L;
{ $h80 = HostedPushNumbers.productHigh(0L, 0L, 0, 100000000000000L); $l81 = 0L * 100000000000000L; }
HostedPushNumbers.checkWideHigh($h80, $l81, 32);
local_avail_hi = $h80; local_avail_lo = $l81;
}
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
for (var $cursor84 = iterate_82(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft_hi, local_budgetLeft_lo, local_avail_hi, local_avail_lo); $cursor84.hasNext();) {
var local_al = $cursor84.next();
{
{ var $array85 = local_al.field_items; if ($array85 != null) for (var $at86 = $array85.first(); $at86 != null; $at86 = $array85.following($at86)) {
Row_QueueItem local_ask = $array85.value($at86);
{
long local_availableQty_hi, local_availableQty_lo;
{
long $q87 = local_ask.field_qty_hi;
long $h88 = $q87 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q87; long $l89 = $q87 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_ask.field_qty_lo;
HostedPushNumbers.checkWideHigh($h88, $l89, 32);
local_availableQty_hi = $h88; local_availableQty_lo = $l89;
}
if (local_useBudget) {
{
{
long $w90 = local_al.field_price;
long $h91 = $w90 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w90 >> 63; long $l92 = $w90;
long $h93 = parameter_config.field_quantityTick_hi; long $l94 = parameter_config.field_quantityTick_lo;
if ($h91 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h93 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h91 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h93 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h95 = HostedPushNumbers.ABSENT_HIGH, $l96 = 0;
{ long[] $s97 = call.wideScratch(); HostedPushFixed.multiplyW($h91, $l92, $h93, $l94, -10, RoundingMode.UNNECESSARY, $s97); $h95 = $s97[0]; $l96 = $s97[1]; }
if (local_budgetLeft_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h98 = HostedPushNumbers.ABSENT_HIGH, $l99 = 0;
{ long[] $s100 = call.wideScratch(); HostedPushFixed.roundedDivisionW(local_budgetLeft_hi, local_budgetLeft_lo, $h95, $l96, 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN, $s100); $h98 = $s100[0]; $l99 = $s100[1]; }
long $h101 = parameter_config.field_quantityTick_hi; long $l102 = parameter_config.field_quantityTick_lo;
if ($h101 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h101 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h103 = HostedPushNumbers.ABSENT_HIGH, $l104 = 0;
{ long[] $s105 = call.wideScratch(); HostedPushFixed.multiplyW($h98, $l99, $h101, $l102, -14, RoundingMode.UNNECESSARY, $s105); $h103 = $s105[0]; $l104 = $s105[1]; }
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
boolean $c106 = HostedPushNumbers.compare128(local_availableQty_hi, local_availableQty_lo, $h103, $l104) <= 0;
long $h107 = $c106 ? local_availableQty_hi : $h103; long $l108 = $c106 ? local_availableQty_lo : $l104;
HostedPushNumbers.checkWideHigh($h107, $l108, 32);
local_availableQty_hi = $h107; local_availableQty_lo = $l108;
}
{
long $w109 = local_al.field_price;
long $h110 = $w109 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w109 >> 63; long $l111 = $w109;
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h110 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h110 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h112 = HostedPushNumbers.ABSENT_HIGH, $l113 = 0;
{ long[] $s114 = call.wideScratch(); HostedPushFixed.multiplyW(local_availableQty_hi, local_availableQty_lo, $h110, $l111, -10, RoundingMode.UNNECESSARY, $s114); $h112 = $s114[0]; $l113 = $s114[1]; }
if (local_budgetLeft_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h116 = HostedPushNumbers.subtractHigh(local_budgetLeft_hi, local_budgetLeft_lo, $h112, $l113); long $l115 = local_budgetLeft_lo - $l113;
HostedPushNumbers.checkWideHigh($h116, $l115, 32);
local_budgetLeft_hi = $h116; local_budgetLeft_lo = $l115;
}
}
} else {
}
{
if (local_avail_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $l117 = local_avail_lo + local_availableQty_lo; long $h118 = HostedPushNumbers.addHigh(local_avail_hi, local_avail_lo, local_availableQty_hi, $l117);
HostedPushNumbers.checkWideHigh($h118, $l117, 32);
local_avail_hi = $h118; local_avail_lo = $l117;
}
}
} }
}
}
}
} else {
{
for (var $cursor121 = iterate_119(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft_hi, local_budgetLeft_lo, local_avail_hi, local_avail_lo); $cursor121.hasNext();) {
var local_bl = $cursor121.next();
{
{ var $array122 = local_bl.field_items; if ($array122 != null) for (var $at123 = $array122.first(); $at123 != null; $at123 = $array122.following($at123)) {
Row_QueueItem local_bid = $array122.value($at123);
{
long local_availableQty_hi, local_availableQty_lo;
{
long $q124 = local_bid.field_qty_hi;
long $h125 = $q124 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q124; long $l126 = $q124 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_bid.field_qty_lo;
long $h127 = HostedPushNumbers.negateHighChecked($h125, $l126); long $l128 = -$l126;
HostedPushNumbers.checkWideHigh($h127, $l128, 32);
local_availableQty_hi = $h127; local_availableQty_lo = $l128;
}
if (local_useBudget) {
{
{
long $w129 = local_bl.field_price;
long $h130 = $w129 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w129 >> 63; long $l131 = $w129;
long $h132 = parameter_config.field_quantityTick_hi; long $l133 = parameter_config.field_quantityTick_lo;
if ($h130 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h132 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h130 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h132 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h134 = HostedPushNumbers.ABSENT_HIGH, $l135 = 0;
{ long[] $s136 = call.wideScratch(); HostedPushFixed.multiplyW($h130, $l131, $h132, $l133, -10, RoundingMode.UNNECESSARY, $s136); $h134 = $s136[0]; $l135 = $s136[1]; }
if (local_budgetLeft_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h137 = HostedPushNumbers.ABSENT_HIGH, $l138 = 0;
{ long[] $s139 = call.wideScratch(); HostedPushFixed.roundedDivisionW(local_budgetLeft_hi, local_budgetLeft_lo, $h134, $l135, 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN, $s139); $h137 = $s139[0]; $l138 = $s139[1]; }
long $h140 = parameter_config.field_quantityTick_hi; long $l141 = parameter_config.field_quantityTick_lo;
if ($h140 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h140 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h142 = HostedPushNumbers.ABSENT_HIGH, $l143 = 0;
{ long[] $s144 = call.wideScratch(); HostedPushFixed.multiplyW($h137, $l138, $h140, $l141, -14, RoundingMode.UNNECESSARY, $s144); $h142 = $s144[0]; $l143 = $s144[1]; }
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
boolean $c145 = HostedPushNumbers.compare128(local_availableQty_hi, local_availableQty_lo, $h142, $l143) <= 0;
long $h146 = $c145 ? local_availableQty_hi : $h142; long $l147 = $c145 ? local_availableQty_lo : $l143;
HostedPushNumbers.checkWideHigh($h146, $l147, 32);
local_availableQty_hi = $h146; local_availableQty_lo = $l147;
}
{
long $w148 = local_bl.field_price;
long $h149 = $w148 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w148 >> 63; long $l150 = $w148;
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h149 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h149 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h151 = HostedPushNumbers.ABSENT_HIGH, $l152 = 0;
{ long[] $s153 = call.wideScratch(); HostedPushFixed.multiplyW(local_availableQty_hi, local_availableQty_lo, $h149, $l150, -10, RoundingMode.UNNECESSARY, $s153); $h151 = $s153[0]; $l152 = $s153[1]; }
if (local_budgetLeft_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h155 = HostedPushNumbers.subtractHigh(local_budgetLeft_hi, local_budgetLeft_lo, $h151, $l152); long $l154 = local_budgetLeft_lo - $l152;
HostedPushNumbers.checkWideHigh($h155, $l154, 32);
local_budgetLeft_hi = $h155; local_budgetLeft_lo = $l154;
}
}
} else {
}
{
if (local_avail_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_availableQty_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $l156 = local_avail_lo + local_availableQty_lo; long $h157 = HostedPushNumbers.addHigh(local_avail_hi, local_avail_lo, local_availableQty_hi, $l156);
HostedPushNumbers.checkWideHigh($h157, $l156, 32);
local_avail_hi = $h157; local_avail_lo = $l156;
}
}
} }
}
}
}
}
long local_need_hi, local_need_lo;
{
long $q158 = local_incoming.field_qty_hi;
long $h159 = $q158 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q158; long $l160 = $q158 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_incoming.field_qty_lo;
boolean $n161 = $h159 < 0;
long $h162 = $n161 ? HostedPushNumbers.negateHighChecked($h159, $l160) : $h159; long $l163 = $n161 ? -$l160 : $l160;
HostedPushNumbers.checkWideHigh($h162, $l163, 32);
local_need_hi = $h162; local_need_lo = $l163;
}
if ((HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(local_avail_hi), local_avail_lo, HostedPushNumbers.requiredWideHigh(local_need_hi), local_need_lo) < 0)) {
{
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
{
if (local_need_hi != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh(local_need_hi, local_need_lo, 32);
local_killed.write_field_quantity(call, local_need_hi, local_need_hi == HostedPushNumbers.ABSENT_HIGH ? 0 : local_need_lo);
}
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source164 = local_incoming; var $target165 = local_incoming;
if (local_need_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source164, $target165, local_need_hi, local_need_lo); }
{ var $source170 = parameter_market; var $target171 = local_incoming.field_pay;
long $w174 = local_incoming.field_price;
long $h175 = $w174 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w174 >> 63; long $l176 = $w174;
if (local_need_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h175 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_need_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h175 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h177 = HostedPushNumbers.ABSENT_HIGH, $l178 = 0;
{ long[] $s179 = call.wideScratch(); HostedPushFixed.multiplyW(local_need_hi, local_need_lo, $h175, $l176, -10, RoundingMode.UNNECESSARY, $s179); $h177 = $s179[0]; $l178 = $s179[1]; }
transfer_Row_MarketAccount_1_Row_Position_2(call, $source170, $target171, $h177, $l178); }
}
} else {
{
{ var $source180 = local_incoming; var $target181 = local_incoming.field_pay;
if (local_need_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_11_Row_Position_2(call, $source180, $target181, local_need_hi, local_need_lo); }
{ var $source184 = local_incoming; var $target185 = parameter_market;
long $q190 = local_incoming.field_claim_hi;
long $h191 = $q190 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q190; long $l192 = $q190 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_incoming.field_claim_lo;
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source184, $target185, $h191, $l192); }
}
}
}
} else {
}
}
} else {
}
}
return 0;
}
private static List<Row_BookQueue> filter_200(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_9171 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_9171.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_9171); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_199(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_al.field_price), 10, true);
return cursor == null ? filter_200(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_11_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0 && source != target) {
long $word288 = source.field_qty_lo - low;
long $word289 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word288, 32);
long $word290 = target.field_qty_lo + low;
long $word291 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word290), $word290, 32);
source.write_field_qty(call, $word289, $word288);
target.write_field_qty(call, $word291, $word290);
}
}
private static void transfer_Row_QueueItem_12_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word294 = source.field_claim_lo - low;
long $word295 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word294, 32);
source.write_field_claim(call, $word295, $word294);
call.credit(target, 2, high, low, 32);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_13(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word317 = source.field_cash_lo - low;
long $word318 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word317, 32);
long $word319 = target.field_improvement_lo + low;
long $word320 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_improvement_hi), target.field_improvement_lo, high, $word319), $word319, 32);
source.write_field_cash(call, $word318, $word317);
target.write_field_improvement(call, $word320, $word319);
}
}
private static void transfer_Row_QueueItem_13_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word333 = source.field_improvement_lo - low;
long $word334 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_improvement_hi), source.field_improvement_lo, high, low), $word333, 32);
source.write_field_improvement(call, $word334, $word333);
call.credit(target, 2, high, low, 32);
}
}
private static int body_372(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget, Row_BookQueue local_bl, Row_QueueItem local_bid) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
return 1;
}
} else {
}
if ((HostedPushNumbers.signWide(local_bid.field_qty_hi, local_bid.field_qty_lo) == 0)) {
{
return 0;
}
} else {
}
boolean local_bidFirst = (((HostedPushNumbers.integerWord(local_bid.field_acceptTs) < HostedPushNumbers.integerWord(local_ask.field_acceptTs))) || (((((HostedPushNumbers.integerWord(local_bid.field_acceptTs) == HostedPushNumbers.integerWord(local_ask.field_acceptTs))) && ((HostedPushNumbers.integerWord(local_bid.field_acceptNo) < HostedPushNumbers.integerWord(local_ask.field_acceptNo)))))));
long local_p_hi, local_p_lo;
{
long $h204, $l205;
if (local_bidFirst) {
long $w206 = local_bl.field_price;
long $h207 = $w206 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w206 >> 63; long $l208 = $w206;
$h204 = $h207; $l205 = $l208;
} else {
long $w209 = local_al.field_price;
long $h210 = $w209 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w209 >> 63; long $l211 = $w209;
$h204 = $h210; $l205 = $l211;
}
long $h212 = $h204, $l213 = $l205;
if ($h204 != HostedPushNumbers.ABSENT_HIGH) { $h212 = HostedPushNumbers.productHigh($h204, $l205, 0, 10000L); $l213 = $l205 * 10000L; }
if ($h212 != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh($h212, $l213, 32);
local_p_hi = $h212; local_p_lo = $h212 == HostedPushNumbers.ABSENT_HIGH ? 0 : $l213;
}
long local_q_hi, local_q_lo;
{
long $q214 = local_bid.field_qty_hi;
long $h215 = $q214 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q214; long $l216 = $q214 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_bid.field_qty_lo;
long $h217 = HostedPushNumbers.negateHighChecked($h215, $l216); long $l218 = -$l216;
long $q219 = local_ask.field_qty_hi;
long $h220 = $q219 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q219; long $l221 = $q219 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_ask.field_qty_lo;
boolean $c222 = HostedPushNumbers.compare128($h217, $l218, $h220, $l221) <= 0;
long $h223 = $c222 ? $h217 : $h220; long $l224 = $c222 ? $l218 : $l221;
HostedPushNumbers.checkWideHigh($h223, $l224, 32);
local_q_hi = $h223; local_q_lo = $l224;
}
boolean local_bidBudget = ((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")));
if (local_bidBudget) {
{
{
long $h225 = local_bid.field_budget_hi; long $l226 = local_bid.field_budget_lo;
long $h227 = parameter_config.field_quantityTick_hi; long $l228 = parameter_config.field_quantityTick_lo;
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h227 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h227 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h229 = HostedPushNumbers.ABSENT_HIGH, $l230 = 0;
{ long[] $s231 = call.wideScratch(); HostedPushFixed.multiplyW(local_p_hi, local_p_lo, $h227, $l228, -14, RoundingMode.UNNECESSARY, $s231); $h229 = $s231[0]; $l230 = $s231[1]; }
if ($h225 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h232 = HostedPushNumbers.ABSENT_HIGH, $l233 = 0;
{ long[] $s234 = call.wideScratch(); HostedPushFixed.roundedDivisionW($h225, $l226, $h229, $l230, 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN, $s234); $h232 = $s234[0]; $l233 = $s234[1]; }
long $h235 = parameter_config.field_quantityTick_hi; long $l236 = parameter_config.field_quantityTick_lo;
if ($h235 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h235 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h237 = HostedPushNumbers.ABSENT_HIGH, $l238 = 0;
{ long[] $s239 = call.wideScratch(); HostedPushFixed.multiplyW($h232, $l233, $h235, $l236, -14, RoundingMode.UNNECESSARY, $s239); $h237 = $s239[0]; $l238 = $s239[1]; }
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
boolean $c240 = HostedPushNumbers.compare128(local_q_hi, local_q_lo, $h237, $l238) <= 0;
long $h241 = $c240 ? local_q_hi : $h237; long $l242 = $c240 ? local_q_lo : $l238;
HostedPushNumbers.checkWideHigh($h241, $l242, 32);
local_q_hi = $h241; local_q_lo = $l242;
}
}
} else {
}
if (local_askBudget) {
{
{
long $h243 = local_ask.field_budget_hi; long $l244 = local_ask.field_budget_lo;
long $h245 = parameter_config.field_quantityTick_hi; long $l246 = parameter_config.field_quantityTick_lo;
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h245 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h245 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h247 = HostedPushNumbers.ABSENT_HIGH, $l248 = 0;
{ long[] $s249 = call.wideScratch(); HostedPushFixed.multiplyW(local_p_hi, local_p_lo, $h245, $l246, -14, RoundingMode.UNNECESSARY, $s249); $h247 = $s249[0]; $l248 = $s249[1]; }
if ($h243 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h250 = HostedPushNumbers.ABSENT_HIGH, $l251 = 0;
{ long[] $s252 = call.wideScratch(); HostedPushFixed.roundedDivisionW($h243, $l244, $h247, $l248, 0, HostedPushFixed.integer(new PushDecimal.Int128(0L, 0L)), 14, RoundingMode.DOWN, $s252); $h250 = $s252[0]; $l251 = $s252[1]; }
long $h253 = parameter_config.field_quantityTick_hi; long $l254 = parameter_config.field_quantityTick_lo;
if ($h253 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h253 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h255 = HostedPushNumbers.ABSENT_HIGH, $l256 = 0;
{ long[] $s257 = call.wideScratch(); HostedPushFixed.multiplyW($h250, $l251, $h253, $l254, -14, RoundingMode.UNNECESSARY, $s257); $h255 = $s257[0]; $l256 = $s257[1]; }
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
boolean $c258 = HostedPushNumbers.compare128(local_q_hi, local_q_lo, $h255, $l256) <= 0;
long $h259 = $c258 ? local_q_hi : $h255; long $l260 = $c258 ? local_q_lo : $l256;
HostedPushNumbers.checkWideHigh($h259, $l260, 32);
local_q_hi = $h259; local_q_lo = $l260;
}
}
} else {
}
if ((HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(local_q_hi), local_q_lo, 0L, 0L) == 0)) {
{
return 0;
}
} else {
}
long local_buyerFee_hi, local_buyerFee_lo;
{
long $h261, $l262;
if (local_bidFirst) {
long $w263 = local_bid.field_makerRate;
long $h264 = $w263 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w263 >> 63; long $l265 = $w263;
$h261 = $h264; $l262 = $l265;
} else {
long $w266 = local_bid.field_takerRate;
long $h267 = $w266 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w266 >> 63; long $l268 = $w266;
$h261 = $h267; $l262 = $l268;
}
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h261 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h269 = HostedPushNumbers.ABSENT_HIGH, $l270 = 0;
{ long[] $s271 = call.wideScratch(); HostedPushFixed.roundedProductW(local_q_hi, local_q_lo, $h261, $l262, 20, parameter_config.field_baseScale.intValue(), 14, RoundingMode.UP, $s271); $h269 = $s271[0]; $l270 = $s271[1]; }
HostedPushNumbers.checkWideHigh($h269, $l270, 32);
local_buyerFee_hi = $h269; local_buyerFee_lo = $l270;
}
long local_sellerFee_hi, local_sellerFee_lo;
{
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h272 = HostedPushNumbers.ABSENT_HIGH, $l273 = 0;
{ long[] $s274 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, local_p_hi, local_p_lo, -14, RoundingMode.UNNECESSARY, $s274); $h272 = $s274[0]; $l273 = $s274[1]; }
long $h275, $l276;
if (local_bidFirst) {
long $w277 = local_ask.field_takerRate;
long $h278 = $w277 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w277 >> 63; long $l279 = $w277;
$h275 = $h278; $l276 = $l279;
} else {
long $w280 = local_ask.field_makerRate;
long $h281 = $w280 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w280 >> 63; long $l282 = $w280;
$h275 = $h281; $l276 = $l282;
}
if ($h275 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h283 = HostedPushNumbers.ABSENT_HIGH, $l284 = 0;
{ long[] $s285 = call.wideScratch(); HostedPushFixed.roundedProductW($h272, $l273, $h275, $l276, 20, parameter_config.field_quoteScale.intValue(), 14, RoundingMode.UP, $s285); $h283 = $s285[0]; $l284 = $s285[1]; }
HostedPushNumbers.checkWideHigh($h283, $l284, 32);
local_sellerFee_hi = $h283; local_sellerFee_lo = $l284;
}
{ var $source286 = local_ask; var $target287 = local_bid;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_11_Row_QueueItem_11(call, $source286, $target287, local_q_hi, local_q_lo); }
{ var $source292 = local_bid; var $target293 = local_bid.field_receive;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_buyerFee_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h297 = HostedPushNumbers.subtractHigh(local_q_hi, local_q_lo, local_buyerFee_hi, local_buyerFee_lo); long $l296 = local_q_lo - local_buyerFee_lo;
transfer_Row_QueueItem_12_Row_Position_2(call, $source292, $target293, $h297, $l296); }
{ var $source298 = local_bid; var $target299 = parameter_market.field_baseFee;
if (local_buyerFee_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_12_Row_Position_2(call, $source298, $target299, local_buyerFee_hi, local_buyerFee_lo); }
long local_askNotional_hi, local_askNotional_lo;
{
long $w300 = local_al.field_price;
long $h301 = $w300 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w300 >> 63; long $l302 = $w300;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h301 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h301 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h303 = HostedPushNumbers.ABSENT_HIGH, $l304 = 0;
{ long[] $s305 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, $h301, $l302, -10, RoundingMode.UNNECESSARY, $s305); $h303 = $s305[0]; $l304 = $s305[1]; }
HostedPushNumbers.checkWideHigh($h303, $l304, 32);
local_askNotional_hi = $h303; local_askNotional_lo = $l304;
}
long local_feeFromClaim_hi, local_feeFromClaim_lo;
{
if (local_sellerFee_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_askNotional_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
boolean $c306 = HostedPushNumbers.compare128(local_sellerFee_hi, local_sellerFee_lo, local_askNotional_hi, local_askNotional_lo) <= 0;
long $h307 = $c306 ? local_sellerFee_hi : local_askNotional_hi; long $l308 = $c306 ? local_sellerFee_lo : local_askNotional_lo;
HostedPushNumbers.checkWideHigh($h307, $l308, 32);
local_feeFromClaim_hi = $h307; local_feeFromClaim_lo = $l308;
}
{ var $source309 = local_ask; var $target310 = local_ask.field_receive;
if (local_askNotional_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_feeFromClaim_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h312 = HostedPushNumbers.subtractHigh(local_askNotional_hi, local_askNotional_lo, local_feeFromClaim_hi, local_feeFromClaim_lo); long $l311 = local_askNotional_lo - local_feeFromClaim_lo;
transfer_Row_QueueItem_12_Row_Position_2(call, $source309, $target310, $h312, $l311); }
{ var $source313 = local_ask; var $target314 = parameter_market.field_quoteFee;
if (local_feeFromClaim_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_12_Row_Position_2(call, $source313, $target314, local_feeFromClaim_hi, local_feeFromClaim_lo); }
if ((HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(local_p_hi), local_p_lo, HostedPushNumbers.productHigh((HostedPushNumbers.requiredWord(local_bl.field_price) >> 63), local_bl.field_price, 0, 10000L), (local_bl.field_price * 10000L)) < 0)) {
{
{ var $source315 = parameter_market; var $target316 = local_bid;
long $w321 = local_bl.field_price;
long $h322 = $w321 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w321 >> 63; long $l323 = $w321;
long $h324 = $h322, $l325 = $l323;
if ($h322 != HostedPushNumbers.ABSENT_HIGH) { $h324 = HostedPushNumbers.productHigh($h322, $l323, 0, 10000L); $l325 = $l323 * 10000L; }
if ($h324 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h327 = HostedPushNumbers.subtractHigh($h324, $l325, local_p_hi, local_p_lo); long $l326 = $l325 - local_p_lo;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h328 = HostedPushNumbers.ABSENT_HIGH, $l329 = 0;
{ long[] $s330 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, $h327, $l326, -14, RoundingMode.UNNECESSARY, $s330); $h328 = $s330[0]; $l329 = $s330[1]; }
transfer_Row_MarketAccount_1_Row_QueueItem_13(call, $source315, $target316, $h328, $l329); }
}
} else {
}
if ((((HostedPushNumbers.signWide(local_bid.field_qty_hi, local_bid.field_qty_lo) == 0)) && ((HostedPushNumbers.signWide(local_bid.field_improvement_hi, local_bid.field_improvement_lo) > 0)))) {
{
{ var $source331 = local_bid; var $target332 = local_bid.field_pay;
long $q335 = local_bid.field_improvement_hi;
long $h336 = $q335 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q335; long $l337 = $q335 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_bid.field_improvement_lo;
transfer_Row_QueueItem_13_Row_Position_2(call, $source331, $target332, $h336, $l337); }
}
} else {
}
if ((HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(local_p_hi), local_p_lo, HostedPushNumbers.productHigh((HostedPushNumbers.requiredWord(local_al.field_price) >> 63), local_al.field_price, 0, 10000L), (local_al.field_price * 10000L)) > 0)) {
{
long local_feeFromCash_hi, local_feeFromCash_lo;
{
if (local_sellerFee_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_feeFromClaim_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h339 = HostedPushNumbers.subtractHigh(local_sellerFee_hi, local_sellerFee_lo, local_feeFromClaim_hi, local_feeFromClaim_lo); long $l338 = local_sellerFee_lo - local_feeFromClaim_lo;
HostedPushNumbers.checkWideHigh($h339, $l338, 32);
local_feeFromCash_hi = $h339; local_feeFromCash_lo = $l338;
}
{ var $source340 = parameter_market; var $target341 = local_ask.field_receive;
long $w342 = local_al.field_price;
long $h343 = $w342 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w342 >> 63; long $l344 = $w342;
long $h345 = $h343, $l346 = $l344;
if ($h343 != HostedPushNumbers.ABSENT_HIGH) { $h345 = HostedPushNumbers.productHigh($h343, $l344, 0, 10000L); $l346 = $l344 * 10000L; }
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h345 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h348 = HostedPushNumbers.subtractHigh(local_p_hi, local_p_lo, $h345, $l346); long $l347 = local_p_lo - $l346;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h349 = HostedPushNumbers.ABSENT_HIGH, $l350 = 0;
{ long[] $s351 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, $h348, $l347, -14, RoundingMode.UNNECESSARY, $s351); $h349 = $s351[0]; $l350 = $s351[1]; }
if (local_feeFromCash_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h353 = HostedPushNumbers.subtractHigh($h349, $l350, local_feeFromCash_hi, local_feeFromCash_lo); long $l352 = $l350 - local_feeFromCash_lo;
transfer_Row_MarketAccount_1_Row_Position_2(call, $source340, $target341, $h353, $l352); }
if ((HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(local_feeFromCash_hi), local_feeFromCash_lo, 0L, 0L) > 0)) {
{
{ var $source354 = parameter_market; var $target355 = parameter_market.field_quoteFee;
if (local_feeFromCash_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_MarketAccount_1_Row_Position_2(call, $source354, $target355, local_feeFromCash_hi, local_feeFromCash_lo); }
}
} else {
}
}
} else {
}
if (local_bidBudget) {
{
{
long $h356 = local_bid.field_budget_hi; long $l357 = local_bid.field_budget_lo;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h358 = HostedPushNumbers.ABSENT_HIGH, $l359 = 0;
{ long[] $s360 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, local_p_hi, local_p_lo, -14, RoundingMode.UNNECESSARY, $s360); $h358 = $s360[0]; $l359 = $s360[1]; }
if ($h356 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h362 = HostedPushNumbers.subtractHigh($h356, $l357, $h358, $l359); long $l361 = $l357 - $l359;
HostedPushNumbers.checkWideHigh($h362, $l361, 32);
local_bid.write_field_budget(call, $h362, $l361);
}
}
} else {
}
if (local_askBudget) {
{
{
long $h363 = local_ask.field_budget_hi; long $l364 = local_ask.field_budget_lo;
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if (local_p_hi == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h365 = HostedPushNumbers.ABSENT_HIGH, $l366 = 0;
{ long[] $s367 = call.wideScratch(); HostedPushFixed.multiplyW(local_q_hi, local_q_lo, local_p_hi, local_p_lo, -14, RoundingMode.UNNECESSARY, $s367); $h365 = $s367[0]; $l366 = $s367[1]; }
if ($h363 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h369 = HostedPushNumbers.subtractHigh($h363, $l364, $h365, $l366); long $l368 = $l364 - $l366;
HostedPushNumbers.checkWideHigh($h369, $l368, 32);
local_ask.write_field_budget(call, $h369, $l368);
}
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_bid.field_orderId);
call.writeField(local_fill, 1, local_ask.field_orderId);
{
long $h370 = local_p_hi, $l371 = local_p_lo;
if (local_p_hi != HostedPushNumbers.ABSENT_HIGH) { $h370 = HostedPushNumbers.divideWideHigh(local_p_hi, local_p_lo, 10000L); $l371 = HostedPushNumbers.divideWideLowExact(local_p_hi, local_p_lo, 10000L); }
local_fill.write_field_price(call, HostedPushNumbers.narrowWord($h370, $l371, 1000000000000000000L));
}
{
if (local_q_hi != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh(local_q_hi, local_q_lo, 32);
local_fill.write_field_quantity(call, local_q_hi, local_q_hi == HostedPushNumbers.ABSENT_HIGH ? 0 : local_q_lo);
}
{
if (local_buyerFee_hi != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh(local_buyerFee_hi, local_buyerFee_lo, 32);
local_fill.write_field_buyerFee(call, local_buyerFee_hi, local_buyerFee_hi == HostedPushNumbers.ABSENT_HIGH ? 0 : local_buyerFee_lo);
}
{
if (local_sellerFee_hi != HostedPushNumbers.ABSENT_HIGH) HostedPushNumbers.checkWideHigh(local_sellerFee_hi, local_sellerFee_lo, 32);
local_fill.write_field_sellerFee(call, local_sellerFee_hi, local_sellerFee_hi == HostedPushNumbers.ABSENT_HIGH ? 0 : local_sellerFee_lo);
}
call.append(parameter_report, 0, local_fill, null, false, false);
}
return 0;
}
private static int body_374(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al) {
{
if (local_done) {
{
return 1 | (local_done ? 2 : 0);
}
} else {
}
{ var $array197 = local_al.field_items; if ($array197 != null) for (var $at198 = $array197.first(); $at198 != null; $at198 = $array197.following($at198)) {
Row_QueueItem local_ask = $array197.value($at198);
{
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
continue;
}
} else {
}
boolean local_askBudget = ((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")));
for (var $cursor201 = iterate_199(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget); $cursor201.hasNext();) {
var local_bl = $cursor201.next();
{
{ var $array202 = local_bl.field_items; if ($array202 != null) for (var $at203 = $array202.first(); $at203 != null; $at203 = $array202.following($at203)) {
Row_QueueItem local_bid = $array202.value($at203);
int $r373 = body_372(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget, local_bl, local_bid);
if (($r373 & 1) != 0) break;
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
return 0 | (local_done ? 2 : 0);
}
private static int body_412(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_QueueItem local_incoming) {
{
boolean local_ioc = ((Objects.equals(local_incoming.field_tif, "IOC")) || (Objects.equals(local_incoming.field_tif, "IOC_BUDGET")));
boolean local_fok = ((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")));
if ((((((local_ioc) || (local_fok)))) && ((HostedPushNumbers.signWide(local_incoming.field_qty_hi, local_incoming.field_qty_lo) != 0)))) {
{
Row_Remainder local_rest = call.create(new Row_Remainder());
call.writeField(local_rest, 0, local_incoming.field_orderId);
{
long $q378 = local_incoming.field_qty_hi;
long $h379 = $q378 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q378; long $l380 = $q378 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_incoming.field_qty_lo;
boolean $n381 = $h379 < 0;
long $h382 = $n381 ? HostedPushNumbers.negateHighChecked($h379, $l380) : $h379; long $l383 = $n381 ? -$l380 : $l380;
HostedPushNumbers.checkWideHigh($h382, $l383, 32);
local_rest.write_field_quantity(call, $h382, $l383);
}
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
{ var $source384 = local_incoming; var $target385 = local_incoming;
long $h386 = local_rest.field_quantity_hi; long $l387 = local_rest.field_quantity_lo;
if ($h386 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source384, $target385, $h386, $l387); }
{ var $source388 = parameter_market; var $target389 = local_incoming.field_pay;
long $h390 = local_rest.field_quantity_hi; long $l391 = local_rest.field_quantity_lo;
long $w392 = local_incoming.field_price;
long $h393 = $w392 == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : $w392 >> 63; long $l394 = $w392;
if ($h390 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h393 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h390 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
if ($h393 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
long $h395 = HostedPushNumbers.ABSENT_HIGH, $l396 = 0;
{ long[] $s397 = call.wideScratch(); HostedPushFixed.multiplyW($h390, $l391, $h393, $l394, -10, RoundingMode.UNNECESSARY, $s397); $h395 = $s397[0]; $l396 = $s397[1]; }
transfer_Row_MarketAccount_1_Row_Position_2(call, $source388, $target389, $h395, $l396); }
if ((HostedPushNumbers.signWide(local_incoming.field_improvement_hi, local_incoming.field_improvement_lo) > 0)) {
{
{ var $source398 = local_incoming; var $target399 = local_incoming.field_pay;
long $q400 = local_incoming.field_improvement_hi;
long $h401 = $q400 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q400; long $l402 = $q400 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_incoming.field_improvement_lo;
transfer_Row_QueueItem_13_Row_Position_2(call, $source398, $target399, $h401, $l402); }
}
} else {
}
}
} else {
{
{ var $source403 = local_incoming; var $target404 = local_incoming.field_pay;
long $h405 = local_rest.field_quantity_hi; long $l406 = local_rest.field_quantity_lo;
if ($h405 == HostedPushNumbers.ABSENT_HIGH) throw new NullPointerException();
transfer_Row_QueueItem_11_Row_Position_2(call, $source403, $target404, $h405, $l406); }
{ var $source407 = local_incoming; var $target408 = parameter_market;
long $q409 = local_incoming.field_claim_hi;
long $h410 = $q409 == HostedPushNumbers.ABSENT_HIGH ? 0 : $q409; long $l411 = $q409 == HostedPushNumbers.ABSENT_HIGH ? 0 : local_incoming.field_claim_lo;
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source407, $target408, $h410, $l411); }
}
}
}
} else {
}
}
return 0;
}
private static List<Row_BookQueue> filter_414(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5408 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5408.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5408); } return filtered; }
private static List<Row_QueueItem> filter_415(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5558 : values) { if (Objects.equals(parameter_$sppFilter_5558.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5558); } return filtered; }
public String laneOwner() { return "MarketAccount"; }

}
