-- Proof that the business rules are enforced by the database.
-- Run after 01_schema.sql and 02_seed.sql:  psql -d akoma_fitness -f sql/03_constraint_tests.sql
-- Each test tries something that must be refused and prints PASS when the database refuses it.
-- The whole script runs in a transaction that is rolled back, so it leaves no data behind.

\set ON_ERROR_STOP on
BEGIN;
SET client_min_messages = notice;

-- Test 1: the overbooked class. Booking 94 (Esi Quaye) is the 9th seat in an 8-seat Strength session.
DO $$
BEGIN
    BEGIN
        INSERT INTO booking (member_id, session_id)
        SELECT m.member_id, s.session_id
          FROM member m, class_session s JOIN class_type ct USING (class_type_id)
         WHERE lower(m.email) = 'esi.q@example.com'
           AND ct.name = 'Strength' AND s.starts_at = '2025-02-07 12:00';
        RAISE EXCEPTION 'FAIL 1: overbooked booking was accepted';
    EXCEPTION WHEN check_violation THEN
        RAISE NOTICE 'PASS 1: 9th booking in an 8-seat class refused (%)', SQLERRM;
    END;
END $$;

-- Test 2: duplicate booking (booking 95: Kwame again, same Pilates class as booking 6).
DO $$
BEGIN
    BEGIN
        INSERT INTO booking (member_id, session_id)
        SELECT m.member_id, s.session_id
          FROM member m, class_session s JOIN class_type ct USING (class_type_id)
         WHERE lower(m.email) = 'kwame.o@example.com'
           AND ct.name = 'Pilates' AND s.starts_at = '2025-02-04 12:00';
        RAISE EXCEPTION 'FAIL 2: duplicate booking was accepted';
    EXCEPTION WHEN unique_violation THEN
        RAISE NOTICE 'PASS 2: same member booking the same session twice refused';
    END;
END $$;

-- Test 3: the same email in capitals is the same person.
DO $$
BEGIN
    BEGIN
        INSERT INTO member (full_name, email, phone, joined_on)
        VALUES ('Kwame Owusu', 'KWAME.O@example.com', '0201234567', '2025-02-28');
        RAISE EXCEPTION 'FAIL 3: duplicate email (different case) was accepted';
    EXCEPTION WHEN unique_violation THEN
        RAISE NOTICE 'PASS 3: email differing only by letter case refused';
    END;
END $$;

-- Test 4: a trainer cannot lead two overlapping sessions (Daniel K. already teaches HIIT 07:00 to 08:00).
DO $$
BEGIN
    BEGIN
        INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity)
        SELECT ct.class_type_id, t.trainer_id, '2025-02-03 07:30', 10
          FROM class_type ct, trainer t WHERE ct.name = 'Spin' AND t.full_name = 'Daniel K.';
        RAISE EXCEPTION 'FAIL 4: overlapping trainer session was accepted';
    EXCEPTION WHEN exclusion_violation THEN
        RAISE NOTICE 'PASS 4: trainer double-booked across overlapping times refused';
    END;
END $$;

-- Test 5: a member cannot be on two plans on the same day (Kwame is MONTHLY from 2025-02-10).
DO $$
BEGIN
    BEGIN
        INSERT INTO membership (member_id, plan_id, valid_from, valid_to, recorded_by)
        SELECT m.member_id, p.plan_id, '2025-02-20', NULL, 'test'
          FROM member m, plan p WHERE lower(m.email) = 'kwame.o@example.com' AND p.code = 'CLASS_PACK';
        RAISE EXCEPTION 'FAIL 5: overlapping plan period was accepted';
    EXCEPTION WHEN exclusion_violation THEN
        RAISE NOTICE 'PASS 5: overlapping plan periods for one member refused';
    END;
END $$;

-- Test 6: a virtual class must have a join link.
DO $$
BEGIN
    BEGIN
        INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity, delivery_mode)
        SELECT ct.class_type_id, t.trainer_id, '2025-03-05 19:00', 20, 'VIRTUAL'
          FROM class_type ct, trainer t WHERE ct.name = 'Yoga' AND t.full_name = 'Comfort A.';
        RAISE EXCEPTION 'FAIL 6: virtual class without a link was accepted';
    EXCEPTION WHEN check_violation THEN
        RAISE NOTICE 'PASS 6: virtual class without a join link refused';
    END;
END $$;

