-- Akoma Fitness Studio: physical schema (PostgreSQL 16)
-- Run on an empty database:  psql -d akoma_fitness -f sql/01_schema.sql
-- Every rule the business fears is enforced here, not in application code.
-- Decisions referenced as A1..A20 are in MODEL.md (ambiguity log).

BEGIN;

-- Needed so an exclusion constraint can mix "= on an id" with "overlaps on a range".
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- ---------------------------------------------------------------------------
-- Reference tables
-- ---------------------------------------------------------------------------

CREATE TABLE member (
    member_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    full_name  text NOT NULL CHECK (btrim(full_name) <> ''),
    email      text NOT NULL CHECK (position('@' IN email) > 1),
    phone      text NOT NULL,                    -- text, not number: keeps the leading 0 (A19)
    joined_on  date NOT NULL                     -- start of the first plan (A5)
);
-- One person per email, ignoring letter case: KWAME.O@... and kwame.o@... are the same (A3).
CREATE UNIQUE INDEX member_email_unique ON member (lower(email));

CREATE TABLE plan (
    plan_id       integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code          text NOT NULL UNIQUE CHECK (code = upper(code) AND code !~ '\s'),
    billing_unit  text NOT NULL CHECK (btrim(billing_unit) <> '')
);

-- Price history (A8): the price on a date is the row with the latest effective_from <= that date.
CREATE TABLE plan_price (
    plan_id         integer NOT NULL REFERENCES plan (plan_id) ON DELETE RESTRICT,
    effective_from  date    NOT NULL,
    price_ghs       numeric(10,2) NOT NULL CHECK (price_ghs >= 0),
    PRIMARY KEY (plan_id, effective_from)
);

CREATE TABLE trainer (
    trainer_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    full_name   text NOT NULL UNIQUE CHECK (btrim(full_name) <> '')
);

CREATE TABLE class_type (
    class_type_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name           text NOT NULL UNIQUE CHECK (btrim(name) <> '')
);

-- ---------------------------------------------------------------------------
-- Plan history: which plan a member was on, and when (A5, A6, A7)
-- valid_from is inclusive, valid_to is exclusive, NULL valid_to = still current.
-- ---------------------------------------------------------------------------

CREATE TABLE membership (
    membership_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id      integer NOT NULL REFERENCES member (member_id) ON DELETE RESTRICT,
    plan_id        integer NOT NULL REFERENCES plan (plan_id)     ON DELETE RESTRICT,
    valid_from     date NOT NULL,
    valid_to       date,
    recorded_by    text NOT NULL CHECK (btrim(recorded_by) <> ''),   -- A9
    CHECK (valid_to IS NULL OR valid_to > valid_from),
    -- A member can be on only one plan at any moment: two periods for the same member cannot overlap.
    CONSTRAINT membership_no_overlap
        EXCLUDE USING gist (member_id WITH =, daterange(valid_from, valid_to, '[)') WITH &&)
);

-- ---------------------------------------------------------------------------
-- Class sessions (one scheduled occurrence of a class type) (A1, A11, A18)
-- ---------------------------------------------------------------------------

CREATE TABLE class_session (
    session_id        integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    class_type_id     integer NOT NULL REFERENCES class_type (class_type_id) ON DELETE RESTRICT,
    trainer_id        integer NOT NULL REFERENCES trainer (trainer_id)       ON DELETE RESTRICT,
    starts_at         timestamp NOT NULL,                       -- studio local time (Accra)
    duration_minutes  integer   NOT NULL DEFAULT 60 CHECK (duration_minutes > 0),
    ends_at           timestamp GENERATED ALWAYS AS
                          (starts_at + duration_minutes * interval '1 minute') STORED,
    capacity          integer   NOT NULL CHECK (capacity > 0),
    delivery_mode     text      NOT NULL DEFAULT 'IN_PERSON' CHECK (delivery_mode IN ('IN_PERSON', 'VIRTUAL')),
    join_url          text,
    -- A virtual class must have a join link. An in-person class must not.
    CONSTRAINT session_mode_matches_link CHECK (
        (delivery_mode = 'VIRTUAL'   AND join_url IS NOT NULL AND btrim(join_url) <> '')
     OR (delivery_mode = 'IN_PERSON' AND join_url IS NULL)),
    -- A trainer cannot lead two sessions that overlap in time (in person or virtual).
    CONSTRAINT trainer_no_double_booking
        EXCLUDE USING gist (trainer_id WITH =, tsrange(starts_at, ends_at) WITH &&)
);

