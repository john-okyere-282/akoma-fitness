package akoma.dao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import akoma.db.Database;
import akoma.model.AuditEntry;

/** Read-only view of the audit log. Writing is done by database triggers, never by Java. */
public final class AuditDao {

    private final Database database;
    private final String actingUser;

    public AuditDao(Database database, String actingUser) {
        this.database = database;
        this.actingUser = actingUser;
    }

    /** The most recent changes made by one person, newest first, at most {@code limit} rows. */
    public List<AuditEntry> findRecentByUser(String changedBy, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1 but was " + limit);
        }
        String sql = "SELECT table_name, row_key, action, changed_by FROM audit_log"
                + " WHERE changed_by = ? ORDER BY audit_id DESC LIMIT ?";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, changedBy);
                statement.setInt(2, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<AuditEntry> entries = new ArrayList<>();
                    while (rows.next()) {
                        entries.add(new AuditEntry(rows.getString("table_name"),
                                rows.getString("row_key"), rows.getString("action"),
                                rows.getString("changed_by")));
                    }
                    return entries;
                }
            }
        });
    }
}
