package akoma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import akoma.db.ConstraintViolationException;
import akoma.model.Member;

class MemberDaoTest {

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
    void createReturnsTheMemberWithAGeneratedId() {
        Member created = data.newMember("create");

        assertNotNull(created.memberId());
        assertTrue(created.memberId() > 0);
        assertEquals("Test create", created.fullName());
    }

    @Test
    void readByIdReturnsTheStoredMember() {
        Member created = data.newMember("read");

        assertEquals(created, data.members.findById(created.memberId()).orElseThrow());
    }

    @Test
    void readByEmailIgnoresLetterCase() {
        Member created = data.newMember("case");

        Member found = data.members.findByEmail(created.email().toUpperCase()).orElseThrow();

        assertEquals(created.memberId(), found.memberId());
    }

    @Test
    void listContainsTheCreatedMember() {
        Member created = data.newMember("list");

        assertTrue(data.members.findAll().stream()
                .anyMatch(member -> member.memberId().equals(created.memberId())));
    }

    @Test
    void updateIsStoredAndKeepsTheLeadingZeroOfThePhone() {
        Member created = data.newMember("update");
        Member changed = new Member(created.memberId(), "Test renamed", created.email(),
                "0201112222", created.joinedOn());

        assertTrue(data.members.update(changed));

        assertEquals(changed, data.members.findById(created.memberId()).orElseThrow());
    }

    @Test
    void deleteRemovesTheMemberAndASecondDeleteReportsFalse() {
        Member created = data.newMember("delete");

        assertTrue(data.members.delete(created.memberId()));

        assertTrue(data.members.findById(created.memberId()).isEmpty());
        assertFalse(data.members.delete(created.memberId()));
    }

    @Test
    void updatingAMissingMemberReportsFalse() {
        Member missing = new Member(-1, "Nobody", "nobody@example.com", "0200000000",
                LocalDate.of(2025, 2, 28));

        assertFalse(data.members.update(missing));
    }

    @Test
    void updateWithoutAnIdIsRejectedWithAClearMessage() {
        Member unsaved = new Member(null, "Unsaved", "unsaved@example.com", "0200000000",
                LocalDate.of(2025, 2, 28));

        IllegalArgumentException thrown =
                assertThrows(IllegalArgumentException.class, () -> data.members.update(unsaved));

        assertEquals("memberId is required to update a member", thrown.getMessage());
    }

    @Test
    void sameEmailInCapitalsIsRefusedAndLeavesNothingBehind() {
        Member created = data.newMember("duplicate");
        int membersBefore = data.members.findAll().size();
        Member sameEmailInCapitals = new Member(null, "Second", created.email().toUpperCase(),
                "0200000001", created.joinedOn());

        ConstraintViolationException thrown = assertThrows(ConstraintViolationException.class,
                () -> data.members.create(sameEmailInCapitals));

        assertTrue(thrown.getMessage().startsWith("Already exists"), thrown.getMessage());
        assertEquals(membersBefore, data.members.findAll().size());
    }

    @Test
    void emailWithoutAnAtSignIsRefusedByTheDatabase() {
        Member badEmail = new Member(null, "Bad Email", "no-at-sign", "0200000002",
                LocalDate.of(2025, 2, 28));

        ConstraintViolationException thrown = assertThrows(ConstraintViolationException.class,
                () -> data.members.create(badEmail));

        assertTrue(thrown.getMessage().startsWith("Rejected by a business rule"),
                thrown.getMessage());
    }
}
