package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.servpp.service.AtomicService;
import com.servpp.service.DelegatingService;

/**
 * The participant decorations the runtime still applies at install (physical backend, snapshot rules): the proxy keeps
 * the service interface and the chained participant runs its members' hooks in order and rolls back in reverse.
 * The phases are driven directly (formerly through DefaultTransactionManager.execute on ScenarioTx).
 */
public class TransactionParticipantProxyTest {
    static final class Balance { int amount; Balance(int amount) { this.amount = amount; } }

    interface BalanceService extends AtomicService { String describe(Balance balance); }

    private static TransactionContext context() { return new TransactionContext(Map.of("account", TransactionMode.LOCAL)); }

    @Test
    public void proxyKeepsServiceInterfaceAndDecoratesParticipant() {
        Balance balance = new Balance(100);
        List<String> events = new ArrayList<>();
        BalanceService service = new BalanceService() {
            public Object execute(Object... role) { ((Balance) role[0]).amount -= 10; events.add("execute"); return null; }
            public String getName() { return "balanceService"; }
            public String getTransactionResourceId() { return "account"; }
            public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
            public String describe(Balance value) { return "manual:" + value.amount; }
            public TransactionParticipant getTransactionParticipant() {
                return new AfterExecuteTransactionParticipant("account", args -> events.add("after"));
            }
        };
        com.servpp.service.Service proxy = TransactionParticipantProxy.decorate(service,
                participant -> new ChainedTransactionParticipant(participant.getResourceId(), participant,
                        new AfterExecuteTransactionParticipant(participant.getResourceId(),
                                args -> events.add("persist:" + ((Balance) args[0]).amount))));
        assertTrue(proxy instanceof BalanceService);
        assertTrue(proxy instanceof DelegatingService);
        assertSame(service, ((DelegatingService) proxy).getDelegateService());
        assertEquals("manual:100", ((BalanceService) proxy).describe(balance));

        TransactionParticipant participant = ((AtomicService) proxy).getTransactionParticipant();
        ((ArgumentAwareTransactionParticipant) participant).setArguments(new Object[] { balance });
        TransactionContext context = context();
        participant.begin(context);
        participant.beforeExecute(context);
        ((AtomicService) proxy).execute(balance);
        participant.afterExecute(context);
        participant.commit(context);
        assertEquals(90, balance.amount);
        assertEquals(List.of("execute", "after", "persist:90"), events);
    }

    @Test
    public void chainedParticipantRunsAfterExecuteHooksAndRollsBackInReverseOrder() {
        Balance balance = new Balance(40);
        List<String> events = new ArrayList<>();
        ChainedTransactionParticipant chained = new ChainedTransactionParticipant("account",
                new AfterExecuteTransactionParticipant("account", args -> { }) {
                    @Override public void rollback(TransactionContext context, Throwable cause) { events.add("rollbackSnapshot"); }
                },
                new AfterExecuteTransactionParticipant("account", args -> events.add("after:" + ((Balance) args[0]).amount)) {
                    @Override public void rollback(TransactionContext context, Throwable cause) { events.add("rollbackAfterHook"); }
                });
        chained.setArguments(new Object[] { balance });
        TransactionContext context = context();
        chained.begin(context);
        chained.beforeExecute(context);
        chained.afterExecute(context);
        chained.rollback(context, new IllegalStateException("later update failed"));
        assertEquals(List.of("after:40", "rollbackAfterHook", "rollbackSnapshot"), events);
    }
}
