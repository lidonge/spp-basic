package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.AtomicService;
import com.servpp.service.scenario.IExecutor;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.Test;

/**
 * {@code for (Line line : lines) { source.pieces -> target.pieces : line.units; }} over two collections of positions
 * (or two members of one): the group nets as a whole, bounds are checked once on the net result of the command
 * (a later leg may repay an earlier overdraw), one failure rolls back all legs.
 */
public class QuantumLoopTransferTest {
    public static class Position {
        public String id;
        public BigDecimal pieces;

        public Position() { }

        Position(String id, String pieces) {
            this.id = id;
            this.pieces = new BigDecimal(pieces);
        }

        public BigDecimal getPieces() { return pieces; }
        public void setPieces(BigDecimal value) { pieces = value; }
    }

    /** The two ends of a line: source position index and target position index in their collections, and the units. */
    private record Line(int from, int to, String units) { }

    private static final class MoveLines implements AtomicService, com.servpp.service.runtime.QuantumServiceMetadataProvider {
        private final List<Line> lines;
        private final boolean sameCollection;

        MoveLines(List<Line> lines, boolean sameCollection) {
            this.lines = lines;
            this.sameCollection = sameCollection;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object execute(Object... arguments) {
            List<Position> givers = (List<Position>) arguments[0];
            List<Position> takers = (List<Position>) arguments[sameCollection ? 0 : 1];
            for (Line line : lines) {
                Position source = givers.get(line.from());
                Position target = takers.get(line.to());
                QuantumTransferExecution.requireDistinct(source, "pieces", target, "pieces");
                BigDecimal units = new BigDecimal(line.units());
                source.pieces = source.pieces.subtract(units);
                target.pieces = target.pieces.add(units);
                QuantumTransferExecution.applied();
            }
            return null;
        }

        @Override public List<String> getQuantumAttributeIds() { return List.of("Position.pieces"); }
        @Override public boolean hasQuantumTransfers() { return true; }
        @Override public String getName() { return "moveLines"; }
        @Override public String getTransactionResourceId() { return "ledger"; }
        @Override public TransactionMode getTransactionMode() { return TransactionMode.QUANTUM; }

        @Override
        public TransactionParticipant getTransactionParticipant() {
            var participant = new QuantumConservationParticipant("ledger")
                    .conserveEachArgument(0, "g", "Position.pieces", "pieces");
            if (!sameCollection) participant.conserveEachArgument(1, "g", "Position.pieces", "pieces");
            return participant.resolveObjectIdentities((type, arguments) -> {
                for (Object argument : arguments)
                    if (argument instanceof Position position) return Optional.of(position.id);
                return Optional.empty();
            });
        }
    }

    private static IExecutor executor(AtomicService service, Object... arguments) {
        return executor(service, List.of(), arguments);
    }

    private static IExecutor executor(AtomicService service, List<QuantumInvocationBounds.Bound> bounds, Object... arguments) {
        return new IExecutor() {
            @Override public List<QuantumInvocationBounds.Bound> getQuantumBounds() { return bounds; }
            @Override public AtomicService getService() { return service; }
            @Override public Object[] getArguments() { return arguments; }
            @Override public boolean isQuantumUpdate() { return true; }
            @Override public void execute() { service.execute(arguments); }
        };
    }

    /** The quantum update the generator emits for one transfer between two single participants. */
    private static final class MoveOne implements AtomicService, com.servpp.service.runtime.QuantumServiceMetadataProvider {
        @Override
        public Object execute(Object... arguments) {
            Position source = (Position) arguments[0];
            Position target = (Position) arguments[1];
            QuantumTransferExecution.requireDistinct(source, "pieces", target, "pieces");
            source.pieces = source.pieces.subtract(new BigDecimal("4"));
            target.pieces = target.pieces.add(new BigDecimal("4"));
            QuantumTransferExecution.applied();
            return null;
        }

        @Override public List<String> getQuantumAttributeIds() { return List.of("Position.pieces"); }
        @Override public boolean hasQuantumTransfers() { return true; }
        @Override public String getName() { return "moveOne"; }
        @Override public String getTransactionResourceId() { return "ledger"; }
        @Override public TransactionMode getTransactionMode() { return TransactionMode.QUANTUM; }

