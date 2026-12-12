# Akoma Fitness Studio: database foundation

A PostgreSQL database for a fitness studio that answers the owner's questions, makes an overbooked
class impossible, and keeps the history of plans, prices, bookings and payments. A Java 21 JDBC
layer reads and writes it. This is the applied lab for Database Fundamentals.

## Deliverables

| Brief asks for | Where |
|----------------|-------|
| Conceptual and logical ERD, ambiguity log | [MODEL.md](MODEL.md) (diagrams are Mermaid, drawn by GitHub) |
| Schema in 3NF with keys, constraints, triggers | [sql/01_schema.sql](sql/01_schema.sql) |
| Seed data | [sql/02_seed.sql](sql/02_seed.sql), generated from `data/*.csv` by [tools/generate_seed.ps1](tools/generate_seed.ps1) |
| SQL answers, each annotated | [sql/04_queries.sql](sql/04_queries.sql) |
| Java data-access layer (Member and Booking CRUD, parameterized, with a demo) | [src/main/java/akoma](src/main/java/akoma) |
| Design rationale, virtual classes, notes recommendation | [DESIGN.md](DESIGN.md) |
| One improvement beyond the brief | [Improvement](#improvement-beyond-the-brief) below |
| Build log, one entry per step | [NOTES.md](NOTES.md) |

## Improvement beyond the brief

A dispute-ready view `v_booking_history` and a partial index `booking_active_by_session`, in
[sql/05_improvement.sql](sql/05_improvement.sql). The view shows, for every booking, the plan, its
price and the amount paid on the class date, so staff can reconstruct a disputed charge without
writing joins. The index keeps the capacity check fast: on a scratch database with 200,000 bookings,
500 new bookings took 26,490 ms without it and 145 ms with it. Reasoning: [NOTES.md](NOTES.md) Step 8.
The numbers come from [tools/index_benchmark.sql](tools/index_benchmark.sql) and are saved in
[tools/index_benchmark_results.txt](tools/index_benchmark_results.txt).

## Evidence

| File | What it shows |
|------|---------------|
| [sql/03_constraint_tests.sql](sql/03_constraint_tests.sql) | 15 SQL tests: each forbidden action is refused, each allowed one works. Run by `tools/rebuild_db.ps1` |
| [tools/concurrency_test.ps1](tools/concurrency_test.ps1) | Two people booking the last seat at the same moment: one is accepted |
| [TEST_OUTPUT.txt](TEST_OUTPUT.txt) | `mvn clean test`: 22 JUnit tests, 0 failures |
| [DEMO_OUTPUT.txt](DEMO_OUTPUT.txt) | Output of the 10-step Java demo |
| [tools/index_benchmark_results.txt](tools/index_benchmark_results.txt) | Index timing |

## Prerequisites

- PostgreSQL 14 or newer (built and tested on 16). `psql` must be on your `PATH`, or pass
  `-Psql <full path>` to the scripts.
- The `btree_gist` extension. `sql/01_schema.sql` runs `CREATE EXTENSION IF NOT EXISTS btree_gist`,
  which needs a superuser or a trusted-extension setup. The extension ships with PostgreSQL's
  contrib package; on Debian or Ubuntu install `postgresql-contrib` first.
- JDK 21 and Maven 3.9 for the Java layer.
- PowerShell for the helper scripts in `tools/` (Windows PowerShell 5.1 or PowerShell 7).

## Run it

All commands run from the repository root.

```powershell
# 1. Create an empty database, load schema, seed and improvement, run the 15 SQL tests.
#    DROPS and recreates the database named by -Database.
powershell -File tools/rebuild_db.ps1 -Port 5432 -User postgres -Database akoma_fitness

# 2. Read the answers to the five business questions.
psql -U postgres -d akoma_fitness -f sql/04_queries.sql

# 3. Tell the Java layer how to connect. All three variables are required.
$env:AKOMA_DB_URL = "jdbc:postgresql://localhost:5432/akoma_fitness"
$env:AKOMA_DB_USER = "akoma_app"
$env:AKOMA_DB_PASSWORD = "<the password you chose for akoma_app>"

# 4. Run the Java tests and the demo (same commands in any shell once the variables are set).
mvn test
mvn -q exec:java
```

Bash equivalents for step 3: `export AKOMA_DB_URL=...`, `export AKOMA_DB_USER=...`,
`export AKOMA_DB_PASSWORD=...`. The `psql` steps and `mvn` steps are identical in Bash. Only the two
helper scripts in `tools/` need PowerShell.

Without PowerShell, load the database by running these with `psql -f`, in this order:
`sql/01_schema.sql`, `sql/02_seed.sql`, `sql/05_improvement.sql`, then `sql/03_constraint_tests.sql`
and `sql/04_queries.sql`. Then continue from step 3.

### Credentials

`psql` and `rebuild_db.ps1` read the password from `PGPASSWORD`, or from a `.pgpass` file. Prefer
`.pgpass` (see the PostgreSQL documentation) because an environment variable can show up in process
listings and shell history.

The Java layer should not run as a superuser. Create a login that can only read and write the
business tables, and can only add to the audit log:

```powershell
psql -U postgres -d akoma_fitness -f sql/06_app_role.sql   # prompts for the new password
```

The 22 Java tests were run as that role and pass.

## Layout

```text
.
├── BUSINESS_QUESTIONS.md, MODEL.md, DESIGN.md, NOTES.md, README.md
├── DEMO_OUTPUT.txt, TEST_OUTPUT.txt
├── pom.xml                      Maven build: compiler, JUnit tests, demo runner
├── data/                        the three CSV exports given with the lab
├── sql/
│   ├── 01_schema.sql            tables, constraints, triggers
│   ├── 02_seed.sql              seed data (generated)
│   ├── 03_constraint_tests.sql  15 rule tests
│   ├── 04_queries.sql           answers to the business questions
│   ├── 05_improvement.sql       view and index
│   └── 06_app_role.sql          least-privilege login for the Java layer
├── tools/
│   ├── rebuild_db.ps1, concurrency_test.ps1, generate_seed.ps1
│   └── index_benchmark.sql, index_benchmark_results.txt
└── src/
    ├── main/java/akoma/         Demo, and db/, dao/, model/ packages
    └── test/java/akoma/         JUnit tests and the TestData fixture
```

## The rule the database enforces

A class can never be booked past its capacity. The sample data contained one that was (Strength,
2025-02-07 12:00: 9 bookings in 8 seats). The 9th booking is not loaded, and the database refuses it:

```text
Session 18 is full (8 of 8 spots taken)
```

## Data decisions

Two rows of `data/class_bookings.csv` are deliberately not loaded: booking 94 (the 9th seat) and
booking 95 (a duplicate of booking 6 with the email in capitals). Two rows of test data were added so
the "include members with no activity" questions can be checked: a member who never booked and a
session nobody booked. Both are marked in the seed file. Reasons: [MODEL.md](MODEL.md) section 5.