-- ---------------------------------------------------------------------------
-- Bookings (A4, A10). Rows are never deleted by the app: a cancelled booking stays as history.
-- ---------------------------------------------------------------------------

CREATE TABLE booking (
    booking_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id   integer NOT NULL REFERENCES member (member_id)        ON DELETE RESTRICT,
    session_id  integer NOT NULL REFERENCES class_session (session_id) ON DELETE RESTRICT,
    booked_at   timestamp NOT NULL DEFAULT now(),
    status      text NOT NULL DEFAULT 'BOOKED' CHECK (status IN ('BOOKED', 'CANCELLED')),
    -- One booking per member per session (A3). To re-book after a cancel, set status back to BOOKED.
    CONSTRAINT booking_one_per_member_session UNIQUE (member_id, session_id),
    -- Lets payment point at (booking, member) together, so a payment cannot name another member's booking.
    CONSTRAINT booking_id_member_unique UNIQUE (booking_id, member_id)
);

-- ---------------------------------------------------------------------------
-- Payments (A16): what was actually charged and paid, so a disputed charge can be checked against the plan
-- and price that applied (v_booking_history). Money history is never lost: RESTRICT, and rows are audited.
-- booking_id is optional because a monthly fee or a class pack is not tied to one class.
-- ---------------------------------------------------------------------------

CREATE TABLE payment (
    payment_id   integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id    integer NOT NULL REFERENCES member (member_id) ON DELETE RESTRICT,
    plan_id      integer NOT NULL REFERENCES plan (plan_id)     ON DELETE RESTRICT,
    booking_id   integer,
    amount_ghs   numeric(10,2) NOT NULL CHECK (amount_ghs > 0),
    paid_at      timestamp NOT NULL DEFAULT now(),
    method       text NOT NULL CHECK (method IN ('CASH', 'MOBILE_MONEY', 'CARD', 'BANK_TRANSFER')),
    reference    text,                                          -- receipt or mobile money transaction id
    recorded_by  text NOT NULL CHECK (btrim(recorded_by) <> ''),
    -- If a booking is named, it must be THIS member's booking. (Not enforced when booking_id is NULL.)
    CONSTRAINT payment_booking_is_members
        FOREIGN KEY (booking_id, member_id) REFERENCES booking (booking_id, member_id) ON DELETE RESTRICT
);

-- ---------------------------------------------------------------------------
-- Member notes (A20): one row per note. Cascade: a note has no meaning without its member.
-- ---------------------------------------------------------------------------

CREATE TABLE member_note (
    note_id     integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id   integer NOT NULL REFERENCES member (member_id) ON DELETE CASCADE,
    category    text NOT NULL CHECK (category IN ('HEALTH', 'GOAL', 'PREFERENCE', 'OTHER')),
    note_text   text NOT NULL CHECK (btrim(note_text) <> ''),
    created_at  timestamp NOT NULL DEFAULT now(),
    created_by  text NOT NULL DEFAULT 'unknown'
);

-- ---------------------------------------------------------------------------
-- Audit log: who changed what, and when. No foreign keys, so history survives deletes.
-- ---------------------------------------------------------------------------

