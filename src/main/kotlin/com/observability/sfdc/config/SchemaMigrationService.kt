package com.observability.sfdc.config

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

@Component
@DependsOn("entityManagerFactory")
class SchemaMigrationService(
    private val jdbcTemplate: JdbcTemplate
) {
    private val logger = LoggerFactory.getLogger(SchemaMigrationService::class.java)

    private val orgScopedTables = listOf(
        "apex_classes",
        "apex_triggers",
        "apex_pages",
        "reports",
        "users",
        "logs"
    )

    @PostConstruct
    fun migrate() {
        orgScopedTables.forEach { table ->
            migrateTable(table)
        }
        migrateMetadataRevisionUnique()
        dropDebugLevelsTable()
    }

    private fun dropDebugLevelsTable() {
        if (!tableExists("debug_levels")) return
        jdbcTemplate.execute("DROP TABLE \"debug_levels\"")
        logger.info("Dropped obsolete debug_levels table")
    }

    private fun migrateMetadataRevisionUnique() {
        if (!tableExists("metadata_revision")) return
        val duplicateGroups = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*) FROM (
                SELECT entity_id, revision_no
                FROM metadata_revision
                GROUP BY entity_id, revision_no
                HAVING COUNT(*) > 1
            ) duplicates
            """.trimIndent(),
            Long::class.java
        ) ?: 0L
        if (duplicateGroups > 0) {
            logger.warn("Skipping metadata_revision unique index: $duplicateGroups legacy duplicate revision group(s) exist")
            return
        }
        jdbcTemplate.execute(
            "CREATE UNIQUE INDEX IF NOT EXISTS \"uk_metadata_revision_entity_no\" ON \"metadata_revision\" (\"entity_id\", \"revision_no\")"
        )
    }

    private fun tableExists(table: String): Boolean {
        val count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = ?",
            Long::class.java,
            table
        ) ?: 0L
        return count > 0
    }

    private fun migrateTable(table: String) {
        dropLegacyGlobalUniqueConstraints(table)
        dropLegacyGlobalUniqueIndexes(table)

        jdbcTemplate.update(
            "UPDATE \"$table\" SET org_id = 'UNKNOWN' WHERE org_id IS NULL OR org_id = ''"
        )
        jdbcTemplate.execute("ALTER TABLE \"$table\" ALTER COLUMN org_id SET NOT NULL")
        jdbcTemplate.execute(
            "CREATE UNIQUE INDEX IF NOT EXISTS \"uk_${table}_org_sfdc\" ON \"$table\" (\"org_id\", \"sfdc_id\")"
        )
        logger.info("Ensured org-scoped unique index on $table(org_id, sfdc_id)")
    }

    private fun dropLegacyGlobalUniqueConstraints(table: String) {
        val constraints = jdbcTemplate.query(
            """
            SELECT c.conname
            FROM pg_constraint c
            JOIN pg_class r ON r.oid = c.conrelid
            WHERE r.relname = ?
              AND c.contype = 'u'
              AND array_length(c.conkey, 1) = 1
              AND (
                SELECT a.attname
                FROM pg_attribute a
                WHERE a.attrelid = r.oid AND a.attnum = c.conkey[1]
              ) = 'sfdc_id'
            """.trimIndent(),
            { rs, _ -> rs.getString(1) },
            table
        )
        constraints.forEach { constraint ->
            val safeName = constraint.replace("\"", "\"\"")
            jdbcTemplate.execute("ALTER TABLE \"$table\" DROP CONSTRAINT \"$safeName\"")
            logger.warn("Dropped legacy global unique constraint $constraint on $table")
        }
    }

    private fun dropLegacyGlobalUniqueIndexes(table: String) {
        val indexes = jdbcTemplate.query(
            """
            SELECT i.relname
            FROM pg_index x
            JOIN pg_class t ON t.oid = x.indrelid
            JOIN pg_class i ON i.oid = x.indexrelid
            WHERE t.relname = ?
              AND x.indisunique
              AND NOT x.indisprimary
              AND x.indnatts = 1
              AND (
                SELECT a.attname
                FROM pg_attribute a
                WHERE a.attrelid = t.oid AND a.attnum = x.indkey[0]
              ) = 'sfdc_id'
              AND NOT EXISTS (
                SELECT 1 FROM pg_constraint c WHERE c.conindid = x.indexrelid
              )
            """.trimIndent(),
            { rs, _ -> rs.getString(1) },
            table
        )
        indexes.forEach { index ->
            val safeName = index.replace("\"", "\"\"")
            jdbcTemplate.execute("DROP INDEX \"$safeName\"")
            logger.warn("Dropped legacy global unique index $index on $table")
        }
    }
}
