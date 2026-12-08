import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SourceTransactions {
    @Transactional
    public void required(Runnable block) {
        block.run();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void requiresNew(Runnable block) {
        block.run();
    }

    @Transactional(propagation = Propagation.NESTED)
    public void nested(Runnable block) {
        block.run();
    }
}
