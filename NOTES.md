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

## Step 4: Seed data (`tools/generate_seed.ps1` -> `sql/02_seed.sql`)
- Why a generator: 93 bookings by hand would have typos. The script reads the CSVs and writes plain SQL, and the SQL is committed, so anyone can load it with `psql -f` without PowerShell.
- Keys in the seed are looked up by natural values (email, class name, start time), not typed numbers, so a reader can check each row.
- Not loaded on purpose: booking 94 (the 9th seat, A2) and booking 95 (case-variant duplicate, A3). Original booking ids are kept for the other 93 so they trace back to the CSV; the sequence continues from 95.
- Added test data, each marked in the file: member Adwoa Tetteh (never booked, A15) and a Yoga session on 2025-02-28 18:00 (nobody booked, A14).
- Assumptions changed while building this, and MODEL.md was updated to match:
  - A5: `joined_on = 2025-01-01` for the original members. My first idea (first booking date) failed for Akosua, whose plan change is dated 2025-01-25, before her first booking.
  - A4: imported bookings get `booked_at` = class time.
  - A8: the single price per plan is effective from 2025-01-01.
- Result after loading: 12 members, 15 membership rows (12 + 3 logged changes), 21 sessions, 93 bookings, 6 notes, 3 plan prices.
- The audit log has 111 rows (3 prices + 15 memberships + 93 bookings), all with `changed_by = 'seed script'`. This shows the audit triggers work on a bulk load.
- The full Strength session (86 to 93, 8 of 8) loaded without error, so the capacity trigger accepts a full house and only refuses the next one.

## Step 5: Prove the rules (`sql/03_constraint_tests.sql` and `tools/concurrency_test.ps1`)
- Why: a rule is only real if you have watched the database refuse the bad input. Each test tries the forbidden thing and prints PASS only when the right error type comes back. The script runs in a transaction and rolls back, so it leaves no data behind.
- Result: 11 of 11 PASS.
  | # | Tried | Refused by |
  |---|-------|-----------|
  | 1 | 9th booking in the 8-seat Strength class (the overbooking in the data) | capacity trigger: "Session 18 is full (8 of 8 spots taken)" |
  | 2 | Kwame booking the same Pilates session again (booking 95) | UNIQUE (member_id, session_id) |
  | 3 | Member with email in capitals | unique index on lower(email) |
  | 4 | Daniel K. teaching two overlapping sessions | trainer EXCLUDE constraint |
  | 5 | Kwame on two plans on the same day | membership EXCLUDE constraint |
  | 6 | Virtual class with no join link | session_mode_matches_link CHECK |
  | 7 | Lowering capacity to 5 with 8 booked | second capacity trigger |
  | 8 | Deleting a member who has history | ON DELETE RESTRICT |
  | 9 | Deleting audit rows | append-only trigger |
  | 10 | (should succeed) cancel one booking, re-book that spot | works, back to 8 of 8 |
  | 11 | (should succeed) price change as Owner | audit row has changed_by Owner, 220 to 230 |
- Concurrency: the capacity trigger locks the session row (`FOR UPDATE`). Test: a 1-seat session, two people book at the same moment, the first holds its transaction open for 3 seconds. The second waits, then is refused with "Session 1 is full (1 of 1 spots taken)". One booking is held, not two.
- Honest limit: the concurrency script was run once on the throwaway server. It shows the lock works; it is not a load test.
- Run it yourself: `powershell -File tools/concurrency_test.ps1 -Port 5432 -User postgres` (needs your own password in `PGPASSWORD`).

## Step 6: SQL answers (`sql/04_queries.sql`)
- Each query has a one-line note on what it does, plus a note on the join, because the join is where these questions go wrong.
- I checked each result against the raw CSV with a separate PowerShell calculation, not only by reading the output.
- Q1 (fullness): 20 February sessions. Strength 7 Feb is 8 of 8 = 100%. The extra empty Yoga session (28 Feb) shows 0 booked, 0.0%.
  - Join: `LEFT JOIN booking ... AND b.status = 'BOOKED'` with the status test in `ON`. In `WHERE` it would turn the LEFT JOIN into an inner join and drop the empty session.
- Q2 (trainers): Comfort A. 44, Daniel K. 27, Priscilla O. 20 (total 91). Matches the CSV count after removing bookings 94 and 95 and the January class.
  - `rank()` so ties share a rank. The February date filter is in the `ON` of the session join so a trainer with no February classes still appears with 0.
