-- Measures what the partial index buys. Run on a SCRATCH database, never on real data:
--   psql -d akoma_perf -f sql/01_schema.sql
--   psql -d akoma_perf -f tools/index_benchmark.sql
-- Builds 20,000 sessions and 200,000 bookings, then times 500 new bookings without and with the index.

\set ON_ERROR_STOP on
\timing off

INSERT INTO member (full_name, email, phone, joined_on)
SELECT 'Member ' || i, 'm' || i || '@example.com', '0200000000', '2024-01-01' FROM generate_series(1, 5000) i;
INSERT INTO trainer (full_name) VALUES ('Bench T.');
INSERT INTO class_type (name) VALUES ('Bench');
INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity)
SELECT 1, 1, timestamp '2024-01-01' + (i * interval '2 hours'), 12 FROM generate_series(1, 20000) i;

-- Bulk load with the per-row triggers off (only for building the test data).
ALTER TABLE booking DISABLE TRIGGER USER;
INSERT INTO booking (member_id, session_id)
SELECT ((s * 7 + k) % 5000) + 1, s FROM generate_series(1, 20000) s, generate_series(0, 9) k;
ALTER TABLE booking ENABLE TRIGGER USER;
ANALYZE booking;

SELECT count(*) AS bookings_loaded FROM booking;

-- Round 1: no index. 500 sessions each take an 11th booking, so the capacity trigger runs 500 times.
DROP INDEX IF EXISTS booking_active_by_session;
\echo === WITHOUT the index: 500 bookings ===
\timing on
INSERT INTO booking (member_id, session_id)
SELECT ((s * 7 + 10) % 5000) + 1, s FROM generate_series(1, 500) s;
\timing off

-- Round 2: with the index, on a different 500 sessions.
CREATE INDEX booking_active_by_session ON booking (session_id) WHERE status = 'BOOKED';
ANALYZE booking;
\echo === WITH the index: 500 bookings ===
\timing on
INSERT INTO booking (member_id, session_id)
SELECT ((s * 7 + 10) % 5000) + 1, s FROM generate_series(501, 1000) s;
\timing off
