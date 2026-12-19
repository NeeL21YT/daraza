# Stage 3 implementation: borrowers, loans and repayments in the app

Stage 3 connects the Stage 1 shell and the Stage 2 financial engine into a usable, offline lending app. This document says what was
built, how data flows, which rules apply, how it was tested and what is deliberately **not** done. Read it together with
[FINANCIAL_ENGINE.md](FINANCIAL_ENGINE.md) (all formulas and rounding rules live there).

## 1. What a user can do now

| Area | Capability |
|---|---|
| Borrowers | add (name only is required), edit, archive/restore (never delete), search by name or phone, sort A–Z or by balance, filter active/archived, profile with totals and loan history |
| Loans | guided 6-step creation, fixed-term or open-ended, simple or compound interest, 7 rate periods (daily, weekly, monthly, 3 months, 6 months, yearly, custom days), 6 compounding frequencies, 4 day-count conventions, 3 repayment allocations, optional different rate after the due date, multiple loans per borrower |
| Loan details | live balance (principal, accrued and capitalized interest, total outstanding), terms in plain words, days elapsed, next compounding date, overdue and settled banners, edit, rate change |
| Repayments | record (cash/UPI/bank/other, reference, notes), allocation shown **before** saving, explicit confirmation, exact-amount settlement, history newest first, audited correction (reversal + replacement) and undo |
| Dashboard | total outstanding, principal outstanding, interest owed, active loans, overdue loans, repayments received, recent activity, quick actions; updates by itself |
| Ledger tab | the borrower list: search, filters (All, Active, Overdue, Settled, Open-ended, Fixed-term), sort, archived list, outstanding and loan counts, status chips |
| History | repayment history and a per-loan transaction (audit) history |

Everything works with no network. The app still declares **no permissions** (verified on the debug and release APKs).

## 2. Navigation

```
Bottom tabs:  Home · Ledger (borrower list) · Assistant · Settings         (tab bar shown only here)

Home ── Add borrower ─────────► add-borrower ──saved──► borrower/{id}
     ── Create loan ──────────► create-loan ──created──► loan/{id}
     ── Record repayment ─────► pick-loan ──pick──► loan/{id}/repay
     ── View ledger / Ask Daraza ► tabs
Ledger ── borrower row ───────► borrower/{id} ──► loan/{id}
       ── Add loan (button) ──► create-loan
borrower/{id}  ─ Edit ► borrower/{id}/edit · Add loan ► create-loan?borrowerId · Archive/Restore
loan/{id}      ─ Record repayment ► loan/{id}/repay
               ─ Settle loan      ► loan/{id}/repay?settle=true
               ─ Repayments       ► loan/{id}/repayments ─ Correct ► loan/{id}/repay?replace={repaymentId}
               ─ Transaction history ► loan/{id}/ledger
               ─ Edit loan        ► loan/{id}/edit ─ Change interest rate ► loan/{id}/rate
```

Routes are defined in one place (`core/navigation/Routes.kt`) and unit-tested. Each path starts with a distinct literal (`create-loan`,
`add-borrower`, `pick-loan`) so it can never be mistaken for an id. Screens other than the four tabs hide the tab bar. Back works at every
step; inside the wizard it walks the steps. Transitions are 90–120 ms fades.

## 3. Architecture and data flow

```
 Compose screen ──events──► ViewModel ──► repository interface (domain) ──► Room implementation
      ▲                        │                                                   │
      └──── immutable UiState ◄┘                    pure domain engine ◄────────────┘
                                       (LoanBalanceCalculator, LoanOperations, RepaymentAllocator, PortfolioCalculator)
```

* Every feature has a **UI**, a **ViewModel**, an immutable **UiState** and sealed **events** (`feature/borrower`, `loan`, `repayment`, `dashboard`).
  ViewModels: `DashboardViewModel`, `BorrowerListViewModel`, `BorrowerFormViewModel`, `BorrowerDetailsViewModel`, `CreateLoanViewModel`,
  `LoanDetailsViewModel`, `LoanEditViewModel`, `RateChangeViewModel`, `LoanPickerViewModel`, `TransactionHistoryViewModel`, `RepaymentViewModel`,
  `RepaymentHistoryViewModel`. No giant ViewModel.
* Features import only `core`, `ui`, `domain` and `feature/common` (checked: no feature imports another feature or `data`).
* Screens collect state with `collectAsStateWithLifecycle`; lists are `LazyColumn`/`LazyRow` with stable keys (ids).
* **No money arithmetic in ViewModels or composables.** ViewModels parse input, hold form state and call repositories; the numbers shown come from the engine.

### Where each number comes from

