package akoma;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;

import akoma.dao.BookingDao;
import akoma.dao.MemberDao;
import akoma.db.ConstraintViolationException;
import akoma.db.Database;
import akoma.db.SessionFullException;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

/**
 * Automated checks for the data-access layer. Plain Java, no framework, exit code 0 = pass, 1 = fail.
 * Needs the database loaded (tools/rebuild_db.ps1) and AKOMA_DB_* set. It cleans up the rows it creates.
 */
public final class DaoTest {

    private static final String USER = "DaoTest (automated)";
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        Database db = Database.fromEnvironment();
        MemberDao members = new MemberDao(db, USER);
        BookingDao bookings = new BookingDao(db, USER);
        String tag = String.valueOf(System.currentTimeMillis());

        memberCrud(members, tag);
        memberRules(members, tag);
        bookingCrudAndHistory(db, members, bookings, tag);
        capacityRule(db, members, bookings, tag);
        injectionIsInert(members);
        auditRecordsTheActingUser(db);

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---------------------------------------------------------------- member

    private static void memberCrud(MemberDao members, String tag) {
        String email = "t." + tag + "@example.com";
        Member created = members.create(new Member(null, "Test Member", email, "0200000001", LocalDate.of(2025, 2, 28)));
        check("member create returns a generated id", created.memberId() != null && created.memberId() > 0);
        check("member read by id returns the same data", members.findById(created.memberId()).orElseThrow().equals(created));
        check("member read by email ignores letter case", members.findByEmail(email.toUpperCase()).isPresent());
        check("member list contains it", members.findAll().stream().anyMatch(m -> m.memberId().equals(created.memberId())));

        Member changed = new Member(created.memberId(), "Test Member Renamed", email, "0200000002", created.joinedOn());
        check("member update reports true", members.update(changed));
        check("member update is stored", members.findById(created.memberId()).orElseThrow().equals(changed));
        check("phone keeps its leading zero", members.findById(created.memberId()).orElseThrow().phone().startsWith("0"));

        check("member delete reports true", members.delete(created.memberId()));
        check("deleted member is gone", members.findById(created.memberId()).isEmpty());
        check("deleting a missing member reports false", !members.delete(created.memberId()));
        check("updating a missing member reports false", !members.update(changed));
        check("update without an id is rejected",
                throwsIllegalArgument(() -> members.update(new Member(null, "x", "x@example.com", "0", LocalDate.now()))));
    }

    private static void memberRules(MemberDao members, String tag) {
        String email = "r." + tag + "@example.com";
        Member first = members.create(new Member(null, "Rule Member", email, "0200000003", LocalDate.of(2025, 2, 28)));
        int before = members.findAll().size();
        check("same email in capitals is refused", throwsConstraint(() ->
                members.create(new Member(null, "Rule Member Again", email.toUpperCase(), "0200000004", LocalDate.of(2025, 2, 28)))));
        check("a refused create leaves nothing behind (rolled back)", members.findAll().size() == before);
        check("member with a bad email is refused", throwsConstraint(() ->
                members.create(new Member(null, "Bad Email", "no-at-sign", "0200000005", LocalDate.of(2025, 2, 28)))));
        members.delete(first.memberId());
    }

    // ---------------------------------------------------------------- booking

    private static void bookingCrudAndHistory(Database db, MemberDao members, BookingDao bookings, String tag) {
        Member m = members.create(new Member(null, "Booking Tester", "b." + tag + "@example.com", "0200000006", LocalDate.of(2025, 2, 28)));
        int session = sessionIdAt(db, "Yoga", "2025-02-28 18:00");

        Booking b = bookings.create(m.memberId(), session);
        check("booking create returns BOOKED with an id", b.bookingId() > 0 && b.status() == BookingStatus.BOOKED);
        check("booking read by id", bookings.findById(b.bookingId()).orElseThrow().equals(b));
        check("member's booking list has it", bookings.findByMember(m.memberId()).size() == 1);
        check("booking the same session twice is refused (duplicate, not 'full')", throwsDuplicateNotFull(() -> bookings.create(m.memberId(), session)));

        check("cancel reports true", bookings.updateStatus(b.bookingId(), BookingStatus.CANCELLED));
        check("cancelled row is kept as history", bookings.findById(b.bookingId()).orElseThrow().status() == BookingStatus.CANCELLED);
        check("re-booking sets BOOKED again", bookings.updateStatus(b.bookingId(), BookingStatus.BOOKED)
                && bookings.findById(b.bookingId()).orElseThrow().status() == BookingStatus.BOOKED);
        check("status update on a missing booking reports false", !bookings.updateStatus(-1, BookingStatus.CANCELLED));

        check("member with bookings cannot be deleted", throwsConstraint(() -> members.delete(m.memberId())));
        check("booking delete reports true", bookings.delete(b.bookingId()));
        check("deleted booking is gone", bookings.findById(b.bookingId()).isEmpty());
        check("member can be deleted once nothing depends on it", members.delete(m.memberId()));
    }

