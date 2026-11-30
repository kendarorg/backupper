package kbackup.server;

import kbackup.server.service.InventoryStore;
import kbackup.server.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.*;

/** Runs against a real MySQL; skipped when no Docker is available. */
@Testcontainers(disabledWithoutDocker = true)
class MySqlSchemaTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withUsername("root").withPassword("root").withCommand("--character-set-server=utf8mb4");

    @Test
    void schemaIsIdempotentAndStoresInventory() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        for (int i = 0; i < 2; i++) {
            try (var c = ds.getConnection()) { ScriptUtils.executeSqlScript(c, new ClassPathResource("schema.sql")); }
        }
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        InventoryStore store = new InventoryStore(jdbc);
        store.upsert(1, "Ünï/cödé.txt", "src/a.txt", 10, 1000, 2000, 2000);
        store.upsert(1, "Ünï/cödé.txt", "src/a.txt", 11, 1000, 3000, 3000);
        assertEquals(1, store.count(1));
        assertEquals(11, store.find(1, "Ünï/cödé.txt").orElseThrow().size());
        assertTrue(store.findBySource(1, "src/a.txt").isPresent());
        UserService users = new UserService(jdbc, new KBackupProperties());
        users.create("Bob", "secret", "user", false);
        assertTrue(users.authenticate("bob", "secret").isPresent());
        assertThrows(IllegalArgumentException.class, () -> users.create("bob", "secret", "user", false));
    }
}
