# Daraza financial engine

This document is the contract for how Daraza turns a loan, its interest terms and its repayments into
balances. Every number in the worked examples is asserted to the exact paisa by a passing unit test
(`app/src/test/.../finance/`); the expected values were first computed independently in exact rational
arithmetic (Python `Fraction`, no floating point) and then compared with the Kotlin engine.

> **Rule of the house:** if behaviour is not written here, it is not a guarantee. Where the engine had to choose,
> the choice is listed in [§17 Assumptions and decisions](#17-assumptions-and-decisions).

## Contents

1. [Architecture](#1-architecture)
2. [Money](#2-money)
3. [Rate periods and conversion](#3-rate-periods-and-conversion)
4. [Day-count conventions](#4-day-count-conventions)
5. [Simple interest](#5-simple-interest)
6. [Compound interest](#6-compound-interest)
7. [The accrual engine](#7-the-accrual-engine)
8. [Loan types, status and overdue policy](#8-loan-types-status-and-overdue-policy)
9. [Repayments and allocation](#9-repayments-and-allocation)
10. [Rounding](#10-rounding)
11. [Dates](#11-dates)
12. [Transaction ledger](#12-transaction-ledger)
13. [Database and migrations](#13-database-and-migrations)
14. [Errors](#14-errors)
15. [Rate changes and adjustments](#15-rate-changes-and-adjustments)
16. [Worked examples](#16-worked-examples)
17. [Assumptions and decisions](#17-assumptions-and-decisions)
18. [Test coverage](#18-test-coverage)
19. [Who uses the engine, and known limits](#19-who-uses-the-engine-and-known-limits)

---

## 1. Architecture

```
domain/                       pure Kotlin: no Android, no Room, no Compose, no clock
├── model/                    Money, Loan, Borrower, InterestConfiguration, Repayment,
│                             FinancialTransaction, LoanBalance, ...
├── error/                    DomainError (sealed), DomainResult
├── validation/               InterestConfigurationValidator, LoanValidator, BorrowerValidator
├── finance/                  THE ENGINE
│   ├── InterestRateConverter     quoted rate -> exact annual / per-compounding-period rate
│   ├── DayCountCalculator        30E/360, actual/360, actual/365, actual/actual
│   ├── CompoundingSchedule       capitalisation dates
│   ├── InterestCalculator        SimpleInterestCalculator, CompoundInterestCalculator
│   ├── InterestAccrualEngine     replays a loan to any date
│   ├── LoanSnapshot              snapshot of a loan and its event history for deterministic valuation
│   ├── LoanBalanceCalculator     THE balance API
│   ├── LoanMaturityCalculator    status as of a date
│   ├── RepaymentAllocator        interest-first / principal-first / proportional
│   ├── LoanSettlementCalculator  what it takes to close a loan
│   ├── LoanEstimator             the preview shown before a loan is confirmed
│   ├── PortfolioCalculator       values every loan on one date and sums the dashboard / analytics totals
│   ├── CollectionScheduleCalculator  pure reminder/collect-day feed derived from PortfolioView
│   └── LoanOperations            validated, allocated repayments & adjustments; reversal rules
└── repository/               interfaces only

data/
├── local/                    Room entities, DAOs, triggers, migrations, mappers
├── repository/               LendingService (transactions + ledger) and thin repository classes
└── backup/                   encrypted database backup and CSV/XLSX import and export (no interest arithmetic)
```

Dependency rules, enforced by the package layout:

* `domain` imports nothing from Android. Financial calculations are **not** in Composables, ViewModels, Activities or DAOs.
* Repositories **persist** what `LoanOperations` decided. They contain no interest arithmetic.
* The engine never reads the system clock. Every function takes an explicit date. `LendingService` holds the only
  `Clock` (for "today" in validation), fixed to `Asia/Kolkata` (see §11).
* There is **one** balance API, `LoanBalanceCalculator.calculate(snapshot, asOfDate)` (exposed as
  `LoanRepository.getLoanBalance`). The dashboard, analytics, assistant, exports and any future client must all use it.
* AI never touches balances or mutates storage directly. Queries run through `LedgerQueryService` / `LoanBalanceCalculator`,
  and every proposed mutation is validated by `NluValidator` and confirmed by the user before `FinancialActionCoordinator`
  calls `LoanOperations` and the repositories (see [`docs/NLU_ARCHITECTURE.md`](docs/NLU_ARCHITECTURE.md)).

## 2. Money

`Money(amountInPaise: Long, currencyCode: String = "INR")`: a `data class`.

* ₹1 = 100 paise. ₹10,000 = 1,000,000. ₹25,500.75 = 2,550,075 (`Money.ofRupees(25_500, 75)`).
* **No `Float` or `Double` anywhere in the financial path.** Interest is computed in `BigDecimal` and converted back to
  `Long` at the explicit rounding boundaries in §10.
* `+`, `−`, unary `−`, `× Long` and `timesRate` use `Math.*Exact`. Overflow throws `DomainException(FinancialOverflow)`,
  which public APIs return as `DomainResult.Failure(FinancialOverflow)`. It never silently wraps.
* Mixing currencies throws `CurrencyMismatch`. Only `INR` is accepted for loans (`InvalidCurrency`).
* `Money.parseRupees("25500.75")` never rounds: more than two decimals is an error.
* Largest accepted principal: `10^15` paise (₹10 trillion). It keeps interest arithmetic inside a `Long` for any
  supported rate and horizon.
* Stored in Room as `INTEGER` paise only (verified by a test reading `typeof(principal_paise)`). Display formatting
  (`util.CurrencyFormatter`, Indian grouping) is UI-only and never stored.
* `Money.paise` is kept as an alias for `amountInPaise` so Stage 1 code is unchanged.

## 3. Rate periods and conversion

A configuration stores **one** rate (percent, `BigDecimal`) and **how it is quoted** (`ratePeriod`):

`DAILY · WEEKLY · MONTHLY · QUARTERLY · HALF_YEARLY · YEARLY · CUSTOM` (`CUSTOM` carries `customPeriodDays`, 1–3650).

> **Rate period** = how often the *quoted rate* applies.
> **Compounding frequency** = when accrued interest is *capitalised*.
> They are independent: "2% per week, compounded monthly" is valid, and every combination passes validation (tested).

### The single conversion rule

A rate period is a length of time. A quoted `r%` per period accrues `r%` for every elapsed period of that length. To
compare periods, each day-count convention has a **nominal year** (`basis`):

| convention | basis |
|---|---|
| `THIRTY_360`, `ACTUAL_360` | 360 |
| `ACTUAL_365`, `ACTUAL_ACTUAL` | 365 |

| rate period | periods per nominal year | exact annual rate |
|---|---|---|
| `DAILY` | basis | `r × basis` |
| `WEEKLY` | basis / 7 | `r × basis / 7` |
| `MONTHLY` | 12 | `r × 12` |
| `QUARTERLY` | 4 | `r × 4` |
| `HALF_YEARLY` | 2 | `r × 2` |
| `YEARLY` | 1 | `r` |
| `CUSTOM(n days)` | basis / n | `r × basis / n` |

Consequences, all covered by tests:

* A monthly rate is **never** "annual ÷ 12". 4% a month is 48% a year; 24% per six months is 48% a year.
* Day-based periods (daily, weekly, custom) accrue exactly `r × days / periodDays` under every convention
  (`basis` cancels), so **1% per week for 14 days is exactly 2%**. The one exception is `ACTUAL_ACTUAL`, where days
  inside a leap year are divided by 366 (so a daily rate earns 365/366 of itself on 29 Feb); that is the documented
  meaning of actual/actual.
* Annual rates are carried as an **exact fraction** (`ExactRate`: numerator/denominator `BigDecimal`s). The only division
  happens once, when the rate is applied to money (§10).

### Per-compounding-period rate (a *completed* period)

`r_period = annual × (period share of the nominal year)`:

| compounding | share of year |
|---|---|
| `DAILY` | 1 / basis |
| `WEEKLY` | 7 / basis |
| `MONTHLY` | 1 / 12 |
| `QUARTERLY` | 1 / 4 |
| `HALF_YEARLY` | 1 / 2 |
| `YEARLY`, `ANNIVERSARY` | 1 |

So 12% per quarter compounded quarterly earns exactly 12% for each completed quarter under **any** convention,
and `A = P × (1 + r)ⁿ` holds exactly.

### Validation (`InterestConfigurationValidator`)

Rejected before saving: negative rate; more than 6 decimal places; annualised rate above 1000% (e.g. 84%/month);
`CUSTOM` without 1–3650 days, or days on a non-custom period; `SIMPLE` with a compounding frequency; `COMPOUND`
without one; an overdue rate that is missing when enabled, present when disabled, or itself out of range; blank id.

## 4. Day-count conventions

Counting is **end-exclusive**: `[start, end)` has `end − start` days, so a loan lent on 1 Jan has accrued 0 days on 1 Jan.

| convention | days | year divisor |
|---|---|---|
| `ACTUAL_365` | actual days | 365 |
| `ACTUAL_360` | actual days | 360 |
| `ACTUAL_ACTUAL` | actual days, split at each 1 January | that calendar year's length (365 or 366) |
| `THIRTY_360` | **30E/360**: `360ΔY + 30ΔM + (min(D₂,30) − min(D₁,30))` | 360 |

30E/360 properties: every whole month is exactly 30 days, so `1 Jan → 1 Feb` is 30 days and 2% a month on ₹10,000 is
**exactly ₹200**. It is additive (counting 15 Jan → 31 Jan → 28 Feb equals 15 Jan → 28 Feb), so splitting an
interval at a repayment never changes interest. Month-end: `31 Jan → 28 Feb` is 28 days, `31 Jan → 31 Mar` is 60.

**Defaults** (`InterestConfiguration.defaultDayCountFor`): rates quoted per month, quarter, half-year or year use
`THIRTY_360`; rates quoted per day, week or custom days use `ACTUAL_365`. All four conventions are selectable per loan.

## 5. Simple interest

```
interest = outstandingPrincipal × annualRate × T
T        = (days under the convention) / (year divisor)          // summed per part for ACTUAL_ACTUAL
```

Never capitalised. Interest does not earn interest. For a monthly rate this is the spec's
`daily rate = monthly × 12 / 365` under `ACTUAL_365`, and exactly "one monthly rate per whole month" under `THIRTY_360`.

## 6. Compound interest

Base for interest = outstanding principal + capitalised interest still owed.

* A **complete compounding period** (boundary to boundary, uninterrupted) earns `base × r_period`. After `n` complete
  periods the base is `P × (1 + r)ⁿ`. There is **no rounding per period**.
* An **incomplete period** (the stub before the as-of date, or split by a repayment, rate change or maturity) earns
  day-count simple interest on the base: `base × annual × T`.
* On reaching a boundary, accrued interest is added to capitalised interest ("capitalised" and "uncapitalised accrued"
  are reported separately).

### Compounding dates

All periodic frequencies are counted **from the lending date**, always from the original date (never from the previous
boundary), so there is no drift:

| frequency | boundary *k* |
|---|---|
| `DAILY` / `WEEKLY` | lending date + k days / + 7k days |
| `MONTHLY` / `QUARTERLY` / `HALF_YEARLY` | lending date + k / 3k / 6k months |
| `YEARLY` / `ANNIVERSARY` | lending date + k years (these two are identical) |

When the lending day does not exist in the target month, the last day of that month is used:

* lent 31 Jan, monthly → 28 Feb (29 in a leap year), 31 Mar, 30 Apr …
* lent 29 Feb 2028, anniversary → 28 Feb 2029, 28 Feb 2030, 28 Feb 2031, **29 Feb 2032**.

A February period that is short in days is still a **complete** period and earns the full periodic rate.

## 7. The accrual engine

`InterestAccrualEngine.accrue(AccrualInput)` replays a loan from its lending date to any as-of date.

**Breakpoints.** Time is cut at: the lending date, the as-of date, every repayment/adjustment, every configuration
(rate) change, the maturity date, and every compounding boundary. Each segment uses the configuration in force at its start.

**Order of operations on a date *D*:**

1. interest accrues up to *D*;
2. if *D* is a compounding boundary, accrued interest is capitalised;
3. events dated *D* are applied in recorded order. A repayment on a compounding date therefore pays capitalised interest.

**Interest payment order:** a repayment's interest part settles *capitalised* (older) interest first, then accrued interest.
Interest-bearing base shrinks accordingly.

**Inputs are plain data.** Repayments are replayed with their **stored** allocation (`RepaymentEvent(interestPaid,
principalPaid)`); allocations are never recomputed, so configuration changes cannot rewrite history. If a stored allocation
no longer fits (more interest than owed), the engine returns `InconsistentHistory` instead of hiding it.

**Output (`LoanBalance`):** principal, outstandingPrincipal, accruedInterest, capitalizedInterest, totalInterest
(= accrued + capitalised, interest still owed), interestPaid, totalRepayments, totalOutstanding
(= outstandingPrincipal + totalInterest), amountOverdue, maturityDate, status, asOfDate, lastAccrualDate,
nextCompoundingDate, and the `effectiveRate` actually in force (including whether it is the overdue rate).

`LoanBalanceCalculator.calculate(snapshot, asOfDate, asKnownAt?)` can also reconstruct the loan **as it was known at an
earlier instant**: entries recorded later are ignored and entries reversed later are still counted (audit reconstruction).

## 8. Loan types, status and overdue policy

* **`FIXED_TERM`**: needs a maturity date strictly after the lending date. **`OPEN_ENDED`**: no maturity date (supplying one is rejected).
  `LoanMaturityCalculator.maturityAfterMonths(17 Dec 2026, 4)` = 17 Apr 2027 (clamped to month end).
* Interest **never stops** at maturity.
* **Status as of a date** (pure function, `LoanMaturityCalculator.statusAsOf`):
  `DRAFT`/`CANCELLED` are explicit and returned as stored. Nothing owed → `SETTLED`. `OPEN_ENDED` → `ACTIVE`.
  `FIXED_TERM`: before maturity `ACTIVE`, **on** the maturity date `MATURED`, after it with anything unpaid `OVERDUE`.
* **A loan is never settled because a date passed.** Settlement happens only when the balance reaches zero through a
  repayment (including `settleLoan`) and can be undone by reversal.
* `DRAFT` loans accrue nothing and accept no repayments; `CANCELLED` loans owe nothing.
* The stored status is a cache that the repository refreshes after every change and in `refreshLoanStatus`
  (no background polling). `LOAN_MATURED` / `LOAN_OVERDUE` ledger entries are written once each (idempotency keys).
* **Overdue rate** (optional, explicit): in the same rate-period unit as the standard rate. From the maturity date
  onwards it **replaces** the standard rate for new accrual (it is not additive). Disabled → the standard rate continues.
  Interest accrued before maturity is never changed. `effectiveRate.isOverdueRate` shows which rate applies.

## 9. Repayments and allocation

`RepaymentAllocator.allocate(policy, amount, interestDue, principalOutstanding)` (the split always sums exactly to the amount):

| policy | rule |
|---|---|
| `INTEREST_FIRST` (default) | interest due first, rest to principal |
| `PRINCIPAL_FIRST` | principal first, rest to interest |
| `PROPORTIONAL` | `interest = round_HALF_UP(amount × interestDue / (interestDue + principal))`; principal gets the exact remainder; any rounding overflow past a side's limit moves to the other side |

* Overpayment is **not supported**: an amount above interest + principal is `RepaymentExceedsBalance`. Zero/negative is `InvalidRepaymentAmount`.
* Policy comes from the configuration in force on the repayment date and the resulting split is **stored on the repayment**.

**Ordering rule (protects recorded allocations).** Because a split depends on everything before it:

* a new repayment/adjustment may not be dated before the latest existing entry (`OutOfOrderEntry`), same-date entries are fine;
* only the **most recent** active entry can be reversed (`ReversalNotAllowed`). To change an older one, reverse the later ones first.
* repayments cannot be dated before the lending date or after today (India).

**Edits are audited:** `reverseRepayment(id, reason)` (reason mandatory) marks it reversed and writes `REVERSAL` ledger entries;
`replaceRepayment` does reversal + new repayment in **one** transaction. Reversing the repayment that settled a loan reopens it.

### 9.1 Interest basis after a partial repayment

Each interest configuration carries a `principalBasis`:

* `REMAINING_PRINCIPAL` (default): after a partial repayment, interest keeps accruing on the principal still owed.
* `FULL_PRINCIPAL`: interest keeps accruing on the full original principal, while any principal remains outstanding. A fully settled loan accrues nothing either way.

The basis is stored on the (immutable) interest configuration, and configurations take effect from their effective date, so interest already accrued is never rewritten. Existing loans migrate to `REMAINING_PRINCIPAL`, so no stored balance changes.

### 9.2 What-if repayments

`LoanOperations.simulateRepayment` answers "what if the borrower repays ₹X on date D?" without saving anything. It runs the same `prepareRepayment` and `LoanBalanceCalculator` used for a real repayment on an in-memory copy of the loan and returns the allocation (interest versus principal), the balance after the payment, the balance one month later with and without the payment, and the balance at maturity for fixed-term loans. It can apply a chosen interest basis (§9.1) to the hypothetical payment. It is read-only by construction: it has no access to storage.

### 9.3 Loan cancellation

`cancelLoan` is allowed only for an unsettled loan that has no repayments and no interest adjustments, and it requires a reason. It sets the status to `CANCELLED` and appends a `REVERSAL` ledger entry that points at the loan's creation entry; nothing is deleted. A cancelled loan owes nothing and is excluded from every portfolio total (see §17).

## 10. Rounding

Single policy: **`HALF_UP` to the nearest paisa**, at exactly these boundaries and nowhere else:

| # | boundary | what is rounded |
|---|---|---|
| 1 | an event (repayment or adjustment) is applied | capitalised interest and accrued interest, each, to whole paise (because the stored allocation is integer paise) |
| 2 | the as-of date is reported | capitalised and accrued interest, each separately (so displayed parts add up exactly) |
| 3 | `PROPORTIONAL` allocation | the interest share |
| 4 | `Money.timesRate` | result, with an explicit mode (default `HALF_UP`) |

Between boundaries values are `BigDecimal` at 34 significant digits (`MathContext.DECIMAL128`). Rates are exact fractions with one
division per segment, so a mathematically exact half-paisa can never be mis-rounded (tested: 0.5 → 1, 1.5 → 2, 0.49 → 0, 0.1 → 0).
Per-period capitalisation is **not** rounded.

## 11. Dates

* `LocalDate` for lending, maturity, repayment and effective dates; `Instant` (stored as epoch milliseconds) for `createdAt`, `recordedAt`, `reversedAt`.
* Stored as ISO-8601 text (`yyyy-MM-dd`), no time zone: a lending date is a calendar date, not an instant.
* The engine is clock-free. For "today" (rejecting future-dated repayments) `DefaultAppContainer` uses
  `Clock.system(ZoneId.of("Asia/Kolkata"))`, not the device zone, so a phone set to another time zone cannot change which dates are valid.
* Leap years (29 Feb), month-end lending dates, anniversaries, historical and future (up to ~100 years, `DateOutOfRange`) as-of dates are covered by tests.
* `recordedAt` is forced strictly increasing per loan (`max(clock, lastRecorded + 1ms)`) so entry order is always total.

## 12. Transaction ledger

`financial_transactions` is an **append-only** audit trail. A SQLite trigger aborts any `UPDATE` or `DELETE` (tested by raw SQL).
Each row stores `effectiveDate` (when it happened) and `recordedAt` (when it was entered), a description, the optional
`relatedTransactionId` and a flat JSON `metadata`. An `idempotencyKey` (unique) stops the same logical entry being written twice;
a duplicate id or key is `DuplicateTransaction`.

| type | written when | amount |
|---|---|---|
| `LOAN_CREATED` | loan created | principal |
| `INTEREST_ACCRUED` | at each repayment/adjustment | interest generated since the previous active entry (integer paise) |
| `INTEREST_CAPITALIZED` | same time, compound loans | the part of that interest that was capitalised |
| `REPAYMENT_RECEIVED` | repayment | amount (metadata: interest/principal split, method, reference) |
| `INTEREST_RATE_CHANGED` | rate change | 0 (metadata: old/new rate, period, effective date) |
| `LOAN_MATURED` / `LOAN_OVERDUE` | first status refresh on/after maturity / the day after, with a balance | outstanding then; effective date = the maturity date / day after |
| `LOAN_SETTLED` | a repayment leaves nothing owed | 0 |
| `ADJUSTMENT` | interest adjustment (`kind=INTEREST`, signed) or pre-repayment terms edit (`kind=TERMS_EDIT`) | signed |
| `REVERSAL` | any correction | magnitude of the entry it cancels; `relatedTransactionId` points at it; reason in metadata |

Corrections never delete: a reversal cancels the entry **and its dependent entries** (the accrual, capitalisation and settlement
lines posted with it), so summing the un-reversed entries always reconstructs the loan. Interest between events is derived by the
engine, not stored; the `INTEREST_*` lines are integer-paise statements made at event times, which makes them exact and auditable.
Repayments additionally cannot be deleted, edited (amount, date, allocation) or reversed twice: also enforced by triggers.

## 13. Database and migrations

Room database **version 4** (schemas for versions 1 to 4 exported to `app/schemas/`). All money `INTEGER` paise, rates `TEXT` (plain decimal), dates `TEXT`, timestamps `INTEGER`.

| table | notes |
|---|---|
| `borrowers` | UUID id, `is_archived`; never physically deleted (FKs are RESTRICT) |
| `interest_configurations` | immutable once used; `rate_period`, `custom_period_days`, `compounding_frequency`, `day_count_convention`, `effective_date`, … |
| `loans` | FK → borrower, FK → current configuration; `version` for optimistic concurrency |
| `loan_interest_configurations` | the loan's rate history (link table) |
| `repayments` | stores the permanent `allocation_to_*_paise`; `reversed_at` |
| `financial_transactions` | append-only ledger (see §12) |
| `conversations`, `conversation_messages` | the assistant's local chat history (added in version 3). Not part of the financial model: no balance is derived from them, and deleting a conversation cascades only to its own messages. |

Indexes on every foreign key, `(loan_id, effective_date)`, `(loan_id, repayment_date)`, `status`, and a **unique** index on `idempotency_key`.
Foreign keys are enforced (tested with raw SQL). Every multi-record change runs in one Room transaction (`LendingService.atomic`);
a failure at any step rolls back all of it (tested by forcing a mid-operation failure).

**Migration 1 → 2** creates the lending tables (SQL copied from the exported `2.json`, so a migrated database equals a fresh one),
leaves `app_meta` untouched, and adds the audit triggers. There is **no** `fallbackToDestructiveMigration()`; opening a v1 file
without the migration fails loudly (tested). Verified three ways: `MigrationTestHelper` schema validation; data preserved after migrating a
seeded v1 database; and a real upgrade of the Stage 1 install on a physical phone (user_version 1 → 2, `app_meta` row kept).
Version 2 contains the final rate-period columns directly.

**Migration 2 → 3** is purely additive: it creates the two conversation tables and their index (SQL copied from the exported `3.json`) and touches no lending table, so every borrower, loan, repayment and ledger entry is preserved. It is covered by a migration test.

**Migration 3 → 4** adds one column, `interest_configurations.interest_basis` (`TEXT NOT NULL DEFAULT 'REMAINING_PRINCIPAL'`), so existing loans behave exactly as before. It touches no loan, repayment or ledger row.

**Idempotent creation.** Retrying a request must never duplicate money records: ledger entries carry a unique `idempotency_key`, loan creation takes a request id that becomes the loan id (repeating it returns the existing loan), a repayment can be created with a caller-supplied id, and `NewBorrower.id` (optional) makes borrower creation return the existing borrower instead of a second one. Assistant proposals reuse their own id for this, so confirming twice is harmless.

**Backup and restore** (`data/backup`) copy and replace the *whole database file*, never rows. A restore therefore preserves ids, relationships, timestamps and the audit triggers exactly, and cannot trip the append-only protections. Restore is validated first (decrypt, version check, SQLite `integrity_check`). No balance is recomputed or altered by a backup, restore, export or import; imported rows pass the same validators as manual entry.

## 14. Errors

Public operations return `DomainResult<T>` (`Success` / `Failure(DomainError)`); raw SQLite and arithmetic exceptions are mapped to domain errors.
`DomainError` includes: `InvalidLoanAmount`, `InvalidRepaymentAmount`, `RepaymentExceedsBalance`, `FinancialOverflow`, `InvalidCurrency`, `CurrencyMismatch`,
`InvalidInterestRate`, `InvalidInterestConfiguration`, `InterestConfigurationNotFound`, `InterestConfigurationInUse`, `InvalidMaturityDate`,
`DateBeforeLendingDate`, `DateInFuture`, `OutOfOrderEntry`, `DateOutOfRange`, `InvalidBorrower`, `BorrowerNotFound`, `BorrowerArchived`, `LoanNotFound`,
`RepaymentNotFound`, `LoanAlreadySettled`, `LoanNotActive`, `LoanHasFinancialHistory`, `ConcurrentModification`, `DuplicateTransaction`,
`RepaymentAlreadyReversed`, `ReversalNotAllowed`, `InvalidAdjustment`, `InconsistentHistory`, `StorageFailure`. Each has a user-presentable message.
`Flow` observers map rows without catching: a corrupt stored row would surface to the collector (ViewModels should `.catch`).

## 15. Rate changes and adjustments

* **Rate change** (`changeInterestConfiguration`): adds a *new* configuration with a later `effectiveDate`; the old one is never edited. It may change the
  rate, rate period, overdue terms and allocation policy, but **not** the calculation type, compounding frequency or day-count convention.
  It cannot be dated before the latest repayment. Interest before the effective date is untouched (tested). A `INTEREST_RATE_CHANGED` entry is recorded.
  A configuration already used by a loan cannot be edited (`InterestConfigurationInUse`).
* **Adjustments** (`recordInterestAdjustment`) are the only sanctioned way to change interest owed: positive adds, negative waives (cannot exceed interest owed),
  reason mandatory, reversible while latest. Principal cannot be written off in Stage 2.
* **Terms edits** (principal, type, maturity) are allowed only before any repayment/adjustment exists and are recorded as a `TERMS_EDIT` adjustment. The lending date never changes.

## 16. Worked examples

All amounts in rupees; every figure is asserted exactly in a test.

**Scenario 1: Rahul.** ₹10,000, 1 Jan 2027, 2% monthly, open-ended, `THIRTY_360` default, valued 1 Feb 2027.
`10,000 × 0.24 × 30/360 = 200.00` → **₹200.00**. (Same loan on `ACTUAL_365`: 31 days → 10,000 × 0.24 × 31/365 = 203.84; `ACTUAL_360` → 206.67.)

**Scenario 2: Amit.** ₹30,000, 1 Jan 2027, 4% monthly, fixed-term, matures 1 Apr 2027.

| as of | interest | status | note |
|---|---|---|---|
| 31 Mar | 3,560.00 | ACTIVE | |
| 1 Apr | 3,600.00 | MATURED | 3 months × 1,200 |
| 2 Apr | 3,640.00 | OVERDUE | standard rate continues (no penalty configured) |
| 15 Apr | 4,160.00 | OVERDUE | 3 months + 14 days |
| 1 Jul | 7,200.00 | OVERDUE | still not settled |

With a 6%/month overdue rate: 2 Apr 3,660.00; 15 Apr **4,440.00** = 3,600 + 14 days × (30,000 × 0.72/360 = 60) = 3,600 + 840.

**Scenario 3: Priya.** ₹10,000 at 4% monthly, ₹400 interest owed, repays ₹2,000 interest-first → interest ₹400, principal ₹1,600,
principal left ₹8,400, interest left ₹0. A month later interest is `8,400 × 4% = ₹336.00`.
With `PRINCIPAL_FIRST`, a ₹3,000 repayment goes entirely to principal and leaves the ₹400 interest outstanding. With `PROPORTIONAL`, the same ₹2,000 splits ₹76.92 interest / ₹1,923.08 principal.

**Scenario 4: Karan.** ₹20,000, 3% monthly (36% a year), compounded on the lending anniversary, lent 1 Jan 2027.

| as of | capitalised | accrued | note |
|---|---|---|---|
| 31 Dec 2027 | 0 | 7,180.00 | 359/360 of a year |
| 1 Jan 2028 (anniversary) | 7,200.00 | 0 | 36% of 20,000 |
| 2 Jan 2028 | 7,200.00 | 27.20 | 1 day on 27,200 |
| 1 Jan 2029 | 16,992.00 | 0 | 20,000 × 1.36² − 20,000 |

**Rate period × compounding combinations** (₹10,000):

| terms | as of | capitalised | accrued |
|---|---|---|---|
| 1% per week, simple | +14 days | 0 | 200.00 |
| 4% per month, simple | +1 month | 0 | 400.00 |
| 2% per week, compounded monthly (`ACTUAL_365`) | +1 month | 869.05 | 0 |
| 12% per quarter, compounded quarterly | +2 quarters | 2,544.00 (1.12²) | 0 |
| 24% per six months, compounded yearly | +1 year | 4,800.00 | 0 |
| 24% per six months, compounded yearly | +1½ years | 4,800.00 | 3,552.00 (6 months × 24% on 14,800) |
| 3% per month, compounded monthly | +3 months | 927.27 (1.03³) | 0 |
| 3% per month, quarterly | +2 quarters | 1,881.00 (1.09²) | 0 |

**Leap years.** 12% yearly, 1 Jan 2028 → 1 Jan 2029 (366 days): `ACTUAL_365` 1,203.29 (366/365); `ACTUAL_ACTUAL` 1,200.00 exactly.
Lent 29 Feb 2028, 3%/month anniversary compounding: capitalised on 28 Feb 2029 (3,600.00), not on 27 Feb (accrued 3,580.00).

**Rate change.** ₹10,000 at 4%/month from 1 Jan, changed to 6% from 1 Mar: on 1 Mar interest 800.00; on 1 May 2,000.00 (800 + 2 × 600).

**Rounding.** ₹0.50 at 1%/month for a month = 0.5 paisa → 1 paisa; ₹1.50 → 1.5 → 2 paise; ₹0.49 → 0.49 → 0.

## 17. Assumptions and decisions

Decisions you confirmed:
* Monthly-quoted rates default to `THIRTY_360` (so Scenario 1 is exactly ₹200); the other conventions stay selectable.
* Periodic compounding is counted from the **lending date**; `YEARLY` and `ANNIVERSARY` are therefore identical.

Decisions made while implementing (change here and in the tests if you disagree):

1. **One `rate` + `ratePeriod`** replaces the spec's separate `annualRate / monthlyRate / yearlyRate / interestFrequency` (contradictory states become unrepresentable). Rates are **percent**, not fractions.
2. **`effectiveDate` lives on the configuration**; a rate change is a new configuration.
3. **`CompoundingFrequency.NONE`** was added (required for simple interest), and **`WEEKLY`** compounding was added so "2% per week compounded weekly" is possible.
4. **Day-count default depends on how the rate is quoted** (§4). The spec's "ACTUAL_365 default" applies to day-quoted rates.
5. **Completed compounding periods use the nominal periodic rate**, incomplete ones use day-count (so 12% per quarter is exactly 12% per quarter on any convention).
6. **Overdue rate replaces** the standard rate after maturity (not additive) and uses the same rate-period unit.
7. **Interest payments settle capitalised interest before accrued interest.**
8. **Entry ordering:** no entry dated before the latest entry; only the latest active entry is reversible (re-allocation is not supported).
9. **Rate changes** may not change calculation type, compounding frequency or day-count convention.
10. **Overpayment is rejected** (no overpayment policy exists yet). Principal write-offs are not supported.
11. **Allocation split is recorded at entry time** and replayed as stored.
12. **Maximum horizon** ~100 years; **maximum rate** 1000% a year; **6** decimal places in rates; **only INR**.
13. **`ACTUAL_ACTUAL`** converts day-based rates with a 365 nominal year, and scales by 365/366 inside leap years.
14. **30E/360** (not US 30/360) is the `THIRTY_360` implementation.
15. **`DRAFT`** loans accrue nothing; **`CANCELLED`** loans owe nothing and require no repayments or adjustments to exist.
16. **Every screen reads the engine.** The dashboard, analytics, ledger, loan and borrower screens, exports and the assistant all take their figures from `LoanBalanceCalculator` / `PortfolioCalculator`; with no loans the app shows true zeros and no sample data.
17. **Portfolio totals** (`PortfolioCalculator.summarize`) count every loan except `DRAFT` and `CANCELLED` toward *lent* and *repaid*, and only open loans (`ACTIVE`, `MATURED`, `OVERDUE`) toward *outstanding*. *Interest collected* is the interest allocated to recorded repayments (`interestPaid`); *total accrued interest* is interest still owed plus interest already paid. A loan whose balance cannot be calculated is shown with its error and contributes zero rather than an invented figure.
18. **AI output is never a source of figures.** The assistant may word an answer, but any wording containing an amount the engine did not produce is discarded and the engine's own sentence is shown.
19. **Reminders are derived, never stored as money.** `CollectionScheduleCalculator` turns the live portfolio into overdue, due-today, due-soon and "collect interest" reminders for a date given by the caller (it reads no clock). It is a pure function of loans and settings; it records nothing in the ledger and changes no balance. Daily-rate loans get no periodic collect day, to avoid an alert every day.
20. **Per-day, per-week, per-month and per-year interest** shown by the assistant is the engine's own difference between a loan's balance today and its balance one day, one week, one month or one year later, summed over open loans and assuming no repayment. It follows each loan's real rate, day count and compounding; nothing is multiplied out by hand.

## 18. Test coverage

**633 JVM unit tests** in total (`./gradlew :app:testDebugUnitTest`, all passing). The **278** below cover the engine, schedule calculation, validation, money and portfolio totals and assert exact paise (no floating-point comparisons):

| suite | tests | covers |
|---|---|---|
| `SimpleInterestTest` | 31 | every rate period, all conventions, partial months, zero days, leap years, month-ends, additivity |
| `CompoundInterestTest` | 32 | monthly/quarterly/half-yearly/yearly/anniversary/weekly/daily/custom, partial periods, user examples, calendar edges, invariants |
| `DayCountAndRateConversionTest` | 29 | day counts, every period→annual conversion, periodic rates, schedules |
| `LoanLifecycleTest` | 23 | fixed-term, open-ended, maturity, overdue (with/without penalty), settled, draft/cancelled, Amit |
| `RepaymentTest` | 46 | all 3 policies, partial/full/multiple/same-day/historical, maturity-date repayment, compound repayments, operations rules, reversal, adjustments, as-known-at |
| `EdgeCaseTest` | 28 | zero/tiny/huge, overflow, rounding ties, invalid dates, out-of-order, duplicate ids, rate changes |
| `ValidationTest` | 23 | configuration, loan and borrower validation |
| `MoneyTest` / `SnapshotAndResultTest` / `MetadataCodecTest` | 21 / 8 / 9 | value object, event ordering & result helpers, ledger JSON |
| `PortfolioCalculatorTest` | 24 | portfolio totals, status counting, borrower summaries, filters and search |
| `CollectionScheduleCalculatorTest` | 4 | overdue, due-today, due-soon and collect-day reminder feed, daily-loan exclusion |

The other **352** JVM tests (`290` AI/NLU/security/speech + `62` core/data/domain/util) cover the surrounding app: extracted NLU modules (`EntityExtractorTest`, `EntityResolverTest`, `ContextManagerTest`, `GrammaticalRoleAndRegistryTest`, `HinglishPromptRegressionTest`, `NluCorpusEvalTest` with 251 labeled cases, `AssistantPhraseEvalTest` replaying 68 device recordings with `68/68` across all three GGUF profiles), intent validation and assistant orchestration, Gemini and Sarvam HTTP clients against MockWebServer, local model capability selection, encrypted credentials and PIN, speech lifecycle, theme/text/language settings, routes and formatting utilities.

The independent reference implementation is included as `tools/financial-oracle/oracle.py` so the expected values can be reproduced. I also mutation-tested the engine: switching `HALF_UP` to `DOWN`, shifting the 30E day count, or drifting the monthly boundary makes 11, 3 and 15 tests fail respectively.

**On-device tests on real SQLite** (`./gradlew :app:connectedDebugAndroidTest`; run on an emulator, never a phone holding real data, because Gradle uninstalls the app afterwards). Across `app/src/androidTest/` (`22` files), **294 `@Test` methods** are defined (**83** in the three core data-layer suites: `LendingRepositoryTest` 50, `PortfolioAndWorkflowTest` 24, `MigrationAndPersistenceTest` 9). In the `0.6.5` verification on an Android 17 `arm64-v8a` emulator (`Daraza_8GB`), `AssistantFlowTest` (`46/46`) and `LocalModelSmokeTest#smokeTestHinglishPromptAudit` (`11/11` across all three GGUF profiles) passed after the final code edit; `smokeTestNegatedNonPaymentHypotheticals` (`5/5` x 3) and `smokeTestMoreNewRealWorldCases` (`23/23` x 3) passed prior to the Hinglish audit fixes, and `AiUiTest` (`41/41`) passed prior to the `invalidFields` currency-carryover refinement (which touched no Compose UI files), while `LocalModelSmokeTest#smokeTestRealLocalModelsWithNewPhrases` (`16/16` x 3) and `#smokeTestAggressiveBrokenVillageEnglish` (`14/14` x 3) passed earlier in the session, and Phase 7's `109/109` (`MigrationAndPersistenceTest`, `AssistantFlowTest`, `AiUiTest`, `Stage4StorageTest`) and `LocalModelEvalTest` (`68` phrases across all three GGUF profiles) passed previously. The data-layer tests cover: borrower archival; foreign keys (raw SQL);
append-only ledger and repayment immutability triggers; atomic rollback on mid-operation failure; duplicate ids; reversal and replacement;
settlement; maturity/overdue events written once; rate changes; adjustments; as-known-at reconstruction; compound loans end-to-end;
migrations 1→2, 2→3 and 3→4 (schema validation, data kept, triggers present, no destructive fallback); idempotent creation; and persistence after closing and reopening a file database.

## 19. Who uses the engine, and known limits

Every consumer goes through the same interfaces: `BorrowerRepository`, `InterestRepository`, `LoanRepository`, `RepaymentRepository`, `PortfolioRepository` and `LoanBalance`, all available from `AppContainer`, with `DomainError.message` for user-facing text and `Flow`s for lists. The manual screens, the analytics dashboard, notification scheduler, spreadsheet export and the assistant (`NluValidator` + `FinancialActionCoordinator`) all read and write through these domain contracts and validators (`LoanValidator`, `InterestConfigurationValidator`, historical edit locks); none contains separate interest arithmetic.

Known limits (documented, not hidden): only the latest entry can be reversed or have older-dated siblings inserted before it; no overpayment or principal write-off; one currency; `observe*` flows do not catch corrupt rows.
