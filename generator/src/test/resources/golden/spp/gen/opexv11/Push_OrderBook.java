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
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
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
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
local_item.write_field_budget(call, HostedPushNumbers.checkStoredWideHigh(parameter_request.field_budget_hi, parameter_request.field_budget_lo, 32), parameter_request.field_budget_lo);
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source2 = parameter_pay; var $target3 = parameter_market;
long $high13 = 0, $low14 = 0; boolean $exact15 = false;
try {
long $word8 = HostedPushNumbers.requiredWideHigh(parameter_request.field_quantity_hi);
long $word9 = parameter_request.field_quantity_lo;
long $word10 = HostedPushNumbers.requiredWord(parameter_request.field_price);
long $word11 = HostedPushNumbers.productHigh($word8, $word9, $word10 >> 63, $word10);
long $word12 = $word9 * $word10;
long $word16 = HostedPushNumbers.divideWideHigh($word11, $word12, 10000000000L);
long $word17 = HostedPushNumbers.divideWideLowExact($word11, $word12, 10000000000L);
$high13 = $word16; $low14 = $word17; $exact15 = true;
} catch (ArithmeticException $overflow) { }
if ($exact15) transfer_Row_Position_2_Row_MarketAccount_1(call, $source2, $target3, $high13, $low14); else transfer_Row_Position_2_Row_MarketAccount_1(call, $source2, $target3, (HostedPushNumbers.decimal(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo, 14)).multiply(HostedPushNumbers.decimal(parameter_request.field_price, 10))); }
{ var $source18 = local_item; var $target19 = local_item;
long $high26 = 0, $low27 = 0; boolean $exact28 = false;
try {
long $word24 = HostedPushNumbers.requiredWideHigh(parameter_request.field_quantity_hi);
long $word25 = parameter_request.field_quantity_lo;
$high26 = $word24; $low27 = $word25; $exact28 = true;
} catch (ArithmeticException $overflow) { }
if ($exact28) transfer_Row_QueueItem_11_Row_QueueItem_12(call, $source18, $target19, $high26, $low27); else transfer_Row_QueueItem_11_Row_QueueItem_12(call, $source18, $target19, HostedPushNumbers.decimal(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo, 14)); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_29(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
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
call.writeField(local_item, 1, Objects.requireNonNull(parameter_request.field_acceptNo));
call.writeField(local_item, 2, Objects.requireNonNull(parameter_request.field_acceptTs));
call.writeField(local_item, 6, parameter_request.field_tif);
local_item.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
local_item.write_field_budget(call, HostedPushNumbers.checkStoredWideHigh(parameter_request.field_budget_hi, parameter_request.field_budget_lo, 32), parameter_request.field_budget_lo);
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
if (local_item.field_acceptNo == null) { call.append(local_level, 1, local_item, null, false, true); } else { call.appendWord(local_level, 1, local_item, HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, true); }
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source31 = parameter_pay; var $target32 = local_item;
long $high39 = 0, $low40 = 0; boolean $exact41 = false;
try {
long $word37 = HostedPushNumbers.requiredWideHigh(parameter_request.field_quantity_hi);
long $word38 = parameter_request.field_quantity_lo;
$high39 = $word37; $low40 = $word38; $exact41 = true;
} catch (ArithmeticException $overflow) { }
if ($exact41) transfer_Row_Position_2_Row_QueueItem_11(call, $source31, $target32, $high39, $low40); else transfer_Row_Position_2_Row_QueueItem_11(call, $source31, $target32, HostedPushNumbers.decimal(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo, 14)); }
{ var $source42 = parameter_market; var $target43 = local_item;
long $high53 = 0, $low54 = 0; boolean $exact55 = false;
try {
long $word48 = HostedPushNumbers.requiredWideHigh(parameter_request.field_quantity_hi);
long $word49 = parameter_request.field_quantity_lo;
long $word50 = HostedPushNumbers.requiredWord(parameter_request.field_price);
long $word51 = HostedPushNumbers.productHigh($word48, $word49, $word50 >> 63, $word50);
long $word52 = $word49 * $word50;
long $word56 = HostedPushNumbers.divideWideHigh($word51, $word52, 10000000000L);
long $word57 = HostedPushNumbers.divideWideLowExact($word51, $word52, 10000000000L);
$high53 = $word56; $low54 = $word57; $exact55 = true;
} catch (ArithmeticException $overflow) { }
if ($exact55) transfer_Row_MarketAccount_1_Row_QueueItem_12(call, $source42, $target43, $high53, $low54); else transfer_Row_MarketAccount_1_Row_QueueItem_12(call, $source42, $target43, (HostedPushNumbers.decimal(parameter_request.field_quantity_hi, parameter_request.field_quantity_lo, 14)).multiply(HostedPushNumbers.decimal(parameter_request.field_price, 10))); }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report) {
call.clear(parameter_report, 0);
call.clear(parameter_report, 1);
call.clear(parameter_report, 2);
{ var $items58 = HostedPushRow.elements(parameter_market.field_fresh); if (!$items58.isEmpty()) for (Row_QueueItem local_incoming : $items58) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
boolean local_useBudget = Objects.equals(local_incoming.field_tif, "FOK_BUDGET");
BigDecimal local_budgetLeft = null; long local_budgetLeft_hi = 0, local_budgetLeft_lo = 0;
try {
long $word59 = HostedPushNumbers.requiredWideHigh(local_incoming.field_budget_hi);
long $word60 = local_incoming.field_budget_lo;
HostedPushNumbers.checkLocalWide($word59, $word60);
local_budgetLeft_hi = $word59; local_budgetLeft_lo = $word60; local_budgetLeft = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_budgetLeft = HostedPushNumbers.decimal(local_incoming.field_budget_hi, local_incoming.field_budget_lo, 14); local_budgetLeft_hi = HostedPushNumbers.ABSENT_HIGH; local_budgetLeft_lo = 0;
}
BigDecimal local_avail = null; long local_avail_hi = 0, local_avail_lo = 0;
try {
long $word61 = 0L;
HostedPushNumbers.checkLocalWide($word61 >> 63, $word61);
local_avail_hi = $word61 >> 63; local_avail_lo = $word61; local_avail = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_avail = $decimal0; local_avail_hi = HostedPushNumbers.ABSENT_HIGH; local_avail_lo = 0;
}
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
for (var $cursor64 = iterate_62(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, local_avail, local_avail_hi, local_avail_lo); $cursor64.hasNext();) {
var local_al = $cursor64.next();
{
{ var $items65 = HostedPushRow.elements(local_al.field_items); if (!$items65.isEmpty()) for (Row_QueueItem local_ask : $items65) {
{
BigDecimal local_availableQty = null; long local_availableQty_hi = 0, local_availableQty_lo = 0;
try {
long $word66 = HostedPushNumbers.zeroWideHigh(local_ask.field_qty_hi);
long $word67 = local_ask.field_qty_lo;
HostedPushNumbers.checkLocalWide($word66, $word67);
local_availableQty_hi = $word66; local_availableQty_lo = $word67; local_availableQty = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_availableQty = HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty_hi, local_ask.field_qty_lo, 14), 14); local_availableQty_hi = HostedPushNumbers.ABSENT_HIGH; local_availableQty_lo = 0;
}
if (local_useBudget) {
{
local_availableQty = (HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)).min(((HostedPushNumbers.localDecimal(local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, 14, 14)).divide(((HostedPushNumbers.decimal(local_al.field_price, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))); local_availableQty_hi = HostedPushNumbers.ABSENT_HIGH; local_availableQty_lo = 0;
local_budgetLeft = (HostedPushNumbers.localDecimal(local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, 14, 14)).subtract((HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_al.field_price, 10))); local_budgetLeft_hi = HostedPushNumbers.ABSENT_HIGH; local_budgetLeft_lo = 0;
}
} else {
}
local_avail = (HostedPushNumbers.localDecimal(local_avail, local_avail_hi, local_avail_lo, 0, 0)).add(HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)); local_avail_hi = HostedPushNumbers.ABSENT_HIGH; local_avail_lo = 0;
}
} }
}
}
}
} else {
{
for (var $cursor72 = iterate_70(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, local_avail, local_avail_hi, local_avail_lo); $cursor72.hasNext();) {
var local_bl = $cursor72.next();
{
{ var $items73 = HostedPushRow.elements(local_bl.field_items); if (!$items73.isEmpty()) for (Row_QueueItem local_bid : $items73) {
{
BigDecimal local_availableQty = null; long local_availableQty_hi = 0, local_availableQty_lo = 0;
try {
long $word74 = HostedPushNumbers.zeroWideHigh(local_bid.field_qty_hi);
long $word75 = local_bid.field_qty_lo;
long $word76 = HostedPushNumbers.negateHighChecked($word74, $word75);
long $word77 = -$word75;
HostedPushNumbers.checkLocalWide($word76, $word77);
local_availableQty_hi = $word76; local_availableQty_lo = $word77; local_availableQty = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_availableQty = (HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty_hi, local_bid.field_qty_lo, 14), 14)).negate(); local_availableQty_hi = HostedPushNumbers.ABSENT_HIGH; local_availableQty_lo = 0;
}
if (local_useBudget) {
{
local_availableQty = (HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)).min(((HostedPushNumbers.localDecimal(local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, 14, 14)).divide(((HostedPushNumbers.decimal(local_bl.field_price, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))); local_availableQty_hi = HostedPushNumbers.ABSENT_HIGH; local_availableQty_lo = 0;
local_budgetLeft = (HostedPushNumbers.localDecimal(local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, 14, 14)).subtract((HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_bl.field_price, 10))); local_budgetLeft_hi = HostedPushNumbers.ABSENT_HIGH; local_budgetLeft_lo = 0;
}
} else {
}
local_avail = (HostedPushNumbers.localDecimal(local_avail, local_avail_hi, local_avail_lo, 0, 0)).add(HostedPushNumbers.localDecimal(local_availableQty, local_availableQty_hi, local_availableQty_lo, 14, 14)); local_avail_hi = HostedPushNumbers.ABSENT_HIGH; local_avail_lo = 0;
}
} }
}
}
}
}
BigDecimal local_need = null; long local_need_hi = 0, local_need_lo = 0;
try {
long $word80 = HostedPushNumbers.zeroWideHigh(local_incoming.field_qty_hi);
long $word81 = local_incoming.field_qty_lo;
long $word82 = $word80 < 0 ? HostedPushNumbers.negateHighChecked($word80, $word81) : $word80;
long $word83 = $word80 < 0 ? -$word81 : $word81;
HostedPushNumbers.checkLocalWide($word82, $word83);
local_need_hi = $word82; local_need_lo = $word83; local_need = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_need = (HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_qty_hi, local_incoming.field_qty_lo, 14), 14)).abs(); local_need_hi = HostedPushNumbers.ABSENT_HIGH; local_need_lo = 0;
}
if (((HostedPushNumbers.localDecimal(local_avail, local_avail_hi, local_avail_lo, 0, 0)).compareTo(HostedPushNumbers.localDecimal(local_need, local_need_hi, local_need_lo, 14, 14)) < 0)) {
{
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
if (local_need_hi == HostedPushNumbers.ABSENT_HIGH && local_need_lo == 0) local_killed.write_field_quantity(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal(HostedPushNumbers.localDecimal(local_need, local_need_hi, local_need_lo, 14, 14)), 32, 14, RoundingMode.DOWN));
else local_killed.write_field_quantity(call, HostedPushNumbers.checkStoredWideHigh(local_need_hi, local_need_lo, 32), local_need_lo);
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source84 = local_incoming; var $target85 = local_incoming;
long $high90 = 0, $low91 = 0; boolean $exact92 = false;
try {
HostedPushNumbers.requireWideWords(local_need_hi, local_need_lo);
$high90 = local_need_hi; $low91 = local_need_lo; $exact92 = true;
} catch (ArithmeticException $overflow) { }
if ($exact92) transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source84, $target85, $high90, $low91); else transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source84, $target85, HostedPushNumbers.localDecimal(local_need, local_need_hi, local_need_lo, 14, 14)); }
{ var $source93 = parameter_market; var $target94 = local_incoming.field_pay;
long $high102 = 0, $low103 = 0; boolean $exact104 = false;
try {
HostedPushNumbers.requireWideWords(local_need_hi, local_need_lo);
long $word99 = HostedPushNumbers.requiredWord(local_incoming.field_price);
long $word100 = HostedPushNumbers.productHigh(local_need_hi, local_need_lo, $word99 >> 63, $word99);
long $word101 = local_need_lo * $word99;
long $word105 = HostedPushNumbers.divideWideHigh($word100, $word101, 10000000000L);
long $word106 = HostedPushNumbers.divideWideLowExact($word100, $word101, 10000000000L);
$high102 = $word105; $low103 = $word106; $exact104 = true;
} catch (ArithmeticException $overflow) { }
if ($exact104) transfer_Row_MarketAccount_1_Row_Position_2(call, $source93, $target94, $high102, $low103); else transfer_Row_MarketAccount_1_Row_Position_2(call, $source93, $target94, (HostedPushNumbers.localDecimal(local_need, local_need_hi, local_need_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_incoming.field_price, 10))); }
}
} else {
{
{ var $source107 = local_incoming; var $target108 = local_incoming.field_pay;
long $high113 = 0, $low114 = 0; boolean $exact115 = false;
try {
HostedPushNumbers.requireWideWords(local_need_hi, local_need_lo);
$high113 = local_need_hi; $low114 = local_need_lo; $exact115 = true;
} catch (ArithmeticException $overflow) { }
if ($exact115) transfer_Row_QueueItem_11_Row_Position_2(call, $source107, $target108, $high113, $low114); else transfer_Row_QueueItem_11_Row_Position_2(call, $source107, $target108, HostedPushNumbers.localDecimal(local_need, local_need_hi, local_need_lo, 14, 14)); }
{ var $source116 = local_incoming; var $target117 = parameter_market;
long $high124 = 0, $low125 = 0; boolean $exact126 = false;
try {
long $word122 = HostedPushNumbers.zeroWideHigh(local_incoming.field_claim_hi);
long $word123 = local_incoming.field_claim_lo;
$high124 = $word122; $low125 = $word123; $exact126 = true;
} catch (ArithmeticException $overflow) { }
if ($exact126) transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source116, $target117, $high124, $low125); else transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source116, $target117, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_claim_hi, local_incoming.field_claim_lo, 14), 14)); }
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
{ var $items127 = HostedPushRow.elements(parameter_market.field_asks); if (!$items127.isEmpty()) for (Row_BookQueue local_al : $items127) {
{
if (local_done) {
{
break;
}
} else {
}
{ var $items128 = HostedPushRow.elements(local_al.field_items); if (!$items128.isEmpty()) for (Row_QueueItem local_ask : $items128) {
{
if ((HostedPushNumbers.signWide(local_ask.field_qty_hi, local_ask.field_qty_lo) == 0)) {
{
continue;
}
} else {
}
boolean local_askBudget = ((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")));
for (var $cursor131 = iterate_129(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget); $cursor131.hasNext();) {
var local_bl = $cursor131.next();
{
{ var $items132 = HostedPushRow.elements(local_bl.field_items); if (!$items132.isEmpty()) for (Row_QueueItem local_bid : $items132) {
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
long local_p = HostedPushNumbers.fitWord((local_bidFirst ? local_bl.field_price : local_al.field_price), 1000000000000000000L);
BigDecimal local_q = null; long local_q_hi = 0, local_q_lo = 0;
try {
long $word133 = HostedPushNumbers.zeroWideHigh(local_bid.field_qty_hi);
long $word134 = local_bid.field_qty_lo;
long $word135 = HostedPushNumbers.negateHighChecked($word133, $word134);
long $word136 = -$word134;
long $word137 = HostedPushNumbers.zeroWideHigh(local_ask.field_qty_hi);
long $word138 = local_ask.field_qty_lo;
boolean $first139 = HostedPushNumbers.compare128($word135, $word136, $word137, $word138) <= 0;
long $word140 = $first139 ? $word135 : $word137;
long $word141 = $first139 ? $word136 : $word138;
HostedPushNumbers.checkLocalWide($word140, $word141);
local_q_hi = $word140; local_q_lo = $word141; local_q = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_q = ((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty_hi, local_bid.field_qty_lo, 14), 14)).negate()).min(HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty_hi, local_ask.field_qty_lo, 14), 14)); local_q_hi = HostedPushNumbers.ABSENT_HIGH; local_q_lo = 0;
}
boolean local_bidBudget = ((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")));
if (local_bidBudget) {
{
local_q = (HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).min(((HostedPushNumbers.decimal(local_bid.field_budget_hi, local_bid.field_budget_lo, 14)).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))); local_q_hi = HostedPushNumbers.ABSENT_HIGH; local_q_lo = 0;
}
} else {
}
if (local_askBudget) {
{
local_q = (HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).min(((HostedPushNumbers.decimal(local_ask.field_budget_hi, local_ask.field_budget_lo, 14)).divide(((HostedPushNumbers.decimal(local_p, 10)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick_hi, parameter_config.field_quantityTick_lo, 14))); local_q_hi = HostedPushNumbers.ABSENT_HIGH; local_q_lo = 0;
}
} else {
}
if ((HostedPushNumbers.localSign(local_q, local_q_hi, local_q_lo) == 0)) {
{
continue;
}
} else {
}
BigDecimal local_buyerFee = null; long local_buyerFee_hi = 0, local_buyerFee_lo = 0;
int local_buyerFee_scale = 0;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
long $word146 = (local_bidFirst ? HostedPushNumbers.requiredWord(local_bid.field_makerRate) : HostedPushNumbers.requiredWord(local_bid.field_takerRate));
long $word147 = HostedPushNumbers.productHigh(local_q_hi, local_q_lo, $word146 >> 63, $word146);
long $word148 = local_q_lo * $word146;
int $scale149 = parameter_config.field_baseScale.intValue();
long[] $rounded150 = call.wideScratch();
HostedPushNumbers.roundUpWide($word147, $word148, 20, $scale149, 14, $rounded150);
HostedPushNumbers.checkLocalWide($rounded150[0], $rounded150[1]);
local_buyerFee_scale = $scale149;
local_buyerFee_hi = $rounded150[0]; local_buyerFee_lo = $rounded150[1]; local_buyerFee = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_buyerFee = ((HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_bid.field_makerRate, 6) : HostedPushNumbers.decimal(local_bid.field_takerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_baseScale)).intValueExact(), RoundingMode.UP); local_buyerFee_hi = HostedPushNumbers.ABSENT_HIGH; local_buyerFee_lo = 0;
}
BigDecimal local_sellerFee = null; long local_sellerFee_hi = 0, local_sellerFee_lo = 0;
int local_sellerFee_scale = 0;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
long $word151 = HostedPushNumbers.requiredWord(local_p);
long $word152 = HostedPushNumbers.productHigh(local_q_hi, local_q_lo, $word151 >> 63, $word151);
long $word153 = local_q_lo * $word151;
long $word154 = (local_bidFirst ? HostedPushNumbers.requiredWord(local_ask.field_takerRate) : HostedPushNumbers.requiredWord(local_ask.field_makerRate));
long $word155 = HostedPushNumbers.productHigh($word152, $word153, $word154 >> 63, $word154);
long $word156 = $word153 * $word154;
int $scale157 = parameter_config.field_quoteScale.intValue();
long[] $rounded158 = call.wideScratch();
HostedPushNumbers.roundUpWide($word155, $word156, 30, $scale157, 14, $rounded158);
HostedPushNumbers.checkLocalWide($rounded158[0], $rounded158[1]);
local_sellerFee_scale = $scale157;
local_sellerFee_hi = $rounded158[0]; local_sellerFee_lo = $rounded158[1]; local_sellerFee = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_sellerFee = (((HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_p, 10))).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_ask.field_takerRate, 6) : HostedPushNumbers.decimal(local_ask.field_makerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_quoteScale)).intValueExact(), RoundingMode.UP); local_sellerFee_hi = HostedPushNumbers.ABSENT_HIGH; local_sellerFee_lo = 0;
}
{ var $source159 = local_ask; var $target160 = local_bid;
long $high165 = 0, $low166 = 0; boolean $exact167 = false;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
$high165 = local_q_hi; $low166 = local_q_lo; $exact167 = true;
} catch (ArithmeticException $overflow) { }
if ($exact167) transfer_Row_QueueItem_11_Row_QueueItem_11(call, $source159, $target160, $high165, $low166); else transfer_Row_QueueItem_11_Row_QueueItem_11(call, $source159, $target160, HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)); }
{ var $source168 = local_bid; var $target169 = local_bid.field_receive;
long $high176 = 0, $low177 = 0; boolean $exact178 = false;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
HostedPushNumbers.requireWideWords(local_buyerFee_hi, local_buyerFee_lo);
long $word174 = local_q_lo - local_buyerFee_lo;
long $word175 = HostedPushNumbers.subtractHigh(local_q_hi, local_q_lo, local_buyerFee_hi, local_buyerFee_lo);
$high176 = $word175; $low177 = $word174; $exact178 = true;
} catch (ArithmeticException $overflow) { }
if ($exact178) transfer_Row_QueueItem_12_Row_Position_2(call, $source168, $target169, $high176, $low177); else transfer_Row_QueueItem_12_Row_Position_2(call, $source168, $target169, (HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).subtract(HostedPushNumbers.localDecimal(local_buyerFee, local_buyerFee_hi, local_buyerFee_lo, 14, local_buyerFee_scale))); }
{ var $source179 = local_bid; var $target180 = parameter_market.field_baseFee;
long $high181 = 0, $low182 = 0; boolean $exact183 = false;
try {
HostedPushNumbers.requireWideWords(local_buyerFee_hi, local_buyerFee_lo);
$high181 = local_buyerFee_hi; $low182 = local_buyerFee_lo; $exact183 = true;
} catch (ArithmeticException $overflow) { }
if ($exact183) transfer_Row_QueueItem_12_Row_Position_2(call, $source179, $target180, $high181, $low182); else transfer_Row_QueueItem_12_Row_Position_2(call, $source179, $target180, HostedPushNumbers.localDecimal(local_buyerFee, local_buyerFee_hi, local_buyerFee_lo, 14, local_buyerFee_scale)); }
BigDecimal local_askNotional = null; long local_askNotional_hi = 0, local_askNotional_lo = 0;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
long $word184 = HostedPushNumbers.requiredWord(local_al.field_price);
long $word185 = HostedPushNumbers.productHigh(local_q_hi, local_q_lo, $word184 >> 63, $word184);
long $word186 = local_q_lo * $word184;
HostedPushNumbers.checkLocalWide($word185, $word186);
local_askNotional_hi = $word185; local_askNotional_lo = $word186; local_askNotional = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_askNotional = (HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_al.field_price, 10)); local_askNotional_hi = HostedPushNumbers.ABSENT_HIGH; local_askNotional_lo = 0;
}
BigDecimal local_feeFromClaim = null; long local_feeFromClaim_hi = 0, local_feeFromClaim_lo = 0;
int local_feeFromClaim_scale = 0;
try {
HostedPushNumbers.requireWideWords(local_sellerFee_hi, local_sellerFee_lo);
HostedPushNumbers.requireWideWords(local_askNotional_hi, local_askNotional_lo);
long $word187 = HostedPushNumbers.productHigh(local_sellerFee_hi, local_sellerFee_lo, 0L, 10000000000L);
long $word188 = local_sellerFee_lo * 10000000000L;
boolean $first189 = HostedPushNumbers.compare128($word187, $word188, local_askNotional_hi, local_askNotional_lo) <= 0;
long $word190 = $first189 ? $word187 : local_askNotional_hi;
long $word191 = $first189 ? $word188 : local_askNotional_lo;
HostedPushNumbers.checkLocalWide($word190, $word191);
local_feeFromClaim_scale = ($first189 ? local_sellerFee_scale : 24);
local_feeFromClaim_hi = $word190; local_feeFromClaim_lo = $word191; local_feeFromClaim = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_feeFromClaim = (HostedPushNumbers.localDecimal(local_sellerFee, local_sellerFee_hi, local_sellerFee_lo, 14, local_sellerFee_scale)).min(HostedPushNumbers.localDecimal(local_askNotional, local_askNotional_hi, local_askNotional_lo, 24, 24)); local_feeFromClaim_hi = HostedPushNumbers.ABSENT_HIGH; local_feeFromClaim_lo = 0;
}
{ var $source192 = local_ask; var $target193 = local_ask.field_receive;
long $high196 = 0, $low197 = 0; boolean $exact198 = false;
try {
HostedPushNumbers.requireWideWords(local_askNotional_hi, local_askNotional_lo);
HostedPushNumbers.requireWideWords(local_feeFromClaim_hi, local_feeFromClaim_lo);
long $word194 = local_askNotional_lo - local_feeFromClaim_lo;
long $word195 = HostedPushNumbers.subtractHigh(local_askNotional_hi, local_askNotional_lo, local_feeFromClaim_hi, local_feeFromClaim_lo);
long $word199 = HostedPushNumbers.divideWideHigh($word195, $word194, 10000000000L);
long $word200 = HostedPushNumbers.divideWideLowExact($word195, $word194, 10000000000L);
$high196 = $word199; $low197 = $word200; $exact198 = true;
} catch (ArithmeticException $overflow) { }
if ($exact198) transfer_Row_QueueItem_12_Row_Position_2(call, $source192, $target193, $high196, $low197); else transfer_Row_QueueItem_12_Row_Position_2(call, $source192, $target193, (HostedPushNumbers.localDecimal(local_askNotional, local_askNotional_hi, local_askNotional_lo, 24, 24)).subtract(HostedPushNumbers.localDecimal(local_feeFromClaim, local_feeFromClaim_hi, local_feeFromClaim_lo, 24, local_feeFromClaim_scale))); }
{ var $source201 = local_ask; var $target202 = parameter_market.field_quoteFee;
long $high203 = 0, $low204 = 0; boolean $exact205 = false;
try {
HostedPushNumbers.requireWideWords(local_feeFromClaim_hi, local_feeFromClaim_lo);
long $word206 = HostedPushNumbers.divideWideHigh(local_feeFromClaim_hi, local_feeFromClaim_lo, 10000000000L);
long $word207 = HostedPushNumbers.divideWideLowExact(local_feeFromClaim_hi, local_feeFromClaim_lo, 10000000000L);
$high203 = $word206; $low204 = $word207; $exact205 = true;
} catch (ArithmeticException $overflow) { }
if ($exact205) transfer_Row_QueueItem_12_Row_Position_2(call, $source201, $target202, $high203, $low204); else transfer_Row_QueueItem_12_Row_Position_2(call, $source201, $target202, HostedPushNumbers.localDecimal(local_feeFromClaim, local_feeFromClaim_hi, local_feeFromClaim_lo, 24, local_feeFromClaim_scale)); }
if ((HostedPushNumbers.requiredWord(local_p) < HostedPushNumbers.requiredWord(local_bl.field_price))) {
{
{ var $source208 = parameter_market; var $target209 = local_bid;
long $high220 = 0, $low221 = 0; boolean $exact222 = false;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
long $word214 = HostedPushNumbers.requiredWord(local_bl.field_price);
long $word215 = HostedPushNumbers.requiredWord(local_p);
long $word216 = $word214 - $word215;
long $word217 = HostedPushNumbers.subtractHigh($word214 >> 63, $word214, $word215 >> 63, $word215);
long $word218 = HostedPushNumbers.productHigh(local_q_hi, local_q_lo, $word217, $word216);
long $word219 = local_q_lo * $word216;
long $word223 = HostedPushNumbers.divideWideHigh($word218, $word219, 10000000000L);
long $word224 = HostedPushNumbers.divideWideLowExact($word218, $word219, 10000000000L);
$high220 = $word223; $low221 = $word224; $exact222 = true;
} catch (ArithmeticException $overflow) { }
if ($exact222) transfer_Row_MarketAccount_1_Row_QueueItem_13(call, $source208, $target209, $high220, $low221); else transfer_Row_MarketAccount_1_Row_QueueItem_13(call, $source208, $target209, (HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(((HostedPushNumbers.decimal(local_bl.field_price, 10)).subtract(HostedPushNumbers.decimal(local_p, 10))))); }
}
} else {
}
if ((((HostedPushNumbers.signWide(local_bid.field_qty_hi, local_bid.field_qty_lo) == 0)) && ((HostedPushNumbers.signWide(local_bid.field_improvement_hi, local_bid.field_improvement_lo) > 0)))) {
{
{ var $source225 = local_bid; var $target226 = local_bid.field_pay;
long $high233 = 0, $low234 = 0; boolean $exact235 = false;
try {
long $word231 = HostedPushNumbers.zeroWideHigh(local_bid.field_improvement_hi);
long $word232 = local_bid.field_improvement_lo;
$high233 = $word231; $low234 = $word232; $exact235 = true;
} catch (ArithmeticException $overflow) { }
if ($exact235) transfer_Row_QueueItem_13_Row_Position_2(call, $source225, $target226, $high233, $low234); else transfer_Row_QueueItem_13_Row_Position_2(call, $source225, $target226, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_improvement_hi, local_bid.field_improvement_lo, 14), 14)); }
}
} else {
}
if ((HostedPushNumbers.requiredWord(local_p) > HostedPushNumbers.requiredWord(local_al.field_price))) {
{
BigDecimal local_feeFromCash = null; long local_feeFromCash_hi = 0, local_feeFromCash_lo = 0;
int local_feeFromCash_scale = 0;
try {
HostedPushNumbers.requireWideWords(local_sellerFee_hi, local_sellerFee_lo);
HostedPushNumbers.requireWideWords(local_feeFromClaim_hi, local_feeFromClaim_lo);
long $word236 = HostedPushNumbers.productHigh(local_sellerFee_hi, local_sellerFee_lo, 0L, 10000000000L);
long $word237 = local_sellerFee_lo * 10000000000L;
long $word238 = $word237 - local_feeFromClaim_lo;
long $word239 = HostedPushNumbers.subtractHigh($word236, $word237, local_feeFromClaim_hi, local_feeFromClaim_lo);
HostedPushNumbers.checkLocalWide($word239, $word238);
local_feeFromCash_scale = Math.max(local_sellerFee_scale, local_feeFromClaim_scale);
local_feeFromCash_hi = $word239; local_feeFromCash_lo = $word238; local_feeFromCash = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_feeFromCash = (HostedPushNumbers.localDecimal(local_sellerFee, local_sellerFee_hi, local_sellerFee_lo, 14, local_sellerFee_scale)).subtract(HostedPushNumbers.localDecimal(local_feeFromClaim, local_feeFromClaim_hi, local_feeFromClaim_lo, 24, local_feeFromClaim_scale)); local_feeFromCash_hi = HostedPushNumbers.ABSENT_HIGH; local_feeFromCash_lo = 0;
}
{ var $source240 = parameter_market; var $target241 = local_ask.field_receive;
long $high250 = 0, $low251 = 0; boolean $exact252 = false;
try {
HostedPushNumbers.requireWideWords(local_q_hi, local_q_lo);
long $word242 = HostedPushNumbers.requiredWord(local_p);
long $word243 = HostedPushNumbers.requiredWord(local_al.field_price);
long $word244 = $word242 - $word243;
long $word245 = HostedPushNumbers.subtractHigh($word242 >> 63, $word242, $word243 >> 63, $word243);
long $word246 = HostedPushNumbers.productHigh(local_q_hi, local_q_lo, $word245, $word244);
long $word247 = local_q_lo * $word244;
HostedPushNumbers.requireWideWords(local_feeFromCash_hi, local_feeFromCash_lo);
long $word248 = $word247 - local_feeFromCash_lo;
long $word249 = HostedPushNumbers.subtractHigh($word246, $word247, local_feeFromCash_hi, local_feeFromCash_lo);
long $word253 = HostedPushNumbers.divideWideHigh($word249, $word248, 10000000000L);
long $word254 = HostedPushNumbers.divideWideLowExact($word249, $word248, 10000000000L);
$high250 = $word253; $low251 = $word254; $exact252 = true;
} catch (ArithmeticException $overflow) { }
if ($exact252) transfer_Row_MarketAccount_1_Row_Position_2(call, $source240, $target241, $high250, $low251); else transfer_Row_MarketAccount_1_Row_Position_2(call, $source240, $target241, ((HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(((HostedPushNumbers.decimal(local_p, 10)).subtract(HostedPushNumbers.decimal(local_al.field_price, 10))))).subtract(HostedPushNumbers.localDecimal(local_feeFromCash, local_feeFromCash_hi, local_feeFromCash_lo, 24, local_feeFromCash_scale))); }
if ((HostedPushNumbers.localSign(local_feeFromCash, local_feeFromCash_hi, local_feeFromCash_lo) > 0)) {
{
{ var $source255 = parameter_market; var $target256 = parameter_market.field_quoteFee;
long $high257 = 0, $low258 = 0; boolean $exact259 = false;
try {
HostedPushNumbers.requireWideWords(local_feeFromCash_hi, local_feeFromCash_lo);
long $word260 = HostedPushNumbers.divideWideHigh(local_feeFromCash_hi, local_feeFromCash_lo, 10000000000L);
long $word261 = HostedPushNumbers.divideWideLowExact(local_feeFromCash_hi, local_feeFromCash_lo, 10000000000L);
$high257 = $word260; $low258 = $word261; $exact259 = true;
} catch (ArithmeticException $overflow) { }
if ($exact259) transfer_Row_MarketAccount_1_Row_Position_2(call, $source255, $target256, $high257, $low258); else transfer_Row_MarketAccount_1_Row_Position_2(call, $source255, $target256, HostedPushNumbers.localDecimal(local_feeFromCash, local_feeFromCash_hi, local_feeFromCash_lo, 24, local_feeFromCash_scale)); }
}
} else {
}
}
} else {
}
if (local_bidBudget) {
{
local_bid.write_field_budget(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_budget_hi, local_bid.field_budget_lo, 14)).subtract((HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_p, 10)))), 32, 14, RoundingMode.DOWN));
}
} else {
}
if (local_askBudget) {
{
local_ask.write_field_budget(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_ask.field_budget_hi, local_ask.field_budget_lo, 14)).subtract((HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_p, 10)))), 32, 14, RoundingMode.DOWN));
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_bid.field_orderId);
call.writeField(local_fill, 1, local_ask.field_orderId);
local_fill.write_field_price(call, HostedPushNumbers.fitWord(local_p, 1000000000000000000L));
if (local_q_hi == HostedPushNumbers.ABSENT_HIGH && local_q_lo == 0) local_fill.write_field_quantity(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal(HostedPushNumbers.localDecimal(local_q, local_q_hi, local_q_lo, 14, 14)), 32, 14, RoundingMode.DOWN));
else local_fill.write_field_quantity(call, HostedPushNumbers.checkStoredWideHigh(local_q_hi, local_q_lo, 32), local_q_lo);
if (local_buyerFee_hi == HostedPushNumbers.ABSENT_HIGH && local_buyerFee_lo == 0) local_fill.write_field_buyerFee(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal(HostedPushNumbers.localDecimal(local_buyerFee, local_buyerFee_hi, local_buyerFee_lo, 14, local_buyerFee_scale)), 32, 14, RoundingMode.DOWN));
else local_fill.write_field_buyerFee(call, HostedPushNumbers.checkStoredWideHigh(local_buyerFee_hi, local_buyerFee_lo, 32), local_buyerFee_lo);
if (local_sellerFee_hi == HostedPushNumbers.ABSENT_HIGH && local_sellerFee_lo == 0) local_fill.write_field_sellerFee(call, HostedPushNumbers.roundedWide(HostedPushNumbers.decimal(HostedPushNumbers.localDecimal(local_sellerFee, local_sellerFee_hi, local_sellerFee_lo, 14, local_sellerFee_scale)), 32, 14, RoundingMode.DOWN));
else local_fill.write_field_sellerFee(call, HostedPushNumbers.checkStoredWideHigh(local_sellerFee_hi, local_sellerFee_lo, 32), local_sellerFee_lo);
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
{ var $items262 = HostedPushRow.elements(parameter_market.field_fresh); if (!$items262.isEmpty()) for (Row_QueueItem local_incoming : $items262) {
{
boolean local_ioc = ((Objects.equals(local_incoming.field_tif, "IOC")) || (Objects.equals(local_incoming.field_tif, "IOC_BUDGET")));
boolean local_fok = ((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")));
if ((((((local_ioc) || (local_fok)))) && ((HostedPushNumbers.signWide(local_incoming.field_qty_hi, local_incoming.field_qty_lo) != 0)))) {
{
Row_Remainder local_rest = call.create(new Row_Remainder());
call.writeField(local_rest, 0, local_incoming.field_orderId);
{
long $word263 = HostedPushNumbers.zeroWideHigh(local_incoming.field_qty_hi);
long $word264 = local_incoming.field_qty_lo;
long $word265 = $word263 < 0 ? HostedPushNumbers.negateHighChecked($word263, $word264) : $word263;
long $word266 = $word263 < 0 ? -$word264 : $word264;
local_rest.write_field_quantity(call, HostedPushNumbers.checkStoredWideHigh($word265, $word266, 32), $word266);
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
{ var $source267 = local_incoming; var $target268 = local_incoming;
long $high271 = 0, $low272 = 0; boolean $exact273 = false;
try {
long $word269 = HostedPushNumbers.requiredWideHigh(local_rest.field_quantity_hi);
long $word270 = local_rest.field_quantity_lo;
$high271 = $word269; $low272 = $word270; $exact273 = true;
} catch (ArithmeticException $overflow) { }
if ($exact273) transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source267, $target268, $high271, $low272); else transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source267, $target268, HostedPushNumbers.decimal(local_rest.field_quantity_hi, local_rest.field_quantity_lo, 14)); }
{ var $source274 = parameter_market; var $target275 = local_incoming.field_pay;
long $high281 = 0, $low282 = 0; boolean $exact283 = false;
try {
long $word276 = HostedPushNumbers.requiredWideHigh(local_rest.field_quantity_hi);
long $word277 = local_rest.field_quantity_lo;
long $word278 = HostedPushNumbers.requiredWord(local_incoming.field_price);
long $word279 = HostedPushNumbers.productHigh($word276, $word277, $word278 >> 63, $word278);
long $word280 = $word277 * $word278;
long $word284 = HostedPushNumbers.divideWideHigh($word279, $word280, 10000000000L);
long $word285 = HostedPushNumbers.divideWideLowExact($word279, $word280, 10000000000L);
$high281 = $word284; $low282 = $word285; $exact283 = true;
} catch (ArithmeticException $overflow) { }
if ($exact283) transfer_Row_MarketAccount_1_Row_Position_2(call, $source274, $target275, $high281, $low282); else transfer_Row_MarketAccount_1_Row_Position_2(call, $source274, $target275, (HostedPushNumbers.decimal(local_rest.field_quantity_hi, local_rest.field_quantity_lo, 14)).multiply(HostedPushNumbers.decimal(local_incoming.field_price, 10))); }
if ((HostedPushNumbers.signWide(local_incoming.field_improvement_hi, local_incoming.field_improvement_lo) > 0)) {
{
{ var $source286 = local_incoming; var $target287 = local_incoming.field_pay;
long $high290 = 0, $low291 = 0; boolean $exact292 = false;
try {
long $word288 = HostedPushNumbers.zeroWideHigh(local_incoming.field_improvement_hi);
long $word289 = local_incoming.field_improvement_lo;
$high290 = $word288; $low291 = $word289; $exact292 = true;
} catch (ArithmeticException $overflow) { }
if ($exact292) transfer_Row_QueueItem_13_Row_Position_2(call, $source286, $target287, $high290, $low291); else transfer_Row_QueueItem_13_Row_Position_2(call, $source286, $target287, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_improvement_hi, local_incoming.field_improvement_lo, 14), 14)); }
}
} else {
}
}
} else {
{
{ var $source293 = local_incoming; var $target294 = local_incoming.field_pay;
long $high297 = 0, $low298 = 0; boolean $exact299 = false;
try {
long $word295 = HostedPushNumbers.requiredWideHigh(local_rest.field_quantity_hi);
long $word296 = local_rest.field_quantity_lo;
$high297 = $word295; $low298 = $word296; $exact299 = true;
} catch (ArithmeticException $overflow) { }
if ($exact299) transfer_Row_QueueItem_11_Row_Position_2(call, $source293, $target294, $high297, $low298); else transfer_Row_QueueItem_11_Row_Position_2(call, $source293, $target294, HostedPushNumbers.decimal(local_rest.field_quantity_hi, local_rest.field_quantity_lo, 14)); }
{ var $source300 = local_incoming; var $target301 = parameter_market;
long $high304 = 0, $low305 = 0; boolean $exact306 = false;
try {
long $word302 = HostedPushNumbers.zeroWideHigh(local_incoming.field_claim_hi);
long $word303 = local_incoming.field_claim_lo;
$high304 = $word302; $low305 = $word303; $exact306 = true;
} catch (ArithmeticException $overflow) { }
if ($exact306) transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source300, $target301, $high304, $low305); else transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source300, $target301, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_claim_hi, local_incoming.field_claim_lo, 14), 14)); }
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
Row_BookQueue local_level = first(filter_307(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_308(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
BigDecimal local_remaining = null; long local_remaining_hi = 0, local_remaining_lo = 0;
try {
long $word309 = HostedPushNumbers.zeroWideHigh(local_item.field_qty_hi);
long $word310 = local_item.field_qty_lo;
long $word311 = HostedPushNumbers.negateHighChecked($word309, $word310);
long $word312 = -$word310;
HostedPushNumbers.checkLocalWide($word311, $word312);
local_remaining_hi = $word311; local_remaining_lo = $word312; local_remaining = null;
} catch (ArithmeticException | NullPointerException $fallback) { local_remaining = (HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_qty_hi, local_item.field_qty_lo, 14), 14)).negate(); local_remaining_hi = HostedPushNumbers.ABSENT_HIGH; local_remaining_lo = 0;
}
{ var $source313 = local_item; var $target314 = local_item;
long $high315 = 0, $low316 = 0; boolean $exact317 = false;
try {
HostedPushNumbers.requireWideWords(local_remaining_hi, local_remaining_lo);
$high315 = local_remaining_hi; $low316 = local_remaining_lo; $exact317 = true;
} catch (ArithmeticException $overflow) { }
if ($exact317) transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source313, $target314, $high315, $low316); else transfer_Row_QueueItem_12_Row_QueueItem_11(call, $source313, $target314, HostedPushNumbers.localDecimal(local_remaining, local_remaining_hi, local_remaining_lo, 14, 14)); }
{ var $source318 = parameter_market; var $target319 = local_item.field_pay;
long $high323 = 0, $low324 = 0; boolean $exact325 = false;
try {
HostedPushNumbers.requireWideWords(local_remaining_hi, local_remaining_lo);
long $word320 = HostedPushNumbers.requiredWord(local_level.field_price);
long $word321 = HostedPushNumbers.productHigh(local_remaining_hi, local_remaining_lo, $word320 >> 63, $word320);
long $word322 = local_remaining_lo * $word320;
long $word326 = HostedPushNumbers.divideWideHigh($word321, $word322, 10000000000L);
long $word327 = HostedPushNumbers.divideWideLowExact($word321, $word322, 10000000000L);
$high323 = $word326; $low324 = $word327; $exact325 = true;
} catch (ArithmeticException $overflow) { }
if ($exact325) transfer_Row_MarketAccount_1_Row_Position_2(call, $source318, $target319, $high323, $low324); else transfer_Row_MarketAccount_1_Row_Position_2(call, $source318, $target319, (HostedPushNumbers.localDecimal(local_remaining, local_remaining_hi, local_remaining_lo, 14, 14)).multiply(HostedPushNumbers.decimal(local_level.field_price, 10))); }
if ((HostedPushNumbers.signWide(local_item.field_improvement_hi, local_item.field_improvement_lo) > 0)) {
{
{ var $source328 = local_item; var $target329 = local_item.field_pay;
long $high332 = 0, $low333 = 0; boolean $exact334 = false;
try {
long $word330 = HostedPushNumbers.zeroWideHigh(local_item.field_improvement_hi);
long $word331 = local_item.field_improvement_lo;
$high332 = $word330; $low333 = $word331; $exact334 = true;
} catch (ArithmeticException $overflow) { }
if ($exact334) transfer_Row_QueueItem_13_Row_Position_2(call, $source328, $target329, $high332, $low333); else transfer_Row_QueueItem_13_Row_Position_2(call, $source328, $target329, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_improvement_hi, local_item.field_improvement_lo, 14), 14)); }
}
} else {
}
}
} else {
{
{ var $source335 = local_item; var $target336 = local_item.field_pay;
long $high339 = 0, $low340 = 0; boolean $exact341 = false;
try {
long $word337 = HostedPushNumbers.zeroWideHigh(local_item.field_qty_hi);
long $word338 = local_item.field_qty_lo;
$high339 = $word337; $low340 = $word338; $exact341 = true;
} catch (ArithmeticException $overflow) { }
if ($exact341) transfer_Row_QueueItem_11_Row_Position_2(call, $source335, $target336, $high339, $low340); else transfer_Row_QueueItem_11_Row_Position_2(call, $source335, $target336, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_qty_hi, local_item.field_qty_lo, 14), 14)); }
{ var $source342 = local_item; var $target343 = parameter_market;
long $high346 = 0, $low347 = 0; boolean $exact348 = false;
try {
long $word344 = HostedPushNumbers.zeroWideHigh(local_item.field_claim_hi);
long $word345 = local_item.field_claim_lo;
$high346 = $word344; $low347 = $word345; $exact348 = true;
} catch (ArithmeticException $overflow) { }
if ($exact348) transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source342, $target343, $high346, $low347); else transfer_Row_QueueItem_12_Row_MarketAccount_1(call, $source342, $target343, HostedPushNumbers.zero(HostedPushNumbers.decimal(local_item.field_claim_hi, local_item.field_claim_lo, 14), 14)); }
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
for (Row_BookQueue parameter_$sppFilter_3494 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_3494.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_3494); } return filtered; }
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
private static void transfer_Row_Position_2_Row_MarketAccount_1(HostedPushInvocation call, Row_Position source, Row_MarketAccount target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_Position_2_Row_MarketAccount_1(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_balance_hi, source.field_balance_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_cash_hi, target.field_cash_lo), decimal, 32, 14, false);
source.write_field_balance(call, nextDebit);
target.write_field_cash(call, nextCredit);
}
private static void transfer_Row_QueueItem_11_Row_QueueItem_12(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word20 = source.field_qty_lo - low;
long $word21 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word20, 32);
long $word22 = target.field_claim_lo + low;
long $word23 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word22), $word22, 32);
source.write_field_qty(call, $word21, $word20);
target.write_field_claim(call, $word23, $word22);
}
}
private static void transfer_Row_QueueItem_11_Row_QueueItem_12(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_11_Row_QueueItem_12(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_qty_hi, source.field_qty_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_claim_hi, target.field_claim_lo), decimal, 32, 14, false);
source.write_field_qty(call, nextDebit);
target.write_field_claim(call, nextCredit);
}
private static List<Row_BookQueue> filter_30(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 10), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4435 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4435.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4435); } return filtered; }
private static Row_BookQueue lookup_29(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return null;
if (ordered.hasOrderLookup()) return ordered.orderLookup(HostedPushNumbers.requiredWord(parameter_request.field_price), 10, false);
return first(filter_30(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static void transfer_Row_Position_2_Row_QueueItem_11(HostedPushInvocation call, Row_Position source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word33 = source.field_balance_lo - low;
long $word34 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_balance_hi), source.field_balance_lo, high, low), $word33, 32);
long $word35 = target.field_qty_lo + low;
long $word36 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word35), $word35, 32);
source.write_field_balance(call, $word34, $word33);
target.write_field_qty(call, $word36, $word35);
}
}
private static void transfer_Row_Position_2_Row_QueueItem_11(HostedPushInvocation call, Row_Position source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_Position_2_Row_QueueItem_11(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_balance_hi, source.field_balance_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_qty_hi, target.field_qty_lo), decimal, 32, 14, false);
source.write_field_balance(call, nextDebit);
target.write_field_qty(call, nextCredit);
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_12(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word44 = source.field_cash_lo - low;
long $word45 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word44, 32);
long $word46 = target.field_claim_lo + low;
long $word47 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_claim_hi), target.field_claim_lo, high, $word46), $word46, 32);
source.write_field_cash(call, $word45, $word44);
target.write_field_claim(call, $word47, $word46);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_12(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_MarketAccount_1_Row_QueueItem_12(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_cash_hi, source.field_cash_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_claim_hi, target.field_claim_lo), decimal, 32, 14, false);
source.write_field_cash(call, nextDebit);
target.write_field_claim(call, nextCredit);
}
private static List<Row_BookQueue> filter_63(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, long local_budgetLeft_hi, long local_budgetLeft_lo, BigDecimal local_avail, long local_avail_hi, long local_avail_lo) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("<=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_6973 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_6973.field_price) <= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_6973); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_62(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, long local_budgetLeft_hi, long local_budgetLeft_lo, BigDecimal local_avail, long local_avail_hi, long local_avail_lo) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.isEmpty()) return java.util.Collections.emptyIterator();
var cursor = ordered.orderIterator("<=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, false);
return cursor == null ? filter_63(call, HostedPushRow.elements(parameter_market.field_asks), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, local_avail, local_avail_hi, local_avail_lo).iterator() : cursor; }
private static List<Row_BookQueue> filter_71(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, long local_budgetLeft_hi, long local_budgetLeft_lo, BigDecimal local_avail, long local_avail_hi, long local_avail_lo) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_incoming.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7549 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7549.field_price) >= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_7549); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_70(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, long local_budgetLeft_hi, long local_budgetLeft_lo, BigDecimal local_avail, long local_avail_hi, long local_avail_lo) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return java.util.Collections.emptyIterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_incoming.field_price), 10, true);
return cursor == null ? filter_71(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_budgetLeft_hi, local_budgetLeft_lo, local_avail, local_avail_hi, local_avail_lo).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_12_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word86 = source.field_claim_lo - low;
long $word87 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word86, 32);
long $word88 = target.field_qty_lo + low;
long $word89 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word88), $word88, 32);
source.write_field_claim(call, $word87, $word86);
target.write_field_qty(call, $word89, $word88);
}
}
private static void transfer_Row_QueueItem_12_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_12_Row_QueueItem_11(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_claim_hi, source.field_claim_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_qty_hi, target.field_qty_lo), decimal, 32, 14, false);
source.write_field_claim(call, nextDebit);
target.write_field_qty(call, nextCredit);
}
private static void transfer_Row_MarketAccount_1_Row_Position_2(HostedPushInvocation call, Row_MarketAccount source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word95 = source.field_cash_lo - low;
long $word96 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word95, 32);
long $word97 = target.field_balance_lo + low;
long $word98 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word97), $word97, 32);
source.write_field_cash(call, $word96, $word95);
target.write_field_balance(call, $word98, $word97);
}
}
private static void transfer_Row_MarketAccount_1_Row_Position_2(HostedPushInvocation call, Row_MarketAccount source, Row_Position target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_MarketAccount_1_Row_Position_2(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_cash_hi, source.field_cash_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_balance_hi, target.field_balance_lo), decimal, 32, 14, false);
source.write_field_cash(call, nextDebit);
target.write_field_balance(call, nextCredit);
}
private static void transfer_Row_QueueItem_11_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word109 = source.field_qty_lo - low;
long $word110 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word109, 32);
long $word111 = target.field_balance_lo + low;
long $word112 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word111), $word111, 32);
source.write_field_qty(call, $word110, $word109);
target.write_field_balance(call, $word112, $word111);
}
}
private static void transfer_Row_QueueItem_11_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_11_Row_Position_2(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_qty_hi, source.field_qty_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_balance_hi, target.field_balance_lo), decimal, 32, 14, false);
source.write_field_qty(call, nextDebit);
target.write_field_balance(call, nextCredit);
}
private static void transfer_Row_QueueItem_12_Row_MarketAccount_1(HostedPushInvocation call, Row_QueueItem source, Row_MarketAccount target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word118 = source.field_claim_lo - low;
long $word119 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word118, 32);
long $word120 = target.field_cash_lo + low;
long $word121 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_cash_hi), target.field_cash_lo, high, $word120), $word120, 32);
source.write_field_claim(call, $word119, $word118);
target.write_field_cash(call, $word121, $word120);
}
}
private static void transfer_Row_QueueItem_12_Row_MarketAccount_1(HostedPushInvocation call, Row_QueueItem source, Row_MarketAccount target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_12_Row_MarketAccount_1(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_claim_hi, source.field_claim_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_cash_hi, target.field_cash_lo), decimal, 32, 14, false);
source.write_field_claim(call, nextDebit);
target.write_field_cash(call, nextCredit);
}
private static List<Row_BookQueue> filter_130(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 10), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_9148 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_9148.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_9148); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_129(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.isEmpty()) return java.util.Collections.emptyIterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.requiredWord(local_al.field_price), 10, true);
return cursor == null ? filter_130(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget).reversed().iterator() : cursor; }
private static void transfer_Row_QueueItem_11_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0 && source != target) {
long $word161 = source.field_qty_lo - low;
long $word162 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_qty_hi), source.field_qty_lo, high, low), $word161, 32);
long $word163 = target.field_qty_lo + low;
long $word164 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_qty_hi), target.field_qty_lo, high, $word163), $word163, 32);
source.write_field_qty(call, $word162, $word161);
target.write_field_qty(call, $word164, $word163);
}
}
private static void transfer_Row_QueueItem_11_Row_QueueItem_11(HostedPushInvocation call, Row_QueueItem source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0 || source == target) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_11_Row_QueueItem_11(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_qty_hi, source.field_qty_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_qty_hi, target.field_qty_lo), decimal, 32, 14, false);
source.write_field_qty(call, nextDebit);
target.write_field_qty(call, nextCredit);
}
private static void transfer_Row_QueueItem_12_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word170 = source.field_claim_lo - low;
long $word171 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_claim_hi), source.field_claim_lo, high, low), $word170, 32);
long $word172 = target.field_balance_lo + low;
long $word173 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word172), $word172, 32);
source.write_field_claim(call, $word171, $word170);
target.write_field_balance(call, $word173, $word172);
}
}
private static void transfer_Row_QueueItem_12_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_12_Row_Position_2(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_claim_hi, source.field_claim_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_balance_hi, target.field_balance_lo), decimal, 32, 14, false);
source.write_field_claim(call, nextDebit);
target.write_field_balance(call, nextCredit);
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_13(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word210 = source.field_cash_lo - low;
long $word211 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_cash_hi), source.field_cash_lo, high, low), $word210, 32);
long $word212 = target.field_improvement_lo + low;
long $word213 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_improvement_hi), target.field_improvement_lo, high, $word212), $word212, 32);
source.write_field_cash(call, $word211, $word210);
target.write_field_improvement(call, $word213, $word212);
}
}
private static void transfer_Row_MarketAccount_1_Row_QueueItem_13(HostedPushInvocation call, Row_MarketAccount source, Row_QueueItem target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_MarketAccount_1_Row_QueueItem_13(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_cash_hi, source.field_cash_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_improvement_hi, target.field_improvement_lo), decimal, 32, 14, false);
source.write_field_cash(call, nextDebit);
target.write_field_improvement(call, nextCredit);
}
private static void transfer_Row_QueueItem_13_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, long high, long low) {
if (HostedPushNumbers.transferSign(high, low) != 0) {
long $word227 = source.field_improvement_lo - low;
long $word228 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.subtractHigh(HostedPushNumbers.zeroWideHigh(source.field_improvement_hi), source.field_improvement_lo, high, low), $word227, 32);
long $word229 = target.field_balance_lo + low;
long $word230 = HostedPushNumbers.checkWideHigh(HostedPushNumbers.addHigh(HostedPushNumbers.zeroWideHigh(target.field_balance_hi), target.field_balance_lo, high, $word229), $word229, 32);
source.write_field_improvement(call, $word228, $word227);
target.write_field_balance(call, $word230, $word229);
}
}
private static void transfer_Row_QueueItem_13_Row_Position_2(HostedPushInvocation call, Row_QueueItem source, Row_Position target, BigDecimal decimal) {
if (HostedPushNumbers.transferSign(decimal) == 0) return;
var amount = HostedPushNumbers.transferWideAmount(decimal, 14);
if (amount != null) {
transfer_Row_QueueItem_13_Row_Position_2(call, source, target, amount.high(), amount.low()); return; }
var nextDebit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(source.field_improvement_hi, source.field_improvement_lo), decimal, 32, 14, true);
var nextCredit = HostedPushNumbers.moveBeyondWide(HostedPushNumbers.wideWords(target.field_balance_hi, target.field_balance_lo), decimal, 32, 14, false);
source.write_field_improvement(call, nextDebit);
target.write_field_balance(call, nextCredit);
}
private static List<Row_BookQueue> filter_307(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5385 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5385.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5385); } return filtered; }
private static List<Row_QueueItem> filter_308(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5535 : values) { if (Objects.equals(parameter_$sppFilter_5535.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5535); } return filtered; }

}
