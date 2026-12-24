package com.multiclouddrive.db;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class SchemaMigrationIntegrationTest {

    private static final Set<String> EXPECTED_TABLES = Set.of(
            "storage_source",
            "file_object",
            "virtual_node",
            "operation_snapshot",
            "dedup_task",
            "dedup_group",
            "dedup_group_item",
            "storage_health_log"
    );

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldMigrateAllEightTables() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class
        );
        assertThat(tables).containsAll(EXPECTED_TABLES);

        Integer v1SuccessCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success = true",
                Integer.class
        );
        assertThat(v1SuccessCount).isEqualTo(1);
    }

    @Test
    void shouldEnforcePartialUniqueIndexOnVirtualNode() {
        String testName = "__init_test_dir__";
        String testPath = "/" + testName;
        try {
            jdbcTemplate.update(
                    "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, status) VALUES (0, 'DIR', ?, ?, 'ACTIVE')",
                    testName, testPath
            );

            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, status) VALUES (0, 'DIR', ?, ?, 'ACTIVE')",
                    testName, testPath
            )).isInstanceOf(DataIntegrityViolationException.class);

            int recycledInserted = jdbcTemplate.update(
                    "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, status) VALUES (0, 'DIR', ?, ?, 'RECYCLED')",
                    testName, testPath
            );
            assertThat(recycledInserted).isEqualTo(1);
        } finally {
            jdbcTemplate.update("DELETE FROM virtual_node WHERE name = ?", testName);
        }
    }

    @Test
    void shouldEnforceFileObjectCheckConstraintOnVirtualNode() {
        String testName = "__init_test_file__.txt";
        String testPath = "/" + testName;
        try {
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, file_object_id, status) VALUES (0, 'FILE', ?, ?, NULL, 'ACTIVE')",
                    testName, testPath
            )).isInstanceOf(DataIntegrityViolationException.class);

            int purgedInserted = jdbcTemplate.update(
                    "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, file_object_id, status) VALUES (0, 'FILE', ?, ?, NULL, 'PURGED')",
                    testName, testPath
            );
            assertThat(purgedInserted).isEqualTo(1);
        } finally {
            jdbcTemplate.update("DELETE FROM virtual_node WHERE name = ?", testName);
        }
    }
}