- Q3 (stopped coming): Kojo Anane and Abena Osei (last class 2025-01-20, lapsed) and Adwoa Tetteh (never booked). The CSV agrees: 9 of the 11 original members booked since 29 January.
  - `NOT EXISTS` is the safe pattern: it keeps members with no rows at all, and `NOT IN` would break on NULLs.
- Q4 (Kwame, disputed charge): 10 bookings. The 4 up to 7 Feb show PAY_AS_YOU_GO at 25.00, the 6 from 10 Feb show MONTHLY at 200.00. The CSV wrongly showed MONTHLY on all of them, which is the point of the plan history table. Also shows the price in force that day.
  - Booking 95 (duplicate) is not there, because it was never loaded.
- Q5 (plan on a date): Yaa Boateng on 2025-02-01 is MONTHLY (2025-01-01 to 2025-02-14, her change to CLASS_PACK is on 14 Feb).
- Assumptions used: today is 2025-02-28, window for Q3 is 29 Jan to 28 Feb on the class date, cancelled bookings do not count (A10, A12, A13).

## Step 7: Java data-access layer over JDBC (`src/main/java/akoma`)
- Entities: **Member** and **Booking** (full create, read, update, delete each). Member is a plain table. Booking shows the capacity rule reaching Java.
- Structure:
  - `db/Database`: opens a connection and runs work in one transaction. Commit on success, rollback on any failure, connection always closed by try-with-resources. Settings come from environment variables (`AKOMA_DB_URL`, `AKOMA_DB_USER`, `AKOMA_DB_PASSWORD`), so no password is in code.
  - `dao/MemberDao` and `dao/BookingDao`: one method per operation, each a `PreparedStatement` with `?` placeholders. No value is ever pasted into SQL text. The only strings built in code are fixed column lists.
  - `model`: Java records (`Member`, `Booking`) and a `BookingStatus` enum that matches the CHECK.
  - `Demo`: runnable walk-through. Output is saved in `DEMO_OUTPUT.txt`.
- Decision: **Java does not check capacity.** The trigger does, and Java only translates the error into `SessionFullException`. A check in Java could be skipped by any other program that talks to the database, which is what the brief said must not be left to the application.
- How Java knows the error is "class full": the trigger raises it with `CONSTRAINT = 'session_capacity'`, and the layer reads that name from the driver (`getServerErrorMessage().getConstraint()`). I did not match on message text, because that breaks if someone rewords the message. This needed a small change to the schema (committed as "Name the capacity constraint").
- Audit: `set_config('app.user', ?, true)` runs at the start of every transaction, so the audit trigger records the staff name (here `Demo (front desk)`). `true` means the setting lasts for that transaction only.
- Decision: delete exists because the brief asks for full CRUD. The normal way to undo a booking is `updateStatus(CANCELLED)`. Deleting a member who has history is refused by the database, which the demo shows.
- Demo results (10 steps): create; read by id and by email in capitals; update phone; book the empty session; cancel and re-book; booking the full class refused with `SessionFullException`; member delete refused (foreign key); `x' OR '1'='1` finds nothing; delete booking then member; audit rows listed.
- Build and run: first done with `javac` and a downloaded driver jar. Replaced by Maven in Step 11 (`mvn exec:java`), so there is now one build path. See the README.
- Compiled with `-Xlint:all`: no warnings (I added `serialVersionUID` to the exceptions).
- Not covered: automated Java tests (the demo is the check). Member changes are not audited, because the brief asks for price and booking changes.

## Step 8: Improvement beyond the brief (`sql/05_improvement.sql`)
Two parts, both tied to something the owner said, not decoration.

**8a. View `v_booking_history` (dispute-ready history).**
- Business problem in the brief: "when a member disputes a charge or a booking, staff cannot reconstruct what actually happened."
- Question 4 answers this for one member, but only if someone writes a five-table join with date-range logic. The view does that once. Staff run `SELECT * FROM v_booking_history WHERE member_email = '...'` and see class, trainer, time, status, the plan on the class date, that plan's price then, and who recorded the plan.
- Design choice: the plan and price joins are LEFT JOINs. A booking is never hidden from a dispute. If no plan covers the class date, `plan_code` is NULL and `needs_review` is true, so a data gap is visible instead of a booking silently disappearing.
- Check: for Kwame it returns the same 10 rows as Question 4 (4 on PAY_AS_YOU_GO at 25.00, then 6 on MONTHLY at 200.00). The view returns 93 rows for 93 bookings (no duplicates from the joins), 0 needing review.

