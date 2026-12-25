package com.servpp.generated.b;

import com.servpp.generated.a.Pocket;
import com.servpp.generated.a.PocketMapper;
import com.servpp.generated.a.Tag;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
/**
 * play-xdomain-mismatch v1: the provider's Tag has a fact (color) the consumer's Tag lacks. Native rejects the read
 * with Jackson's "Unrecognized field"; Spring fails the read with the same conversion error and returns no role
 * (an unhandled failure, not a business rejection code: the conversion-provider rule records the outcome, not the status).
 */
class PlayXdomainExtraFactSpringTest {
    @Autowired PocketMapper pockets;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ShowPayerService show;

    @Test void aProviderFactTheConsumerTypeLacksFailsTheRead() {
        var tag = new Tag();
        tag.setName("n");
        tag.setColor("red");
        var pocket = new Pocket();
        pocket.setAccount("P");
        pocket.setTag(tag);
        pocket.setTags(new ArrayList<>(List.of(tag)));
        new TransactionTemplate(transactions).executeWithoutResult(status -> pockets.insert(pocket));
        var ask = new Ask();
        ask.setAccount("P");
        var failure = assertThrows(IllegalArgumentException.class, () -> show.showPayer(ask, new Payer()));
        assertTrue(failure.getMessage().contains("Unrecognized field \"color\""), failure.getMessage());
    }
}
