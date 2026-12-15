package com.sandbox.gateway.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

@Slf4j
public class RoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        return TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? DataSourceType.READ : DataSourceType.WRITE;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = super.getConnection();
        logTargetNode(connection);
        return connection;
    }

    private void logTargetNode(Connection connection) {
        if (!log.isDebugEnabled() || Thread.currentThread().getName().startsWith("scheduling-")) {
            return;
        }

        DataSourceType route = TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? DataSourceType.READ : DataSourceType.WRITE;

        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT inet_server_addr()::text, pg_is_in_recovery()")) {
            if (rs.next()) {
                log.debug("DB route [{}] -> host={}, isReplica={}", route, rs.getString(1), rs.getBoolean(2));
            }
        } catch (SQLException e) {
            log.debug("DB route [{}] -> unable to inspect backend node: {}", route, e.getMessage());
        }
    }
}