| Shown on screen | Produced by |
|---|---|
| Loan balance (principal, accrued, capitalized, total, status, overdue amount) | `LoanBalanceCalculator` (via `PortfolioRepository.observeLoanDetail`) |
| Borrower outstanding, active-loan count, status | `PortfolioCalculator` summing `LoanBalanceCalculator` results |
| Dashboard totals and counts | `PortfolioCalculator.summarize` |
| Repayment allocation and remaining balances (before saving) | `RepaymentRepository.previewRepayment` → `LoanOperations` → `RepaymentAllocator` |
| Settlement amount | `LoanBalance.totalOutstanding` on the chosen date, printed exactly (never typed, never rounded) |
| Loan creation estimate | `LoanEstimator`, which runs the real engine on a throwaway in-memory loan |

### Stage 3 additions to the domain and data layers

| Addition | Why |
|---|---|
| `PortfolioCalculator`, `PortfolioView`, `LoanSummary`, `BorrowerSummary`, `PortfolioSummary`, `LoanDetailView` | one place that groups, sums, filters and sorts engine balances (pure, clock-free, unit-tested) |
| `PortfolioRepository` + `RoomPortfolioRepository` | live `Flow`s over loans, configurations, repayments and the ledger; re-emit on any change or when the valuation date changes; valued off the main thread |
| `LoanRepository.createLoanWithConfiguration(NewLoanRequest)` | the configuration, loan, link row and ledger entry in **one** transaction; the request id becomes the loan id, so repeating it returns the same loan |
| `RepaymentRepository.previewRepayment(request, replacingRepaymentId?)` | shows what a repayment (or a correction) would do without writing anything |
| `NewRepayment.id` | optional client id making `recordRepayment` / `replaceRepayment` idempotent |
| `LoanEstimator` | illustrative interest for the review step |
| `SnapshotAssembler` | single place that builds a `LoanSnapshot` from rows (used by transactions and by the live flows) |
| `TodayTicker`, `AppContainer.clock` | the valuation date for screens, in India time; refreshed when the app returns to the foreground |
| `BorrowerListQuery`, `LoanFilter`, `BorrowerSort` | search/filter/sort model |
| `DomainError.InvalidBorrower.field` | lets forms put an error under the right field |

Stage 1's placeholder `LendingSummary` / `LocalLendingSummaryRepository` were removed.

## 4. Borrower management

* **List (Ledger tab).** Search matches the name (case-insensitive) or the phone number by digits (`98765` finds `+91 98765 43210`). Filters: a borrower
  appears when **any** of their loans matches (one overdue and one settled loan shows under both). Sort: A–Z (case-insensitive, then creation order) or
  biggest outstanding (ties broken by name). Archived borrowers are a separate list. Rows show name, optional phone, "N active loans", outstanding
  amount and a status word (Overdue / Active / All settled / No loans yet / Archived).
* **Add / edit.** Only the name is required. Duplicate names are allowed. Errors appear under the field that caused them ("Enter the borrower's name.",
  "That phone number does not look right."). A confirmation snackbar appears on success.
* **Profile.** total outstanding (large), total lent, repayments received, active and settled loan counts, contact details, and the loan history (every
  loan, each opening its details). Actions: Add loan, Edit, Archive/Restore.
* **Archiving** asks for confirmation, hides the borrower from the active list and from new loans, and **keeps every loan, repayment and ledger entry**.
  Money still owed by an archived borrower still counts in the dashboard.

## 5. Loan creation

Six steps with a progress header ("Step 2 of 6"), plus an explicit confirmation:

1. **Borrower**: search, pick, or **Add a new borrower** in a dialog. The new borrower is selected and nothing already entered is lost.
2. **Amount and date**: large ₹ field with the numeric keypad, live Indian-grouped preview ("₹12,34,567.89"), lending date (not in the future).
3. **Type**: fixed-term (due date required, after the lending date; quick choices 1/3/6 months, 1 year) or open-ended (no end date).
4. **Interest**: simple or compound; rate (%); rate period (per day, week, month, 3 months, 6 months, year, custom N days); for compound, how often
   interest is added (daily, weekly, monthly, quarterly, half-yearly, yearly, i.e. exactly what Stage 2 supports); day counting (4 conventions, the
   recommended one marked, default 30/360 for month-based rates and actual/365 for day-based); optional "different rate after the due date" for fixed-term loans.
   Each technical choice has a plain-language explanation.
5. **How payments are counted**: interest first (default), principal first, proportional, with a sentence each.
6. **Review**: borrower, amount, dates, type, rate and period, interest type, compounding, day counting, allocation. An **estimate** from the real engine
   ("An estimate only. It assumes nothing is repaid…"): at the due date for fixed-term loans, after 1 month / 3 months / 1 year for open-ended ones.

