package akoma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import akoma.db.ConstraintViolationException;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

class BookingDaoTest {

    private static final int SPARE_SEATS = 5;

    private Fixtures data;
    private Member member;
    private int sessionId;

    @BeforeEach
    void setUp() {
        data = new Fixtures();
        member = data.newMember("booker");
        sessionId = data.newSession(SPARE_SEATS);
    }

    @AfterEach
    void tearDown() {
        data.cleanUp();
    }

    @Test
    void createReturnsABookedBookingWithAnId() {
        Booking booking = data.bookings.create(member.memberId(), sessionId);

        assertTrue(booking.bookingId() > 0);
        assertEquals(BookingStatus.BOOKED, booking.status());
        assertEquals(sessionId, booking.sessionId());
    }

    @Test
    void readByIdAndByMemberReturnTheBooking() {
        Booking booking = data.bookings.create(member.memberId(), sessionId);

        assertEquals(booking, data.bookings.findById(booking.bookingId()).orElseThrow());
        assertEquals(1, data.bookings.findByMember(member.memberId()).size());
    }

    @Test
    void bookingTheSameSessionTwiceIsReportedAsADuplicateNotAsFull() {
        data.bookings.create(member.memberId(), sessionId);

        ConstraintViolationException thrown = assertThrows(ConstraintViolationException.class,
                () -> data.bookings.create(member.memberId(), sessionId));

        assertEquals(ConstraintViolationException.class, thrown.getClass());
        assertTrue(thrown.getMessage().startsWith("Already exists"), thrown.getMessage());
    }

    @Test
    void cancelKeepsTheRowAndRebookingRestoresIt() {
        Booking booking = data.bookings.create(member.memberId(), sessionId);

        assertTrue(data.bookings.updateStatus(booking.bookingId(), BookingStatus.CANCELLED));
        assertEquals(BookingStatus.CANCELLED,
                data.bookings.findById(booking.bookingId()).orElseThrow().status());

        assertTrue(data.bookings.updateStatus(booking.bookingId(), BookingStatus.BOOKED));
        assertEquals(BookingStatus.BOOKED,
                data.bookings.findById(booking.bookingId()).orElseThrow().status());
    }

    @Test
    void statusUpdateOnAMissingBookingReportsFalse() {
        assertFalse(data.bookings.updateStatus(-1, BookingStatus.CANCELLED));
    }

    @Test
    void aMemberWithBookingsCannotBeDeletedUntilTheBookingIsGone() {
        Booking booking = data.bookings.create(member.memberId(), sessionId);

        ConstraintViolationException thrown = assertThrows(ConstraintViolationException.class,
                () -> data.members.delete(member.memberId()));
        assertTrue(thrown.getMessage().contains("history is kept"), thrown.getMessage());

        assertTrue(data.bookings.delete(booking.bookingId()));
        assertTrue(data.bookings.findById(booking.bookingId()).isEmpty());
        assertTrue(data.members.delete(member.memberId()));
    }

    @Test
    void deletingAMissingBookingReportsFalse() {
        assertFalse(data.bookings.delete(-1));
    }
}
