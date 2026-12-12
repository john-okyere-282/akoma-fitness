package akoma.model;

import java.time.LocalDateTime;

/** One member's place in one class session. */
public record Booking(
        int bookingId, int memberId, int sessionId, LocalDateTime bookedAt, BookingStatus status) {
}
