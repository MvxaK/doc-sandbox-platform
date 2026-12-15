package com.sandbox.sanitizer.config;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.atomic.AtomicInteger;

public class RoutingDataSource extends AbstractRoutingDataSource {

    private final AtomicInteger counter = new AtomicInteger(0);

    @Override
    protected Object determineCurrentLookupKey() {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            int index = Math.abs(counter.getAndIncrement() % 2);
            return index == 0 ? DataSourceType.REPLICA_1 : DataSourceType.REPLICA_2;
        }

        return DataSourceType.LEADER;
    }
}