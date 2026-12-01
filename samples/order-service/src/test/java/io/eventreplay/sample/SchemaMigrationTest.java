package io.eventreplay.sample;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SchemaMigrationTest extends PostgresTestSupport {
    @Test
    void migratesAnEmptyPostgresDatabaseAndPreservesExactNumericValues() {
        assertTrue(jdbc.queryForObject("SELECT version()", String.class).startsWith("PostgreSQL 18.7"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        jdbc.update("INSERT INTO orders VALUES (?, 'CREATED', NULL, NULL, 0)", "schema-test");
        jdbc.update("INSERT INTO payments VALUES (?, ?, 'AUTHORISED', 'GBP', ?, 0)",
                "payment-test", "schema-test", new BigDecimal("9007199254740993.01"));
        assertEquals(new BigDecimal("9007199254740993.01"),
                jdbc.queryForObject("SELECT authorised_amount FROM payments", BigDecimal.class));
    }
}
