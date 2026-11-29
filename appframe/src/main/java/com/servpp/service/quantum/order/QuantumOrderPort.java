package com.servpp.service.quantum.order;

/**
 * The order port: how a generated {@code quantum order} service reaches the order engine of a QService unit.
 *
 * <p>{@link #submit} runs the command inside the engine's view of the source transaction and returns the result
 * the service copies into its result participant. The transaction later ends with exactly one of
 * {@link #commit} or {@link #rollback}, both addressed by the command key. A production adapter maps
 * {@code submit} to the Limit, Market or Cancel command of the QService order interface and the two
 * completions to the commit or abort of the same QService transaction; {@link InMemoryQuantumOrderPort} is the
 * reference fake for tests.
 */
public interface QuantumOrderPort {
    /** @throws OrderRejectedException a fixed runtime diagnostic; the transaction rolls back */
    OrderResult submit(OrderCommand command);

    /** The source transaction committed. */
    default void commit(String key) { }

    /** The source transaction rolled back after, or instead of, a successful submit. */
    default void rollback(String key) { }
}
