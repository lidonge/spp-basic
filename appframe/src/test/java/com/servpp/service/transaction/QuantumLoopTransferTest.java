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
 * (or two members of one): the group nets as a whole, every leg keeps its bounds, one failure rolls back all legs.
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
                QuantumTransferExecution.leg(source, "pieces", target, "pieces");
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

    private static IExecutor executor(MoveLines service, Object... arguments) {
        return new IExecutor() {
            @Override public AtomicService getService() { return service; }
            @Override public Object[] getArguments() { return arguments; }
            @Override public boolean isQuantumUpdate() { return true; }
            @Override public void execute() { service.execute(arguments); }
        };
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
}
