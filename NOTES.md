# Working notes (one entry per step)

## Step 1: Read the data before designing anything
- Why first: the CSVs show what goes wrong when the data lives in spreadsheets. Every defect found here becomes a constraint later.
- Method: loaded `class_bookings.csv` (95 rows) with PowerShell `Import-Csv` and grouped it, instead of reading by eye.

Findings:
| # | Finding | Evidence | What it forces in the design |
|---|---------|----------|------------------------------|
| 1 | One class is overbooked | Strength, 2025-02-07 12:00, capacity 8, bookings 86 to 94 = **9** | The database must refuse the 9th booking (trigger, step 5) |
| 2 | A duplicate booking hidden by letter case | Booking 95 is `KWAME.O@example.com`, same class as booking 6 (Pilates, 2025-02-04 12:00) | Emails compared case-insensitively. One booking per member per session (UNIQUE) |
| 3 | The same member data is repeated on every row | Kwame Owusu appears 11 times with name, phone, plan | Members, trainers, classes and sessions become separate tables (normalization) |
| 4 | `current_plan` is only the plan today | Kwame is `MONTHLY` on every row, but `plan_changes.csv` says he was `PAY_AS_YOU_GO` until 2025-02-10 | Plan history table with date ranges, not a column on member |
| 5 | Only 3 plan changes are logged, none for the first plan | Kwame, Yaa, Akosua | The start date of each member's first plan is unknown (ambiguity log) |
| 6 | Notes are free text, one per member, repeated on each row | 6 members have notes | Notes move out of the booking data (see notes decision in MODEL.md) |
| 7 | Two members have only one booking, in January | Kojo Anane and Abena Osei, both 2025-01-20 | These are the "quietly stopped coming" members for question 3 |
| 8 | No member has never booked | All 11 members have at least one row | Seed data needs one extra member so question 3 tests "never booked" |
| 9 | Capacity and trainer look tied to class type | HIIT is always 10 and Daniel K. | Capacity is still stored per session (virtual classes will differ) |
| 10 | No trainer clashes today | No trainer has two classes at one time | Still enforced by the database, because nothing stops it today |

- Not in the data at all: when a booking was made, cancellations, session length, rooms, payments, who edited a price.
  These are decisions for the ambiguity log, not things to guess silently.
- Result: 20 sessions, 11 members, 3 trainers, 5 class types, 3 plans, 1 overbooked session, 1 duplicate booking.

## Step 2: MODEL.md (conceptual ERD, logical ERD, ambiguity log)
- Why before DDL: the README requires it, and a wrong modelling choice is cheapest to fix on paper.
- Format: Mermaid `erDiagram` blocks inside MODEL.md. GitHub draws them, so no image file is needed and the diagram stays in version control.
- Main decisions (full list of 20 in the ambiguity log):
  - Class type and class session are separate tables, because capacity, trainer and time belong to the occurrence.
  - Plan history is a table of date ranges (`membership`), and prices have their own history (`plan_price`).
  - Notes stay in the relational database as `member_note` (my call, to defend at the review).
  - Virtual classes are a `delivery_mode` column with a CHECK, not a new table.
  - `audit_log` has no foreign keys so history survives deletes.
- Each "must never happen" rule has a named mechanism in section 4 of MODEL.md. They are built in later steps.
- Next: stop and get the reviewer's reaction to the ERD before writing any schema.

## Step 3: Physical schema (sql/01_schema.sql)
- Test setup: you did not know the PostgreSQL password on this machine, so I did not touch your installed server. I started a **separate throwaway server on port 5433** from a temp folder (`initdb` with trust login). Your own PostgreSQL is untouched. To run the schema yourself on any empty database: `psql -d akoma_fitness -f sql/01_schema.sql`.
- Result: the script runs with `ON_ERROR_STOP` and creates 10 tables.
- 3NF in one line per table: every column depends on the key, the whole key, and nothing but the key.
  - member, trainer, class_type, plan: facts about one thing each, so they are no longer repeated on 95 rows.
  - class_session: time, trainer, capacity, mode belong to the occurrence. `ends_at` is a generated column, so it cannot disagree with start and duration.
  - plan_price: key is (plan, effective_from), price depends on both.
- Rules made true by the database (not the app):
  | Rule | How |
  |------|-----|
  | Never over capacity | `booking_capacity` trigger locks the session row, counts BOOKED rows, raises `check_violation` when full. A second trigger stops lowering capacity below bookings held |
  | One booking per member per session | `UNIQUE (member_id, session_id)` |
  | Trainer not in two places | `EXCLUDE USING gist (trainer_id WITH =, tsrange(starts_at, ends_at) WITH &&)` |
  | One plan at a time | `EXCLUDE USING gist (member_id WITH =, daterange(valid_from, valid_to, '[)') WITH &&)` |
  | Virtual class has a link | `session_mode_matches_link` CHECK |
  | Same email in other case | unique index on `lower(email)` |
  | History cannot be edited | audit triggers on booking, membership, plan_price, and `audit_log` rejects UPDATE/DELETE |
- Delete rules (each is a business decision):
  - `ON DELETE RESTRICT` for everything that is history (booking, membership, plan_price, class_session): the brief says history is never lost, so you cannot delete a member, plan, trainer or session that has records. The database refuses.
  - `ON DELETE CASCADE` only for `member_note`: a note about a member has no meaning without them.
  - `ON UPDATE` is left at the default: keys are generated numbers that never change.
- Why a trigger for capacity and not a CHECK: a CHECK sees only its own row, and capacity needs a count of other rows. The `FOR UPDATE` lock is what stops two staff booking the last spot at once (shown in step 5).
- Why a booking is never deleted: cancel sets status to CANCELLED and keeps the row, so the history is intact and the audit log records who did it.