        @Override
        public TransactionParticipant getTransactionParticipant() {
            return new QuantumConservationParticipant("ledger")
                    .conserveArgument(0, "g", "Position.pieces", "pieces")
                    .conserveArgument(1, "g", "Position.pieces", "pieces")
                    .resolveObjectIdentities((type, arguments) -> {
                        for (Object argument : arguments)
                            if (argument instanceof Position position) return Optional.of(position.id);
                        return Optional.empty();
                    });
        }
    }

    private static Position unset(String id) {
        Position position = new Position();
        position.id = id;
        return position;
    }

    @Test
    public void anUnsetQuantumOfANewParticipantIsZeroForASingleArgument() {
        Position giver = new Position("A", "10");
        Position created = unset("B");
        new DefaultTransactionManager().execute(List.of(executor(new MoveOne(), giver, created)));
        assertEquals(0, created.pieces.compareTo(new BigDecimal("4")));
        assertEquals(0, giver.pieces.compareTo(new BigDecimal("6")));
    }

    @Test
    public void aPositionThatWasUnsetBeforeTheServiceRanIsReportedAsOpening() {
        Position created = unset("B");
        new DefaultTransactionManager().execute(List.of(executor(new MoveOne(), new Position("A", "10"), created)));
        var openings = DefaultTransactionManager.getLastContext().getQuantumEntanglementBoundary().getOpenings();
        assertEquals(1, openings.size());
        assertEquals("Position.pieces", openings.get(0)[0]);
        assertEquals("B", openings.get(0)[1]);
    }

    @Test
    public void anUnsetQuantumOfANewMemberOfACollectionIsZero() {
        List<Position> givers = positions("A", "10");
        List<Position> takers = new java.util.ArrayList<>(List.of(unset("B")));
        run(new MoveLines(List.of(new Line(0, 0, "4")), false), givers, takers);
        assertEquals(0, takers.get(0).pieces.compareTo(new BigDecimal("4")));
    }

    private static List<Position> positions(String... idsAndPieces) {
        List<Position> positions = new java.util.ArrayList<>();
        for (int i = 0; i < idsAndPieces.length; i += 2) positions.add(new Position(idsAndPieces[i], idsAndPieces[i + 1]));
        return positions;
    }

    private static void run(MoveLines service, Object... arguments) {
        new DefaultTransactionManager().execute(List.of(executor(service, arguments)));
    }

    @Test
    public void everyLegOfTwoCollectionsMovesAndTheGroupNetsToZero() {
        List<Position> givers = positions("A1", "10", "A2", "5");
        List<Position> takers = positions("B1", "0", "B2", "0");
        run(new MoveLines(List.of(new Line(0, 0, "4"), new Line(1, 1, "5")), false), givers, takers);
        assertEquals(0, givers.get(0).pieces.compareTo(new BigDecimal("6")));
        assertEquals(0, givers.get(1).pieces.signum());
        assertEquals(0, takers.get(1).pieces.compareTo(new BigDecimal("5")));
        var records = QuantumConservationParticipant.getRecords(DefaultTransactionManager.getLastContext());
        assertEquals(4, records.size());
        assertEquals(0, records.stream().map(QuantumConservationRecord::getDeltaValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add).signum());
    }

    @Test
    public void legsOfOneCollectionBetweenItsOwnMembersAreAccepted() {
        List<Position> all = positions("A", "10", "B", "0", "C", "3");
        run(new MoveLines(List.of(new Line(0, 1, "4"), new Line(1, 2, "1")), true), all);
        assertEquals(0, all.get(0).pieces.compareTo(new BigDecimal("6")));
        assertEquals(0, all.get(1).pieces.compareTo(new BigDecimal("3")));
        assertEquals(0, all.get(2).pieces.compareTo(new BigDecimal("4")));
    }

