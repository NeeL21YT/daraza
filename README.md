# Daraza

> **Just speak. We'll handle the numbers.**

Daraza is a modern, lightweight, **offline-first personal lending manager** for Indian users: money lent, repayments, interest and outstanding balances, in one place. It is built for people who would rather speak than type, and it never needs an account or an internet connection.

This repository is at **Stage 4.1: a complete offline lending app plus an optional, confirmation-first voice and chat assistant.** Stages 1-3 built the design system,
the deterministic financial engine and the full borrower / loan / repayment workflows. **Stage 4** adds a conversational assistant using *your own* Google Gemini key,
optional Sarvam speech, and an encrypted key vault. **Stage 4.1** makes Android's own speech recognition the main voice input (no extra key needed), with Hinglish support,
on-device recognition where the phone has it, and Sarvam as an optional fallback.

The assistant only ever **proposes**: every loan, repayment or borrower it understands appears as a card you must confirm, with the figures calculated by the local engine.
Everything works without it, and offline.

Details: [FINANCIAL_ENGINE.md](FINANCIAL_ENGINE.md) (formulas, rounding, ledger), [STAGE_3_IMPLEMENTATION.md](STAGE_3_IMPLEMENTATION.md) (screens, workflows) and
[STAGE_4_IMPLEMENTATION.md](STAGE_4_IMPLEMENTATION.md) (assistant, keys, voice, what is and is not verified). Voice accuracy has **not** been measured: see
[tools/voice-test-phrases.md](tools/voice-test-phrases.md).

## What is and is not implemented

| Implemented | Not implemented (later stages) |
|---|---|
| Android project, design system, light/dark/system theme, larger-text option | Reports and PDF export |
| **Borrowers**: add, edit, archive, search, sort, filter, profile | Cloud sync, accounts, payments |
| **Loan wizard**: fixed-term/open-ended, simple/compound, 7 rate periods, day counting, allocation, estimate, explicit confirmation | Regional-language *interface* (assistant replies already follow your language) |
| **Loan details** with live balances; **repayments** with preview, confirmation, settlement, history, audited corrections; rate changes | Measured voice accuracy (protocol provided, not yet run) |
| **Assistant (Stage 4)**: typed chat with your own Gemini key; adds borrowers, loans and repayments *only after you confirm*; read-only "ask your ledger"; local chat history | Live-tested Gemini and Sarvam calls (verified against documented shapes with mock servers only) |
| **Voice (Stage 4.1)**: Android speech recognition (default, on-device or Sarvam), Hinglish, live partial text, edit before sending | A backend proxy for keys (recommended before wide public release) |
| **Secure key vault**: AES-256-GCM in the Android Keystore, masked keys, fingerprint / screen lock / Daraza PIN to show, copy, replace or delete | |
| **Sarvam (optional)**: Saaras v4 speech-to-text and Bulbul v4 Flash text-to-speech; Assamese speech falls back to an installed Android voice or text | |
| **Dashboard and ledger** fed by the engine (search, filters, sort), recent activity | Cloud sync, accounts, payments (Stage 9) |
| **Money** value object (exact paise, overflow-checked) | Regional languages (Stage 10) |
| **Interest engine**: simple and compound, 7 rate periods, 4 day-count conventions, 7 compounding frequencies | Interest waivers and loan cancellation screens (supported by the repositories) |
| **Loans**: fixed-term and open-ended, maturity, overdue (optional penalty rate), settlement | Overpayment policy, principal write-off |
| **Repayments**: partial/full, 3 allocation policies, audited reversal and replacement | Editing amount or due date after repayments exist (locked by design) |
| **Append-only transaction ledger**, interest adjustments, rate changes | |
| **Room v2** database, foreign keys, audit triggers, tested 1 to 2 migration, repositories | |

Every number on the dashboard, ledger, loan screens and assistant answers comes from the local engine; there is no sample or demo data (an empty app shows zeros and empty states). The assistant needs a Gemini key and internet; without them it says so and the rest of the app is unaffected.

## Vision and audience

Daraza makes personal lending management accessible through natural conversation, voice interaction and transparent financial records. It is aimed at small shopkeepers, local merchants, individual lenders, freelancers, small business owners and families tracking informal lending, including non-technical users.

Principles: voice-first but never voice-only · offline-first · privacy-conscious · simple · light enough for 2 GB RAM phones · no mandatory registration or AI subscription · **financial accuracy above AI convenience**.

## Technical stack

| Area | Choice |
|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3 |
| Build | Android Gradle Plugin 9.5.3, Gradle 9.9.2 (Kotlin DSL, version catalog), KSP |
| Async / state | Coroutines, `StateFlow`, `ViewModel`, lifecycle-aware collection |
| Navigation | Navigation Compose (string routes) |
| Storage | Room (SQLite, schema v2) for records, DataStore Preferences for settings |
| DI | Manual (`AppContainer`), no Hilt |
| Tests | JUnit 4, kotlinx-coroutines-test (JVM); AndroidX Test + Room testing (on-device) |
| SDK | `minSdk 26` (Android 8.0), `compileSdk`/`targetSdk 37` |

