package com.servpp.generated.book;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The read-cache interception rule (a): the member-row writes of SppMembers are write exits of the read-cache interception of the member table. */
@SpringBootTest
class MemberReadCacheSpringTest {
    @Autowired AccountMapper accounts;
    @Autowired ScheduleMapper schedules;
    @Autowired HoldMapper holds;
    @Autowired OpenHoldService open;
    @Autowired CancelHoldService cancel;

    private static Request request(String eventNo) {
        var request = new Request();
        request.setCode("A");
        request.setEventNo(eventNo);
        request.setAmount(2L);
        request.setUntil(30L);
        return request;
    }

    @Test void aMemberInsertEvictsTheAbsentEntryAndADeleteEvictsTheRow() {
        var account = new Account();
        account.setCode("A");
        account.setFree(10L);
        accounts.insert(account);
        var schedule = new Schedule();
        schedule.setCode("Q");
        schedules.insert(schedule);

        assertNull(HoldReadCacheInterception.findById(holds, "A1"));   // the absent entry is cached
        open.openHold(null, null, request("A1"));
        assertNotNull(HoldReadCacheInterception.findById(holds, "A1"), "the member insert evicts the absent entry");

        var close = request("A1");
        close.setAmount(0L);
        cancel.cancelHold(null, null, close, null);
        assertNull(HoldReadCacheInterception.findById(holds, "A1"), "the member delete evicts the cached row");
    }
}
