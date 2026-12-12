# Design rationale

Short version of why the database looks the way it does. The ERDs and the full ambiguity log are in
[MODEL.md](MODEL.md). The build log, with evidence for each step, is in [NOTES.md](NOTES.md).

## 1. Key modelling and normalization decisions

**One table per thing, one fact in one place (3NF).** The export repeated a member's name, phone, plan and
notes on every booking row, and a class's trainer and capacity on every row for that class. Changing a phone
number meant editing 11 rows and hoping none was missed. Now:

| Table | One row is | Why it is separate |
|-------|-----------|--------------------|
| `member`, `trainer`, `class_type`, `plan` | one person, trainer, kind of class, plan | Facts about the thing itself, stored once |
| `class_session` | one scheduled class (Yoga, 5 Feb, 18:00) | Time, trainer, capacity and delivery mode belong to the occurrence, not to "Yoga" |
| `booking` | one member in one session | The link between the two. Holds only what belongs to the link: status and when |
| `membership` | one member on one plan for a date range | The plan is a fact that changes over time, so it needs a range |
| `plan_price` | one plan's price from a date | Same reason: prices change |
| `member_note` | one note | A member has many notes, so it cannot be a column |
| `payment` | one payment received | What was actually paid. Optionally tied to one booking, and a composite foreign key makes sure that booking is the same member's |
| `audit_log` | one change to a price, plan or booking | History of changes, separate from the data |

Every non-key column depends on the key, the whole key, and nothing else. Two cases I checked on purpose:
`ends_at` could be derived from start and duration, so it is a generated column and cannot disagree. Capacity
looks derivable from class type in the data (HIIT is always 10), but it is not a rule, because virtual classes
will differ, so it stays on the session.

**History is never overwritten.** `current_plan` in the export is the reason nobody could say what Kwame was on
before 10 February. A plan change now closes one `membership` row and opens another. A booking is cancelled, not
deleted. Prices have their own history. The foreign keys use `ON DELETE RESTRICT` for all of this, so a member,
plan, trainer or session with records cannot be removed. The one `CASCADE` is `member_note`, because a note has
no meaning without its member.

**The rules are in the database, not in the app.** The brief says capacity "must never" be exceeded and cannot be
left to the application. So:

| Rule | Mechanism | Proven by |
|------|-----------|-----------|
| Never over capacity | trigger that locks the session row and counts | test 1, 7, 10 and the concurrency test |
| One booking per member per session | `UNIQUE (member_id, session_id)` | test 2 |
| One person, one email, any letter case | unique index on `lower(email)` | test 3 |
| Trainer not in two places at once | exclusion constraint on trainer and time range | test 4 |
| One plan at a time | exclusion constraint on member and date range | test 5 |
| Virtual class has a join link | CHECK | test 6, 12 |
| Audit trail cannot be edited | trigger rejects UPDATE and DELETE on `audit_log` | test 9 |
| Health notes and payments are audited | same audit trigger | test 13, 15 |
| A payment is for a real amount and the member's own booking | CHECK (amount > 0) and a composite foreign key | test 14, 15 |

A CHECK cannot count other rows, so capacity needs a trigger. The trigger locks the session row (`FOR UPDATE`),
so two people booking the last spot at the same moment take turns and the second one is refused. That was tested
with two simultaneous transactions.

**Audit.** Triggers copy every change to a price, plan period or booking into `audit_log`, with the old and new
values, the time (the database's clock) and the person. The app tells the database who is acting with
`set_config('app.user', ...)` at the start of each transaction. `audit_log` has no foreign keys so its history
survives even if a row is later deleted.

**Data problems found in the export** (details in NOTES.md, Step 1): one class had 9 bookings in 8 seats, and one
booking was a duplicate hidden by capital letters in an email. Neither is loaded. The schema would refuse both.

## 2. How the schema takes on virtual classes without a rebuild

Virtual classes are a column value, not a new structure: `class_session.delivery_mode` is `IN_PERSON` or
`VIRTUAL`, and a CHECK requires a `join_url` for virtual and none for in-person.

Everything else is shared, which is the reason I did not make a second table: bookings, capacity, the trainer
clash rule, the audit trail and every query already work. Test 12 adds a virtual class with a link and shows the
same capacity rule refusing the second booking in a 1-seat virtual class. No existing query, trigger or Java
class changes.

A third mode later (for example HYBRID) is one word added to the CHECK. If virtual classes later need their own
fields (platform, recording link), those would go in a small `virtual_session_detail` table keyed by `session_id`,
so in-person rows do not carry empty columns. That is not needed today (YAGNI).

Not modelled because the brief and data do not say: rooms, staff accounts, waiting lists, refunds. Each is a new
table that points at an existing one, so none needs the current tables rebuilt.

## 3. Free-form notes: relational database or document store?

**Recommendation: keep them in the relational database**, in `member_note`. This is my reasoning, and I am
prepared to defend it.

Why relational:
1. **Small and simple.** There are 6 notes for 12 members. Each is a sentence with a category. That does not
   need a flexible schema.
2. **Always read by member.** The only access pattern is "show this member's notes", which is a foreign key
   lookup. The owner is not running analytics over note text.
3. **It is health information** (injury, asthma, pregnancy). Keeping it in one database means one place for
   access control, backup, deletion and audit. A second system doubles the places that can leak and must be
   secured. Health data is normally treated as sensitive personal data under data-protection law (in Ghana, the
   Data Protection Act, 2012). I have not taken legal advice, so check this before going live.
4. **Consistency.** With a second store, a member can be deleted in one system and their notes stay in the other,
   and there is no transaction across the two. In one database the foreign key handles it.
5. **No lock-in.** PostgreSQL has `jsonb` and full-text search, so if notes grow more structured I can add a
   `jsonb` column without a new system.

What would change my answer: notes become long documents with changing structure (training plans, assessments,
attachments), staff need fast free-text search over thousands of notes, or notes need a different retention or
access policy from the booking data. Then a separate document store, linked by `member_id`, is justified.

Audit: `member_note` changes are audited with the same trigger as prices and bookings (test 13). One trade-off: the
audit log then holds a copy of the note text, so it needs the same access control as the notes themselves.

## 4. The improvement beyond the brief

A dispute-ready view `v_booking_history` and a partial index that keeps the capacity check fast (one run on a
scratch database: 500 bookings in 26.5 s without the index, 0.15 s with, at 200,000 existing bookings). Reasoning
and evidence: NOTES.md, Step 8.

## 5. Known limits

- Assumed dates are labelled in MODEL.md: every member's first plan starts 2025-01-01 (A5), imported bookings have
  `booked_at` equal to the class time (A4), classes last 60 minutes (A11).
- "Plan at the time of a booking" uses the class date, because the export has no booking timestamp.
- Payments are modelled (`payment`, audited, linked to the member and optionally a booking) but no payment rows are
  seeded, because the sample data has none. Refunds are not modelled. `payment.member_id` repeats what `booking_id`
  already implies when a booking is named; I kept it on purpose so a monthly fee with no booking has an owner, and a
  composite foreign key stops the two disagreeing. That is a deliberate, enforced exception to strict 3NF.
- The concurrency test is one run on one machine. It shows the lock works, not how it behaves under heavy load.
- The Java layer has a demo and 22 JUnit tests (`src/test/java/akoma`, run with `mvn test`). They need a live
  database loaded first, so they cannot run on a clean machine without PostgreSQL.
