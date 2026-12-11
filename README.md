# Akoma Fitness Studio: database foundation

Database Fundamentals applied lab. A PostgreSQL database for a fitness studio that can answer the owner's
questions, makes an overbooked class impossible, and keeps the history of plans, prices and bookings.

## Where everything is

| Deliverable | File |
|-------------|------|
| ERDs (conceptual and logical) and ambiguity log | [MODEL.md](MODEL.md) |
| Schema (DDL, 3NF, keys, constraints, triggers) | [sql/01_schema.sql](sql/01_schema.sql) |
| Seed data (generated from `data/*.csv`) | [sql/02_seed.sql](sql/02_seed.sql), generator in [tools/generate_seed.ps1](tools/generate_seed.ps1) |
| Proof the rules hold (15 SQL tests) | [sql/03_constraint_tests.sql](sql/03_constraint_tests.sql), [tools/concurrency_test.ps1](tools/concurrency_test.ps1) |
| SQL answers to the business questions | [sql/04_queries.sql](sql/04_queries.sql) |
| Improvement: dispute-ready view and index | [sql/05_improvement.sql](sql/05_improvement.sql), benchmark in [tools/](tools/index_benchmark_results.txt) |
| Java data-access layer (JDBC) | [src/main/java/akoma](src/main/java/akoma), output in [DEMO_OUTPUT.txt](DEMO_OUTPUT.txt) |
| Java automated tests (36 checks) | [src/test/java/akoma/DaoTest.java](src/test/java/akoma/DaoTest.java), output in [DAO_TEST_OUTPUT.txt](DAO_TEST_OUTPUT.txt) |
| Design rationale | [DESIGN.md](DESIGN.md) |
| Step-by-step build log | [NOTES.md](NOTES.md) |
| The original brief data and questions | [BUSINESS_QUESTIONS.md](BUSINESS_QUESTIONS.md), [data/](data/) |

## Run it

Needs PostgreSQL 14 or newer (built and tested on 16) with the `btree_gist` extension (ships with PostgreSQL),
Java 17 or newer (tested on 21), and PowerShell for the helper scripts.

```powershell
# 1. Create an empty database and load everything (schema, seed, improvement), then run the 15 SQL tests.
#    Set PGPASSWORD first if your server asks for a password. This DROPS and recreates the database.
$env:PGPASSWORD = "<your postgres password>"
powershell -File tools/rebuild_db.ps1 -Port 5432 -User postgres -Database akoma_fitness

# 2. See the answers to the five business questions.
psql -U postgres -d akoma_fitness -f sql/04_queries.sql

# 3. Build and run the Java demo.
New-Item -ItemType Directory -Force lib | Out-Null
Invoke-WebRequest https://repo1.maven.org/maven2/org/postgresql/postgresql/42.7.4/postgresql-42.7.4.jar -OutFile lib/postgresql-42.7.4.jar
javac -d out -cp lib/postgresql-42.7.4.jar (Get-ChildItem -Recurse src/main/java -Filter *.java).FullName
$env:AKOMA_DB_URL = "jdbc:postgresql://localhost:5432/akoma_fitness"
$env:AKOMA_DB_USER = "postgres"
$env:AKOMA_DB_PASSWORD = "<your postgres password>"
java -cp "out;lib/postgresql-42.7.4.jar" akoma.Demo

# 4. Run the automated Java tests (same environment variables, database loaded as in step 1).
javac -d out -cp lib/postgresql-42.7.4.jar (Get-ChildItem -Recurse src -Filter *.java).FullName
java -cp "out;lib/postgresql-42.7.4.jar" akoma.DaoTest
```

Without PowerShell, run the files in order with `psql -f`: `01_schema.sql`, `02_seed.sql`, `05_improvement.sql`, then
`03_constraint_tests.sql` and `04_queries.sql`.

## The rule the database enforces

A class can never be booked past its capacity. The sample data contained one that was
(Strength, 2025-02-07 12:00: 9 bookings in 8 seats). The 9th booking is not loaded, and the database refuses it:

```
Session 18 is full (8 of 8 spots taken)
```

## Data decisions to know about

Two rows of `data/class_bookings.csv` are deliberately not loaded: booking 94 (the 9th seat) and booking 95 (a
duplicate of booking 6 with the email in capitals). Two rows of test data were added so the "include members with
no activity" questions can be checked: a member who never booked and a session nobody booked. Both are marked in
the seed file. Details and reasons: [MODEL.md](MODEL.md) section 5.
