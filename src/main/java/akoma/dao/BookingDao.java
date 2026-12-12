package akoma.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import akoma.db.DataAccessException;
import akoma.db.Database;
import akoma.model.Booking;
import akoma.model.BookingStatus;

/**
 * Create, read, update and delete for bookings.
 *
 * <p>The Java code does NOT check capacity. The database trigger does, and a full class surfaces
 * as {@link akoma.db.SessionFullException}. That is deliberate: a check in Java could be skipped
 * by any other program that writes to the database.
 */
public final class BookingDao {

    private static final String COLUMNS = "booking_id, member_id, session_id, booked_at, status";

    private final Database database;
    private final String actingUser;

    public BookingDao(Database database, String actingUser) {
        this.database = database;
        this.actingUser = actingUser;
    }

    /**
     * Books a member into a session.
     *
     * @throws akoma.db.SessionFullException if the class is at capacity
     * @throws akoma.db.ConstraintViolationException if the member already has a booking there
     */
    public Booking create(int memberId, int sessionId) {
        String sql = "INSERT INTO booking (member_id, session_id) VALUES (?, ?)"
                + " RETURNING " + COLUMNS;
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, memberId);
                statement.setInt(2, sessionId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        throw new DataAccessException("Insert returned no row for member "
                                + memberId + " in session " + sessionId);
                    }
                    return map(rows);
                }
            }
        });
    }

    public Optional<Booking> findById(int bookingId) {
        String sql = "SELECT " + COLUMNS + " FROM booking WHERE booking_id = ?";
        return database.inTransaction(actingUser, (Connection connection) -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, bookingId);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(map(rows)) : Optional.<Booking>empty();
                }
            }
        });
    }

    /** A member's whole booking history in class order, cancelled rows included. */
    public List<Booking> findByMember(int memberId) {
        String sql = "SELECT " + COLUMNS + " FROM booking JOIN class_session USING (session_id)"
                + " WHERE member_id = ? ORDER BY starts_at";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, memberId);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Booking> bookings = new ArrayList<>();
                    while (rows.next()) {
                        bookings.add(map(rows));
                    }
                    return bookings;
                }
            }
        });
    }

    /**
     * Sets the status. Cancelling frees the spot and keeps the row. Setting BOOKED again
     * re-checks capacity.
     *
     * @return false when no booking has that id
     * @throws akoma.db.SessionFullException when re-booking into a class that is now full
     */
    public boolean updateStatus(int bookingId, BookingStatus status) {
        String sql = "UPDATE booking SET status = ? WHERE booking_id = ?";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, status.name());
                statement.setInt(2, bookingId);
                return statement.executeUpdate() == 1;
            }
        });
    }

    /**
     * Deletes a booking. The database allows it and records it in the audit log, but the normal
     * way to undo a booking is {@link #updateStatus} to CANCELLED, which keeps the history.
     * A booking that has a payment cannot be deleted.
     *
     * @return false when no booking has that id
     */
    public boolean delete(int bookingId) {
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement =
                         connection.prepareStatement("DELETE FROM booking WHERE booking_id = ?")) {
                statement.setInt(1, bookingId);
                return statement.executeUpdate() == 1;
            }
        });
    }

    private static Booking map(ResultSet rows) throws SQLException {
        return new Booking(
                rows.getInt("booking_id"),
                rows.getInt("member_id"),
                rows.getInt("session_id"),
                rows.getTimestamp("booked_at").toLocalDateTime(),
                BookingStatus.valueOf(rows.getString("status")));
    }
}