Dependency versions are pinned in `gradle/libs.versions.toml`. Compose BOM is intentionally `2026.09.00`: newer Compose releases require `compileSdk 37.1`, which is not part of the SDK this project was set up against. Bump it together with the SDK platform.

## Architecture: Clean Architecture Lite, feature-based

```
app/src/main/java/com/daraza/app/
├── DarazaApplication.kt, MainActivity.kt, MainViewModel.kt, DarazaApp.kt
├── AppContainer.kt              composition root (the only place that knows implementations)
├── core/
│   ├── common/                  AppContainer interface + LocalAppContainer
│   ├── designsystem/            Spacing, Radius, Size tokens
│   ├── navigation/              DarazaDestination, nav host, bottom bar
│   └── platform/                AppInfo (version/build facts)
├── ai/                          Stage 4/4.1: provider, gemini, sarvam, security, intent, action, query, conversation, speech, voice
├── data/
│   ├── local/                   DarazaDatabase (v3), entities, DAOs, audit triggers, migrations, mappers
│   └── repository/              Room-backed repositories + transactional LendingService
├── domain/                      pure Kotlin: no Android, no Room, no clock
│   ├── model/                   Money, Borrower, Loan, InterestConfiguration, Repayment, FinancialTransaction, LoanBalance, ...
│   ├── finance/                 THE interest engine and balance calculator (see FINANCIAL_ENGINE.md)
│   ├── validation/              configuration, loan and borrower validators
│   ├── error/                   DomainError, DomainResult
│   └── repository/              repository interfaces
├── feature/                     each with screens, ViewModels, immutable UiState and events
│   ├── dashboard/  borrower/  loan/  repayment/        lending workflows (Stage 3)
│   ├── assistant/  ai/  settings/                      assistant chat and confirmation cards, AI and voice settings (Stage 4/4.1)
│   └── common/                  plain-language labels, shared LoanRow
├── ui/
│   ├── theme/                   colours, typography, shapes, DarazaTheme
│   └── components/              reusable composables (cards, amounts, empty state, ...)
└── util/                        CurrencyFormatter, Greeting
```

Dependency direction: `feature → core / ui / domain`, `data → domain`, and only `AppContainer.kt` wires `data` into `domain` interfaces. Features import only `feature/common`, never each other or `data` (checked).

### Decisions that future stages depend on

1. **Money is `Long` paise.** `Money(amountInPaise: Long, currencyCode)` is the only monetary type. Float/Double are never used for money. `CurrencyFormatter` formats with pure integer/string math (Indian grouping: `₹12,34,567.89`), so output is identical on every device.
2. **Financial logic is UI-independent.** `domain/` is plain Kotlin with no Android or Compose imports. The Stage 2 interest engine lives there (`domain/finance`) and is unit-tested on the JVM.
3. **Repositories are interfaces in `domain/`.** Swapping or adding implementations (Room aggregates, future sync) does not touch features. The dashboard and ledger read `PortfolioRepository`, whose live views are built from the Room tables and valued by the engine.
4. **No destructive migrations.** Users' money records must never be silently dropped. Each schema change needs a version bump, an explicit `Migration` in `DarazaMigrations`, and the regenerated JSON in `app/schemas/` (committed). `fallbackToDestructiveMigration()` is deliberately absent.
5. **AI never mutates balances.** Gemini returns JSON that is parsed and re-validated against the real ledger into a *proposal*; only the user's Confirm tap reaches `FinancialActionCoordinator`, which calls the existing repositories (idempotent, so a repeat can never duplicate). Speech recognition only ever produces text for the user to review.
6. **Replaceable providers.** `ConversationProvider`, `SpeechToTextProvider`, `TextToSpeechProvider` and the native speech engine are interfaces; `AiServices` is reached through `AppContainer.ai`, so fakes can replace any of them.
7. **Offline core, opt-in network.** The manifest declares only `INTERNET` (for the optional assistant, using your own keys) and `RECORD_AUDIO` (only while you are speaking a message). Lending features never need either. Keys are stored encrypted only; nothing is uploaded to a Daraza server because there is none.
8. **Centralised theming.** `ThemeMode` is persisted via `SettingsRepository` (DataStore). `MainViewModel` exposes the one authoritative stream; `ThemeMode.resolveIsDark` is the single place that decides light vs dark. The splash screen is held until the saved value loads, so there is no wrong-theme flash.
9. **Low-end device friendliness.** No bundled fonts or images, vector icons only, `LazyColumn` with stable keys, short fade transitions, lazily created database, no services or polling, only English strings bundled. The R8-shrunk release APK is ≈2.6 MB with the networking and biometric libraries.

## Financial engine (Stage 2)

