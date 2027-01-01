package com.orgask.testsupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Postgres and SpiceDB for integration tests, shared by all tests in a JVM.
 *
 * <p>Resolution order for each service:
 * <ol>
 *   <li>Existing servers named by environment variables (local development without Docker):
 *       {@code ORGASK_TEST_PG_HOST}, {@code ORGASK_TEST_PG_PORT}, {@code ORGASK_TEST_PG_ADMIN_USER},
 *       {@code ORGASK_TEST_PG_ADMIN_PASSWORD}; {@code ORGASK_TEST_SPICEDB_ENDPOINT},
 *       {@code ORGASK_TEST_SPICEDB_KEY}.</li>
 *   <li>Testcontainers, if Docker is available.</li>
 *   <li>Otherwise the calling test is skipped, or fails if {@code ORGASK_REQUIRE_INTEGRATION=true} (CI).</li>
 * </ol>
 *
 * <p>The database is created fresh per JVM, owned by a non-superuser role ({@value #APP_ROLE}),
 * and migrated with Flyway as that role. Superusers bypass row-level security, so tests must never
 * connect as one.
 */
public final class TestInfrastructure {

    public static final String POSTGRES_IMAGE = "pgvector/pgvector:pg18";
    public static final String SPICEDB_IMAGE = "authzed/spicedb:v1.57.1";
    public static final String APP_ROLE = "orgask_app";
    private static final String APP_PASSWORD = "orgask_app";
    private static final String CONTAINER_SPICEDB_KEY = "integration-test-key";

    /** A migrated database, accessed as the application role. */
    public record Database(String jdbcUrl, String username, String password) {
        public DataSource dataSource() {
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setUrl(jdbcUrl);
            dataSource.setUser(username);
            dataSource.setPassword(password);
            return dataSource;
        }
    }

    /** A SpiceDB gRPC endpoint (plaintext). */
    public record SpiceDb(String endpoint, String presharedKey) {}

    private record PostgresServer(String host, int port, String adminUser, String adminPassword) {
        String url(String database) {
            return "jdbc:postgresql://" + host + ":" + port + "/" + database;
        }
    }

    private static Database database;
    private static SpiceDb spiceDb;

    private TestInfrastructure() {}

    public static synchronized Database database() {
        if (database == null) {
            database = createDatabase(postgresServer());
        }
        return database;
    }

    /** A migrated database that nothing else uses, for what can only be tried on an empty one. */
    public static Database newDatabase() {
        return createDatabase(postgresServer());
    }

    /** The same database as a superuser, which OrgAsk must never be. Only to test that it notices. */
    public static Database asSuperuser(Database database) {
        PostgresServer server = postgresServer();
        return new Database(database.jdbcUrl(), server.adminUser(), server.adminPassword());
    }

    public static synchronized SpiceDb spiceDb() {
        if (spiceDb == null) {
            spiceDb = startSpiceDb();
        }
        return spiceDb;
    }

    private static PostgresServer postgresServer() {
        String host = System.getenv("ORGASK_TEST_PG_HOST");
        if (host != null) {
            return new PostgresServer(host,
                    Integer.parseInt(env("ORGASK_TEST_PG_PORT", "5432")),
                    env("ORGASK_TEST_PG_ADMIN_USER", "postgres"),
                    env("ORGASK_TEST_PG_ADMIN_PASSWORD", ""));
        }
        requireDocker("Postgres");
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(POSTGRES_IMAGE))
                .withEnv("POSTGRES_PASSWORD", "postgres")
                .withExposedPorts(5432)
                .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2));
        container.start();
        return new PostgresServer(container.getHost(), container.getMappedPort(5432), "postgres", "postgres");
    }

    private static Database createDatabase(PostgresServer server) {
        String name = "orgask_it_" + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextLong()).toLowerCase(Locale.ROOT);
        try (Connection admin = DriverManager.getConnection(server.url("postgres"), server.adminUser(), server.adminPassword());
             Statement statement = admin.createStatement()) {
            statement.execute("""
                    do $$ begin
                      if not exists (select from pg_roles where rolname = '%s') then
                        create role %s login password '%s' nosuperuser nobypassrls;
                      end if;
                    end $$""".formatted(APP_ROLE, APP_ROLE, APP_PASSWORD));
            statement.execute("create database " + name + " owner " + APP_ROLE);
        } catch (SQLException e) {
            throw new IllegalStateException("could not create test database", e);
        }
        try (Connection admin = DriverManager.getConnection(server.url(name), server.adminUser(), server.adminPassword());
             Statement statement = admin.createStatement()) {
            statement.execute("create extension if not exists vector");
            statement.execute("create extension if not exists btree_gist");
        } catch (SQLException e) {
            throw new IllegalStateException("could not create extensions in " + name, e);
        }
        Database created = new Database(server.url(name), APP_ROLE, APP_PASSWORD);
        Flyway.configure()
                .dataSource(created.jdbcUrl(), created.username(), created.password())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        return created;
    }

    private static SpiceDb startSpiceDb() {
        String endpoint = System.getenv("ORGASK_TEST_SPICEDB_ENDPOINT");
        if (endpoint != null) {
            return new SpiceDb(endpoint, env("ORGASK_TEST_SPICEDB_KEY", ""));
        }
        requireDocker("SpiceDB");
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(SPICEDB_IMAGE))
                .withCommand("serve", "--grpc-preshared-key", CONTAINER_SPICEDB_KEY, "--datastore-engine", "memory",
                        "--http-enabled=false", "--metrics-enabled=false")
                .withExposedPorts(50051)
                .waitingFor(Wait.forLogMessage(".*grpc server started serving.*", 1));
        container.start();
        return new SpiceDb(container.getHost() + ":" + container.getMappedPort(50051), CONTAINER_SPICEDB_KEY);
    }

    private static void requireDocker(String service) {
        if (DockerClientFactory.instance().isDockerAvailable()) {
            return;
        }
        String message = "No " + service + " for integration tests: Docker is unavailable and ORGASK_TEST_* "
                + "environment variables are not set";
        if (Boolean.parseBoolean(System.getenv("ORGASK_REQUIRE_INTEGRATION"))) {
            throw new IllegalStateException(message);
        }
        Assumptions.abort(message);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null ? fallback : value;
    }
}
