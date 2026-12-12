package com.servpp.service;

import com.servpp.service.transaction.TransactionParticipant;
import java.util.Objects;
import java.util.function.Function;

/** Keeps source-generated scenario classes intact while binding technical participant hooks. */
public abstract class SourceScenarioService implements Scenario {
    private Function<TransactionParticipant, TransactionParticipant> participantDecorator = Function.identity();

    public final void decorateTransactionParticipant(Function<TransactionParticipant, TransactionParticipant> decorator) {
        participantDecorator = participantDecorator.andThen(Objects.requireNonNull(decorator, "decorator"));
    }

    @Override
    public TransactionParticipant getTransactionParticipant() {
        return participantDecorator.apply(TransactionParticipant.noop(getTransactionResourceId()));
    }
}
