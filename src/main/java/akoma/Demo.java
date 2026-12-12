package akoma;

import java.io.PrintStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import akoma.dao.AuditDao;
import akoma.dao.BookingDao;
import akoma.dao.MemberDao;
import akoma.dao.SessionDao;
import akoma.db.ConstraintViolationException;
import akoma.db.Database;
import akoma.db.SessionFullException;
import akoma.model.AuditEntry;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

/**
 * Runnable walk-through of the data-access layer against the seeded database.
 * It leaves the data as it found it; the audit log keeps a record of what the demo did.
 * If any step behaves differently from what the business rules promise, the demo throws and the
 * process exits with a non-zero code.
 */
public final class Demo {

    private static final String STAFF_NAME = "Demo (front desk)";
    private static final int AUDIT_ROWS_TO_SHOW = 10;
    private static final LocalDateTime EMPTY_YOGA_START = LocalDateTime.of(2025, 2, 28, 18, 0);
    private static final LocalDateTime FULL_STRENGTH_START = LocalDateTime.of(2025, 2, 7, 12, 0);

    private final PrintStream out;
    private final MemberDao members;
    private final BookingDao bookings;
    private final SessionDao sessions;
    private final AuditDao audit;

    Demo(Database database, PrintStream out) {
        this.out = out;
        this.members = new MemberDao(database, STAFF_NAME);
        this.bookings = new BookingDao(database, STAFF_NAME);
        this.sessions = new SessionDao(database, STAFF_NAME);
        this.audit = new AuditDao(database, STAFF_NAME);
    }

    public static void main(String[] args) {
        new Demo(Database.fromEnvironment(), System.out).run();
    }

    void run() {
        Member created = createMember();
        readMember(created);
        updatePhone(created);
        Booking booking = createBooking(created);
        readAndChangeBooking(created, booking);
        showCapacityRule(created);
        showProtectedHistory(created);
        showInjectionIsInert();
        deleteEverything(created, booking);
        showAudit();
    }

    private Member createMember() {
        step("1. CREATE a member");
        String email = "demo." + System.currentTimeMillis() + "@example.com";
        Member member = members.create(
                new Member(null, "Demo Member", email, "0240000000", LocalDate.of(2025, 2, 28)));
        out.println("created: " + member);
        return member;
    }

    private void readMember(Member created) {
        step("2. READ it back by id and by email (case-insensitive)");
        out.println("by id:    " + members.findById(created.memberId()).orElseThrow());
        Member byEmail = members.findByEmail(created.email().toUpperCase()).orElseThrow();
        out.println("by email: " + byEmail);
    }

    private void updatePhone(Member created) {
        step("3. UPDATE the phone number");
        Member changed = new Member(created.memberId(), created.fullName(), created.email(),
                "0249999999", created.joinedOn());
        boolean updated = members.update(changed);
        String storedPhone = members.findById(created.memberId()).orElseThrow().phone();
        out.println("updated: " + updated + " -> " + storedPhone);
    }

    private Booking createBooking(Member created) {
        step("4. CREATE a booking in the empty Yoga session on 2025-02-28 18:00");
        int yogaSessionId = sessions.findIdByClassAndStart("Yoga", EMPTY_YOGA_START);
        Booking booking = bookings.create(created.memberId(), yogaSessionId);
        out.println("created: " + booking);
        return booking;
    }

    private void readAndChangeBooking(Member created, Booking booking) {
        step("5. READ the member's bookings, then UPDATE the status (cancel, then book again)");
        out.println("history: " + bookings.findByMember(created.memberId()));
        bookings.updateStatus(booking.bookingId(), BookingStatus.CANCELLED);
        out.println("after cancel: " + statusOf(booking));
        bookings.updateStatus(booking.bookingId(), BookingStatus.BOOKED);
        out.println("after re-book: " + statusOf(booking));
    }

    private void showCapacityRule(Member created) {
        step("6. The capacity rule: book the Strength class on 2025-02-07 12:00 (8 of 8 taken)");
        int strengthSessionId = sessions.findIdByClassAndStart("Strength", FULL_STRENGTH_START);
        try {
            bookings.create(created.memberId(), strengthSessionId);
        } catch (SessionFullException refused) {
            out.println("refused by the database: " + refused.getMessage());
            return;
        }
        throw new IllegalStateException("Capacity rule broken: a full class accepted a booking");
    }

    private void showProtectedHistory(Member created) {
        step("7. Protected history: try to delete the member while a booking exists");
        try {
            members.delete(created.memberId());
        } catch (ConstraintViolationException refused) {
            out.println("refused by the database: " + refused.getMessage());
            return;
        }
        throw new IllegalStateException("History rule broken: a member with bookings was deleted");
    }

    private void showInjectionIsInert() {
        step("8. SQL injection attempt is treated as plain text");
        String attack = "x' OR '1'='1";
        Optional<Member> found = members.findByEmail(attack);
        String result = found.map(Member::toString).orElse("none");
        out.println("members found for \"" + attack + "\": " + result);
        if (found.isPresent()) {
            throw new IllegalStateException("Injection text matched a member");
        }
    }

    private void deleteEverything(Member created, Booking booking) {
        step("9. DELETE the booking, then the member (now allowed, nothing depends on it)");
        out.println("booking deleted: " + bookings.delete(booking.bookingId()));
        out.println("member deleted:  " + members.delete(created.memberId()));
        out.println("member still there? " + members.findById(created.memberId()).isPresent());
    }

    private void showAudit() {
        step("10. The audit log recorded who did all of this (latest " + AUDIT_ROWS_TO_SHOW + ")");
        for (AuditEntry entry : audit.findRecentByUser(STAFF_NAME, AUDIT_ROWS_TO_SHOW)) {
            out.printf("  %-10s %-7s by %s%n",
                    entry.tableName(), entry.action(), entry.changedBy());
        }
    }

    private BookingStatus statusOf(Booking booking) {
        return bookings.findById(booking.bookingId()).orElseThrow().status();
    }

    private void step(String title) {
        out.println();
        out.println("== " + title);
    }
}