Then **Review and create → "Create this loan?"**. Nothing is stored before the user confirms (tested). On confirmation one transaction stores the interest
configuration, the loan, its link and the `LOAN_CREATED` ledger entry; the user lands on the loan details with a "Loan created" message. Repeated taps cannot
create a second loan: the button is disabled while saving, repeated events are ignored, and the repository is idempotent on the request id. A failure keeps
everything the user typed and shows the reason with a retry.

## 6. Repayments

* **Record.** amount, date (between the lending date and today), method, optional reference and notes. As soon as an amount is valid, the **"What will
  happen"** card (directly under the date, so it is visible while typing) shows: principal and interest owed on that date, the repayment, how much goes to
  interest and to principal, and the remaining principal, interest and total. "Pay the full amount (₹…)" fills the exact balance.
  **Review repayment → "Record this repayment?"** shows the allocation again; **Yes, save it** persists the repayment (with its permanent allocation) and
  the ledger entries in one transaction, then returns to the loan with updated balances. Cancel saves nothing (tested).
* **Settle.** From the loan details; the amount is the exact balance on the chosen date and cannot be edited (changing the date recomputes it). The dialog
  reads **"Settle this loan?"** with the exact figure. After confirming, the loan is `SETTLED`, the settlement date is the repayment date, the banner says
  "Fully repaid on …" and no further repayment can be recorded. Paying the exact total by typing it settles too.
* **History.** newest first, each row: date, amount, interest/principal split, method and reference; reversed rows stay visible, struck through and tagged.
  Tapping a row shows everything, including when it was recorded.
* **Corrections.** Only the **most recent** active repayment can be corrected (Stage 2 rule). **Correct this repayment** opens the form pre-filled with the
  preview computed as if the original were already reversed; a reason is required; saving reverses the original and records the replacement in one
  transaction. **Undo this repayment** reverses it (reason required). Nothing is ever deleted; the ledger gets `REVERSAL` entries.

## 7. Editing

* **Notes**: always editable (no confirmation, not a financial change).
* **Amount and due date**: editable only while the loan has no repayment or adjustment; changing them requires confirmation with an explanation
  ("Interest will be worked out again from the lending date…") and is recorded in the ledger. Afterwards they are locked so history stays exact.
* **Interest rate** (rate, period, after-due-date rate, allocation policy): a separate **Change interest rate** screen. The new rate starts on a date the user
  chooses, which cannot precede the latest repayment. The confirmation says that interest before that date stays exactly as it is and that recorded
  repayments are not changed. A new configuration is added; the old one is never edited (`INTEREST_RATE_CHANGED` is written).
* A **settled** loan cannot be edited or re-opened except by undoing its settling repayment (the supported reversal workflow).

## 8. Dashboard and ledger definitions

* **Open** loans = Active, Due-today (matured) and Overdue: money still owed. **Active loans** on the dashboard and the **Active** filter mean open loans
  (so they include overdue ones); **Overdue** is the subset past its due date with something unpaid.
