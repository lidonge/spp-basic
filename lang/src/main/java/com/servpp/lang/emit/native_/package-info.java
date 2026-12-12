/**
 * NGR native-target emission seams (docs/ngr/extension-points.md). Every runtime-facing piece of the native (appframe)
 * target is emitted from here; one class per slice: {@link com.servpp.lang.emit.native_.QuantumEmit} (S1),
 * {@link com.servpp.lang.emit.native_.TxEmit} (S2), {@link com.servpp.lang.emit.native_.RepoEmit} (S3),
 * {@link com.servpp.lang.emit.native_.RoleEmit} (S4), {@link com.servpp.lang.emit.native_.InterceptEmit} (S5),
 * {@link com.servpp.lang.emit.native_.DistEmit} (S6), {@link com.servpp.lang.emit.native_.AppWiringEmit} (S7),
 * {@link com.servpp.lang.emit.native_.TestEmit} (S8). Methods are static and take the model object
 * ({@code SppService}, {@code SppDomain}) as their first argument; the model keeps the mustache hook getter as a
 * one-line delegation.
 *
 * <h2>{@code <App>Application} wiring skeleton (emitted by AppWiringEmit, S7)</h2>
 * <pre>{@code
 * public final class LedgerApplication implements AutoCloseable {
 *     // PHY values are literals in the emitted code; changing PHY = regenerate.
 *     private final javax.sql.DataSource dataSource = new com.servpp.service.jdbc.PooledJdbcConnections(...);
 *     // spp.lib stores bound in APP (journal/value table, saga log, idempotency, serials).
 *     private final JdbcQuantumJournalStore quantumJournal = new JdbcQuantumJournalStore(dataSource, ...);
 *     // Services in dependency order; callees and bound technical services by constructor.
 *     private final SimpleCallCounter callCounter = new SimpleCallCounter(dataSource);
 *     private final SimpleMoveWallet moveWallet = new SimpleMoveWallet(dataSource, quantumJournal, callCounter);
 *     private final SimpleTransferWallet transferWallet = new SimpleTransferWallet(dataSource, moveWallet, callCounter);
 *
 *     public void start(com.servpp.service.server.GeneratedWebServer server) {
 *         Schema.apply(dataSource);                           // emitted schema.sql, run once
 *         server.post("/ledger/transferWallet", TransferWalletRequest::decode, transferWallet::execute);
 *     }
 * }
 * }</pre>
 * Generated services hold the {@code DataSource} and their callees as final fields and open boundaries with
 * {@code try (com.servpp.service.ngr.LocalTx tx = com.servpp.service.ngr.LocalTx.begin(dataSource)) { ... tx.commit(); }};
 * bodies inside the same S++ transaction block receive {@code tx} as a parameter. Nothing in the application or the
 * services reads {@code META-INF/spp} or decides behaviour from metadata at run time.
 *
 * <h2>Retained runtime API</h2>
 * See docs/ngr/extension-points.md section 4 (LocalTx, jdbc adapters, spp.lib stores and data structures,
 * numeric/text/date helpers, evidence recording, trace data collection, HTTP server/client and Seata/DTM adapters).
 */
package com.servpp.lang.emit.native_;
