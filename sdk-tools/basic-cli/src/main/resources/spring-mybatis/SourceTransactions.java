import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class SourceTransactions {
    @Transactional
    public void required(Runnable block) {
        block.run();
    }

    @Transactional
    public void withOutcome(java.util.function.Consumer<String> outcome, Runnable block) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                outcome.accept(switch (status) {
                    case STATUS_COMMITTED -> "COMMITTED";
                    case STATUS_ROLLED_BACK -> "ROLLED_BACK";
                    default -> "UNKNOWN";
                });
            }
        });
        block.run();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void requiresNew(Runnable block) {
        block.run();
    }

    @Transactional(propagation = Propagation.NESTED)
    public void nested(Runnable block) {
        // A savepoint that rolls back undoes the row writes and locks taken since, so the row registry forgets them.
        var mark = SppTxRows.mark();
        try {
            block.run();
        } catch (RuntimeException | Error failure) {
            SppTxRows.reset(mark);
            throw failure;
        }
    }
}
