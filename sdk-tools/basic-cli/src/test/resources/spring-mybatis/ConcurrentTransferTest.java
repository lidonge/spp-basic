package example.client.ledger;

import java.math.BigDecimal;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import example.client.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class ConcurrentTransferTest {
    @Autowired TransferService ledger;
    @Autowired JdbcTemplate db;

    @Test
    void oppositeTransfersConserveFunds() throws Exception {
        db.update("INSERT INTO \"ACCOUNTS\" (\"ACCOUNTID\", \"BALANCE\") VALUES (?, ?), (?, ?)", "A", 500, "B", 500);
        var start = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> forward = workers.submit(() -> transferRepeatedly(start, "A", "B"));
            Future<?> reverse = workers.submit(() -> transferRepeatedly(start, "B", "A"));
            forward.get(30, TimeUnit.SECONDS);
            reverse.get(30, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
        assertEquals(new BigDecimal("1000.00"),
                db.queryForObject("SELECT SUM(\"BALANCE\") FROM \"ACCOUNTS\"", BigDecimal.class));
        assertEquals(new BigDecimal("500.00"), balance("A"));
        assertEquals(new BigDecimal("500.00"), balance("B"));

        var rejected = assertThrows(BusinessException.class, () -> ledger.transfer(source("A"), destination("A"), transferOrder()));
        assertEquals("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position", rejected.getMessage());
        assertEquals(new BigDecimal("500.00"), balance("A"));
    }

    private Void transferRepeatedly(CyclicBarrier start, String debit, String credit) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        for (int i = 0; i < 500; i++) ledger.transfer(source(debit), destination(credit), transferOrder());
        return null;
    }

    private BigDecimal balance(String key) {
        return db.queryForObject("SELECT \"BALANCE\" FROM \"ACCOUNTS\" WHERE \"ACCOUNTID\" = ?", BigDecimal.class, key);
    }

    private static SourceAccount source(String key) {
        var account = new SourceAccount();
        account.setAccountId(key);
        return account;
    }

    private static DestinationAccount destination(String key) {
        var account = new DestinationAccount();
        account.setAccountId(key);
        return account;
    }

    private static TransferOrder transferOrder() {
        var order = new TransferOrder();
        order.setAmount(BigDecimal.ONE);
        return order;
    }
}
