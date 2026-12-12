package akoma.dao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDateTime;

import akoma.db.DataAccessException;
import akoma.db.Database;

/** Looks up class sessions, so no other class has to write SQL against class_session. */
public final class SessionDao {

    private final Database database;
    private final String actingUser;

    public SessionDao(Database database, String actingUser) {
        this.database = database;
        this.actingUser = actingUser;
    }

    /**
     * Finds the session of one class type that starts at an exact time.
     *
     * @throws DataAccessException naming the class and time if no such session exists
     */
    public int findIdByClassAndStart(String className, LocalDateTime startsAt) {
        String sql = "SELECT s.session_id FROM class_session s"
                + " JOIN class_type ct ON ct.class_type_id = s.class_type_id"
                + " WHERE ct.name = ? AND s.starts_at = ?";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, className);
                statement.setTimestamp(2, Timestamp.valueOf(startsAt));
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        throw new DataAccessException(
                                "No " + className + " session starts at " + startsAt);
                    }
                    return rows.getInt("session_id");
                }
            }
        });
    }
}