**8b. Partial index `booking_active_by_session`.**
- Business problem: the capacity trigger counts the BOOKED rows of one session on every booking, while the session row is locked. Without an index it reads the whole booking table, so booking slows down as history grows, and everyone booking the same class queues behind it.
- Measured on a scratch database (`tools/index_benchmark.sql`, results in `tools/index_benchmark_results.txt`): 200,000 existing bookings, 500 new bookings.
  | | Time for 500 bookings | Per booking |
  |---|---|---|
  | No index | 26,490 ms | about 53 ms |
  | With index | 145 ms | about 0.3 ms |
- That is about 180 times faster. The studio does not have 200,000 bookings today, so this is about staying fast as history grows. The index only covers BOOKED rows because the trigger counts only those, so it stays small.
- Honest limit: one run on one machine, so the exact numbers will vary. The size of the gap is what matters.
- Scratch database `akoma_perf` was dropped after the run.
- `tools/rebuild_db.ps1` now also applies this script.

## Step 9: Design rationale, README and final verification
- `DESIGN.md`: modelling and 3NF decisions, how virtual classes fit without a rebuild, the notes recommendation (keep in PostgreSQL, with the conditions that would change my answer), the improvement, and known limits.
- Virtual-class claim is tested, not just argued: test 12 adds a virtual class with a join link and shows the same capacity rule refusing the second booking in a 1-seat virtual class. Total is now 12 tests.
- `README.md` rewritten as the entry point: where each deliverable is, how to run it, and the data decisions.
- Final check on a freshly rebuilt database:
  | Check | Result |
  |-------|--------|
  | Schema, seed, improvement scripts | all exit 0 |
  | Constraint tests | 12 passed, 0 failed |
  | `sql/04_queries.sql` | runs with exit 0 |
  | Java compile with `-Xlint:all` | no warnings, 12 classes |
  | Java demo | 38 lines of output, 0 "UNEXPECTED" |
  | Concurrency test | only 1 of 2 simultaneous bookings accepted |
- Things I could not do: test on your own PostgreSQL install (I did not have its password, so everything ran on a separate throwaway server on port 5433), and run the Java layer against PostgreSQL 17 (the README suggests Docker with 17; I tested on 16).

## Step 10: Close the three known gaps
Gaps listed at the end of Step 9: no payments table, `member_note` not audited, no automated Java tests.

**10a. Payments (`payment` table in `sql/01_schema.sql`).**
- This reverses my earlier decision A16 (no payments table, because it would be invented data). Reason for the change: a disputed charge needs what was actually paid, not only the plan and price that applied. The table is structure only, so no payment rows are seeded and no data is invented.
- Columns: member, plan, optional booking, amount (CHECK > 0), method (CHECK list), reference, who recorded it, when.
- Booking is optional because a monthly fee or a class pack is not tied to one class.
- Rule: a payment that names a booking must name **that member's** booking. Done with a composite foreign key `(booking_id, member_id)` to `booking`, which needs a `UNIQUE (booking_id, member_id)` on booking. In PostgreSQL a composite foreign key is not checked when `booking_id` is NULL, so monthly fees still work.
- Normalization note: `member_id` is partly implied by `booking_id` when a booking is named. I kept it on purpose, because payments with no booking still need an owner, and the composite foreign key stops the two from disagreeing. This is a deliberate exception to strict 3NF and is written in DESIGN.md.
- `ON DELETE RESTRICT` everywhere: money history is never lost. A booking with a payment cannot be deleted.
- `v_booking_history` gained one column, `amount_paid_ghs`, so a dispute view shows plan, price then, and what was paid.
- Not modelled: refunds (negative amounts are refused by the CHECK).

**10b. Audit for notes and payments.**
- Two more triggers using the existing `write_audit` function (no new logic): `audit_member_note` and `audit_payment`.
- Trade-off: the audit log now holds a copy of note text. Health text is in two tables, so `audit_log` needs the same access control as `member_note`.

**10c. Automated Java tests (first version, one `DaoTest.java` program; rewritten with JUnit in Step 11).**
- Plain Java, no framework (same reason as the earlier cannery project: no dependency to install). Exit code 0 or 1. It creates its own rows, uses a scratch 1-seat session in 2030, and cleans up.
- 36 checks: member create/read/update/delete, case-insensitive email, missing-row results, duplicate and bad email refused, failed create rolled back, booking CRUD, duplicate booking reported as a duplicate and not as "full", cancel keeps history, full class gives `SessionFullException`, cancel then re-book works, re-activating while full is refused, member with bookings cannot be deleted, two injection strings find nothing and the table is intact, audit records the acting user.
- Proof the tests can fail: I dropped the capacity trigger on the test database and re-ran. The two capacity checks failed (`a full class refuses a booking...` and `second person is refused`). I then rebuilt the database and got 36 passed, 0 failed.
- Output was saved in `DAO_TEST_OUTPUT.txt` (removed in Step 11; current evidence is `TEST_OUTPUT.txt`).

