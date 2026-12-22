package com.servpp.generated.b;

import com.servpp.generated.a.Pocket;
import com.servpp.generated.a.PocketMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
/**
 * play-xdomain-mismatch v5: the consumer's Kind has no constant for the stored code F. Native rejects the read
 * ("Unexpected value 'F' for enum Kind"); Spring fails the read with the conversion error and returns no role.
 */
class PlayXdomainMissingCodeSpringTest {
    @Autowired PocketMapper pockets;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ShowPayerService show;

    @Test void aCodeTheConsumerEnumLacksFailsTheRead() {
        var pocket = new Pocket();
        pocket.setAccount("P");
        pocket.setKind(com.servpp.generated.a.Kind.FRAGILE);
        new TransactionTemplate(transactions).executeWithoutResult(status -> pockets.insert(pocket));
        var ask = new Ask();
        ask.setAccount("P");
        var failure = assertThrows(IllegalArgumentException.class, () -> show.showPayer(ask, new Payer()));
        assertTrue(failure.getMessage().contains("Kind"), failure.getMessage());
    }
}
