package com.morningtider.spk.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

/**
 * 验证未登记版本的旧数据库升级和失败时的数据保留。
 */
class SqliteMigrationsTest {

    @TempDir
    Path directory;

    @Test
    void migratesLegacyDataAndRestartsWithoutReapplying() throws Exception {
        DataSource dataSource = legacyDatabase();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertEquals(57, tableCount(jdbc));
        jdbc.execute("""
            INSERT INTO upstream_projects VALUES
            ('project', 'Project', 'https://git.example.com/team/repo', 'BRANCH', 'main', ''),
            ('default', 'Default', 'https://git.example.com/team/default', 'BRANCH', 'main', '')
            """);
        jdbc.execute("INSERT INTO upstream_deployment_policies VALUES ('project', 'CONTAINER_ALLOWED')");
        jdbc.execute("INSERT INTO upstream_release_policies VALUES ('project', 1)");
        jdbc.execute("INSERT INTO upstream_release_asset_rules VALUES ('project', '.spk')");
        jdbc.execute("""
            INSERT INTO spk_build_pipeline_revisions VALUES
            ('rev', 'project', 'native', 'image', '.', 'dist', 'info', 'service', 'admin'),
            ('legacy', 'project', 'native', 'image', '.', 'dist', 'info', 'service', 'admin')
            """);
        jdbc.execute("INSERT INTO spk_build_pipeline_schema_versions VALUES ('rev', 2)");
        jdbc.execute("INSERT INTO spk_build_pipeline_upgrade_hooks VALUES ('rev', 'before', 'after')");
        jdbc.execute("INSERT INTO spk_build_pipeline_stages VALUES ('rev', 0, 'build', 'image', '.', 'make', 'dist')");
        jdbc.execute("""
            INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
            VALUES
                ('task', 'project', 'https://git.example.com/team/repo', 'BRANCH', 'main', 'sha', 'image', 'QUEUED', '2026-01-01'),
                ('public', 'project', 'https://git.example.com/team/repo', 'BRANCH', 'main', 'sha', 'image', 'QUEUED', '2026-01-02')
            """);
        jdbc.execute("INSERT INTO spk_build_task_pipelines VALUES ('task', 'rev')");
        jdbc.execute("INSERT INTO spk_build_task_package_versions VALUES ('task', '1.0-2')");
        jdbc.execute("INSERT INTO spk_build_recipe_digests VALUES ('task', 'digest')");
        jdbc.execute("INSERT INTO spk_build_automatic_tasks VALUES ('task')");
        jdbc.execute("""
            INSERT INTO upstream_git_credentials (id, name, origin, username, encrypted_secret)
            VALUES ('credential', 'Test', 'https://git.example.com', 'test', 'fixture')
            """);
        jdbc.execute("INSERT INTO spk_build_task_git_sources VALUES ('task', 'credential'), ('public', NULL)");
        jdbc.execute("INSERT INTO spk_artifacts VALUES ('package', 'demo', '1.0-1', 'noarch', 'Demo', 'sha', 12, 'PUBLISHED', '2026-01-01')");
        jdbc.execute("INSERT INTO spk_manual_uploads VALUES ('package')");
        jdbc.execute("INSERT INTO spk_publication_events VALUES ('event', 'package', 'APPROVED', 'PUBLISHED', 'admin', '2026-01-01')");
        jdbc.execute("INSERT INTO spk_build_automation VALUES ('project', 'rev', '1.0', 3, 1)");
        jdbc.execute("INSERT INTO spk_build_automation_queue VALUES ('project', 1)");
        jdbc.execute("INSERT INTO spk_build_automation_release VALUES ('project', '7.2-64570')");

        migrate(dataSource);
        assertEquals(5,
            jdbc.queryForObject("PRAGMA user_version", Integer.class));
        assertEquals(44, tableCount(jdbc));
        assertEquals(List.of("CONTAINER_ALLOWED|1|.spk", "NATIVE_PREFERRED|0|"),
            jdbc.queryForList("""
                SELECT deployment_policy || '|' || include_prereleases || '|' || COALESCE(release_asset_suffix, '')
                FROM upstream_projects ORDER BY id DESC
                """,
                String.class));
        assertEquals(List.of("2|before|after", "1||"),
            jdbc.queryForList("""
                SELECT schema_version || '|' || COALESCE(pre_upgrade, '') || '|' || COALESCE(post_upgrade, '')
                FROM spk_build_pipeline_revisions ORDER BY id DESC
                """,
                String.class));
        assertEquals("rev|1.0-2|digest|1|1|credential",
            jdbc.queryForObject("""
                SELECT pipeline_revision_id || '|' || package_version || '|' || recipe_sha256 || '|' ||
                    automatic_task || '|' || https_git_required || '|' || git_credential_id
                FROM spk_build_tasks WHERE id = 'task'
                """,
                String.class));
        assertEquals(1,
            jdbc.queryForObject("SELECT https_git_required FROM spk_build_tasks WHERE id = 'public'",
                Integer.class));
        assertNull(jdbc.queryForObject("SELECT git_credential_id FROM spk_build_tasks WHERE id = 'public'",
                String.class));
        assertEquals(1,
            jdbc.queryForObject("SELECT manual_upload FROM spk_artifacts",
                Integer.class));
        assertEquals("1|7.2-64570",
            jdbc.queryForObject("SELECT keep_latest || '|' || publish_firmware FROM spk_build_automation",
                String.class));
        assertEquals("PUBLISHED",
            jdbc.queryForObject("SELECT new_state FROM spk_publication_events",
                String.class));
        assertEquals("build|shell",
            jdbc.queryForObject("SELECT name || '|' || executor FROM spk_build_pipeline_stages",
                String.class));
        try (Connection connection = dataSource.getConnection();
            Statement statement = connection.createStatement()) {
            SQLiteException artifactConstraint = assertThrows(SQLiteException.class,
                () ->
                    statement.executeUpdate("DELETE FROM spk_artifacts WHERE id = 'package'"));
            assertEquals(SQLiteErrorCode.SQLITE_CONSTRAINT_FOREIGNKEY,
                artifactConstraint.getResultCode());
            SQLiteException revisionConstraint = assertThrows(SQLiteException.class,
                () ->
                    statement.executeUpdate("DELETE FROM spk_build_pipeline_revisions WHERE id = 'rev'"));
            assertEquals(SQLiteErrorCode.SQLITE_CONSTRAINT_FOREIGNKEY,
                revisionConstraint.getResultCode());
        }
        migrate(dataSource);
        assertEquals(44, tableCount(jdbc));
    }

    @Test
    void keepsLegacyTablesIfMigrationWouldLoseData() throws Exception {
        DataSource dataSource = legacyDatabase();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("INSERT INTO spk_build_recipe_digests VALUES ('missing-task', 'digest')");

        assertThrows(BeanCreationException.class, () -> migrate(dataSource));
        assertEquals(0,
            jdbc.queryForObject("PRAGMA user_version", Integer.class));
        assertEquals(57, tableCount(jdbc));
        assertEquals("digest",
            jdbc.queryForObject("SELECT recipe_sha256 FROM spk_build_recipe_digests",
                String.class));
    }

    private DataSource legacyDatabase() throws Exception {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + directory.resolve("legacy.db"));
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                new ClassPathResource("db/migration/V001__baseline.sql"));
        }
        return dataSource;
    }

    private void migrate(DataSource dataSource) {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> dataSource);
            context.register(SqliteMigrations.class);
            context.refresh();
        }
    }

    private int tableCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sqlite_schema WHERE type = 'table'",
            Integer.class);
    }
}
