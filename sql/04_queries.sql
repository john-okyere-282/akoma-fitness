-- SQL answers to BUSINESS_QUESTIONS.md. Run after 01_schema.sql and 02_seed.sql.
--   psql -d akoma_fitness -f sql/04_queries.sql
-- "Today" is 2025-02-28 and "last month" is February 2025, as the business questions say.
-- Cancelled bookings never count as "booked" (A10, A12). Date ranges are half-open (A13).

-- ===========================================================================
-- Q1. How full was each class last month?
-- Lists every February session with booked count, capacity and percent full, including sessions nobody booked.
-- Join note: booking is LEFT JOINed and the status test sits in the ON clause. Put it in WHERE and the
-- empty sessions (and sessions with only cancellations) would disappear, which is the bug this question tests.
-- ===========================================================================
SELECT s.session_id,
       ct.name                                              AS class,
       s.starts_at,
       t.full_name                                          AS trainer,
       s.capacity,
       count(b.booking_id)                                  AS booked,
       round(100.0 * count(b.booking_id) / s.capacity, 1)   AS percent_full
  FROM class_session s
  JOIN class_type ct ON ct.class_type_id = s.class_type_id
  JOIN trainer    t  ON t.trainer_id     = s.trainer_id
  LEFT JOIN booking b ON b.session_id = s.session_id AND b.status = 'BOOKED'
 WHERE s.starts_at >= DATE '2025-02-01' AND s.starts_at < DATE '2025-03-01'
 GROUP BY s.session_id, ct.name, s.starts_at, t.full_name, s.capacity
 ORDER BY s.starts_at;

-- ===========================================================================
-- Q2. Which trainers are the most booked?
-- Ranks every trainer by February bookings, with ties sharing a rank and a trainer with none shown as 0.
-- Join note: both date and status filters are in the ON clauses so a trainer with no February bookings still appears.
-- ===========================================================================
SELECT rank() OVER (ORDER BY count(b.booking_id) DESC) AS rank,
       t.full_name                                      AS trainer,
       count(b.booking_id)                              AS bookings,
       count(DISTINCT s.session_id)                     AS sessions_taught
  FROM trainer t
  LEFT JOIN class_session s ON s.trainer_id = t.trainer_id
                           AND s.starts_at >= DATE '2025-02-01' AND s.starts_at < DATE '2025-03-01'
  LEFT JOIN booking b ON b.session_id = s.session_id AND b.status = 'BOOKED'
 GROUP BY t.trainer_id, t.full_name
 ORDER BY bookings DESC, t.full_name;

-- ===========================================================================
-- Q3. Which members have quietly stopped coming?
-- Lists members with no booked class in the 30 days up to today (2025-01-29 to 2025-02-28), including members who never booked.
-- Join note: NOT EXISTS keeps members with no bookings at all, and a LEFT JOIN supplies their last class date (NULL if none).
-- ===========================================================================
WITH params AS (SELECT DATE '2025-02-28' AS today)
SELECT m.member_id,
       m.full_name,
       m.email,
       max(s.starts_at)::date                    AS last_class,
       CASE WHEN count(b.booking_id) = 0 THEN 'never booked' ELSE 'lapsed' END AS reason
  FROM member m
  CROSS JOIN params p
  LEFT JOIN booking b ON b.member_id = m.member_id AND b.status = 'BOOKED'
  LEFT JOIN class_session s ON s.session_id = b.session_id
 WHERE NOT EXISTS (
         SELECT 1
           FROM booking b2
           JOIN class_session s2 ON s2.session_id = b2.session_id
          WHERE b2.member_id = m.member_id
            AND b2.status = 'BOOKED'
            AND s2.starts_at >= p.today - 30
            AND s2.starts_at <  p.today + 1)
 GROUP BY m.member_id, m.full_name, m.email
 ORDER BY last_class NULLS FIRST, m.full_name;

-- ===========================================================================
-- Q4. A member's booking history, for a disputed charge.
-- Lists every booking Kwame Owusu made with class, time, status, the plan he was on that day and that plan's price then.
-- Join note: the plan comes from membership by date range (valid_from <= class date < valid_to), not from any "current plan"
-- column, so a booking before 2025-02-10 shows PAY_AS_YOU_GO and later ones MONTHLY. Cancelled bookings are kept and shown.
-- ===========================================================================
SELECT b.booking_id,
       ct.name        AS class,
       s.starts_at,
       b.status,
       p.code         AS plan_at_the_time,
       pp.price_ghs   AS plan_price_then,
       p.billing_unit
  FROM member m
  JOIN booking b        ON b.member_id = m.member_id
  JOIN class_session s  ON s.session_id = b.session_id
  JOIN class_type ct    ON ct.class_type_id = s.class_type_id
  JOIN membership ms    ON ms.member_id = m.member_id
                       AND s.starts_at::date >= ms.valid_from
                       AND (ms.valid_to IS NULL OR s.starts_at::date < ms.valid_to)
  JOIN plan p           ON p.plan_id = ms.plan_id
  LEFT JOIN LATERAL (                       -- the price in force on the class date: latest effective_from not after it
         SELECT price_ghs FROM plan_price
          WHERE plan_id = p.plan_id AND effective_from <= s.starts_at::date
          ORDER BY effective_from DESC LIMIT 1) pp ON true
 WHERE m.full_name = 'Kwame Owusu'
 ORDER BY s.starts_at;

-- ===========================================================================
-- Q5. Which plan was a member on, on a given date?
-- Returns the plan Yaa Boateng was on at 2025-02-01 with the period it covers and who recorded it.
-- Join note: valid_from is inclusive and valid_to is exclusive, so on the change date itself the NEW plan applies (A7).
-- ===========================================================================
WITH params AS (SELECT 'Yaa Boateng'::text AS member_name, DATE '2025-02-01' AS on_date)
SELECT m.full_name,
       p.on_date,
       pl.code        AS plan_on_that_date,
       ms.valid_from,
       ms.valid_to,
       ms.recorded_by
  FROM params p
  JOIN member m      ON m.full_name = p.member_name
  JOIN membership ms ON ms.member_id = m.member_id
                    AND p.on_date >= ms.valid_from
                    AND (ms.valid_to IS NULL OR p.on_date < ms.valid_to)
  JOIN plan pl       ON pl.plan_id = ms.plan_id;
