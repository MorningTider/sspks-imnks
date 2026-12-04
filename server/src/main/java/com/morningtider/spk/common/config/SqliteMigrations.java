package com.morningtider.spk.common.config;

import jakarta.annotation.Resource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.boot.jdbc.init.DataSourceScriptDatabaseInitializer;
import org.springframework.boot.sql.init.DatabaseInitializationMode;
import org.springframework.boot.sql.init.DatabaseInitializationSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 按版本升级 SQLite，兼容旧版通过 schema.sql 初始化的数据库。
 */
@Configuration(proxyBeanMethods = false)
public class SqliteMigrations {

    private static final List<String> MIGRATIONS = List.of("classpath:db/migration/V001__baseline.sql",
        "classpath:db/migration/V002__consolidate_platform.sql",
        "classpath:db/migration/V003__artifact_metadata.sql",
        "classpath:db/migration/V004__build_stage_executor.sql",
        "classpath:db/migration/V005__pipeline_steps.sql");

    @Resource
    private DataSource dataSource;

    @Resource
    private ResourceLoader resources;

    /**
     * 在数据库消费者初始化前应用迁移。
     *
     * @return 由 Spring Boot 管理初始化顺序的执行器
     */
    @Bean
    public DataSourceScriptDatabaseInitializer sqliteDatabaseInitializer() {
        DatabaseInitializationSettings settings =
            new DatabaseInitializationSettings();
        settings.setMode(DatabaseInitializationMode.ALWAYS);
        settings.setSchemaLocations(MIGRATIONS);
        return new DataSourceScriptDatabaseInitializer(dataSource, settings) {
            @Override
            protected void runScripts(Scripts scripts) {
                migrate();
            }
        };
    }

    private void migrate() {
        try (Connection connection = dataSource.getConnection();
            Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            int running = 0;
            try {
                int current;
                try (ResultSet rows = statement.executeQuery("PRAGMA user_version")) {
                    rows.next();
                    current = rows.getInt(1);
                }
                if (current > MIGRATIONS.size()) {
                    throw new IllegalStateException("数据库版本高于当前程序支持的版本 " + current);
                }
                for (int index = current; index < MIGRATIONS.size(); index++) {
                    running = index + 1;
                    ScriptUtils.executeSqlScript(connection,
                        resources.getResource(MIGRATIONS.get(index)));
                    statement.execute("PRAGMA user_version = " + running);
                }
                if (current < MIGRATIONS.size()) {
                    try (ResultSet violations = statement.executeQuery("PRAGMA foreign_key_check")) {
                        if (violations.next()) {
                            throw new IllegalStateException("数据库存在无效引用，涉及表 " +
                                    violations.getString(1));
                        }
                    }
                }
                connection.commit();
            } catch (RuntimeException | SQLException failure) {
                connection.rollback();
                throw new IllegalStateException("SQLite 数据库初始化失败，迁移版本 " + running,
                    failure);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("无法初始化 SQLite 连接", failure);
        }
    }
}
