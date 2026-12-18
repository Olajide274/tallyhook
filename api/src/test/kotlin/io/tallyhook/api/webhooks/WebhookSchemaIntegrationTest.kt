// This test proves PostgreSQL itself enforces webhook tenancy, deduplication, and append-only attempts.
package io.tallyhook.api.webhooks

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID

private class SchemaPostgres : PostgreSQLContainer<SchemaPostgres>("postgres:16-alpine")

@Testcontainers(disabledWithoutDocker = true)
class WebhookSchemaIntegrationTest {
    companion object {
        @Container
        @JvmStatic
        private val postgres = SchemaPostgres()

        @BeforeAll
        @JvmStatic
        fun migrate() {
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .load()
                .migrate()
        }
    }

    @Test
    fun `migration creates the webhook tables`() {
        val count =
            query(
                "SELECT count(*) FROM information_schema.tables WHERE table_name IN " +
                    "('webhook_endpoints', 'webhook_deliveries', 'webhook_delivery_attempts')",
            )
        assertEquals(3, count)
    }

    @Test
    fun `duplicate endpoint ids within a tenant are rejected`() {
        val tenant = tenant()
        val id = insertEndpoint(tenant)
        assertSqlState("23505") { insertEndpoint(tenant, id) }
    }

    @Test
    fun `previous secret columns must be all present or all absent`() {
        val tenant = tenant()
        val id = insertEndpoint(tenant)
        assertSqlState("23514") {
            exec("UPDATE webhook_endpoints SET previous_secret_ciphertext = 'x' WHERE id = ?", id)
        }
    }

    @Test
    fun `the same event cannot be delivered twice to one endpoint`() {
        val tenant = tenant()
        val endpoint = insertEndpoint(tenant)
        val otherEndpoint = insertEndpoint(tenant)
        val event = UUID.randomUUID()
        insertDelivery(tenant, endpoint, event)
        assertSqlState("23505") { insertDelivery(tenant, endpoint, event) }
        insertDelivery(tenant, otherEndpoint, event)
    }

    @Test
    fun `a delivery cannot reference another tenants endpoint`() {
        val endpoint = insertEndpoint(tenant())
        assertSqlState("23503") { insertDelivery(tenant(), endpoint) }
    }

    @Test
    fun `invalid delivery status is rejected`() {
        val tenant = tenant()
        val endpoint = insertEndpoint(tenant)
        assertSqlState("23514") { insertDelivery(tenant, endpoint, status = "SENT") }
    }

    @Test
    fun `attempts are append only`() {
        val tenant = tenant()
        val delivery = insertDelivery(tenant, insertEndpoint(tenant))
        insertAttempt(tenant, delivery)
        val update = "UPDATE webhook_delivery_attempts SET duration_ms = 1 WHERE delivery_id = ?"
        assertSqlState("P0001") { exec(update, delivery) }
        assertSqlState("P0001") { exec("DELETE FROM webhook_delivery_attempts WHERE delivery_id = ?", delivery) }
    }

    @Test
    fun `oversized response snippets are rejected`() {
        val tenant = tenant()
        val delivery = insertDelivery(tenant, insertEndpoint(tenant))
        assertSqlState("23514") { insertAttempt(tenant, delivery, snippet = "x".repeat(513)) }
        insertAttempt(tenant, delivery, snippet = "x".repeat(512))
    }

    @Test
    fun `an attempt must belong to a delivery of the same tenant`() {
        val tenant = tenant()
        val delivery = insertDelivery(tenant, insertEndpoint(tenant))
        assertSqlState("23503") { insertAttempt(tenant(), delivery) }
    }

    private fun tenant(): String = "tenant-" + UUID.randomUUID()

    private fun insertEndpoint(
        tenant: String,
        id: UUID = UUID.randomUUID(),
    ): UUID {
        exec(
            "INSERT INTO webhook_endpoints (id, tenant_id, url, secret_ciphertext, secret_key_id) " +
                "VALUES (?, ?, 'https://hooks.example.com/x', 'cipher', 'k1')",
            id,
            tenant,
        )
        return id
    }

    private fun insertDelivery(
        tenant: String,
        endpoint: UUID,
        event: UUID = UUID.randomUUID(),
        status: String = "PENDING",
    ): UUID {
        val id = UUID.randomUUID()
        exec(
            "INSERT INTO webhook_deliveries (id, tenant_id, endpoint_id, event_id, event_type, payload, status) " +
                "VALUES (?, ?, ?, ?, 'ledger.transaction.posted', '{}'::jsonb, ?)",
            id,
            tenant,
            endpoint,
            event,
            status,
        )
        return id
    }

    private fun insertAttempt(
        tenant: String,
        delivery: UUID,
        snippet: String? = null,
    ) {
        exec(
            "INSERT INTO webhook_delivery_attempts (tenant_id, delivery_id, attempt_number, started_at, " +
                "duration_ms, status_code, outcome, response_snippet) VALUES (?, ?, 1, now(), 12, 200, 'SUCCESS', ?)",
            tenant,
            delivery,
            snippet,
        )
    }

    private fun exec(
        sql: String,
        vararg params: Any?,
    ): Int =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.prepareStatement(sql).use { statement ->
                params.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.executeUpdate()
            }
        }

    private fun query(sql: String): Int =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { result ->
                    result.next()
                    result.getInt(1)
                }
            }
        }

    private fun assertSqlState(
        expected: String,
        block: () -> Unit,
    ) {
        val failure = assertThrows(SQLException::class.java) { block() }
        assertEquals(expected, failure.sqlState)
    }
}
