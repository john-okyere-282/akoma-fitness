package akoma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import akoma.db.SessionFullException;
import akoma.model.Booking;
import akoma.model.BookingStatus;
import akoma.model.Member;

/** The business rule: a class can never be booked past its capacity. */
class CapacityRuleTest {

    private static final int CAPACITY = 2;

    private Fixtures data;
    private int sessionId;
    private Member first;
    private Member second;
    private Member third;

    @BeforeEach
    void setUp() {
        data = new Fixtures();
        sessionId = data.newSession(CAPACITY);
        first = data.newMember("first");
        second = data.newMember("second");
        third = data.newMember("third");
    }

    @AfterEach
    void tearDown() {
        data.cleanUp();
    }

    @Test
    void aFullClassRefusesTheNextBookingWithTheNumbersInTheMessage() {
        data.bookings.create(first.memberId(), sessionId);
        data.bookings.create(second.memberId(), sessionId);

        SessionFullException thrown = assertThrows(SessionFullException.class,
                () -> data.bookings.create(third.memberId(), sessionId));

        assertTrue(thrown.getMessage().contains("is full (2 of 2 spots taken)"),
                thrown.getMessage());
        assertEquals(CAPACITY, countBooked());
    }

    @Test
    void aCancellationFreesTheSeatForSomeoneElse() {
        Booking firstBooking = data.bookings.create(first.memberId(), sessionId);
        data.bookings.create(second.memberId(), sessionId);
        data.bookings.updateStatus(firstBooking.bookingId(), BookingStatus.CANCELLED);

        Booking thirdBooking = data.bookings.create(third.memberId(), sessionId);

        assertEquals(BookingStatus.BOOKED, thirdBooking.status());
        assertEquals(CAPACITY, countBooked());
    }

    @Test
    void reactivatingACancelledBookingIsRefusedWhileTheClassIsFull() {
        Booking firstBooking = data.bookings.create(first.memberId(), sessionId);
        data.bookings.create(second.memberId(), sessionId);
        data.bookings.updateStatus(firstBooking.bookingId(), BookingStatus.CANCELLED);
        data.bookings.create(third.memberId(), sessionId);

        SessionFullException thrown = assertThrows(SessionFullException.class,
                () -> data.bookings.updateStatus(firstBooking.bookingId(), BookingStatus.BOOKED));
        assertTrue(thrown.getMessage().contains("is full"), thrown.getMessage());
        assertEquals(BookingStatus.CANCELLED,
                data.bookings.findById(firstBooking.bookingId()).orElseThrow().status());
    }

    private long countBooked() {
        return Stream.of(first, second, third)
                .flatMap(member -> data.bookings.findByMember(member.memberId()).stream())
                .filter(booking -> booking.status() == BookingStatus.BOOKED)
                .count();
    }
}