    private static void capacityRule(Database db, MemberDao members, BookingDao bookings, String tag) {
        int fullSession = sessionIdAt(db, "Strength", "2025-02-07 12:00");   // 8 of 8 in the seed data
        Member a = members.create(new Member(null, "Cap A", "ca." + tag + "@example.com", "0200000007", LocalDate.of(2025, 2, 28)));
        Member b = members.create(new Member(null, "Cap B", "cb." + tag + "@example.com", "0200000008", LocalDate.of(2025, 2, 28)));
        try {
            check("a full class refuses a booking with SessionFullException", throwsSessionFull(() -> bookings.create(a.memberId(), fullSession)));

            // A scratch 1-seat session far in the future, removed at the end.
            int one = insertScratchSession(db);
            try {
                Booking first = bookings.create(a.memberId(), one);
                check("first person takes the only seat", first.status() == BookingStatus.BOOKED);
                check("second person is refused", throwsSessionFull(() -> bookings.create(b.memberId(), one)));
                bookings.updateStatus(first.bookingId(), BookingStatus.CANCELLED);
                Booking second = bookings.create(b.memberId(), one);
                check("after a cancellation the seat can be re-booked", second.status() == BookingStatus.BOOKED);
                check("re-activating the cancelled booking is refused while the seat is taken",
                        throwsSessionFull(() -> bookings.updateStatus(first.bookingId(), BookingStatus.BOOKED)));
                bookings.delete(first.bookingId());
                bookings.delete(second.bookingId());
            } finally {
                deleteScratchSession(db, one);
            }
        } finally {
            members.delete(a.memberId());
            members.delete(b.memberId());
        }
    }

    // ---------------------------------------------------------------- safety and audit

    private static void injectionIsInert(MemberDao members) {
        int before = members.findAll().size();
        check("injection text in a lookup finds nothing", members.findByEmail("x' OR '1'='1").isEmpty());
        check("injection text with DROP does not run", members.findByEmail("'; DROP TABLE member; --").isEmpty());
        check("member table is untouched afterwards", members.findAll().size() == before);
    }

    private static void auditRecordsTheActingUser(Database db) {
        int count = db.inTransaction(USER, c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT count(*) FROM audit_log WHERE changed_by = ? AND table_name = 'booking'")) {
                ps.setString(1, USER);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        });
        check("audit log recorded this test's bookings under the acting user's name", count > 0);
    }

    // ---------------------------------------------------------------- helpers

    private static int sessionIdAt(Database db, String className, String startsAt) {
        return db.inTransaction(USER, c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT s.session_id FROM class_session s JOIN class_type ct ON ct.class_type_id = s.class_type_id"
                            + " WHERE ct.name = ? AND s.starts_at = ?::timestamp")) {
                ps.setString(1, className);
                ps.setString(2, startsAt);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        });
    }

    private static int insertScratchSession(Database db) {
        return db.inTransaction(USER, c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity)"
                            + " SELECT ct.class_type_id, t.trainer_id, ?::timestamp, 1"
                            + "   FROM class_type ct, trainer t WHERE ct.name = 'Yoga' AND t.full_name = 'Comfort A.'"
                            + " RETURNING session_id")) {
                ps.setString(1, "2030-01-01 10:00");
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        });
    }

    private static void deleteScratchSession(Database db, int sessionId) {
        db.inTransaction(USER, c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM class_session WHERE session_id = ?")) {
                ps.setInt(1, sessionId);
                return ps.executeUpdate();
            }
        });
    }

    private static boolean throwsConstraint(Runnable r) {
        try {
            r.run();
            return false;
        } catch (ConstraintViolationException e) {
            return true;
        }
    }

    private static boolean throwsSessionFull(Runnable r) {
        try {
            r.run();
            return false;
        } catch (SessionFullException e) {
            return true;
        }
    }

    private static boolean throwsDuplicateNotFull(Runnable r) {
        try {
            r.run();
            return false;
        } catch (SessionFullException e) {
            return false;
        } catch (ConstraintViolationException e) {
            return true;
        }
    }

    private static boolean throwsIllegalArgument(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }
}
