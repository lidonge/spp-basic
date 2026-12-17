package com.servpp.generated.directory;

import com.servpp.generated.BusinessException;
import com.servpp.generated.UnitOfWork;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class QueryPathSpringTest {
    @Autowired JdbcTemplate sql;
    @Autowired TransactionTemplate tx;
    @Autowired LocateService locate;
    @Autowired VisitService visit;
    @Autowired RemoveTicketService remove;
    @Autowired TicketMapper mapper;
    @Autowired TicketStore store;

    @Test void performerAndReferenceQueriesRetainTheReadRevision() {
        sql.update("insert into PEOPLE(code,email) values ('A','a@test'),('B','b@test')");
        sql.update("insert into MEMBERS(code,active) values ('A',true),('B',false)");
        sql.update("insert into TICKETS(number,owner_code,visits) values ('T','A',4),('U','B',10)");
        var search = new Search();
        search.setEmail("a@test");
        var member = locate.locate(search, new Member()).member();
        assertEquals("A", member.getCode());
        assertEquals("a@test", member.getEmail());
        var ticket = visit.visit(search, new Ticket()).ticket();
        assertEquals("A", ticket.getOwner().getCode());
        assertEquals(5L, sql.queryForObject("select visits from TICKETS where number='T'", Long.class));

        var work = new UnitOfWork();
        work.remember(ticket, mapper.selectByOwner("a@test", false).getFirst());
        sql.update("update TICKETS set spp_revision='other' where number='T'");
        assertEquals("PERSISTENCE_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> tx.executeWithoutResult(status -> store.updateTicket(work, ticket))).getMessage());
        assertEquals("PERSISTENCE_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> tx.executeWithoutResult(status -> store.deleteTicket(work, ticket))).getMessage());
        remove.removeTicket(search, new Ticket());
        assertEquals("U", sql.queryForObject("select number from TICKETS", String.class));
    }
}
