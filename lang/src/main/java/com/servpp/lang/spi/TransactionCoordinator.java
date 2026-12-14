package com.servpp.lang.spi;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Native generation contract. Implementations select a direct call once per staged transaction. */
@FunctionalInterface
public interface TransactionCoordinator {
    @FunctionalInterface
    interface Provider {
        Optional<TransactionCoordinator> transactionCoordinator(Backend backend);
    }

    record Backend(String domain, String name, String selector, String transactionMode,
                   String quantumSystem, Map<String, String> configuration) {
        public Backend {
            configuration = Map.copyOf(configuration);
        }
    }

    record Boundary(String service, int ordinal, String propagation, List<String> stageModes) {
        public Boundary {
            stageModes = List.copyOf(stageModes);
        }
        public String id() { return service + "#" + ordinal; }
    }

    /** Trusted Java source. The type must have a no-throw close method. The expression is evaluated on wired boot. */
    record Resource(String javaType, String initializer) {
        public Resource {
            if (javaType.isBlank() || initializer.isBlank())
                throw new IllegalArgumentException("Missing transaction coordinator type or initializer");
        }
    }

    /** Qualified static method taking (resource, boundaryId, propagation, objects, LocalBlocks.Stage...). */
    record Call(Resource resource, String method) {
        public Call {
            if (resource == null || method.isBlank())
                throw new IllegalArgumentException("Incomplete transaction coordinator call");
        }
    }

    /** Reject unsupported transactions by throwing. A claimed backend cannot silently execute locally. */
    Call select(Boundary boundary);
}
