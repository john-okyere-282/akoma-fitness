package akoma;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.Optional;

import akoma.dao.BookingDao;
import akoma.dao.MemberDao;
import akoma.db.ConstraintViolationException;
import akoma.db.Database;
import akoma.db.SessionFullException;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

/**
 * Runnable walk-through of the data-access layer. It leaves the data as it found it
 * (the audit log keeps a record of what the demo did, which is the point of an audit log).
 *
 * Settings come from AKOMA_DB_URL, AKOMA_DB_USER, AKOMA_DB_PASSWORD (see README).
 */
public final class Demo {

    private static final String STAFF = "Demo (front desk)";

    public static void main(String[] args) {
        Database db = Database.fromEnvironment();
        MemberDao members = new MemberDao(db, STAFF);
        BookingDao bookings = new BookingDao(db, STAFF);

        step("1. CREATE a member");
        String email = "demo." + System.currentTimeMillis() + "@example.com";
        Member created = members.create(new Member(null, "Demo Member", email, "0240000000", LocalDate.of(2025, 2, 28)));
        System.out.println("created: " + created);

        step("2. READ it back by id and by email (case-insensitive)");
        System.out.println("by id:    " + members.findById(created.memberId()).orElseThrow());
        System.out.println("by email: " + members.findByEmail(email.toUpperCase()).orElseThrow());

        step("3. UPDATE the phone number");
        Member changed = new Member(created.memberId(), created.fullName(), created.email(), "0249999999", created.joinedOn());
        System.out.println("updated: " + members.update(changed) + " -> " + members.findById(created.memberId()).orElseThrow().phone());

        step("4. CREATE a booking in the empty Yoga session on 2025-02-28 18:00");
        int emptySession = sessionIdAt(db, "Yoga", "2025-02-28 18:00");
        Booking booking = bookings.create(created.memberId(), emptySession);
        System.out.println("created: " + booking);

        step("5. READ the member's bookings, then UPDATE the status (cancel, then book again)");
        System.out.println("history: " + bookings.findByMember(created.memberId()));
        bookings.updateStatus(booking.bookingId(), BookingStatus.CANCELLED);
        System.out.println("after cancel: " + bookings.findById(booking.bookingId()).orElseThrow().status());
        bookings.updateStatus(booking.bookingId(), BookingStatus.BOOKED);
        System.out.println("after re-book: " + bookings.findById(booking.bookingId()).orElseThrow().status());

        step("6. The capacity rule: try to book the full Strength class on 2025-02-07 12:00 (8 of 8)");
        int fullSession = sessionIdAt(db, "Strength", "2025-02-07 12:00");
        try {
            bookings.create(created.memberId(), fullSession);
            System.out.println("UNEXPECTED: booking accepted");
        } catch (SessionFullException e) {
            System.out.println("refused by the database: " + e.getMessage());
        }

        step("7. Protected history: try to delete the member while a booking exists");
        try {
            members.delete(created.memberId());
            System.out.println("UNEXPECTED: member deleted");
        } catch (ConstraintViolationException e) {
            System.out.println("refused by the database: " + firstLine(e.getMessage()));
        }

        step("8. SQL injection attempt is treated as plain text");
        Optional<Member> hit = members.findByEmail("x' OR '1'='1");
        System.out.println("members found for \"x' OR '1'='1\": " + hit.map(Member::toString).orElse("none"));

        step("9. DELETE the booking, then the member (now allowed, nothing depends on it)");
        System.out.println("booking deleted: " + bookings.delete(booking.bookingId()));
        System.out.println("member deleted:  " + members.delete(created.memberId()));
        System.out.println("member still there? " + members.findById(created.memberId()).isPresent());

        step("10. The audit log recorded who did all of this");
        printAudit(db);
    }

    private static int sessionIdAt(Database db, String className, String startsAt) {
        String sql = "SELECT s.session_id FROM class_session s JOIN class_type ct ON ct.class_type_id = s.class_type_id"
                + " WHERE ct.name = ? AND s.starts_at = ?::timestamp";
        return db.inTransaction(STAFF, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, className);
                ps.setString(2, startsAt);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        });
    }

    private static void printAudit(Database db) {
        String sql = "SELECT table_name, action, changed_by FROM audit_log WHERE changed_by = ? ORDER BY audit_id";
        db.inTransaction(STAFF, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, STAFF);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        System.out.printf("  %-10s %-7s by %s%n", rs.getString(1), rs.getString(2), rs.getString(3));
                    }
                }
            }
            return null;
        });
    }

    private static void step(String title) {
        System.out.println();
        System.out.println("== " + title);
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
