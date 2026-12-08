package kbackup.server.service;

import org.springframework.jdbc.core.JdbcTemplate;

/** Adds columns introduced after the first release to existing databases (schema.sql only creates missing tables). */
final class Migrations {
    private Migrations() {}

    static void ensureColumn(JdbcTemplate jdbc, String table, String column, String ddl) {
        try {
            jdbc.queryForList("SELECT " + column + " FROM " + table + " LIMIT 1");
        } catch (org.springframework.dao.DataAccessException e) {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + ddl);
        }
    }
}