    @Test
    public void aPositionTouchedByTwoLegsIsOnePositionAndRecordsComeInLockOrder() {
        List<Position> givers = positions("Z", "10", "M", "10");
        List<Position> takers = positions("B", "0");
        run(new MoveLines(List.of(new Line(0, 0, "4"), new Line(1, 0, "3"), new Line(0, 0, "1")), false), givers, takers);
        var records = QuantumConservationParticipant.getRecords(DefaultTransactionManager.getLastContext());
        assertEquals(List.of("B", "M", "Z"), records.stream().map(QuantumConservationRecord::getObjectId).toList());
        assertEquals(0, takers.get(0).pieces.compareTo(new BigDecimal("8")));
        assertEquals(0, givers.get(0).pieces.compareTo(new BigDecimal("5")));
    }

    @Test
    public void aPositionInTwoCollectionsIsRejectedAsDuplicated() {
        List<Position> givers = positions("A", "10");
        List<Position> takers = positions("A", "10");
        var failure = assertThrows(IllegalStateException.class,
                () -> run(new MoveLines(List.of(new Line(0, 0, "1")), false), givers, takers));
        assertTrue(failure.getMessage(), failure.getMessage().contains("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED"));
    }

    @Test
    public void aMemberKeyedTwiceIsRejectedAndNothingMoves() {
        List<Position> givers = positions("A", "10", "A", "10");
        List<Position> takers = positions("B", "0");
        assertThrows(IllegalStateException.class,
                () -> run(new MoveLines(List.of(new Line(0, 0, "1")), false), givers, takers));
        assertEquals(0, givers.get(0).pieces.compareTo(BigDecimal.TEN));
    }

    private static javax.sql.DataSource source() {
        var source = new org.h2.jdbcx.JdbcDataSource();
        source.setURL("jdbc:h2:mem:loop_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source;
    }

    /** LOCAL: the JDBC journal settles the net value of every position and enforces the call's interval on it. */
    private static void runBounded(MoveLines service, List<Position> bounded, Object... arguments) {
        var manager = DefaultTransactionManager.getInstance();
        var previousStore = manager.getQuantumJournalStore();
        var previousAdapter = manager.getQuantumAccessAdapter();
        try {
            manager.setQuantumJournalStore(new JdbcQuantumJournalStore(source()));
            managedExecute(manager, service, bounded, arguments);
        } finally { manager.setQuantumJournalStore(previousStore); manager.setQuantumAccessAdapter(previousAdapter); }
    }

    /** Bounded invocations run inside a managed source transaction, as a generated scenario runs them. */
    private static void managedExecute(DefaultTransactionManager manager, MoveLines service, List<Position> bounded, Object... arguments) {
        var bounds = List.of(new QuantumInvocationBounds.Bound(bounded, "pieces", BigDecimal.ZERO, null, null));
        SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.QUANTUM,
                () -> manager.execute(List.of(executor(service, bounds, arguments))));
    }

    @Test
    public void aLegThatDipsBelowTheBoundIsRepaidByALaterLegAndTheNetResultHolds() {
        // A goes 5 -> -3 after the first leg and back to 5 after the second: only the final value counts.
        List<Position> all = positions("A", "5", "B", "0", "C", "10");
        runBounded(new MoveLines(List.of(new Line(0, 1, "8"), new Line(2, 0, "8")), true), all, all);
        assertEquals(0, all.get(0).pieces.compareTo(new BigDecimal("5")));
        assertEquals(0, all.get(1).pieces.compareTo(new BigDecimal("8")));
        assertEquals(0, all.get(2).pieces.compareTo(new BigDecimal("2")));
    }

    @Test
    public void aNetResultOutsideTheBoundRejectsTheWholeCommand() {
        List<Position> all = positions("A", "5", "B", "0", "C", "10");
        var rejected = assertThrows(QuantumBoundRejection.class,
                () -> runBounded(new MoveLines(List.of(new Line(2, 1, "3"), new Line(0, 1, "8")), true), all, all));
        assertEquals("QUANTUM_BOUND_REJECTED", rejected.getFailureCode());
        assertEquals("Position.pieces", rejected.getFailureAttribute());
        assertEquals("-3", rejected.getFailureActualValue());
        assertEquals("0", rejected.getFailureMinimum());
        assertEquals("Proposed value -3 is outside [0, unbounded] for Position.pieces", rejected.getFailureReason());
    }

