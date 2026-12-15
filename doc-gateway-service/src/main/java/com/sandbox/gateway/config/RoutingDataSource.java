package com.sandbox.gateway.config;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public class RoutingDataSource extends AbstractRoutingDataSource {

    private static final long HEALTH_COOLDOWN_MS = 5_000L;

    private final AtomicInteger counter = new AtomicInteger(0);
    private final Map<DataSourceType, Instant> unhealthyUntil = new ConcurrentHashMap<>();

    @Override
    protected Object determineCurrentLookupKey() {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            return Math.abs(counter.getAndIncrement() % 2) == 0
                    ? DataSourceType.REPLICA_1
                    : DataSourceType.REPLICA_2;
        }
        return DataSourceType.LEADER;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return getConnectionWithFailover(null, null);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnectionWithFailover(username, password);
    }

    private Connection getConnectionWithFailover(String username, String password) throws SQLException {
        if (!TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            return acquireConnection(DataSourceType.LEADER, username, password);
        }

        List<DataSourceType> candidates = buildReadCandidates();
        SQLException lastException = null;

        for (DataSourceType candidate : candidates) {
            if (isTemporarilyUnhealthy(candidate)) {
                continue;
            }
            try {
                Connection connection = acquireConnection(candidate, username, password);
                unhealthyUntil.remove(candidate);
                return connection;
            } catch (SQLException ex) {
                lastException = ex;
                if (candidate != DataSourceType.LEADER) {
                    unhealthyUntil.put(candidate, Instant.now().plusMillis(HEALTH_COOLDOWN_MS));
                }
            }
        }

        for (DataSourceType candidate : candidates) {
            try {
                Connection connection = acquireConnection(candidate, username, password);
                unhealthyUntil.remove(candidate);
                return connection;
            } catch (SQLException ex) {
                lastException = ex;
            }
        }

        throw lastException != null ? lastException : new SQLException("No available database nodes in cluster");
    }

    private List<DataSourceType> buildReadCandidates() {
        int index = Math.abs(counter.getAndIncrement() % 2);
        List<DataSourceType> order = new ArrayList<>(3);
        if (index == 0) {
            order.add(DataSourceType.REPLICA_1);
            order.add(DataSourceType.REPLICA_2);
        } else {
            order.add(DataSourceType.REPLICA_2);
            order.add(DataSourceType.REPLICA_1);
        }
        order.add(DataSourceType.LEADER);
        return order;
    }

    private boolean isTemporarilyUnhealthy(DataSourceType type) {
        Instant deadline = unhealthyUntil.get(type);
        if (deadline == null) {
            return false;
        }
        if (Instant.now().isAfter(deadline)) {
            unhealthyUntil.remove(type);
            return false;
        }
        return true;
    }

    private Connection acquireConnection(DataSourceType type, String username, String password) throws SQLException {
        DataSource target = getResolvedDataSources().get(type);
        if (target == null) {
            throw new SQLException("Target DataSource not configured: " + type);
        }
        return username == null ? target.getConnection() : target.getConnection(username, password);
    }
}