package example.interception;

import example.interception.receipts.Delivery;
import example.interception.receipts.Item;
import example.interception.receipts.ReceiveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SpringReceiptTest {
    @Autowired ReceiveService service;
    @Autowired JdbcTemplate jdbc;

    @Test void scenarioLifecycle() {
        ReceiptService.verify((reference, units) -> {
            var item = new Item();
            item.setCode(reference);
            var delivery = new Delivery();
            delivery.setReference(reference);
            delivery.setUnits(units);
            try {
                return new ReceiptService.Reply(service.receive(item, delivery), "");
            } catch (BusinessException rejection) {
                if (!rejection.isBusinessRejection()) throw rejection;
                return new ReceiptService.Reply(null, rejection.getMessage());
            }
        }, () -> jdbc.queryForObject("select count(*) from \"ITEMS\"", Integer.class),
                () -> jdbc.execute("drop table \"ITEMS\""));
    }
}