Read **[FINANCIAL_ENGINE.md](FINANCIAL_ENGINE.md)**: it is the contract for every financial behaviour (formulas, rate conversion,
day counts, compounding, repayment allocation, overdue policy, rounding, dates, ledger, schema, errors) with worked examples and
every assumption listed.

In one paragraph: money is `Long` paise; interest is `BigDecimal` with exact rational rates and a single `HALF_UP` rounding policy at
named boundaries; the engine replays a loan to *any* date with an explicit date (never a clock); one function,
`LoanBalanceCalculator`, produces the balance every screen will use; repayments store their interest/principal split permanently;
the ledger is append-only and enforced by database triggers; corrections are reversals, never edits.

Architectural rules later stages depend on (in addition to the Stage 1 rules below):

* **One balance API.** Dashboard, assistant, reports and the web client call `LoanRepository.getLoanBalance` / `LoanBalanceCalculator`; nobody calculates interest elsewhere.
* **Rate period and compounding frequency are independent settings**, and the day-count convention is per loan (default 30/360 for monthly rates).
* **Allocations are history.** A repayment's split is stored when recorded and replayed as stored; configuration changes only affect the future.
* **Atomic mutations.** Every multi-record financial change is one Room transaction through `LendingService`; the UI never sees raw database errors (`DomainResult`).
* **A loan is never settled by the passing of time**, and interest never silently stops at maturity.

## Build, run and test

Requirements: JDK 17+ (JDK 21 recommended), Android SDK with platform 37 and build-tools. Create `local.properties` with `sdk.dir=/path/to/Android/sdk` (Android Studio does this automatically; the file is git-ignored).

```bash
export JAVA_HOME=/path/to/jdk21        # if no JDK is on your PATH

./gradlew :app:assembleDebug           # build  → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest       # 513 JVM unit tests (engine, portfolio logic, AI providers, intents, speech input)
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest   # 251 on-device tests: Room, Keystore, ViewModels, Compose UI (+3 opt-in tools)
./gradlew :app:lintDebug               # Android lint
./gradlew :app:assembleRelease         # R8-shrunk, unsigned release APK
```

Run on an emulator or device (Android 8.0+):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.daraza.app/.MainActivity
```

or open the project in Android Studio and press Run.

> **Tip:** set `ANDROID_SERIAL` when running `connected*` tasks if a physical phone is also attached. Gradle uninstalls the app after the run, which would wipe a real device's app data.

### Tests

* **JVM unit tests (513)**, which now also cover Stage 4/4.1 (mock-server Gemini and Sarvam, credentials and PIN, intents and validation, speech provider selection and session lifecycle) alongside: the financial engine asserts exact paise for simple and compound interest across every rate period, partial periods, leap years, month-ends, rounding ties, overdue policy, repayment allocation, settlement, rate changes, adjustments and validation, plus the Stage 1 suites (currency formatting and Indian grouping, theme and text-size preferences, DataStore persistence, navigation routes, assistant behaviour).
* **On-device tests (251)**, which now also cover Stage 4/4.1 (real Keystore and DataStore, concurrent confirmation, full assistant and voice flows, migration 2 to 3, a real speech-service probe) alongside: 80 repository tests on real SQLite (Stage 3 adds atomic/idempotent loan creation, repayment preview, live portfolio flows), 49 ViewModel tests and 31 Compose UI tests that drive the real app (wizard, repayments, settlement, corrections, dashboard, ledger). Of these, the Stage 2 set covers: foreign keys, append-only ledger triggers, atomic rollback, borrower archival, reversal/replacement, settlement, maturity events, migration 1 to 2 (schema validated against the exported JSON, data preserved, no destructive fallback) and persistence after closing and reopening the database.
* Expected values for the engine were produced independently with exact rational arithmetic (`tools/financial-oracle/oracle.py`) and cross-checked; the suite was mutation-tested (breaking rounding, day-count or compounding dates makes tests fail).

## Roadmap

| Stage | Scope |
|---|---|
| 1 | Foundation (done) |
| 2 | **Financial domain models, deterministic interest engine, loan lifecycle (done)** |
| 3 | **Borrower, loan and repayment management in the app (done)** |
| 4 | **Gemini BYOK assistant, Sarvam voice, secure key vault, confirmation-first financial actions (done)** |
| 4.1 | **Native Android speech input, Hinglish, on-device option, optional Sarvam fallback (done; accuracy not yet measured)** |
| 5-7 | Original voice, assistant and BYOK stages were delivered earlier as Stages 4 and 4.1; remaining work there is live testing and a key proxy |
| 8 | Reports and PDF exports |
| 9 | Optional encrypted mobile-web synchronisation |
| 10 | Regional languages and optional local LLM support |

## Notes

- `android:allowBackup` is `false` for now (privacy-conscious default). Revisit alongside export/backup in Stage 8.
- Database upgrades are never destructive: every schema change needs a migration, exported schema JSON and a migration test (see `DarazaMigrations`).
- The release build is unsigned; no signing keys or secrets are in this repository.

## License

[MIT](LICENSE) © 2026 NeeL21YT
