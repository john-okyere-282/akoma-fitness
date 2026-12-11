package akoma.dao;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import akoma.db.Database;
import akoma.model.Member;

/**
 * Create, read, update and delete for members.
 * Every statement is a PreparedStatement with ? placeholders. No value is ever pasted into SQL text.
 */
public final class MemberDao {

    private static final String COLUMNS = "member_id, full_name, email, phone, joined_on";

    private final Database db;
    private final String actingUser;

    /** @param actingUser who is using the app; the audit log records this name against each change */
    public MemberDao(Database db, String actingUser) {
        this.db = db;
        this.actingUser = actingUser;
    }

    /** Create: inserts the member and returns it with the generated id. */
    public Member create(Member m) {
        String sql = "INSERT INTO member (full_name, email, phone, joined_on) VALUES (?, ?, ?, ?) RETURNING " + COLUMNS;
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, m.fullName());
                ps.setString(2, m.email());
                ps.setString(3, m.phone());
                ps.setDate(4, Date.valueOf(m.joinedOn()));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return map(rs);
                }
            }
        });
    }

    /** Read one by id. */
    public Optional<Member> findById(int memberId) {
        return findOne("SELECT " + COLUMNS + " FROM member WHERE member_id = ?", ps -> ps.setInt(1, memberId));
    }

    /** Read one by email, ignoring letter case (the database treats KWAME@ and kwame@ as one person). */
    public Optional<Member> findByEmail(String email) {
        return findOne("SELECT " + COLUMNS + " FROM member WHERE lower(email) = lower(?)", ps -> ps.setString(1, email));
    }

    /** Read all, in name order. */
    public List<Member> findAll() {
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM member ORDER BY full_name");
                 ResultSet rs = ps.executeQuery()) {
                List<Member> members = new ArrayList<>();
                while (rs.next()) {
                    members.add(map(rs));
                }
                return members;
            }
        });
    }

    /** Update name, email, phone and join date. Returns false when no member has that id. */
    public boolean update(Member m) {
        if (m.memberId() == null) {
            throw new IllegalArgumentException("memberId is required to update");
        }
        String sql = "UPDATE member SET full_name = ?, email = ?, phone = ?, joined_on = ? WHERE member_id = ?";
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, m.fullName());
                ps.setString(2, m.email());
                ps.setString(3, m.phone());
                ps.setDate(4, Date.valueOf(m.joinedOn()));
                ps.setInt(5, m.memberId());
                return ps.executeUpdate() == 1;
            }
        });
    }

    /**
     * Delete. The database refuses (ConstraintViolationException) if the member has bookings or plan history,
     * because the business never loses history. Only a member with no records can be removed.
     */
    public boolean delete(int memberId) {
        return db.inTransaction(actingUser, c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM member WHERE member_id = ?")) {
                ps.setInt(1, memberId);
                return ps.executeUpdate() == 1;
            }
        });
    }

    // ---- helpers ----

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private Optional<Member> findOne(String sql, Binder binder) {
        return db.inTransaction(actingUser, (Connection c) -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                binder.bind(ps);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.<Member>empty();
                }
            }
        });
    }

    private static Member map(ResultSet rs) throws SQLException {
        return new Member(
                rs.getInt("member_id"),
                rs.getString("full_name"),
                rs.getString("email"),
                rs.getString("phone"),
                rs.getDate("joined_on").toLocalDate());
    }
}
