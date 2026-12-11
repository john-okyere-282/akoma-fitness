# MODEL.md: Akoma Fitness Studio data model (modelling check-in)

Status: draft for reviewer check-in. Committed **before any schema (DDL) is written**.

## 1. What the business needs (and what it only implies)

| Need | Said in the brief | Implied |
|------|-------------------|---------|
| Class fullness, trainer popularity, lapsed members | Yes | Needs one row per booking with a real date and a real link to class and trainer |
| Never book past capacity | Yes | The database itself must refuse it, even with two front-desk staff booking at the same moment |
| Rebuild a member's booking history | Yes | Bookings are never deleted. A cancelled booking stays as a cancelled row |
| Which plan a member was on at a past date | Yes | Plan history with date ranges, never an overwritten column |
| Who changed a price or a booking, and when | Yes | An audit log written by the database, not by the application |
| Price at a past date | No | A charge dispute needs the price that applied then, so prices need history too |
| Virtual classes later | Yes ("about to start") | Delivery mode is data, not a new table structure |
| Member notes | Yes | Personal health data, so access and privacy matter |

## 2. Conceptual ERD (entities and relationships only)

```mermaid
erDiagram
    MEMBER ||--o{ MEMBERSHIP : "holds over time"
    PLAN ||--o{ MEMBERSHIP : "is held as"
    PLAN ||--o{ PLAN_PRICE : "priced over time"
    MEMBER ||--o{ BOOKING : makes
    CLASS_SESSION ||--o{ BOOKING : receives
    CLASS_TYPE ||--o{ CLASS_SESSION : "is scheduled as"
    TRAINER ||--o{ CLASS_SESSION : leads
    MEMBER ||--o{ MEMBER_NOTE : "has notes"
    MEMBER ||--o{ PAYMENT : pays
    PLAN ||--o{ PAYMENT : "paid under"
    BOOKING |o--o{ PAYMENT : "may settle"
    AUDIT_LOG }o..o{ PLAN_PRICE : "records changes to"
    AUDIT_LOG }o..o{ BOOKING : "records changes to"
```

## 3. Logical ERD (keys, main attributes, cardinality)

```mermaid
erDiagram
    MEMBER {
        int member_id PK
        text full_name
        text email "unique, case-insensitive"
        text phone "text, keeps leading zero"
        date joined_on
    }
    PLAN {
        int plan_id PK
        text code "unique: MONTHLY, CLASS_PACK, PAY_AS_YOU_GO"
        text billing_unit
    }
    PLAN_PRICE {
        int plan_id PK, FK
        date effective_from PK
        numeric price_ghs
    }
    MEMBERSHIP {
        int membership_id PK
        int member_id FK
        int plan_id FK
        date valid_from
        date valid_to "null = current"
        text recorded_by
    }
    TRAINER {
        int trainer_id PK
        text full_name
    }
    CLASS_TYPE {
        int class_type_id PK
        text name "unique: Yoga, HIIT, ..."
    }
    CLASS_SESSION {
        int session_id PK
        int class_type_id FK
        int trainer_id FK
        timestamp starts_at
        int duration_minutes
        int capacity "CHECK > 0"
        text delivery_mode "IN_PERSON or VIRTUAL"
        text join_url "required if VIRTUAL"
    }
    BOOKING {
        int booking_id PK
        int member_id FK
        int session_id FK
        timestamp booked_at
        text status "BOOKED or CANCELLED"
    }
    PAYMENT {
        int payment_id PK
        int member_id FK
        int plan_id FK
        int booking_id FK "optional, must be this member's booking"
        numeric amount_ghs "CHECK > 0"
        timestamp paid_at
        text method "CASH, MOBILE_MONEY, CARD, BANK_TRANSFER"
        text recorded_by
    }
    MEMBER_NOTE {
        int note_id PK
        int member_id FK
        text category
        text note_text
        timestamp created_at
        text created_by
    }
    AUDIT_LOG {
        bigint audit_id PK
        text table_name
        text row_key
        text action "INSERT, UPDATE, DELETE"
        jsonb old_values
        jsonb new_values
        text changed_by
        timestamp changed_at
    }

    MEMBER ||--o{ MEMBERSHIP : has
    PLAN ||--o{ MEMBERSHIP : "is held as"
    PLAN ||--o{ PLAN_PRICE : "priced by"
    MEMBER ||--o{ BOOKING : makes
    CLASS_SESSION ||--o{ BOOKING : receives
    CLASS_TYPE ||--o{ CLASS_SESSION : "scheduled as"
    TRAINER ||--o{ CLASS_SESSION : leads
    MEMBER ||--o{ MEMBER_NOTE : has
    MEMBER ||--o{ PAYMENT : pays
    PLAN ||--o{ PAYMENT : "paid under"
    BOOKING |o--o{ PAYMENT : "may settle"
```

`AUDIT_LOG` has no foreign keys on purpose. It stores `table_name` and `row_key`, so it keeps the history even after a row is deleted.

## 4. How each rule the business fears is made impossible

| Rule | Mechanism (built in a later step) |
|------|-----------------------------------|
| A class is never over capacity | Trigger on `booking` that locks the session row, counts active bookings and rejects the insert when full. A plain CHECK cannot count other rows |
| A member cannot book the same session twice | `UNIQUE (member_id, session_id)` |
| A trainer cannot lead two overlapping sessions | Exclusion constraint on `(trainer_id, time range of the session)` |
| A member is on one plan at a time | Exclusion constraint on `(member_id, date range)` so plan periods cannot overlap |
| A virtual class always has a join link | CHECK on `delivery_mode` and `join_url` |
| Price and booking changes are traceable | Audit trigger writes to `audit_log` using the database's own clock |

