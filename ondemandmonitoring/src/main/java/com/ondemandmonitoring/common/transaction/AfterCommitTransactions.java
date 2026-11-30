package com.ondemandmonitoring.common.transaction;

import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Post-commit mutations must not join resources belonging to an already committed transaction. */
@Component
public class AfterCommitTransactions {
    private final TransactionTemplate transactions;

    public AfterCommitTransactions(PlatformTransactionManager manager) {
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void execute(Runnable action, Consumer<RuntimeException> onFailure) {
        Runnable committedAction = () -> {
            try {
                transactions.executeWithoutResult(status -> action.run());
            } catch (RuntimeException failure) {
                onFailure.accept(failure);
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            committedAction.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { committedAction.run(); }
        });
    }
}
