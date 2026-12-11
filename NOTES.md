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