* Settled, cancelled and draft loans never add to outstanding or to the open count; cancelled and draft loans are also left out of "total lent".
* "Repayments received" counts every non-reversed repayment on loans that are not cancelled/draft, settled loans included.
* "Interest accrued" on the dashboard is interest still owed (accrued + capitalized) on open loans.
* Recent activity: the last five meaningful ledger entries (loan created, repayment, settlement, rate change, correction…); per-repayment interest
  bookkeeping lines are hidden there (they are available in the loan's transaction history via a switch).

## 9. Validation and error handling

| Where | Rule |
|---|---|
| Borrower | name required (trimmed, ≤ 200); phone/email optional but must look valid when given |
| Amount | required, > 0, ≤ ₹10 trillion; max two decimals (never rounded); non-numbers are removed as the user types |
| Dates | lending date ≤ today; due date after lending date; repayment date between lending date and today; rate change not before the latest entry |
| Interest | rate required; custom period 1–3650 days; domain rules (≤ 1000 % a year, ≤ 6 decimals, compound needs a frequency, overdue rate required when on) |
| Repayment | amount > 0; cannot exceed what is owed (explained on screen and Review stays disabled); settled/cancelled loans reject repayments |
| Corrections | a reason is required |

Domain errors are shown with their plain-language message; raw exceptions never reach the screen (`DomainResult`). Duplicate submissions are prevented in
the UI (disabled/ignored while saving) **and** in the repositories (idempotent ids). Database failures surface as "Could not read or write local data".

## 10. Accessibility and design

Stage 1 design system throughout (Material 3, #087F5B, light and dark, 14 sp minimum text, larger-text option, 48 dp minimum touch targets, status as
words and colour). Amounts use tabular figures and Indian grouping. Testing the real semantics tree found one real accessibility bug, which is fixed: the
Ledger's floating "Add loan" button exposed no label at all to screen readers (the Material extended FAB drops its text from the semantics tree); it now has
an explicit content description.

## 11. Testing

Run on an API 37 emulator (`Pixel_10_Pro`); all numbers are from executed runs.

| Suite | Count | Covers |
|---|---|---|
| JVM unit tests | **340** | Stage 1 + Stage 2 (298) plus `PortfolioCalculator` (dashboard totals, open/overdue/settled counts, settled/cancelled/draft exclusion, multiple loans per borrower, search by name and phone, identical names, every filter, sorting, loan detail view), `LoanEstimator`, amount input sanitising/parsing, route definitions |
| On-device repositories | 80 | Stage 2 repositories, FK/trigger/rollback/migration/persistence, plus atomic and idempotent loan creation, repayment preview (no writes, correction mode, settlement), idempotent repayments, live portfolio flows (update by themselves, re-value on a new day), recent activity |
| On-device ViewModels | 49 | wizard step validation (every rate period, compounding, day-count default following the period), estimate from the engine, inline borrower, duplicate-submit, failure keeps input; repayment preview/confirm/settle/correct; borrower form/list/details; dashboard; history; edit lock; rate change |
| On-device UI (Compose, real navigation and Room) | 31 | empty states, tabs, quick actions, borrower add/duplicates/validation/archive/edit, ledger search and filters, the whole wizard incl. cancel-saves-nothing, fixed-term due date, inline borrower, all period/compounding options offered, loan details, overdue and settled screens, repayment preview/cancel/confirm, overpayment, settlement, correction, history, transaction history, edit lock, rate change, live dashboard |

**160 instrumented tests + 3 opt-in tools** (`ScreenshotTour`, `RealAppSeed`) that skip themselves unless asked. Final results: **340 / 340 unit** and **163 reported / 0 failed instrumented** (the 160 real tests plus the 3 opt-in tools, which skip); clean uncached `assembleDebug` and `assembleRelease` succeed; lint has no errors.

Manual verification: the opt-in seeder wrote a loan and a repayment into the **real** app database; after killing the process and relaunching, the dashboard
showed the right figures (₹20,910.00 outstanding on ₹25,000 lent two months earlier at 2 %/month with ₹5,000 repaid). The release APK has no INTERNET permission.

How the tests found real bugs: the wizard validated its interest configuration with a blank id (every loan creation would have failed); a test-harness
issue exposed that ViewModels over `WhileSubscribed` flows must be collected; the semantics-tree dump revealed the unlabeled "Add loan" button; a screenshot
review moved the repayment preview above the optional fields.

## 12. Decisions and assumptions

1. **The Ledger tab is the borrower list.** One screen serves both "borrower list" and "ledger overview"; there is no duplicate screen.
2. **Open vs active**, defined in §8.
3. **Lending dates cannot be in the future in the UI** (the domain would allow it); repayments are dated between the lending date and today (India time).
4. **Default day counting** follows how the rate is quoted (30/360 for month-based, actual/365 for day-based) unless the user chooses otherwise.
5. **ANNIVERSARY compounding is not offered**; it is identical to YEARLY in Stage 2.
6. **The "different rate after the due date" option is offered** for fixed-term loans (a Stage 2 capability) although the brief did not list it.
7. **Corrections follow the Stage 2 ordering rule** (only the latest active repayment), which the UI states.
8. **Idempotency ids** are generated once per screen, so a retry is safe and a new screen is a new operation.

## 13. Known limitations and deferred work

* No UI yet for **interest adjustments / waivers** (the repository supports them), for **cancelling or drafting a loan**, or for **extending a due date after
  repayments exist** (locked by design; use a new loan or the rate-change flow).
* Only the **latest** repayment can be corrected or undone; older ones need the later ones undone first.
* The portfolio is recomputed in full when anything changes. That is fast for hundreds of loans on the test devices, but it is not paged or incremental;
  a very large ledger would need that. The borrower list is filtered in memory.
* `LOAN_MATURED` / `LOAN_OVERDUE` ledger entries are written when the loan is next changed or refreshed (no background job); balances and statuses on screen are
  always computed for today regardless.
* The compound-interest estimate assumes no repayments (stated on screen).
* Not verified on a physical low-end (2 GB) device; the design avoids heavy work, but only a stronger phone and an emulator were used.
* The assistant, voice and everything in Stages 5–10 are untouched (the assistant still gives its honest "preview" reply).
* Compose UI tests use `createComposeRule`, which the library has deprecated in favour of a v2 API.