**Results after this step (fresh rebuild):** SQL tests 15 passed, 0 failed (new: 13 note audit, 14 payment for someone else's booking refused, 15 payment rules). Java tests 36 passed, 0 failed (first version; current suite is 22 JUnit tests, see Step 11).
- Not done, still true: the concurrency test is one run, and the tests need a live database loaded first.

## Step 11: Professional Hygiene Check fixes
- Source: the check returned -8.94 pts (19 units) over 10 categories. I cloned the open-source `kephas-here/zero-slopiness` skill and read its scanner and installer before running them (the scanner only reads files and runs `git log`). I installed it with its own `install.ps1` into `~/.agents/skills` and ran `Scan.java` on this repo: 116 findings before, 12 after.
- Every finding the check cited, and what I did:

| Category | Finding | Fix |
|----------|---------|-----|
| Readability | `emptySession`, `fullSession`, `firstLine(String s)` names | Renamed to `yogaSessionId`, `strengthSessionId`. `firstLine` removed because messages are now short |
| Structure | `sessionIdAt` copied in Demo and test. Demo queried `audit_log` itself | New `SessionDao` and `AuditDao`, used by the demo and tests. Demo split into one method per step. Output goes through an injected `PrintStream` |
| Correctness | unchecked `rs.next()` after `INSERT ... RETURNING`. Test cleanup in a `finally` could mask the real failure | Guarded with a `DataAccessException` that names the row. Test cleanup logs and never throws |
| Error handling | empty-password fallback. Demo printed `UNEXPECTED` and still exited 0 | `AKOMA_DB_URL`, `_USER` and `_PASSWORD` are all required and fail fast. The demo throws if a rule is broken. Rollback uses `finally` and a logger instead of `catch (RuntimeException)` |
| Security | default user `postgres`. `PGPASSWORD` advice | No default user. `sql/06_app_role.sql` creates a least-privilege role, and the 22 Java tests pass as that role. README prefers `.pgpass` |
| Configuration | hard-coded `psql` path. Magic `2030-01-01` | Scripts use `psql` from `PATH` or `-Psql`. Fixture dates are named constants with a reason |
| API and database | column list repeated in `BookingDao`. Unbounded audit query | One `COLUMNS` constant. `AuditDao` takes a `LIMIT` |
| Tests | capacity test depended on seed data. Audit test only checked `count > 0` | Each test builds its own session, trainer and members (`Fixtures`). The audit test asserts table, action, row id and user |
| Build | no single build path | `pom.xml` with pinned versions: `mvn test` and `mvn exec:java`. The `lib/` download and `javac` steps are gone |
| Documentation | benchmark script not named. `btree_gist` unexplained. Fallback steps incomplete | README rewritten: deliverables, evidence index, prerequisites with versions, layout tree, run steps for both shells |

- Tests: the single `DaoTest` program became 22 JUnit tests (`MemberDaoTest` 10, `BookingDaoTest` 7, `CapacityRuleTest` 3, `SafetyAndAuditTest` 2). Mutation check: with the capacity trigger dropped, 2 of the 3 `CapacityRuleTest` tests failed. After a rebuild all 22 pass. Evidence: `TEST_OUTPUT.txt`.
- Scanner results I judged to be false positives: the "multiple variables" hits (commas inside SQL text), the `instanceof PSQLException` hit (only that driver class exposes the constraint name, so the check is needed), and one `assertThrows` that is assigned on the line above.
- Not done:
  - (Done afterwards, with approval) Commit subjects from the first 13 commits used `Step N:` and ran past 72 characters. I rewrote only the messages, with `git commit-tree`, so every commit keeps its tree, author and date, and every subject is now conventional and 71 characters or fewer. I checked that the new `main` has the same files as the old one, then force-pushed with `--force-with-lease`. The old history is kept in the local branch `backup-before-history-rewrite`. Anyone with an older clone must re-clone or reset to `origin/main`.
  - The `\password` line in `sql/06_app_role.sql` is interactive, so I could not run it non-interactively. I tested the same grants with a password given on the command line.
  - The tests still need a database loaded first.
