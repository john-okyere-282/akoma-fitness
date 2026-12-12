package akoma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import akoma.model.AuditEntry;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

class SafetyAndAuditTest {

    private static final int AUDIT_ROWS_TO_READ = 20;

    private Fixtures data;

    @BeforeEach
    void setUp() {
        data = new Fixtures();
    }

    @AfterEach
    void tearDown() {
        data.cleanUp();
    }

    @Test
    void injectionTextInALookupMatchesNothingAndLeavesTheTableIntact() {
        int membersBefore = data.members.findAll().size();

        assertTrue(data.members.findByEmail("x' OR '1'='1").isEmpty());
        assertTrue(data.members.findByEmail("'; DROP TABLE member; --").isEmpty());

        assertEquals(membersBefore, data.members.findAll().size());
    }

    @Test
    void theAuditLogNamesTheActingUserTheTableTheActionAndTheRow() {
        Member member = data.newMember("audited");
        Booking booking = data.bookings.create(member.memberId(), data.newSession(1));
        data.bookings.updateStatus(booking.bookingId(), BookingStatus.CANCELLED);

        List<AuditEntry> entries =
                data.audit.findRecentByUser(Fixtures.TEST_USER, AUDIT_ROWS_TO_READ);

        String bookingKey = String.valueOf(booking.bookingId());
        assertTrue(entries.contains(
                new AuditEntry("booking", bookingKey, "INSERT", Fixtures.TEST_USER)), "insert row");
        assertTrue(entries.contains(
                new AuditEntry("booking", bookingKey, "UPDATE", Fixtures.TEST_USER)), "update row");
    }
}
