package akoma.dao;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import akoma.db.DataAccessException;
import akoma.db.Database;
import akoma.model.Member;

/**
 * Create, read, update and delete for members.
 * Every statement is a PreparedStatement with ? placeholders. No value is ever pasted into SQL
 * text; the only strings joined into SQL are the fixed column list below.
 */
public final class MemberDao {

    private static final String COLUMNS = "member_id, full_name, email, phone, joined_on";

    private final Database database;
    private final String actingUser;

    /** @param actingUser who is using the app; the audit log records this name for each change */
    public MemberDao(Database database, String actingUser) {
        this.database = database;
        this.actingUser = actingUser;
    }

    /**
     * Inserts the member and returns it with the generated id.
     *
     * @throws akoma.db.ConstraintViolationException if the email already exists (any letter case)
     */
    public Member create(Member member) {
        String sql = "INSERT INTO member (full_name, email, phone, joined_on)"
                + " VALUES (?, ?, ?, ?) RETURNING " + COLUMNS;
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, member.fullName());
                statement.setString(2, member.email());
                statement.setString(3, member.phone());
                statement.setDate(4, Date.valueOf(member.joinedOn()));
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        throw new DataAccessException(
                                "Insert returned no row for member " + member.email());
                    }
                    return map(rows);
                }
            }
        });
    }

    public Optional<Member> findById(int memberId) {
        return findOne("SELECT " + COLUMNS + " FROM member WHERE member_id = ?",
                statement -> statement.setInt(1, memberId));
    }

    /** Finds by email ignoring letter case, because the database treats those as one person. */
    public Optional<Member> findByEmail(String email) {
        return findOne("SELECT " + COLUMNS + " FROM member WHERE lower(email) = lower(?)",
                statement -> statement.setString(1, email));
    }

    /** All members in name order. */
    public List<Member> findAll() {
        String sql = "SELECT " + COLUMNS + " FROM member ORDER BY full_name";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet rows = statement.executeQuery()) {
                List<Member> members = new ArrayList<>();
                while (rows.next()) {
                    members.add(map(rows));
                }
                return members;
            }
        });
    }

    /**
     * Updates name, email, phone and join date.
     *
     * @return false when no member has that id
     * @throws IllegalArgumentException if the member has no id yet
     */
    public boolean update(Member member) {
        if (member.memberId() == null) {
            throw new IllegalArgumentException("memberId is required to update a member");
        }
        String sql = "UPDATE member SET full_name = ?, email = ?, phone = ?, joined_on = ?"
                + " WHERE member_id = ?";
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, member.fullName());
                statement.setString(2, member.email());
                statement.setString(3, member.phone());
                statement.setDate(4, Date.valueOf(member.joinedOn()));
                statement.setInt(5, member.memberId());
                return statement.executeUpdate() == 1;
            }
        });
    }

    /**
     * Deletes a member. The database refuses with ConstraintViolationException if the member has
     * bookings, plan history or payments, because the business never loses history. Only a member
     * with no records can be removed.
     *
     * @return false when no member has that id
     */
    public boolean delete(int memberId) {
        return database.inTransaction(actingUser, connection -> {
            try (PreparedStatement statement =
                         connection.prepareStatement("DELETE FROM member WHERE member_id = ?")) {
                statement.setInt(1, memberId);
                return statement.executeUpdate() == 1;
            }
        });
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    private Optional<Member> findOne(String sql, Binder binder) {
        return database.inTransaction(actingUser, (Connection connection) -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                binder.bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(map(rows)) : Optional.<Member>empty();
                }
            }
        });
    }

    private static Member map(ResultSet rows) throws SQLException {
        return new Member(
                rows.getInt("member_id"),
                rows.getString("full_name"),
                rows.getString("email"),
                rows.getString("phone"),
                rows.getDate("joined_on").toLocalDate());
    }
}
