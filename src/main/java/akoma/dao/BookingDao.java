package akoma.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import akoma.db.Database;
import akoma.model.Booking;
import akoma.model.BookingStatus;

/**
 * Create, read, update and delete for bookings.
 * The Java code does NOT check capacity. The database trigger does, and a full class surfaces as
 * {@link akoma.db.SessionFullException}. That is deliberate: a check in Java could be skipped by another program.
 */
public final class BookingDao {

    private static final String COLUMNS = "booking_id, member_id, session_id, booked_at, status";

    private final Database db;
    private final String actingUser;

    public BookingDao(Database db, String actingUser) {
        this.db = db;
        this.actingUser = actingUser;
    }

    /** Create: books a member into a session. Throws SessionFullException if the class is full. */
    public Booking create(int memberId, int sessionId) {
        String sql = "INSERT INTO booking (member_id, session_id) VALUES (?, ?) RETURNING " + COLUMNS;
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setInt(1, memberId);
                ps.setInt(2, sessionId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return map(rs);
                }
            }
        });
    }

    /** Read one by id. */
    public Optional<Booking> findById(int bookingId) {
        return db.inTransaction(actingUser, (Connection c) -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM booking WHERE booking_id = ?")) {
                ps.setInt(1, bookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.<Booking>empty();
                }
            }
        });
    }

    /** Read a member's whole booking history, oldest class first, cancelled rows included. */
    public List<Booking> findByMember(int memberId) {
        String sql = "SELECT b.booking_id, b.member_id, b.session_id, b.booked_at, b.status"
                + " FROM booking b JOIN class_session s ON s.session_id = b.session_id"
                + " WHERE b.member_id = ? ORDER BY s.starts_at";
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setInt(1, memberId);
                try (ResultSet rs = ps.executeQuery()) {
                    List<Booking> bookings = new ArrayList<>();
                    while (rs.next()) {
                        bookings.add(map(rs));
                    }
                    return bookings;
                }
            }
        });
    }

    /**
     * Update the status. Cancelling frees the spot and keeps the row. Setting BOOKED again re-checks capacity.
     * Returns false when no booking has that id.
     */
    public boolean updateStatus(int bookingId, BookingStatus status) {
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE booking SET status = ? WHERE booking_id = ?")) {
                ps.setString(1, status.name());
                ps.setInt(2, bookingId);
                return ps.executeUpdate() == 1;
            }
        });
    }

    /**
     * Delete. Allowed by the database and recorded in the audit log, but the normal way to undo a booking is
     * {@link #updateStatus} to CANCELLED, which keeps the history.
     */
    public boolean delete(int bookingId) {
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM booking WHERE booking_id = ?")) {
                ps.setInt(1, bookingId);
                return ps.executeUpdate() == 1;
            }
        });
    }

    private static Booking map(ResultSet rs) throws SQLException {
        return new Booking(
                rs.getInt("booking_id"),
                rs.getInt("member_id"),
                rs.getInt("session_id"),
                rs.getTimestamp("booked_at").toLocalDateTime(),
                BookingStatus.valueOf(rs.getString("status")));
    }
}
