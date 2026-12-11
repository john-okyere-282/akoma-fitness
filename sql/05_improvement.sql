-- Improvement beyond the brief: dispute-ready booking history, and a fast capacity check.
-- Run after 01_schema.sql:  psql -d akoma_fitness -f sql/05_improvement.sql
-- Why it matters is explained in NOTES.md (Step 8) and the README.

-- ---------------------------------------------------------------------------
-- 1. View v_booking_history
-- The owner's complaint: "when a member disputes a charge or a booking, staff cannot reconstruct what happened."
-- Staff should not have to write a five-table join with date-range logic to answer that.
-- One row per booking, with the plan and price in force on the class date. Usage:
--     SELECT * FROM v_booking_history WHERE member_email = 'kwame.o@example.com' ORDER BY starts_at;
-- LEFT JOINs on purpose: a booking is never hidden. If no plan covers the class date, plan_code is NULL and
-- needs_review is true, which shows a data gap instead of silently dropping the booking from a dispute.
-- ---------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_booking_history AS
SELECT b.booking_id,
       m.member_id,
       m.full_name                 AS member_name,
       m.email                     AS member_email,
       ct.name                     AS class_name,
       t.full_name                 AS trainer,
       s.starts_at,
       s.delivery_mode,
       b.status,
       b.booked_at,
       p.code                      AS plan_code,
       p.billing_unit,
       pp.price_ghs                AS plan_price_then,
       ms.recorded_by              AS plan_recorded_by,
       (p.code IS NULL)            AS needs_review,
       pay.amount_paid_ghs         -- paid against this booking itself (NULL if none; monthly fees are not tied to a class)
  FROM booking b
  JOIN member m         ON m.member_id = b.member_id
  JOIN class_session s  ON s.session_id = b.session_id
  JOIN class_type ct    ON ct.class_type_id = s.class_type_id
  JOIN trainer t        ON t.trainer_id = s.trainer_id
  LEFT JOIN membership ms ON ms.member_id = b.member_id
                         AND s.starts_at::date >= ms.valid_from
                         AND (ms.valid_to IS NULL OR s.starts_at::date < ms.valid_to)
  LEFT JOIN plan p        ON p.plan_id = ms.plan_id
  LEFT JOIN LATERAL (
         SELECT price_ghs FROM plan_price
          WHERE plan_id = p.plan_id AND effective_from <= s.starts_at::date
          ORDER BY effective_from DESC LIMIT 1) pp ON true
  LEFT JOIN LATERAL (
         SELECT sum(amount_ghs) AS amount_paid_ghs FROM payment
          WHERE booking_id = b.booking_id) pay ON true;

-- ---------------------------------------------------------------------------
-- 2. Partial index on booking(session_id) for active bookings
-- The capacity trigger counts the BOOKED rows of one session on every booking. Without an index that count
-- reads the whole booking table, so booking gets slower as the studio's history grows, and it runs while the
-- session row is locked, so every other person booking that class waits for it.
-- The index covers only BOOKED rows, which are the only ones the trigger counts.
-- ---------------------------------------------------------------------------
CREATE INDEX IF NOT EXISTS booking_active_by_session
    ON booking (session_id) WHERE status = 'BOOKED';
