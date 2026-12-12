package akoma;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import akoma.dao.AuditDao;
import akoma.dao.BookingDao;
import akoma.dao.MemberDao;
import akoma.db.DataAccessException;
import akoma.db.Database;
import akoma.model.Booking;
import akoma.model.Member;

/**
 * Creates the rows each test needs and removes them afterwards, so no test depends on the seed
 * data or on another test. Every session gets its own trainer and class type, which also keeps
 * the trainer-overlap rule out of the way.
 */
final class Fixtures {

    static final String TEST_USER = "DaoTest (automated)";

    /** Far from the 2025 seed sessions, so a fixture session never collides with real data. */
    private static final LocalDateTime FIXTURE_SESSION_START = LocalDateTime.of(2031, 6, 1, 10, 0);
    private static final LocalDate FIXTURE_JOIN_DATE = LocalDate.of(2025, 2, 28);
    private static final Logger LOGGER = Logger.getLogger(Fixtures.class.getName());

    final Database database = Database.fromEnvironment();
    final MemberDao members = new MemberDao(database, TEST_USER);
    final BookingDao bookings = new BookingDao(database, TEST_USER);
    final AuditDao audit = new AuditDao(database, TEST_USER);

    private final String runTag = Long.toString(System.nanoTime());
    private int counter;
    private final List<Member> createdMembers = new ArrayList<>();
    private final List<Integer> createdSessionIds = new ArrayList<>();
    private final List<Integer> createdClassTypeIds = new ArrayList<>();
    private final List<Integer> createdTrainerIds = new ArrayList<>();

    private String uniqueEmail(String label) {
        return label + "." + runTag + "." + (++counter) + "@example.com";
    }

    Member newMember(String label) {
        Member member = members.create(new Member(
                null, "Test " + label, uniqueEmail(label), "0200000000", FIXTURE_JOIN_DATE));
        createdMembers.add(member);
        return member;
    }

    /** A session with its own trainer and class type and the given number of seats. */
    int newSession(int capacity) {
        String name = "Test " + runTag + " " + (++counter);
        int trainerId = insertReturningId(
                "INSERT INTO trainer (full_name) VALUES (?) RETURNING trainer_id", name);
        createdTrainerIds.add(trainerId);
        int classTypeId = insertReturningId(
                "INSERT INTO class_type (name) VALUES (?) RETURNING class_type_id", name);
        createdClassTypeIds.add(classTypeId);

        String sql = "INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity)"
                + " VALUES (?, ?, ?, ?) RETURNING session_id";
        int sessionId = database.inTransaction(TEST_USER, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, classTypeId);
                statement.setInt(2, trainerId);
                statement.setTimestamp(3, Timestamp.valueOf(FIXTURE_SESSION_START));
                statement.setInt(4, capacity);
                return readId(statement);
            }
        });
        createdSessionIds.add(sessionId);
        return sessionId;
    }

    /** Removes everything this run created. A failed cleanup step is logged, never thrown. */
    void cleanUp() {
        for (Member member : createdMembers) {
            quietly("bookings of member " + member.memberId(), () -> {
                for (Booking booking : bookings.findByMember(member.memberId())) {
                    bookings.delete(booking.bookingId());
                }
            });
            quietly("member " + member.memberId(), () -> members.delete(member.memberId()));
        }
        createdSessionIds.forEach(id -> quietly("session " + id,
                () -> deleteById("DELETE FROM class_session WHERE session_id = ?", id)));
        createdClassTypeIds.forEach(id -> quietly("class type " + id,
                () -> deleteById("DELETE FROM class_type WHERE class_type_id = ?", id)));
        createdTrainerIds.forEach(id -> quietly("trainer " + id,
                () -> deleteById("DELETE FROM trainer WHERE trainer_id = ?", id)));
    }

    private int insertReturningId(String sql, String name) {
        return database.inTransaction(TEST_USER, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, name);
                return readId(statement);
            }
        });
    }

    private static int readId(PreparedStatement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new DataAccessException("Fixture insert returned no id");
            }
            return rows.getInt(1);
        }
    }

    private void deleteById(String sql, int id) {
        database.inTransaction(TEST_USER, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, id);
                return statement.executeUpdate();
            }
        });
    }

    private static void quietly(String description, Runnable step) {
        try {
            step.run();
        } catch (DataAccessException failure) {
            LOGGER.log(Level.WARNING, "Cleanup of " + description + " failed", failure);
        }
    }
}
