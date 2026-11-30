package br.com.urutau.jigs.production;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class ManufacturingLock {
    private final JdbcClient jdbc;

    ManufacturingLock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void acquire() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("O bloqueio de fabricação exige uma transação.");
        }
        jdbc.sql("select id from manufacturing_guard where id = 1 for update").query(Integer.class).single();
    }
}
