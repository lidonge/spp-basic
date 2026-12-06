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
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_quantity); field_quantity = value; }
private String field_tif;
private String field_orderType;
private Boolean field_defaultMarketPrice;
private long field_budget = HostedPushNumbers.ABSENT;
private void write_field_budget(HostedPushInvocation call, long value) { if (field_budget == value) { call.touchRow(this); return; } call.beforeWord(this, 8, field_budget); field_budget = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_price, 8);
case 4: return HostedPushNumbers.decimal(field_quantity, 6);
case 5: return field_tif;
case 6: return field_orderType;
case 7: return field_defaultMarketPrice;
case 8: return HostedPushNumbers.decimal(field_budget, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_tif = (String) value; return;
case 6: field_orderType = (String) value; return;
case 7: field_defaultMarketPrice = (Boolean) value; return;
case 8: field_budget = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
case 4: field_quantity = value; return;
case 8: field_budget = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 18;
case 4: return 18;
case 8: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 3: return 8;
case 4: return 6;
case 8: return 6;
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
private long field_balance = HostedPushNumbers.ABSENT;
private void write_field_balance(HostedPushInvocation call, long value) { if (field_balance == value) { call.touchRow(this); return; } call.beforeWord(this, 2, field_balance); field_balance = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_account;
case 1: return field_trader;
case 2: return HostedPushNumbers.decimal(field_balance, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_account = (String) value; return;
case 1: field_trader = (String) value; return;
case 2: field_balance = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_balance = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 6;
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
private long field_cash = HostedPushNumbers.ABSENT;
private void write_field_cash(HostedPushInvocation call, long value) { if (field_cash == value) { call.touchRow(this); return; } call.beforeWord(this, 1, field_cash); field_cash = value; }
private Row_Position field_baseFee;
private Row_Position field_quoteFee;
private Array<Row_BookQueue> field_bids;
private Array<Row_BookQueue> field_asks;
private Array<Row_QueueItem> field_fresh;
public Object field(int slot) { switch (slot) {
case 0: return field_symbol;
case 1: return HostedPushNumbers.decimal(field_cash, 6);
case 2: return field_baseFee;
case 3: return field_quoteFee;
case 4: return field_bids;
case 5: return field_asks;
case 6: return field_fresh;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_symbol = (String) value; return;
case 1: field_cash = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 2: field_baseFee = (Row_Position) value; return;
case 3: field_quoteFee = (Row_Position) value; return;
case 4: field_bids = (Array<Row_BookQueue>) value; return;
case 5: field_asks = (Array<Row_BookQueue>) value; return;
case 6: field_fresh = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 1: field_cash = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 6;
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
case 0: return HostedPushNumbers.decimal(field_price, 8);
case 1: return field_items;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 1: field_items = (Array<Row_QueueItem>) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 0: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 0: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 0: return 8;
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
private long field_budget = HostedPushNumbers.ABSENT;
private void write_field_budget(HostedPushInvocation call, long value) { if (field_budget == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_budget); field_budget = value; }
private String field_side;
private String field_tif;
private long field_makerRate = HostedPushNumbers.ABSENT;
private void write_field_makerRate(HostedPushInvocation call, long value) { if (field_makerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 7, field_makerRate); field_makerRate = value; }
private long field_takerRate = HostedPushNumbers.ABSENT;
private void write_field_takerRate(HostedPushInvocation call, long value) { if (field_takerRate == value) { call.touchRow(this); return; } call.beforeWord(this, 8, field_takerRate); field_takerRate = value; }
private Row_Position field_pay;
private Row_Position field_receive;
private long field_qty = HostedPushNumbers.ABSENT;
private void write_field_qty(HostedPushInvocation call, long value) { if (field_qty == value) { call.touchRow(this); return; } call.beforeWord(this, 11, field_qty); field_qty = value; }
private long field_claim = HostedPushNumbers.ABSENT;
private void write_field_claim(HostedPushInvocation call, long value) { if (field_claim == value) { call.touchRow(this); return; } call.beforeWord(this, 12, field_claim); field_claim = value; }
private long field_improvement = HostedPushNumbers.ABSENT;
private void write_field_improvement(HostedPushInvocation call, long value) { if (field_improvement == value) { call.touchRow(this); return; } call.beforeWord(this, 13, field_improvement); field_improvement = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return field_acceptNo;
case 2: return field_acceptTs;
case 3: return HostedPushNumbers.decimal(field_price, 8);
case 4: return HostedPushNumbers.decimal(field_budget, 6);
case 5: return field_side;
case 6: return field_tif;
case 7: return HostedPushNumbers.decimal(field_makerRate, 6);
case 8: return HostedPushNumbers.decimal(field_takerRate, 6);
case 9: return field_pay;
case 10: return field_receive;
case 11: return HostedPushNumbers.decimal(field_qty, 6);
case 12: return HostedPushNumbers.decimal(field_claim, 6);
case 13: return HostedPushNumbers.decimal(field_improvement, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_acceptNo = HostedPushNumbers.longValue(value); return;
case 2: field_acceptTs = HostedPushNumbers.longValue(value); return;
case 3: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_budget = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_side = (String) value; return;
case 6: field_tif = (String) value; return;
case 7: field_makerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 8: field_takerRate = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 100000000L, RoundingMode.UNNECESSARY); return;
case 9: field_pay = (Row_Position) value; return;
case 10: field_receive = (Row_Position) value; return;
case 11: field_qty = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 12: field_claim = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 13: field_improvement = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 3: field_price = value; return;
case 4: field_budget = value; return;
case 7: field_makerRate = value; return;
case 8: field_takerRate = value; return;
case 11: field_qty = value; return;
case 12: field_claim = value; return;
case 13: field_improvement = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 3: return 18;
case 4: return 18;
case 7: return 8;
case 8: return 8;
case 11: return 18;
case 12: return 18;
case 13: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 3: return 8;
case 4: return 6;
case 7: return 6;
case 8: return 6;
case 11: return 6;
case 12: return 6;
case 13: return 6;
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
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 3, field_quantity); field_quantity = value; }
private long field_buyerFee = HostedPushNumbers.ABSENT;
private void write_field_buyerFee(HostedPushInvocation call, long value) { if (field_buyerFee == value) { call.touchRow(this); return; } call.beforeWord(this, 4, field_buyerFee); field_buyerFee = value; }
private long field_sellerFee = HostedPushNumbers.ABSENT;
private void write_field_sellerFee(HostedPushInvocation call, long value) { if (field_sellerFee == value) { call.touchRow(this); return; } call.beforeWord(this, 5, field_sellerFee); field_sellerFee = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_bidId;
case 1: return field_askId;
case 2: return HostedPushNumbers.decimal(field_price, 8);
case 3: return HostedPushNumbers.decimal(field_quantity, 6);
case 4: return HostedPushNumbers.decimal(field_buyerFee, 6);
case 5: return HostedPushNumbers.decimal(field_sellerFee, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_bidId = (String) value; return;
case 1: field_askId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 4: field_buyerFee = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 5: field_sellerFee = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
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
case 2: return 8;
case 3: return 6;
case 4: return 6;
case 5: return 6;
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
private long field_quantity = HostedPushNumbers.ABSENT;
private void write_field_quantity(HostedPushInvocation call, long value) { if (field_quantity == value) { call.touchRow(this); return; } call.beforeWord(this, 1, field_quantity); field_quantity = value; }
public Object field(int slot) { switch (slot) {
case 0: return field_orderId;
case 1: return HostedPushNumbers.decimal(field_quantity, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_orderId = (String) value; return;
case 1: field_quantity = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 1: field_quantity = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 1: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 1: return 6;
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
case 5: return HostedPushNumbers.decimal(field_priceTick, 8);
case 6: return HostedPushNumbers.decimal(field_quantityTick, 6);
case 7: return HostedPushNumbers.decimal(field_minOrder, 6);
case 8: return HostedPushNumbers.decimal(field_maxOrder, 6);
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_baseScale = HostedPushNumbers.intValue(value); return;
case 1: field_quoteScale = HostedPushNumbers.intValue(value); return;
case 2: field_available = (Boolean) value; return;
case 3: field_limitEnabled = (Boolean) value; return;
case 4: field_marketEnabled = (Boolean) value; return;
case 5: field_priceTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 6: field_quantityTick = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 7: field_minOrder = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 8: field_maxOrder = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 6, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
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
case 5: return 8;
case 6: return 6;
case 7: return 6;
case 8: return 6;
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
case 2: return HostedPushNumbers.decimal(field_price, 8);
case 3: return field_side;
default: throw new IllegalArgumentException(); } }
@SuppressWarnings("unchecked") public void restoreField(int slot, Object value) { switch (slot) {
case 0: field_trader = (String) value; return;
case 1: field_orderId = (String) value; return;
case 2: field_price = HostedPushNumbers.word(HostedPushNumbers.decimal(value), 8, 1000000000000000000L, RoundingMode.UNNECESSARY); return;
case 3: field_side = (String) value; return;
default: throw new IllegalArgumentException(); } }
public void restoreWord(int slot, long value) { switch (slot) {
case 2: field_price = value; return;
default: throw new IllegalArgumentException(); } }
public int precision(int slot) { switch (slot) {
case 2: return 18;
default: return 0; } }
public int scale(int slot) { switch (slot) {
case 2: return 8;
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
Row_Position parameter_pay = (Row_Position) call.keyed("pay.account");
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_Position parameter_settlement_receive = (Row_Position) call.keyed("settlement.receive.account");
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
parameter_rates.write_field_makerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.makerRate")), 6, 100000000L, RoundingMode.DOWN));
parameter_rates.write_field_takerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.takerRate")), 6, 100000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptNo")).longValueExact()));
call.writeField(parameter_request, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptTs")).longValueExact()));
parameter_request.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.budget")), 6, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 0, call.input("request.orderId"));
parameter_request.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.price")), 8, 1000000000000000000L, RoundingMode.DOWN));
parameter_request.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.quantity")), 6, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 5, call.input("request.tif"));
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market, null};
}
if ("recordSell".equals(service)) {
Row_OrderRequest parameter_request = call.create(new Row_OrderRequest());
Row_TraderContract parameter_rates = call.create(new Row_TraderContract());
Row_Position parameter_pay = (Row_Position) call.keyed("pay.account");
Row_Settlement parameter_settlement = call.create(new Row_Settlement());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_Position parameter_settlement_receive = (Row_Position) call.keyed("settlement.receive.account");
call.writeField(parameter_settlement, 0, parameter_settlement_receive);
parameter_rates.write_field_makerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.makerRate")), 6, 100000000L, RoundingMode.DOWN));
parameter_rates.write_field_takerRate(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("rates.takerRate")), 6, 100000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptNo")).longValueExact()));
call.writeField(parameter_request, 2, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("request.acceptTs")).longValueExact()));
parameter_request.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.budget")), 6, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 0, call.input("request.orderId"));
parameter_request.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.price")), 8, 1000000000000000000L, RoundingMode.DOWN));
parameter_request.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("request.quantity")), 6, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_request, 5, call.input("request.tif"));
return new Object[] {parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market, null};
}
if ("reconcile".equals(service)) {
Row_Market parameter_config = call.create(new Row_Market());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_MatchReport parameter_report = call.create(new Row_MatchReport());
call.writeField(parameter_config, 0, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.baseScale")).intValueExact()));
parameter_config.write_field_quantityTick(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("config.quantityTick")), 6, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_config, 1, BigDecimal.valueOf(HostedPushNumbers.decimal(call.input("config.quoteScale")).intValueExact()));
return new Object[] {parameter_config, parameter_market, parameter_report};
}
if ("cancelOrder".equals(service)) {
Row_CancelRequest parameter_cancellation = call.create(new Row_CancelRequest());
Row_MarketAccount parameter_market = (Row_MarketAccount) call.keyed("market.symbol");
Row_CancelTicket parameter_ticket = call.create(new Row_CancelTicket());
call.writeField(parameter_cancellation, 1, call.input("cancellation.orderId"));
parameter_cancellation.write_field_price(call, HostedPushNumbers.word(HostedPushNumbers.decimal(call.input("cancellation.price")), 8, 1000000000000000000L, RoundingMode.DOWN));
call.writeField(parameter_cancellation, 3, call.input("cancellation.side"));
call.writeField(parameter_cancellation, 0, call.input("cancellation.trader"));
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
call.append(parameter_market, 4, local_level, HostedPushNumbers.decimal(local_level.field_price, 8), true, true);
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
local_item.write_field_budget(call, HostedPushNumbers.fitWord(parameter_request.field_budget, 1000000000000000000L));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_acceptNo), false, true);
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source2 = parameter_pay; var $target3 = parameter_market; var $amount4 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(parameter_request.field_quantity), 6, HostedPushNumbers.requiredWord(parameter_request.field_price), 8, 6);
if (HostedPushNumbers.transferSign($amount4) != 0) {
var $debit5 = HostedPushNumbers.moveWord($source2.field_balance, $amount4, 6, 1000000000000000000L, true);
var $credit6 = HostedPushNumbers.moveWord($target3.field_cash, $amount4, 6, 1000000000000000000L, false);
call.beforeTransfer($source2, 2, $source2.field_balance, $target3, 1, $target3.field_cash);
$source2.field_balance = $debit5;
$target3.field_cash = $credit6;
} }
{ var $source7 = local_item; var $target8 = local_item; var $amount9 = HostedPushNumbers.requiredWord(parameter_request.field_quantity);
if (HostedPushNumbers.transferSign($amount9) != 0) {
var $debit10 = HostedPushNumbers.moveWord($source7.field_qty, $amount9, 6, 1000000000000000000L, true);
var $credit11 = HostedPushNumbers.moveWord($target8.field_claim, $amount9, 6, 1000000000000000000L, false);
call.beforeTransfer($source7, 11, $source7.field_qty, $target8, 12, $target8.field_claim);
$source7.field_qty = $debit10;
$target8.field_claim = $credit11;
} }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_recordSell(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
Row_BookQueue local_level = lookup_12(call, parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market);
if (Objects.equals(local_level, null)) {
{
local_level = call.create(new Row_BookQueue());
local_level.write_field_price(call, HostedPushNumbers.fitWord(parameter_request.field_price, 1000000000000000000L));
call.append(parameter_market, 5, local_level, HostedPushNumbers.decimal(local_level.field_price, 8), true, true);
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
local_item.write_field_budget(call, HostedPushNumbers.fitWord(parameter_request.field_budget, 1000000000000000000L));
call.writeField(local_item, 9, parameter_pay);
call.writeField(local_item, 10, parameter_settlement.field_receive);
local_item.write_field_makerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_makerRate, 100000000L));
local_item.write_field_takerRate(call, HostedPushNumbers.fitWord(parameter_rates.field_takerRate, 100000000L));
call.append(local_level, 1, local_item, HostedPushNumbers.decimal(local_item.field_acceptNo), false, true);
call.append(parameter_market, 6, local_item, null, false, true);
{ var $source14 = parameter_pay; var $target15 = local_item; var $amount16 = HostedPushNumbers.requiredWord(parameter_request.field_quantity);
if (HostedPushNumbers.transferSign($amount16) != 0) {
var $debit17 = HostedPushNumbers.moveWord($source14.field_balance, $amount16, 6, 1000000000000000000L, true);
var $credit18 = HostedPushNumbers.moveWord($target15.field_qty, $amount16, 6, 1000000000000000000L, false);
call.beforeTransfer($source14, 2, $source14.field_balance, $target15, 11, $target15.field_qty);
$source14.field_balance = $debit17;
$target15.field_qty = $credit18;
} }
{ var $source19 = parameter_market; var $target20 = local_item; var $amount21 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(parameter_request.field_quantity), 6, HostedPushNumbers.requiredWord(parameter_request.field_price), 8, 6);
if (HostedPushNumbers.transferSign($amount21) != 0) {
var $debit22 = HostedPushNumbers.moveWord($source19.field_cash, $amount21, 6, 1000000000000000000L, true);
var $credit23 = HostedPushNumbers.moveWord($target20.field_claim, $amount21, 6, 1000000000000000000L, false);
call.beforeTransfer($source19, 1, $source19.field_cash, $target20, 12, $target20.field_claim);
$source19.field_cash = $debit22;
$target20.field_claim = $credit23;
} }
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_reconcile(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report) {
{ var $elements24 = List.<Row_Fill>of();
call.clear(parameter_report, 0);
for (var item : $elements24) { call.append(parameter_report, 0, item, null, false, false); }
}
{ var $elements25 = List.<Row_Remainder>of();
call.clear(parameter_report, 1);
for (var item : $elements25) { call.append(parameter_report, 1, item, null, false, false); }
}
{ var $elements26 = List.<Row_Remainder>of();
call.clear(parameter_report, 2);
for (var item : $elements26) { call.append(parameter_report, 2, item, null, false, false); }
}
for (Row_QueueItem local_incoming : HostedPushRow.elements(parameter_market.field_fresh)) {
{
if (((Objects.equals(local_incoming.field_tif, "FOK")) || (Objects.equals(local_incoming.field_tif, "FOK_BUDGET")))) {
{
boolean local_useBudget = Objects.equals(local_incoming.field_tif, "FOK_BUDGET");
BigDecimal local_budgetLeft = HostedPushNumbers.decimal(HostedPushNumbers.decimal(local_incoming.field_budget, 6));
BigDecimal local_avail = HostedPushNumbers.decimal($decimal0);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
for (var $cursor29 = iterate_27(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor29.hasNext();) {
var local_al = $cursor29.next();
{
for (Row_QueueItem local_ask : HostedPushRow.elements(local_al.field_items)) {
{
BigDecimal local_availableQty = HostedPushNumbers.decimal(HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty, 6), 6));
if (local_useBudget) {
{
local_availableQty = HostedPushNumbers.decimal((local_availableQty).min(((local_budgetLeft).divide(((HostedPushNumbers.decimal(local_al.field_price, 8)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))));
local_budgetLeft = HostedPushNumbers.decimal((local_budgetLeft).subtract((local_availableQty).multiply(HostedPushNumbers.decimal(local_al.field_price, 8))));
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
for (var $cursor32 = iterate_30(call, parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail); $cursor32.hasNext();) {
var local_bl = $cursor32.next();
{
for (Row_QueueItem local_bid : HostedPushRow.elements(local_bl.field_items)) {
{
BigDecimal local_availableQty = HostedPushNumbers.decimal((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty, 6), 6)).negate());
if (local_useBudget) {
{
local_availableQty = HostedPushNumbers.decimal((local_availableQty).min(((local_budgetLeft).divide(((HostedPushNumbers.decimal(local_bl.field_price, 8)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))));
local_budgetLeft = HostedPushNumbers.decimal((local_budgetLeft).subtract((local_availableQty).multiply(HostedPushNumbers.decimal(local_bl.field_price, 8))));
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
long local_need = HostedPushNumbers.fitWord(HostedPushNumbers.absWord(HostedPushNumbers.zeroWord(local_incoming.field_qty)), 1000000000000000000L);
if (((local_avail).compareTo(HostedPushNumbers.decimal(local_need, 6)) < 0)) {
{
Row_Remainder local_killed = call.create(new Row_Remainder());
call.writeField(local_killed, 0, local_incoming.field_orderId);
local_killed.write_field_quantity(call, HostedPushNumbers.fitWord(local_need, 1000000000000000000L));
call.append(parameter_report, 2, local_killed, null, false, false);
if (Objects.equals(local_incoming.field_side, "BUY")) {
{
{ var $source33 = local_incoming; var $target34 = local_incoming; var $amount35 = HostedPushNumbers.requiredWord(local_need);
if (HostedPushNumbers.transferSign($amount35) != 0) {
var $debit36 = HostedPushNumbers.moveWord($source33.field_claim, $amount35, 6, 1000000000000000000L, true);
var $credit37 = HostedPushNumbers.moveWord($target34.field_qty, $amount35, 6, 1000000000000000000L, false);
call.beforeTransfer($source33, 12, $source33.field_claim, $target34, 11, $target34.field_qty);
$source33.field_claim = $debit36;
$target34.field_qty = $credit37;
} }
{ var $source38 = parameter_market; var $target39 = local_incoming.field_pay; var $amount40 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_need), 6, HostedPushNumbers.requiredWord(local_incoming.field_price), 8, 6);
if (HostedPushNumbers.transferSign($amount40) != 0) {
var $debit41 = HostedPushNumbers.moveWord($source38.field_cash, $amount40, 6, 1000000000000000000L, true);
var $credit42 = HostedPushNumbers.moveWord($target39.field_balance, $amount40, 6, 1000000000000000000L, false);
call.beforeTransfer($source38, 1, $source38.field_cash, $target39, 2, $target39.field_balance);
$source38.field_cash = $debit41;
$target39.field_balance = $credit42;
} }
}
} else {
{
{ var $source43 = local_incoming; var $target44 = local_incoming.field_pay; var $amount45 = HostedPushNumbers.requiredWord(local_need);
if (HostedPushNumbers.transferSign($amount45) != 0) {
var $debit46 = HostedPushNumbers.moveWord($source43.field_qty, $amount45, 6, 1000000000000000000L, true);
var $credit47 = HostedPushNumbers.moveWord($target44.field_balance, $amount45, 6, 1000000000000000000L, false);
call.beforeTransfer($source43, 11, $source43.field_qty, $target44, 2, $target44.field_balance);
$source43.field_qty = $debit46;
$target44.field_balance = $credit47;
} }
{ var $source48 = local_incoming; var $target49 = parameter_market; var $amount50 = HostedPushNumbers.zeroWord(local_incoming.field_claim);
if (HostedPushNumbers.transferSign($amount50) != 0) {
var $debit51 = HostedPushNumbers.moveWord($source48.field_claim, $amount50, 6, 1000000000000000000L, true);
var $credit52 = HostedPushNumbers.moveWord($target49.field_cash, $amount50, 6, 1000000000000000000L, false);
call.beforeTransfer($source48, 12, $source48.field_claim, $target49, 1, $target49.field_cash);
$source48.field_claim = $debit51;
$target49.field_cash = $credit52;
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
if ((HostedPushNumbers.zeroWord(local_ask.field_qty) == 0L)) {
{
continue;
}
} else {
}
boolean local_askBudget = ((Objects.equals(local_ask.field_tif, "IOC_BUDGET")) || (Objects.equals(local_ask.field_tif, "FOK_BUDGET")));
for (var $cursor55 = iterate_53(call, parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget); $cursor55.hasNext();) {
var local_bl = $cursor55.next();
{
for (Row_QueueItem local_bid : HostedPushRow.elements(local_bl.field_items)) {
{
if ((HostedPushNumbers.zeroWord(local_ask.field_qty) == 0L)) {
{
break;
}
} else {
}
if ((HostedPushNumbers.zeroWord(local_bid.field_qty) == 0L)) {
{
continue;
}
} else {
}
boolean local_bidFirst = (((HostedPushNumbers.integerWord(local_bid.field_acceptTs) < HostedPushNumbers.integerWord(local_ask.field_acceptTs))) || (((((HostedPushNumbers.integerWord(local_bid.field_acceptTs) == HostedPushNumbers.integerWord(local_ask.field_acceptTs))) && ((HostedPushNumbers.integerWord(local_bid.field_acceptNo) < HostedPushNumbers.integerWord(local_ask.field_acceptNo)))))));
long local_p = HostedPushNumbers.fitWord((local_bidFirst ? local_bl.field_price : local_al.field_price), 1000000000000000000L);
BigDecimal local_q = HostedPushNumbers.decimal(((HostedPushNumbers.zero(HostedPushNumbers.decimal(local_bid.field_qty, 6), 6)).negate()).min(HostedPushNumbers.zero(HostedPushNumbers.decimal(local_ask.field_qty, 6), 6)));
boolean local_bidBudget = ((Objects.equals(local_bid.field_tif, "IOC_BUDGET")) || (Objects.equals(local_bid.field_tif, "FOK_BUDGET")));
if (local_bidBudget) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((HostedPushNumbers.decimal(local_bid.field_budget, 6)).divide(((HostedPushNumbers.decimal(local_p, 8)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))));
}
} else {
}
if (local_askBudget) {
{
local_q = HostedPushNumbers.decimal((local_q).min(((HostedPushNumbers.decimal(local_ask.field_budget, 6)).divide(((HostedPushNumbers.decimal(local_p, 8)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))), ($decimal0).intValueExact(), RoundingMode.DOWN)).multiply(HostedPushNumbers.decimal(parameter_config.field_quantityTick, 6))));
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
BigDecimal local_sellerFee = HostedPushNumbers.decimal((((local_q).multiply(HostedPushNumbers.decimal(local_p, 8))).multiply(((local_bidFirst ? HostedPushNumbers.decimal(local_ask.field_takerRate, 6) : HostedPushNumbers.decimal(local_ask.field_makerRate, 6))))).setScale((HostedPushNumbers.decimal(parameter_config.field_quoteScale)).intValueExact(), RoundingMode.UP));
{ var $source56 = local_ask; var $target57 = local_bid; var $amount58 = local_q;
if (HostedPushNumbers.transferSign($amount58) != 0 && $source56 != $target57) {
var $debit59 = HostedPushNumbers.moveWord($source56.field_qty, $amount58, 6, 1000000000000000000L, true);
var $credit60 = HostedPushNumbers.moveWord($target57.field_qty, $amount58, 6, 1000000000000000000L, false);
call.beforeTransfer($source56, 11, $source56.field_qty, $target57, 11, $target57.field_qty);
$source56.field_qty = $debit59;
$target57.field_qty = $credit60;
} }
{ var $source61 = local_bid; var $target62 = local_bid.field_receive; var $amount63 = (local_q).subtract(local_buyerFee);
if (HostedPushNumbers.transferSign($amount63) != 0) {
var $debit64 = HostedPushNumbers.moveWord($source61.field_claim, $amount63, 6, 1000000000000000000L, true);
var $credit65 = HostedPushNumbers.moveWord($target62.field_balance, $amount63, 6, 1000000000000000000L, false);
call.beforeTransfer($source61, 12, $source61.field_claim, $target62, 2, $target62.field_balance);
$source61.field_claim = $debit64;
$target62.field_balance = $credit65;
} }
{ var $source66 = local_bid; var $target67 = parameter_market.field_baseFee; var $amount68 = local_buyerFee;
if (HostedPushNumbers.transferSign($amount68) != 0) {
var $debit69 = HostedPushNumbers.moveWord($source66.field_claim, $amount68, 6, 1000000000000000000L, true);
var $credit70 = HostedPushNumbers.moveWord($target67.field_balance, $amount68, 6, 1000000000000000000L, false);
call.beforeTransfer($source66, 12, $source66.field_claim, $target67, 2, $target67.field_balance);
$source66.field_claim = $debit69;
$target67.field_balance = $credit70;
} }
BigDecimal local_askNotional = HostedPushNumbers.decimal((local_q).multiply(HostedPushNumbers.decimal(local_al.field_price, 8)));
BigDecimal local_feeFromClaim = HostedPushNumbers.decimal((local_sellerFee).min(local_askNotional));
{ var $source71 = local_ask; var $target72 = local_ask.field_receive; var $amount73 = (local_askNotional).subtract(local_feeFromClaim);
if (HostedPushNumbers.transferSign($amount73) != 0) {
var $debit74 = HostedPushNumbers.moveWord($source71.field_claim, $amount73, 6, 1000000000000000000L, true);
var $credit75 = HostedPushNumbers.moveWord($target72.field_balance, $amount73, 6, 1000000000000000000L, false);
call.beforeTransfer($source71, 12, $source71.field_claim, $target72, 2, $target72.field_balance);
$source71.field_claim = $debit74;
$target72.field_balance = $credit75;
} }
{ var $source76 = local_ask; var $target77 = parameter_market.field_quoteFee; var $amount78 = local_feeFromClaim;
if (HostedPushNumbers.transferSign($amount78) != 0) {
var $debit79 = HostedPushNumbers.moveWord($source76.field_claim, $amount78, 6, 1000000000000000000L, true);
var $credit80 = HostedPushNumbers.moveWord($target77.field_balance, $amount78, 6, 1000000000000000000L, false);
call.beforeTransfer($source76, 12, $source76.field_claim, $target77, 2, $target77.field_balance);
$source76.field_claim = $debit79;
$target77.field_balance = $credit80;
} }
if ((HostedPushNumbers.requiredWord(local_p) < HostedPushNumbers.requiredWord(local_bl.field_price))) {
{
{ var $source81 = parameter_market; var $target82 = local_bid; var $amount83 = (local_q).multiply(((HostedPushNumbers.decimal(local_bl.field_price, 8)).subtract(HostedPushNumbers.decimal(local_p, 8))));
if (HostedPushNumbers.transferSign($amount83) != 0) {
var $debit84 = HostedPushNumbers.moveWord($source81.field_cash, $amount83, 6, 1000000000000000000L, true);
var $credit85 = HostedPushNumbers.moveWord($target82.field_improvement, $amount83, 6, 1000000000000000000L, false);
call.beforeTransfer($source81, 1, $source81.field_cash, $target82, 13, $target82.field_improvement);
$source81.field_cash = $debit84;
$target82.field_improvement = $credit85;
} }
}
} else {
}
if ((((HostedPushNumbers.zeroWord(local_bid.field_qty) == 0L)) && ((HostedPushNumbers.zeroWord(local_bid.field_improvement) > 0L)))) {
{
{ var $source86 = local_bid; var $target87 = local_bid.field_pay; var $amount88 = HostedPushNumbers.zeroWord(local_bid.field_improvement);
if (HostedPushNumbers.transferSign($amount88) != 0) {
var $debit89 = HostedPushNumbers.moveWord($source86.field_improvement, $amount88, 6, 1000000000000000000L, true);
var $credit90 = HostedPushNumbers.moveWord($target87.field_balance, $amount88, 6, 1000000000000000000L, false);
call.beforeTransfer($source86, 13, $source86.field_improvement, $target87, 2, $target87.field_balance);
$source86.field_improvement = $debit89;
$target87.field_balance = $credit90;
} }
}
} else {
}
if ((HostedPushNumbers.requiredWord(local_p) > HostedPushNumbers.requiredWord(local_al.field_price))) {
{
BigDecimal local_feeFromCash = HostedPushNumbers.decimal((local_sellerFee).subtract(local_feeFromClaim));
{ var $source91 = parameter_market; var $target92 = local_ask.field_receive; var $amount93 = ((local_q).multiply(((HostedPushNumbers.decimal(local_p, 8)).subtract(HostedPushNumbers.decimal(local_al.field_price, 8))))).subtract(local_feeFromCash);
if (HostedPushNumbers.transferSign($amount93) != 0) {
var $debit94 = HostedPushNumbers.moveWord($source91.field_cash, $amount93, 6, 1000000000000000000L, true);
var $credit95 = HostedPushNumbers.moveWord($target92.field_balance, $amount93, 6, 1000000000000000000L, false);
call.beforeTransfer($source91, 1, $source91.field_cash, $target92, 2, $target92.field_balance);
$source91.field_cash = $debit94;
$target92.field_balance = $credit95;
} }
if (((local_feeFromCash).compareTo($decimal0) > 0)) {
{
{ var $source96 = parameter_market; var $target97 = parameter_market.field_quoteFee; var $amount98 = local_feeFromCash;
if (HostedPushNumbers.transferSign($amount98) != 0) {
var $debit99 = HostedPushNumbers.moveWord($source96.field_cash, $amount98, 6, 1000000000000000000L, true);
var $credit100 = HostedPushNumbers.moveWord($target97.field_balance, $amount98, 6, 1000000000000000000L, false);
call.beforeTransfer($source96, 1, $source96.field_cash, $target97, 2, $target97.field_balance);
$source96.field_cash = $debit99;
$target97.field_balance = $credit100;
} }
}
} else {
}
}
} else {
}
if (local_bidBudget) {
{
local_bid.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_bid.field_budget, 6)).subtract((local_q).multiply(HostedPushNumbers.decimal(local_p, 8)))), 6, 1000000000000000000L, RoundingMode.DOWN));
}
} else {
}
if (local_askBudget) {
{
local_ask.write_field_budget(call, HostedPushNumbers.word(HostedPushNumbers.decimal((HostedPushNumbers.decimal(local_ask.field_budget, 6)).subtract((local_q).multiply(HostedPushNumbers.decimal(local_p, 8)))), 6, 1000000000000000000L, RoundingMode.DOWN));
}
} else {
}
Row_Fill local_fill = call.create(new Row_Fill());
call.writeField(local_fill, 0, local_bid.field_orderId);
call.writeField(local_fill, 1, local_ask.field_orderId);
local_fill.write_field_price(call, HostedPushNumbers.fitWord(local_p, 1000000000000000000L));
local_fill.write_field_quantity(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_q), 6, 1000000000000000000L, RoundingMode.DOWN));
local_fill.write_field_buyerFee(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_buyerFee), 6, 1000000000000000000L, RoundingMode.DOWN));
local_fill.write_field_sellerFee(call, HostedPushNumbers.word(HostedPushNumbers.decimal(local_sellerFee), 6, 1000000000000000000L, RoundingMode.DOWN));
call.append(parameter_report, 0, local_fill, null, false, false);
}
}
if ((HostedPushNumbers.zeroWord(local_ask.field_qty) == 0L)) {
{
break;
}
} else {
}
}
}
if ((((HostedPushNumbers.zeroWord(local_ask.field_qty) > 0L)) && (!(local_askBudget)))) {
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
if ((((((local_ioc) || (local_fok)))) && ((HostedPushNumbers.zeroWord(local_incoming.field_qty) != 0L)))) {
{
Row_Remainder local_rest = call.create(new Row_Remainder());
call.writeField(local_rest, 0, local_incoming.field_orderId);
local_rest.write_field_quantity(call, HostedPushNumbers.fitWord(HostedPushNumbers.absWord(HostedPushNumbers.zeroWord(local_incoming.field_qty)), 1000000000000000000L));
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
{ var $source101 = local_incoming; var $target102 = local_incoming; var $amount103 = HostedPushNumbers.requiredWord(local_rest.field_quantity);
if (HostedPushNumbers.transferSign($amount103) != 0) {
var $debit104 = HostedPushNumbers.moveWord($source101.field_claim, $amount103, 6, 1000000000000000000L, true);
var $credit105 = HostedPushNumbers.moveWord($target102.field_qty, $amount103, 6, 1000000000000000000L, false);
call.beforeTransfer($source101, 12, $source101.field_claim, $target102, 11, $target102.field_qty);
$source101.field_claim = $debit104;
$target102.field_qty = $credit105;
} }
{ var $source106 = parameter_market; var $target107 = local_incoming.field_pay; var $amount108 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_rest.field_quantity), 6, HostedPushNumbers.requiredWord(local_incoming.field_price), 8, 6);
if (HostedPushNumbers.transferSign($amount108) != 0) {
var $debit109 = HostedPushNumbers.moveWord($source106.field_cash, $amount108, 6, 1000000000000000000L, true);
var $credit110 = HostedPushNumbers.moveWord($target107.field_balance, $amount108, 6, 1000000000000000000L, false);
call.beforeTransfer($source106, 1, $source106.field_cash, $target107, 2, $target107.field_balance);
$source106.field_cash = $debit109;
$target107.field_balance = $credit110;
} }
if ((HostedPushNumbers.zeroWord(local_incoming.field_improvement) > 0L)) {
{
{ var $source111 = local_incoming; var $target112 = local_incoming.field_pay; var $amount113 = HostedPushNumbers.zeroWord(local_incoming.field_improvement);
if (HostedPushNumbers.transferSign($amount113) != 0) {
var $debit114 = HostedPushNumbers.moveWord($source111.field_improvement, $amount113, 6, 1000000000000000000L, true);
var $credit115 = HostedPushNumbers.moveWord($target112.field_balance, $amount113, 6, 1000000000000000000L, false);
call.beforeTransfer($source111, 13, $source111.field_improvement, $target112, 2, $target112.field_balance);
$source111.field_improvement = $debit114;
$target112.field_balance = $credit115;
} }
}
} else {
}
}
} else {
{
{ var $source116 = local_incoming; var $target117 = local_incoming.field_pay; var $amount118 = HostedPushNumbers.requiredWord(local_rest.field_quantity);
if (HostedPushNumbers.transferSign($amount118) != 0) {
var $debit119 = HostedPushNumbers.moveWord($source116.field_qty, $amount118, 6, 1000000000000000000L, true);
var $credit120 = HostedPushNumbers.moveWord($target117.field_balance, $amount118, 6, 1000000000000000000L, false);
call.beforeTransfer($source116, 11, $source116.field_qty, $target117, 2, $target117.field_balance);
$source116.field_qty = $debit119;
$target117.field_balance = $credit120;
} }
{ var $source121 = local_incoming; var $target122 = parameter_market; var $amount123 = HostedPushNumbers.zeroWord(local_incoming.field_claim);
if (HostedPushNumbers.transferSign($amount123) != 0) {
var $debit124 = HostedPushNumbers.moveWord($source121.field_claim, $amount123, 6, 1000000000000000000L, true);
var $credit125 = HostedPushNumbers.moveWord($target122.field_cash, $amount123, 6, 1000000000000000000L, false);
call.beforeTransfer($source121, 12, $source121.field_claim, $target122, 1, $target122.field_cash);
$source121.field_claim = $debit124;
$target122.field_cash = $credit125;
} }
}
}
}
} else {
}
}
}
{ var $elements126 = List.<Row_QueueItem>of();
call.clear(parameter_market, 6);
for (var item : $elements126) { call.append(parameter_market, 6, item, null, false, true); }
}
if (call.fast()) call.retireWritten(); else {
call.beginRetirement();
retire_MarketAccount(call, parameter_market);
}
}
private static void run_cancelOrder(HostedPushInvocation call, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
call.writeField(parameter_ticket, 0, null);
Row_BookQueue local_level = first(filter_127(call, ((Objects.equals(parameter_cancellation.field_side, "BUY") ? HostedPushRow.elements(parameter_market.field_bids) : HostedPushRow.elements(parameter_market.field_asks))), parameter_cancellation, parameter_market, parameter_ticket));
if (!Objects.equals(local_level, null)) {
{
Row_QueueItem local_item = first(filter_128(call, HostedPushRow.elements(local_level.field_items), parameter_cancellation, parameter_market, parameter_ticket, local_level));
if (((!Objects.equals(local_item, null)) && (Objects.equals(local_item.field_pay.field_trader, parameter_cancellation.field_trader)))) {
{
if (Objects.equals(local_item.field_side, "BUY")) {
{
long local_remaining = HostedPushNumbers.fitWord((-HostedPushNumbers.zeroWord(local_item.field_qty)), 1000000000000000000L);
{ var $source129 = local_item; var $target130 = local_item; var $amount131 = HostedPushNumbers.requiredWord(local_remaining);
if (HostedPushNumbers.transferSign($amount131) != 0) {
var $debit132 = HostedPushNumbers.moveWord($source129.field_claim, $amount131, 6, 1000000000000000000L, true);
var $credit133 = HostedPushNumbers.moveWord($target130.field_qty, $amount131, 6, 1000000000000000000L, false);
call.beforeTransfer($source129, 12, $source129.field_claim, $target130, 11, $target130.field_qty);
$source129.field_claim = $debit132;
$target130.field_qty = $credit133;
} }
{ var $source134 = parameter_market; var $target135 = local_item.field_pay; var $amount136 = HostedPushNumbers.transferProductWord(HostedPushNumbers.requiredWord(local_remaining), 6, HostedPushNumbers.requiredWord(local_level.field_price), 8, 6);
if (HostedPushNumbers.transferSign($amount136) != 0) {
var $debit137 = HostedPushNumbers.moveWord($source134.field_cash, $amount136, 6, 1000000000000000000L, true);
var $credit138 = HostedPushNumbers.moveWord($target135.field_balance, $amount136, 6, 1000000000000000000L, false);
call.beforeTransfer($source134, 1, $source134.field_cash, $target135, 2, $target135.field_balance);
$source134.field_cash = $debit137;
$target135.field_balance = $credit138;
} }
if ((HostedPushNumbers.zeroWord(local_item.field_improvement) > 0L)) {
{
{ var $source139 = local_item; var $target140 = local_item.field_pay; var $amount141 = HostedPushNumbers.zeroWord(local_item.field_improvement);
if (HostedPushNumbers.transferSign($amount141) != 0) {
var $debit142 = HostedPushNumbers.moveWord($source139.field_improvement, $amount141, 6, 1000000000000000000L, true);
var $credit143 = HostedPushNumbers.moveWord($target140.field_balance, $amount141, 6, 1000000000000000000L, false);
call.beforeTransfer($source139, 13, $source139.field_improvement, $target140, 2, $target140.field_balance);
$source139.field_improvement = $debit142;
$target140.field_balance = $credit143;
} }
}
} else {
}
}
} else {
{
{ var $source144 = local_item; var $target145 = local_item.field_pay; var $amount146 = HostedPushNumbers.zeroWord(local_item.field_qty);
if (HostedPushNumbers.transferSign($amount146) != 0) {
var $debit147 = HostedPushNumbers.moveWord($source144.field_qty, $amount146, 6, 1000000000000000000L, true);
var $credit148 = HostedPushNumbers.moveWord($target145.field_balance, $amount146, 6, 1000000000000000000L, false);
call.beforeTransfer($source144, 11, $source144.field_qty, $target145, 2, $target145.field_balance);
$source144.field_qty = $debit147;
$target145.field_balance = $credit148;
} }
{ var $source149 = local_item; var $target150 = parameter_market; var $amount151 = HostedPushNumbers.zeroWord(local_item.field_claim);
if (HostedPushNumbers.transferSign($amount151) != 0) {
var $debit152 = HostedPushNumbers.moveWord($source149.field_claim, $amount151, 6, 1000000000000000000L, true);
var $credit153 = HostedPushNumbers.moveWord($target150.field_cash, $amount151, 6, 1000000000000000000L, false);
call.beforeTransfer($source149, 12, $source149.field_claim, $target150, 1, $target150.field_cash);
$source149.field_claim = $debit152;
$target150.field_cash = $credit153;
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
if (!((((((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) == 0L)) && ((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) == 0L)))) && ((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_improvement) == 0L))))) return false;
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_improvement) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
return true;
}
private static boolean retirable_QueueItem(Row_QueueItem parameter_$sppRetire) {
if (!((((((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) == 0L)) && ((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) == 0L)))) && ((HostedPushNumbers.zeroWord(parameter_$sppRetire.field_improvement) == 0L))))) return false;
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_qty) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_claim) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
if (HostedPushNumbers.zeroWord(parameter_$sppRetire.field_improvement) != 0) throw new CalcRejection("QUANTUM_ARRAY_ELEMENT_NOT_EMPTY");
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
var range = parameter_market.field_bids.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 8), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_3473 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_3473.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_3473); } return filtered; }
private static <E extends HostedPushRow> E first(List<E> values) { return values.isEmpty() ? null : values.getFirst(); }
private static Row_BookQueue lookup_0(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return null;
if (ordered.hasOrderLookup()) { Object key = HostedPushNumbers.decimal(parameter_request.field_price, 8); if (key != null) return ordered.orderLookup(key, false); }
return first(filter_1(call, HostedPushRow.elements(parameter_market.field_bids), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static List<Row_BookQueue> filter_13(HostedPushInvocation call, List<Row_BookQueue> values, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("==", HostedPushNumbers.decimal(parameter_request.field_price, 8), false);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_4414 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_4414.field_price) == HostedPushNumbers.requiredWord(parameter_request.field_price))) filtered.add(parameter_$sppFilter_4414); } return filtered; }
private static Row_BookQueue lookup_12(HostedPushInvocation call, Row_OrderRequest parameter_request, Row_TraderContract parameter_rates, Row_Position parameter_pay, Row_Settlement parameter_settlement, Row_MarketAccount parameter_market) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.elements().isEmpty()) return null;
if (ordered.hasOrderLookup()) { Object key = HostedPushNumbers.decimal(parameter_request.field_price, 8); if (key != null) return ordered.orderLookup(key, false); }
return first(filter_13(call, HostedPushRow.elements(parameter_market.field_asks), parameter_request, parameter_rates, parameter_pay, parameter_settlement, parameter_market)); }
private static List<Row_BookQueue> filter_28(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_asks.range("<=", HostedPushNumbers.decimal(local_incoming.field_price, 8), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_6952 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_6952.field_price) <= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_6952); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_27(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
var ordered = parameter_market.field_asks;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator("<=", HostedPushNumbers.decimal(local_incoming.field_price, 8), false);
return cursor == null ? filter_28(call, HostedPushRow.elements(parameter_market.field_asks), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).iterator() : cursor; }
private static List<Row_BookQueue> filter_31(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_incoming.field_price, 8), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_7528 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_7528.field_price) >= HostedPushNumbers.requiredWord(local_incoming.field_price))) filtered.add(parameter_$sppFilter_7528); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_30(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, Row_QueueItem local_incoming, boolean local_useBudget, BigDecimal local_budgetLeft, BigDecimal local_avail) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.decimal(local_incoming.field_price, 8), true);
return cursor == null ? filter_31(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_incoming, local_useBudget, local_budgetLeft, local_avail).reversed().iterator() : cursor; }
private static List<Row_BookQueue> filter_54(HostedPushInvocation call, List<Row_BookQueue> values, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
if (values.isEmpty()) return values;
var range = parameter_market.field_bids.range(">=", HostedPushNumbers.decimal(local_al.field_price, 8), true);
if (range != null) return range;
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_9127 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_9127.field_price) >= HostedPushNumbers.requiredWord(local_al.field_price))) filtered.add(parameter_$sppFilter_9127); } return filtered; }
private static java.util.Iterator<Row_BookQueue> iterate_53(HostedPushInvocation call, Row_Market parameter_config, Row_MarketAccount parameter_market, Row_MatchReport parameter_report, boolean local_done, Row_BookQueue local_al, Row_QueueItem local_ask, boolean local_askBudget) {
var ordered = parameter_market.field_bids;
if (ordered == null || ordered.elements().isEmpty()) return List.<Row_BookQueue>of().iterator();
var cursor = ordered.orderIterator(">=", HostedPushNumbers.decimal(local_al.field_price, 8), true);
return cursor == null ? filter_54(call, HostedPushRow.elements(parameter_market.field_bids), parameter_config, parameter_market, parameter_report, local_done, local_al, local_ask, local_askBudget).reversed().iterator() : cursor; }
private static List<Row_BookQueue> filter_127(HostedPushInvocation call, List<Row_BookQueue> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket) {
var filtered = new ArrayList<Row_BookQueue>();
for (Row_BookQueue parameter_$sppFilter_5364 : values) { if ((HostedPushNumbers.requiredWord(parameter_$sppFilter_5364.field_price) == HostedPushNumbers.requiredWord(parameter_cancellation.field_price))) filtered.add(parameter_$sppFilter_5364); } return filtered; }
private static List<Row_QueueItem> filter_128(HostedPushInvocation call, List<Row_QueueItem> values, Row_CancelRequest parameter_cancellation, Row_MarketAccount parameter_market, Row_CancelTicket parameter_ticket, Row_BookQueue local_level) {
var filtered = new ArrayList<Row_QueueItem>();
for (Row_QueueItem parameter_$sppFilter_5514 : values) { if (Objects.equals(parameter_$sppFilter_5514.field_orderId, parameter_cancellation.field_orderId)) filtered.add(parameter_$sppFilter_5514); } return filtered; }

}