    /** A QService stand-in that checks the net value of each quantum against the caller's interval, as the service does. */
    private static final class NettingService implements LogicalQuantumServiceClient {
        final java.util.Map<String, BigDecimal> committed = new java.util.HashMap<>(java.util.Map.of(
                "A", new BigDecimal("5"), "B", BigDecimal.ZERO, "C", BigDecimal.TEN));
        @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            LogicalQuantumServiceResponse.FailureReason failure = null;
            for (var mutation : command.mutations()) {
                var key = mutation.logicalKey();
                var value = committed.getOrDefault(key.objectId(), BigDecimal.ZERO).add(new BigDecimal(mutation.delta()));
                var interval = mutation.invocationBounds();
                if (interval != null && interval.min() != null && value.compareTo(new BigDecimal(interval.min())) < 0)
                    failure = new LogicalQuantumServiceResponse.FailureReason(
                            LogicalQuantumServiceResponse.FailureCode.LOWER_BOUND, key, "below");
            }
            if (failure == null) for (var mutation : command.mutations())
                committed.merge(mutation.logicalKey().objectId(), new BigDecimal(mutation.delta()), BigDecimal::add);
            return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), null,
                    new LogicalQuantumServiceResponse.BoundaryResponse(1, null, command.operation(),
                            failure == null ? LogicalQuantumServiceResponse.Outcome.SUCCESS
                                    : LogicalQuantumServiceResponse.Outcome.BUSINESS_FAILED), null, failure);
        }
        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(List.of("ONE_PHASE", "INVOCATION_BOUNDS"), LogicalQuantumCapabilities.CONTRACT);
        }
        @Override public LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) { return null; }
    }

    private static NettingService runOnQService(MoveLines service, List<Position> bounded, Object... arguments) {
        var client = new NettingService();
        var definition = new com.servpp.service.quantum.settlement.QuantumDefinition(
                com.servpp.service.quantum.settlement.QuantumDefinition.NumberType.LONG, "-1000000", "1000000", 0);
        var manager = DefaultTransactionManager.getInstance();
        var previousAdapter = manager.getQuantumAccessAdapter();
        try {
            manager.setQuantumAccessAdapter(new SettlementQuantumAccessAdapter(
                    new QServiceQuantumSettlement("q", client, request -> { throw new AssertionError("no provisioning"); }),
                    "ns", java.util.Map.of("Position.pieces", definition)));
            managedExecute(manager, service, bounded, arguments);
        } finally { manager.setQuantumAccessAdapter(previousAdapter); }
        return client;
    }

    @Test
    public void qServiceAcceptsTheSameDipAndRepayThatLocalAccepts() {
        List<Position> all = positions("A", "5", "B", "0", "C", "10");
        var client = runOnQService(new MoveLines(List.of(new Line(0, 1, "8"), new Line(2, 0, "8")), true), all, all);
        assertEquals(0, client.committed.get("A").compareTo(new BigDecimal("5")));   // A's net delta is zero
        assertEquals(0, client.committed.get("B").compareTo(new BigDecimal("8")));
        assertEquals(0, client.committed.get("C").compareTo(new BigDecimal("2")));
    }

    @Test
    public void qServiceRejectsTheSameNetViolationWithTheSameCodeAndDiagnostic() {
        List<Position> all = positions("A", "5", "B", "0", "C", "10");
        var rejected = assertThrows(QuantumBoundRejection.class,
                () -> runOnQService(new MoveLines(List.of(new Line(2, 1, "3"), new Line(0, 1, "8")), true), all, all));
        assertEquals("QUANTUM_BOUND_REJECTED", rejected.getFailureCode());
        assertEquals("Position.pieces", rejected.getFailureAttribute());
        assertEquals("-3", rejected.getFailureActualValue());
        assertEquals("Proposed value -3 is outside [0, unbounded] for Position.pieces", rejected.getFailureReason());
    }
}
