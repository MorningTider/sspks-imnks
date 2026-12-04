package com.morningtider.spk.common.config;

import jakarta.annotation.Resource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * 读事务可以共享 SQLite 快照，写事务在读取业务数据前领取写锁。
 */
@Configuration(proxyBeanMethods = false)
public class SqliteTransactionConfiguration {

    @Resource
    private DataSource dataSource;

    /**
     * 为 Spring 管理的写事务提前获取 SQLite 写锁。
     *
     * @return SQLite 平台事务管理器
     */
    @Bean
    public JdbcTransactionManager transactionManager() {
        return new JdbcTransactionManager(dataSource) {
            @Override
            protected void prepareTransactionalConnection(Connection connection,
                TransactionDefinition definition) throws SQLException {
                super.prepareTransactionalConnection(connection, definition);
                if (definition.isReadOnly()) {
                    return;
                }
                try (Statement statement = connection.createStatement()) {
                    // JDBC 已打开空的 DEFERRED 事务，替换为 IMMEDIATE 后仍由 JDBC 完成提交或回滚。
                    statement.execute("ROLLBACK");
                    try {
                        statement.execute("BEGIN IMMEDIATE");
                    } catch (SQLException lockFailure) {
                        // 恢复 JDBC 所跟踪的事务，连接池归还连接时才能正常回滚。
                        try {
                            statement.execute("BEGIN DEFERRED");
                        } catch (SQLException resetFailure) {
                            lockFailure.addSuppressed(resetFailure);
                        }
                        throw lockFailure;
                    }
                }
            }
        };
    }
}