CREATE TABLE audit_log (
    audit_id    bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    table_name  text NOT NULL,
    row_key     text NOT NULL,
    action      text NOT NULL CHECK (action IN ('INSERT', 'UPDATE', 'DELETE')),
    old_values  jsonb,
    new_values  jsonb,
    -- The app sets this per transaction with: SELECT set_config('app.user', 'Esi', true)
    changed_by  text NOT NULL DEFAULT coalesce(nullif(current_setting('app.user', true), ''), session_user),
    changed_at  timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------------
-- Trigger functions
-- ---------------------------------------------------------------------------

-- Capacity rule: refuse a booking that would put a session over capacity.
-- Locking the session row makes two simultaneous bookings take turns, so both cannot slip in.
CREATE FUNCTION enforce_session_capacity() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    cap    integer;
    taken  integer;
BEGIN
    IF NEW.status <> 'BOOKED' THEN
        RETURN NEW;                                   -- a cancellation never needs a free spot
    END IF;

    SELECT capacity INTO cap FROM class_session WHERE session_id = NEW.session_id FOR UPDATE;

    SELECT count(*) INTO taken
      FROM booking
     WHERE session_id = NEW.session_id
       AND status = 'BOOKED'
       AND booking_id IS DISTINCT FROM NEW.booking_id;   -- do not count this row against itself

    IF taken >= cap THEN
        RAISE EXCEPTION 'Session % is full (% of % spots taken)', NEW.session_id, taken, cap
            USING ERRCODE = 'check_violation', CONSTRAINT = 'session_capacity';   -- named so the Java layer can recognise it
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER booking_capacity
    BEFORE INSERT OR UPDATE OF status, session_id ON booking
    FOR EACH ROW EXECUTE FUNCTION enforce_session_capacity();

-- Capacity rule, other side: capacity cannot be lowered below the bookings already held.
CREATE FUNCTION enforce_capacity_not_below_booked() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    taken integer;
BEGIN
    SELECT count(*) INTO taken FROM booking WHERE session_id = NEW.session_id AND status = 'BOOKED';
    IF NEW.capacity < taken THEN
        RAISE EXCEPTION 'Cannot set capacity of session % to %: % spots already booked',
            NEW.session_id, NEW.capacity, taken USING ERRCODE = 'check_violation', CONSTRAINT = 'session_capacity';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER session_capacity_not_below_booked
    BEFORE UPDATE OF capacity ON class_session
    FOR EACH ROW EXECUTE FUNCTION enforce_capacity_not_below_booked();

-- Audit: copy every change into audit_log. Trigger arguments are the primary-key column names.
CREATE FUNCTION write_audit() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    src  jsonb;
    k    text := '';
    col  text;
BEGIN
    IF TG_OP = 'DELETE' THEN src := to_jsonb(OLD); ELSE src := to_jsonb(NEW); END IF;

    FOREACH col IN ARRAY TG_ARGV LOOP
        k := k || CASE WHEN k = '' THEN '' ELSE '/' END || (src ->> col);
    END LOOP;

    IF TG_OP = 'INSERT' THEN
        INSERT INTO audit_log (table_name, row_key, action, new_values)
        VALUES (TG_TABLE_NAME, k, TG_OP, to_jsonb(NEW));
    ELSIF TG_OP = 'UPDATE' THEN
        INSERT INTO audit_log (table_name, row_key, action, old_values, new_values)
        VALUES (TG_TABLE_NAME, k, TG_OP, to_jsonb(OLD), to_jsonb(NEW));
    ELSE
        INSERT INTO audit_log (table_name, row_key, action, old_values)
        VALUES (TG_TABLE_NAME, k, TG_OP, to_jsonb(OLD));
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER audit_plan_price  AFTER INSERT OR UPDATE OR DELETE ON plan_price
    FOR EACH ROW EXECUTE FUNCTION write_audit('plan_id', 'effective_from');
CREATE TRIGGER audit_booking     AFTER INSERT OR UPDATE OR DELETE ON booking
    FOR EACH ROW EXECUTE FUNCTION write_audit('booking_id');
CREATE TRIGGER audit_membership  AFTER INSERT OR UPDATE OR DELETE ON membership
    FOR EACH ROW EXECUTE FUNCTION write_audit('membership_id');
-- Health notes and money are the most sensitive data here, so changes to them are audited too.
CREATE TRIGGER audit_member_note AFTER INSERT OR UPDATE OR DELETE ON member_note
    FOR EACH ROW EXECUTE FUNCTION write_audit('note_id');
CREATE TRIGGER audit_payment     AFTER INSERT OR UPDATE OR DELETE ON payment
    FOR EACH ROW EXECUTE FUNCTION write_audit('payment_id');

-- The audit log is append-only: nobody can edit or erase history, not even by mistake.
CREATE FUNCTION audit_log_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only' USING ERRCODE = 'insufficient_privilege';
END $$;

CREATE TRIGGER audit_log_no_change
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_append_only();

COMMIT;