-- Test 7: capacity cannot be lowered below the number already booked (Strength 07 Feb has 8 booked).
DO $$
BEGIN
    BEGIN
        UPDATE class_session SET capacity = 5 WHERE starts_at = '2025-02-07 12:00';
        RAISE EXCEPTION 'FAIL 7: capacity lowered below bookings';
    EXCEPTION WHEN check_violation THEN
        RAISE NOTICE 'PASS 7: capacity below booked count refused (%)', SQLERRM;
    END;
END $$;

-- Test 8: history cannot be deleted. Kwame has bookings, so the member row cannot be removed.
DO $$
BEGIN
    BEGIN
        DELETE FROM member WHERE lower(email) = 'kwame.o@example.com';
        RAISE EXCEPTION 'FAIL 8: member with history was deleted';
    EXCEPTION WHEN foreign_key_violation THEN
        RAISE NOTICE 'PASS 8: deleting a member who has history refused (ON DELETE RESTRICT)';
    END;
END $$;

-- Test 9: the audit log cannot be edited or erased.
DO $$
BEGIN
    BEGIN
        DELETE FROM audit_log;
        RAISE EXCEPTION 'FAIL 9: audit_log rows were deleted';
    EXCEPTION WHEN insufficient_privilege THEN
        RAISE NOTICE 'PASS 9: audit_log is append-only';
    END;
END $$;

-- Test 10 (positive): cancelling a booking frees the spot, and the next person can take it.
DO $$
DECLARE
    sid integer;
    n   integer;
BEGIN
    SELECT session_id INTO sid FROM class_session WHERE starts_at = '2025-02-07 12:00';
    UPDATE booking SET status = 'CANCELLED' WHERE booking_id = 93;
    INSERT INTO booking (member_id, session_id)
    SELECT member_id, sid FROM member WHERE lower(email) = 'esi.q@example.com';
    SELECT count(*) INTO n FROM booking WHERE session_id = sid AND status = 'BOOKED';
    IF n <> 8 THEN RAISE EXCEPTION 'FAIL 10: expected 8 booked, got %', n; END IF;
    RAISE NOTICE 'PASS 10: after a cancellation the freed spot can be re-booked (8 of 8 again)';
END $$;

-- Test 11 (positive): a price change is recorded with who made it and the old and new values.
DO $$
DECLARE
    r audit_log%ROWTYPE;
BEGIN
    PERFORM set_config('app.user', 'Owner', true);
    INSERT INTO plan_price (plan_id, effective_from, price_ghs)
    SELECT plan_id, '2025-03-01', 220 FROM plan WHERE code = 'MONTHLY';
    UPDATE plan_price SET price_ghs = 230
     WHERE plan_id = (SELECT plan_id FROM plan WHERE code = 'MONTHLY') AND effective_from = '2025-03-01';
    SELECT * INTO r FROM audit_log WHERE table_name = 'plan_price' ORDER BY audit_id DESC LIMIT 1;
    IF r.changed_by <> 'Owner' OR r.action <> 'UPDATE'
       OR (r.old_values ->> 'price_ghs')::numeric <> 220 OR (r.new_values ->> 'price_ghs')::numeric <> 230 THEN
        RAISE EXCEPTION 'FAIL 11: audit row wrong: %', r;
    END IF;
    RAISE NOTICE 'PASS 11: price change audited (by %, % -> %)', r.changed_by, r.old_values ->> 'price_ghs', r.new_values ->> 'price_ghs';
END $$;

-- Test 12 (positive): virtual classes work with no schema change. Same table, same capacity rule, same booking.
DO $$
DECLARE
    sid integer;
BEGIN
    INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity, delivery_mode, join_url)
    SELECT ct.class_type_id, t.trainer_id, '2025-03-05 19:00', 1, 'VIRTUAL', 'https://meet.example.com/yoga-online'
      FROM class_type ct, trainer t WHERE ct.name = 'Yoga' AND t.full_name = 'Comfort A.'
    RETURNING session_id INTO sid;

    INSERT INTO booking (member_id, session_id) SELECT member_id, sid FROM member WHERE lower(email) = 'ama.d@example.com';
    BEGIN
        INSERT INTO booking (member_id, session_id) SELECT member_id, sid FROM member WHERE lower(email) = 'yaw.a@example.com';
        RAISE EXCEPTION 'FAIL 12: second booking in a 1-seat virtual class was accepted';
    EXCEPTION WHEN check_violation THEN
        RAISE NOTICE 'PASS 12: virtual class accepted with a join link, and its capacity is enforced like any other';
    END;
END $$;

ROLLBACK;
