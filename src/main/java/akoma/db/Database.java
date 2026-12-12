package akoma.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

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

    /** Constraint name the capacity trigger raises (see sql/01_schema.sql). */
    static final String CAPACITY_CONSTRAINT = "session_capacity";

    private static final Logger LOGGER = Logger.getLogger(Database.class.getName());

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

    /**
     * Reads AKOMA_DB_URL, AKOMA_DB_USER and AKOMA_DB_PASSWORD. All three are required, so a
     * missing setting fails here with a clear message instead of as an authentication error later.
     * Use an application role that can only read and write these tables, not a superuser.
     *
     * @throws IllegalStateException if a variable is missing or blank
     */
    public static Database fromEnvironment() {
        return new Database(
                requiredEnv("AKOMA_DB_URL"),
                requiredEnv("AKOMA_DB_USER"),
                requiredEnv("AKOMA_DB_PASSWORD"));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Environment variable " + name + " is not set. See 'Run it' in the README.");
        }
        return value;
    }

    /**
     * Runs {@code work} in a single transaction as {@code actingUser}.
     * The name is stored with {@code set_config(..., true)}, so it applies to this transaction
     * only and the audit triggers can read it.
     *
     * @throws DataAccessException if the database refuses or fails the work
     */
    public <T> T inTransaction(String actingUser, SqlWork<T> work) {
        if (actingUser == null || actingUser.isBlank()) {
            throw new IllegalArgumentException(
                    "actingUser is required so the audit log can name them");
        }
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                setActingUser(connection, actingUser);
                T result = work.run(connection);
                connection.commit();
                committed = true;
                return result;
            } catch (SQLException e) {
                throw translate(e);
            } finally {
                if (!committed) {
                    rollbackQuietly(connection);
                }
            }
        } catch (SQLException e) {
            throw translate(e);    // failed to connect or to close
        }
    }

    private static void setActingUser(Connection connection, String actingUser)
            throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT set_config('app.user', ?, true)")) {
            statement.setString(1, actingUser);
            statement.execute();
        }
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            LOGGER.log(Level.WARNING,
                    "Rollback failed; the original error is reported", rollbackFailure);
        }
    }

    /** Turns a database error into an exception that says what went wrong in business terms. */
    static DataAccessException translate(SQLException error) {
        String state = error.getSQLState() == null ? "" : error.getSQLState();
        String constraint = null;
        String message = error.getMessage();
        // Only the PostgreSQL driver exposes the constraint name and the short server message.
        if (error instanceof PSQLException postgresError) {
            ServerErrorMessage server = postgresError.getServerErrorMessage();
            if (server != null) {
                constraint = server.getConstraint();
                message = server.getMessage();   // short text, without the PL/pgSQL "Where:" lines
            }
        }
        if (CAPACITY_CONSTRAINT.equals(constraint)) {
            return new SessionFullException(message, error);
        }
        return switch (state) {
            case "23505" -> new ConstraintViolationException("Already exists: " + message, error);
            case "23503" -> new ConstraintViolationException(
                    "Blocked because other records depend on it (history is kept): "
                            + message, error);
            case "23514", "23P01", "23502" -> new ConstraintViolationException(
                    "Rejected by a business rule: " + message, error);
            default -> new DataAccessException("Database error (" + state + "): " + message, error);
        };
    }
}
