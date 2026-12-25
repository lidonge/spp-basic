package com.servpp.generated.book;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** number() on a member added with += : a blank number is filled in the transaction with the prefix and a UUIDv7. */
@SpringBootTest
class MemberNumberSpringTest {
    private static final Pattern NUMBER = Pattern
            .compile("EV-[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    @Autowired AccountMapper accounts;
    @Autowired ScheduleMapper schedules;
    @Autowired OpenHoldService open;
    @Autowired JdbcTemplate jdbc;

    @Test void aBlankMemberNumberBecomesAPrefixAndAVersion7() {
        var account = new Account();
        account.setCode("N");
        account.setFree(10L);
        accounts.insert(account);
        var schedule = new Schedule();
        schedule.setCode("Q");
        schedules.insert(schedule);
        var request = new Request();
        request.setCode("N");
        request.setAmount(2L);
        request.setUntil(30L);
        open.openHold(null, null, request);
        List<String> numbers = jdbc.queryForList("SELECT * FROM SPP_HOLD").stream()
                .flatMap(row -> row.values().stream()).filter(value -> value instanceof String text && text.startsWith("EV-"))
                .map(String::valueOf).toList();
        assertEquals(1, numbers.size(), numbers.toString());
        assertTrue(NUMBER.matcher(numbers.get(0)).matches(), numbers.get(0));
    }
}
