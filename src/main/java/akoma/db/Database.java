package akoma.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/**
 * Opens connections and runs a unit of work in one transaction.
 *
 * <p>Every DAO goes through {@link #inTransaction}, so resource handling lives in one place:
 * the connection is always closed (try-with-resources), the work is committed on success and
 * rolled back on any failure, and the name of the person acting is passed to the database so
 * the audit log records who made the change.
 */
public final class Database {

    /** A piece of work that uses an open connection. */
    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private final String url;
    private final String user;
    private final String password;

    public Database(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /** Reads AKOMA_DB_URL, AKOMA_DB_USER and AKOMA_DB_PASSWORD. Nothing secret is stored in code. */
    public static Database fromEnvironment() {
        return new Database(
                env("AKOMA_DB_URL", "jdbc:postgresql://localhost:5432/akoma_fitness"),
                env("AKOMA_DB_USER", "postgres"),
                env("AKOMA_DB_PASSWORD", ""));
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    /**
     * Runs {@code work} in a single transaction as {@code actingUser}.
     * The name is stored with {@code set_config(..., true)}, so it applies to this transaction only
     * and the audit triggers can read it.
     */
    public <T> T inTransaction(String actingUser, SqlWork<T> work) {
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setAutoCommit(false);
            try {
                setActingUser(connection, actingUser);
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException e) {
                rollbackQuietly(connection, e);
                throw translate(e);
            } catch (RuntimeException e) {
                rollbackQuietly(connection, e);
                throw e;
            }
        } catch (SQLException e) {
            throw translate(e);    // failed to connect or to close
        }
    }

    private static void setActingUser(Connection connection, String actingUser) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT set_config('app.user', ?, true)")) {
            ps.setString(1, actingUser);
            ps.execute();
        }
    }

    private static void rollbackQuietly(Connection connection, Exception cause) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            cause.addSuppressed(rollbackFailure);   // keep the original error as the main one
        }
    }

    /** Turns a database error into an exception that says what went wrong in business terms. */
    static DataAccessException translate(SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        String constraint = null;
        String message = e.getMessage();
        if (e instanceof PSQLException pe) {
            ServerErrorMessage server = pe.getServerErrorMessage();
            if (server != null) {
                constraint = server.getConstraint();
                message = server.getMessage();      // the short text, without the PL/pgSQL "Where:" lines
            }
        }
        if ("session_capacity".equals(constraint)) {
            return new SessionFullException(message, e);
        }
        return switch (state) {
            case "23505" -> new ConstraintViolationException("Already exists: " + message, e);
            case "23503" -> new ConstraintViolationException(
                    "Blocked because other records depend on it (history is kept): " + message, e);
            case "23514", "23P01", "23502" -> new ConstraintViolationException(
                    "Rejected by a business rule: " + message, e);
            default -> new DataAccessException("Database error (" + state + "): " + message, e);
        };
    }
}