## 5. Ambiguity log

Each row is something the brief or the data left unclear, what I decided, and why.
These are my decisions and they are open to challenge at the check-in.

| # | Ambiguity | Decision | Why |
|---|-----------|----------|-----|
| A1 | "Class" can mean a type (Yoga) or one scheduled occurrence (Yoga on 5 Feb at 18:00) | Two tables: `class_type` and `class_session` | Bookings, capacity and trainer belong to the occurrence, not the type. Mixing them repeats data (3NF) |
| A2 | Which booking is the 9th in the overbooked Strength session? The export has no booking time | Load bookings 86 to 93 (first 8 by id). Booking 94 (Esi Quaye) is **not loaded** and is used to prove the trigger rejects it | Cannot be loaded without breaking the rule. Staff must decide whether Esi gets a spot elsewhere. Flag it, do not hide it |
| A3 | Booking 95 is the same member and class as booking 6, with the email in capitals | Treat as a duplicate. Not loaded. Email is unique ignoring case | A person has one booking per session. A case difference should not create a second person |
| A4 | The export has no booking timestamp, only the class time | `booked_at` is recorded for new bookings. Imported rows get `booked_at` = class time. "Plan at booking" is the plan on the **class date** | The only date the data has. Documented so the reviewer knows the limit |
| A5 | When did each member's first plan start? Only 3 changes are logged | Every original member gets `joined_on = 2025-01-01`, the start of the data window. The first membership row starts there. The plan before a logged change comes from `old_plan` | Akosua's change is dated 2025-01-25, before her first booking (2025-02-03), so "first booking date" would leave her old plan with no period. One clear start date for everyone is simpler and is labelled as an assumption |
| A6 | Plan history for members with no logged change | One membership row from `joined_on` to open-ended, on their `current_plan` | The export shows the current plan, and no change means it never changed |
| A7 | Does a plan change take effect on `changed_on` or the day after? | Takes effect **on** `changed_on` (new plan from that date, inclusive) | Simple rule, one date, no gaps or overlaps. Example: Kwame is MONTHLY from 2025-02-10 |
| A8 | Price history: the brief says a price changes, but `plans.csv` has only the current price | `plan_price` with `effective_from`. Seed has one price per plan, effective 2025-01-01 | Charge disputes need the price at the time. Only one price is known, so no history is invented |
| A9 | Who made a plan change: "Front desk (Esi)" and "Owner" are free text | Stored as text in `recorded_by` | There is no staff or user table in the brief. A staff table would be speculation (YAGNI) |
| A10 | Cancellations and attendance are not in the data | `status` BOOKED or CANCELLED. Cancelled rows are kept. Cancelled bookings do not count toward capacity or "booked" figures | History is never lost, and a cancelled spot can be reused. No "attended" status because nothing records attendance |
| A11 | Session length and rooms are not given | `duration_minutes` defaults to 60. No room table | The trainer clash rule needs a length. Rooms are not in the data, so a room table would be invented. Revisit if the owner has several rooms |
| A12 | "No booking in the last 30 days" from 2025-02-28 | Window is 2025-01-29 to 2025-02-28 on the **class date**, cancelled bookings excluded | Today is fixed by `BUSINESS_QUESTIONS.md`. A cancelled booking is not "coming" |
| A13 | "Last month" | February 2025: 2025-02-01 up to but not including 2025-03-01 | Half-open range avoids losing 28 Feb after 00:00 |
| A14 | Question 1 says include sessions nobody booked, but every session in the data has a booking | Seed adds one February session with no bookings, marked as added test data | Otherwise the LEFT JOIN logic is never tested |
| A15 | Question 3 says include members who never booked, but none exist in the data | Seed adds one member with no bookings, marked as added test data | Same reason as A14 |
| A16 | "Dispute a charge" implies payments, but there is no payment data | **Revised in step 10:** a `payment` table exists (amount, method, who recorded it, optional booking). No payments are seeded, because there is no real data to load. A booking's plan and price are still worked out from `membership` and `plan_price` on the class date | A dispute needs what was charged as well as what should have been charged. First decision was no table because it would be invented data. The table is structure only, so no data is invented. Open point: refunds (negative amounts) are not modelled |
| A17 | Trainer names are shown as "Daniel K." | `trainer.full_name` stores that text as given. Trainers are a table | The data has no full names. A trainer teaches several class types, so a table avoids repeating |
| A18 | Virtual classes: new table, or a column? | Same `class_session` table with `delivery_mode` and `join_url` plus a CHECK | Booking, capacity and trainer rules are identical for virtual. A second table would duplicate every query and constraint |
| A19 | Phone numbers | Stored as text | A number like `0244332211` loses its leading zero as an integer |
| A20 | Free-form member notes: same database or not | **Same database, in `member_note`**, one row per note, not in a document store. Full reasoning goes in the design rationale | Short, always read by member, health data needs the same access control and audit, and the volume is tiny. A document store is the later option if notes get structured or searched at scale |

## 6. Questions for the reviewer

1. Is A2 acceptable, leaving booking 94 out of the seed instead of cancelling a booking I cannot judge?
2. Is A5 acceptable, assuming every member's first plan started on 2025-01-01?
3. Is A20 (notes in the relational database) a reasonable call for this business?
