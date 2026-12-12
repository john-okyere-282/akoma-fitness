package akoma.model;

import java.time.LocalDate;

/** A studio member. {@code memberId} is null until the database has generated it. */
public record Member(
        Integer memberId, String fullName, String email, String phone, LocalDate joinedOn) {
}
