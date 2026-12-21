<p align="center">
  <img src="app/src/main/res/drawable-nodpi/daraza_dashboard_logo.png" alt="Daraza logo: an emerald cabinet with an open door and a rising sun" width="160">
</p>

<h1 align="center">Daraza</h1>

<p align="center"><b>Just speak. We'll handle the numbers.</b></p>

Daraza is an **offline-first personal lending manager for Android**, built for India (amounts in ₹ INR). It keeps track of money you have lent, the repayments you receive, the interest that has built up and who still owes what, all on your own phone. There is no account, no sign-up and no server of ours.

It is made for people who would rather talk than type: small shopkeepers, local merchants, individual lenders, freelancers and families who lend informally. An optional assistant lets you say *"Ravi ko 5000 diye 2% par"* and turns it into a loan you can review and confirm. The assistant can run **entirely on the phone with no internet and no key**: download a small AI model once (on any connection, for example Wi-Fi in town), and from then on it works with no signal, which suits shops, farms and villages with poor or no coverage. Or it can use **your own** Google Gemini key and an optional Sarvam key. Daraza never sees either.

| | |
|---|---|
| **Package** | `com.daraza.app` |
| **Version** | 0.6.5 (versionCode 11) |
| **Platform** | Android 8.0+ (`minSdk 26`, `compileSdk`/`targetSdk 37`) |
| **Stack** | Kotlin, Jetpack Compose, Material 3, Room, DataStore |
| **Interface languages** | English and Hindi |
| **APK size** | Debug build about 33.6 MB, mostly the native llama.cpp runtime (`arm64-v8a` and `x86_64`). Model files are not bundled; they are downloaded on request. An earlier release build measured about 2.6 MB before the on-device AI runtime was added. |
| **License** | [MIT](LICENSE) |

> **Accuracy before AI convenience.** Every number in Daraza comes from a deterministic, unit-tested interest engine. The AI only *proposes*. It never calculates a balance, never writes to the database, and nothing is saved until you tap **Confirm**.

---

## Contents

1. [What you can do with it](#what-you-can-do-with-it)
2. [Screens and navigation](#screens-and-navigation)
3. [The assistant](#the-assistant)
4. [Voice input and spoken answers](#voice-input-and-spoken-answers)
5. [Privacy and security](#privacy-and-security)
6. [Your data: backup, export, import and sharing](#your-data-backup-export-import-and-sharing)
7. [Financial engine](#financial-engine)
8. [Languages](#languages)
9. [Technical stack](#technical-stack)
10. [Architecture](#architecture)
11. [Design decisions](#design-decisions)
12. [Build, run and test](#build-run-and-test)
13. [Setting up the assistant (bring your own keys)](#setting-up-the-assistant-bring-your-own-keys)
14. [Verification status and known limits](#verification-status-and-known-limits)
15. [Release history](#release-history)
16. [Repository layout](#repository-layout)
17. [License](#license)

---

## What you can do with it

**Lending records (works with no internet, ever)**

- **Borrowers**: add, edit, archive, search, sort and filter; a profile with their loans and transaction history; one-tap call and SMS (these open your dialer and messaging app, so Daraza needs no phone permissions).
- **Loans**: a step-by-step wizard for fixed-term or open-ended loans, **simple or compound** interest, seven rate periods, four day-count conventions and seven compounding frequencies. It shows an estimate and asks for explicit confirmation before saving.
- **Repayments**: partial or full payments with a preview of how each rupee is split between interest and principal, three allocation policies, one-tap settlement, and **audited corrections** (a reversal plus a replacement, never a silent edit).
- **Live balances**: outstanding principal, interest owed, overdue status (with an optional penalty rate), maturity, and a projection table for any loan.
- **Append-only ledger**: every financial event is recorded permanently; database triggers refuse edits and deletes of ledger rows.
- **Rate changes** on an existing loan, applied from the change date forward without rewriting history.
- **Cancel loan**: a loan entered by mistake can be cancelled with a mandatory reason and a confirmation. It is marked Cancelled and leaves every total; its history stays in the ledger. Only loans with no repayments or interest adjustments can be cancelled.
- **"On the due date" summary** on every fixed-term loan: original principal, total interest by the due date, and principal + interest, from the engine's projection.
- **Interest basis after a partial repayment**: ongoing interest can be calculated on the remaining principal (default) or on the full original principal.
- **Reminders** (offline): a Collect Day calendar and a Reminders hub for overdue loans, loans due today or soon, and interest collect days, with local notifications you can tune (on or off, collect-day and overdue alerts, how many days ahead, time of day). Reminders are rebuilt after a reboot.

**Insight**

- **Dashboard**: total outstanding, principal outstanding, total principal lent, repayments received, interest accrued and collected, active and overdue loan counts, recent activity and quick actions.
- **Analytics**: Overview, Loans and Borrowers tabs (with an export shortcut to Import & Export); nine reporting periods (today, this week, this month, last month, last 3 months, last 6 months, this year, previous year, all time); lent-vs-repaid trend chart; period-over-period change; repayment rate; loan distribution; rankings.
- **Ask your ledger** (assistant): read-only questions (outstanding balance for one person or everyone, who owes the most, interest earned or accrued, **interest earned per day, week, month or year**, overdue loans, total lent, repayment history, monthly summaries, projections to a future date, what-if repayments) answered from the same engine.

**Assistant and voice (optional)**

- Chat by typing or speaking in English, Hindi or Hinglish. The chat can run **on your phone** with a small downloaded model (no key, and **no internet after the one-time download**, so it works in remote areas with no network) or through Google Gemini with your own key.
- It can add a borrower, create a loan, record a repayment or edit a loan (principal, maturity date or interest rate), always as a card you confirm.
- The assistant can answer in Hindi or English and read replies aloud.

**Your data**

- Encrypted local backup and restore, Excel (`.xlsx`) and CSV export and import, and PNG or plain-text summaries you can share.

**Everything else**

- Light, dark or system theme, a larger-text option for older users, English or Hindi interface, a biometric or PIN-protected key vault. There is **no sample data**: an empty app shows zeros and empty states.

---

## Screens and navigation

On a fresh install, a three-page onboarding introduces Daraza (welcome, loan tracking and privacy). It can be swiped or dismissed with **Skip**; completion is saved once, so later opens go straight to the dashboard.

Five bottom tabs, everything else opens on top of them.

| Tab | What it holds |
|---|---|
| **Home** | Emerald hero card with total outstanding, KPI tiles (principal outstanding, repayments received, interest, active and overdue loans), an "Ask Daraza" strip, recent activity and 2x2 quick actions (create loan, record repayment, add borrower, view ledger). |
| **Analytics** | Overview, Loans and Borrowers tabs, a period selector, the trend chart and an export shortcut. |
| **Ledger** | A *Borrowers* tab (search, status filters All, Active, Overdue, Settled) and a *Transactions* tab (filters All, Loans, Repayments, Other) with a detail sheet showing repayment progress. |
| **Assistant** | The chat: text box, microphone, confirmation cards and an analytics shortcut. |
| **Settings** | Backup and restore, import and export, appearance, text size, app language, AI and voice, privacy and about. |

Screens reached from those tabs:

- **Borrower**: avatar header, Call / Message / Share chips, Overview / Loans / Transactions tabs, Edit and Archive.
- **Loan**: Overview / Repayments / Projection tabs, repayment-progress bar, buttons for *Record repayment*, *Settle loan*, *Repayments* and *Transaction history*; separate screens for editing terms and changing the rate.
- **Create loan**, **Record repayment** (preview, then confirm), **Repayment history** and **Transaction history**.
- **Backup & Restore**, **Import & Export**.
- **Gemini**, **Sarvam**, **Voice and language** and **PIN** settings.

The visual design (emerald fintech palette, pastel KPI tiles, pill tabs, vector icons only) follows the reference images in [`mockup/`](mockup/). These are design references, not screenshots of the running app.

---

## The assistant

The assistant is a thin, **confirmation-first** layer over the same repositories the manual screens use (full pipeline documentation: [`docs/NLU_ARCHITECTURE.md`](docs/NLU_ARCHITECTURE.md)).

```
 typed text or speech transcript
              │
              ├──────────────────────────────┐
              ▼                              ▼
   Single LLM call                  Concurrent Pre-Extraction
   (Local GGUF or Gemini BYOK)      (EntityExtractor + GrammaticalRoleAnalyzer
   returns structured JSON           on Dispatchers.Default)
              │                              │
              └──────────────┬───────────────┘
                             ▼
   IntentParser              repair/parse JSON; read-only KeywordIntent fallback when needed
                             │
                             ▼
   NluValidator              grammar/tense guards, EntityResolver + NameMatcher,
   (IntentValidator facade)  ContextManager, IntentRegistry, domain validation & math
                             │
                             ▼
   Proposal card             all editable fields shown, figures from the engine
                             │
                       you tap Confirm   ← the ONLY path to a write
                             ▼
   FinancialActionCoordinator → existing repositories (idempotent)
```

**What it can do**

| Request | Result |
|---|---|
| "Add Ravi Sharma, 98xxxxxx10" | Proposal to create a borrower |
| "Ravi ko 5000 diye 2% monthly" | Proposal to create a loan (the "X ko ... diye" or "X took from me" forms mean a loan) |
| "Ravi ne 1000 diye" | Proposal to record a repayment (the "X ne ... diye" form means a repayment) |
| "Woh kal 1000 lauta dega" | Future-promise clarification (asks whether to simulate, mark already paid, or ignore — never records a completed repayment silently) |
| "Change Ravi's loan rate" / edit a loan | Edit proposal (principal, maturity date on pre-history loans, or forward-dated interest rate) with all fields editable before confirming |
| "Who owes me the most?", "How much is overdue?", "By June 2027 how much will I earn?" | Read-only answer from the engine |
| "How much interest am I getting per day from Laxmi?", then "per month?" | Interest earned per day, week, month and year, from the engine; the follow-up keeps Laxmi (or switches to everyone on "what about all?") |
| "What if Laxmi repays ₹2,000?" | What-if simulation (asks return date and partial-repayment basis if missing): split and balances one month later and at maturity; nothing is saved |

**Safety rules built into the code**

- The model (local or Gemini) **never** writes to Room, runs SQL or calculates balances.
- **Grammatical role and tense guards (`GrammaticalRoleAnalyzer`)**: distinguishes giving (`ko`) vs receiving (`ne` / `mere se`) and completed payments vs future repayment promises or hypothetical questions.
- **A borrower name nobody said is never trusted.** Small models sometimes copy a name from their own prompt examples; such a name is discarded, and `NameMatcher` enforces word boundaries plus an initial-sound guard (for example `"Riya"` never fuzzily collapses into `"Priya"`).
- **Weak models degrade gracefully.** If a model returns unusable output twice (or says "unknown"), plain read-only questions are still understood from `KeywordIntent`. That fallback can only return read-only queries; it can never create or change a record.
- An **`AmountGuard`** discards any Gemini wording that contains an amount the local engine did not compute.
- Existing-vs-new borrower and create-vs-edit ambiguity is resolved by asking, not guessing. Cross-script matching links Latin and Devanagari spellings (for example `"लक्ष्मी"` ↔ `"Laxmi"`).
- **Editable proposals and quick resend**: tapping **Edit** on a proposal opens the full field editor (`EditProposalDialog`, re-validating every change through `NluValidator`), and a **Copy previous** chip lets you reuse your last prompt immediately.
- Every proposal has a stable id, which is reused as the loan request id, repayment id or borrower id. Tapping Confirm twice, or retrying after a timeout, **cannot create duplicates**.
- A financial mutation is **never retried automatically** after an AI timeout.
- Conversation history is stored locally in Room (and is therefore included in your encrypted backups).

**Model handling.** The default Gemini model is `gemini-3.8-flash`, and the model id is configurable in settings (presets: `gemini-3.8-flash`, `gemini-3.6-flash`, `gemini-3.5-flash-lite`). If the primary model is busy or unavailable, Daraza can fall back through the other presets in order, with short timeouts on the fallback attempts and a per-model cooldown. This is on by default and can be switched off. A key counts as **Connected** only after a real test request succeeds.

**On-device AI (default).** The chat provider defaults to **Local AI** and automatically reloads your last active downloaded model when the app restarts (unless disabled). Models are never bundled: from Settings you download one profile (Gemma 3 270M IT, about 253 MB; Qwen3 0.6B, about 639 MB; or Qwen3 1.7B, about 1.83 GB) from Hugging Face (`n_ctx=2048`, `n_batch=256`, `n_threads=4`, greedy decoding; see [`docs/local-ai-models.md`](docs/local-ai-models.md)). The download resumes if interrupted and is verified against the published SHA-256 before use. Inference runs through an embedded **llama.cpp** runtime (arm64 and x86_64), and a manually tuned compact prompt keeps requests small (`IntentRegistry` is never auto-expanded into it). With a local model, answers are shown as Daraza's own verified sentence rather than being reworded by the model. Switch to Gemini any time in Settings.

**Using the assistant with no internet (remote areas).** Everything in the lending app already works offline. The AI chat can too:

1. Once, while you have any internet connection (home or town Wi-Fi, mobile data), open Settings → AI and voice and download the model your phone recommends. The download can be paused and resumes where it stopped, which helps on a weak connection.
2. After that, typed chat, borrower and loan questions, per-day/month/year interest, what-if repayments and proposals you confirm all work with **no network at all**. Nothing is sent anywhere.
3. Voice input uses your phone's own speech recognition. It also works offline only if the phone has an offline language pack installed for your language (Voice and language settings show what your phone offers); the optional Sarvam voice and the Gemini option always need internet.

The model must fit your phone's memory: roughly 3 GB phones can run Gemma 270M, 4 GB phones also Qwen 0.6B, and Qwen 1.7B needs 6 GB or more. Unsupported models are shown disabled with the reason. The models are small, so very unusual wording may need rephrasing; the lending records and every figure are always calculated by Daraza itself.

---

### Assistant benchmark (measured on real on-device models & NLU corpus)

The NLU pipeline is evaluated across two complementary suites (full breakdown in [`docs/NLU_ARCHITECTURE.md`](docs/NLU_ARCHITECTURE.md)):

1. **Versioned JVM regression corpus** (`app/src/test/resources/corpus/nlu_corpus.json`, **`v1.0`**, **251** reviewed cases across English, Hindi Devanagari, and Hinglish): `251/251 (100%)` intent/outcome accuracy, `55/55` entity extraction, `14/14` missing-field detection, `168/168` grammatical direction/tense accuracy, `4/4` malformed JSON recovery, and `0` unsafe mutations.
2. **Curated on-device GGUF suite** (`EvalCorpus v2.0`, **68** phrases including `14` grammatical-role, direction, tense, ambiguity, and mutation safety checks). All three downloadable models were run through the app's `llama.cpp` JNI runtime on an Android 17 `arm64-v8a` emulator (`Daraza_8GB`, `8,039 MB` RAM), and raw replies are stored in `app/src/test/resources/eval/` for deterministic JVM replay:

| Model (`Quantization File`) | Raw intent (raw exact entities) | Invalid JSON | End-to-end through Daraza | Grammar & safety (`14`) | Median / mean latency | Peak PSS memory |
|---|---|---|---|---|---|---|
| Gemma 3 270M IT (`gemma-3-270m-it.gguf`) | 13 / 68 (4 / 68) | 10 / 68 | **68 / 68** | 14 / 14 | 1.95 s / 2.17 s | 623 MB |
| Qwen3 0.6B (`qwen3-0.6b.gguf`) | 27 / 68 (13 / 68) | 1 / 68 | **68 / 68** | 14 / 14 | 2.07 s / 2.16 s | 1,623 MB |
| Qwen3 1.7B (`qwen3-1.7b.gguf`) | 35 / 68 (16 / 68) | 0 / 68 | **68 / 68** | 14 / 14 | 5.76 s / 5.89 s | 3,905 MB |

How to read it: small 270M–1.7B models get raw intent/entities right in at most 51% / 24% of utterances on their own and occasionally hallucinate borrower names (`gemma-3-270m-it` invented `9` names) or invalid `currency` fields when the user spoke in rupees. Daraza's deterministic extraction, grammatical-role guards, ambiguity clarification, foreign-currency detection (rejecting real foreign currencies like `$500` even when a model drops `currency`, while ignoring spurious JSON `currency` hallucinations on INR inputs), and context management carry **all three models (Gemma 3 270M, Qwen 0.6B, Qwen 1.7B) to 68 / 68 (`14 / 14` grammar & safety)** with zero crashes or timeouts. Simulated failure modes (`v2.0`) score `CORRECT 68/68`, `UNKNOWN 67/67`, `INVENTED_NAME 61/61`, `WRONG_INTENT 67/67`, `MALFORMED 56/56`. Timings were captured on an Android 17 emulator on a Mac; earlier tests confirmed Qwen 1.7B is correctly gated off on 3 GB low-RAM emulators, matching the app's 6 GB requirement.

To re-record on your own device (never through Gradle's connected-test task, which uninstalls the app and its downloaded models): build and install the app and test APK, then run `adb shell am instrument -w -e class com.daraza.app.ai.LocalModelEvalTest -e models gemma-3-270m-it,qwen3-0.6b,qwen3-1.7b com.daraza.app.test/androidx.test.runner.AndroidJUnitRunner` and copy the `eval-*.json` files from the app's external files directory into `app/src/test/resources/eval/`.

---

## Voice input and spoken answers

**Input: Android's own speech recognition is the default.** It needs no extra key, uses the phone's default recognition service and runs on-device where the phone supports it.

- A `SpeechInputManager` runs one recognizer at a time, shows live partial text, enforces start and stop timeouts and a 60-second cap, and releases the microphone immediately. Late or duplicate callbacks are ignored.
- **Hindi + English (`hi-en`) is the default speech setting**, prioritizing `hi-IN` + `en-IN` together (with a quick script toggle in the assistant composer). Other choices: Hinglish (Romanized Hindi + English), automatic detection, English or Hindi. Recognition options are applied only where the Android version supports them.
- You can edit the transcript before sending, and the original is preserved. Transcripts are never translated or transliterated.
- The Voice settings screen reports what *this phone* offers: whether recognition is available, whether on-device recognition is supported, and which languages are installed or can be downloaded.
- **Sarvam (Saaras v4) is optional.** It is used only if you choose it, or if you turn on "use Sarvam as a fallback" (off by default) and have saved a key. That path uploads your recording to Sarvam, and the app says so.

**Output: spoken answers** use Sarvam Bulbul v4 Flash when you have a Sarvam key, otherwise an installed Android text-to-speech voice, otherwise text only. The spoken language follows the script of the text being read, so a Hindi answer is not read with an English voice.

---

## Privacy and security

**What leaves your phone**

| Feature | What is sent | To whom | When |
|---|---|---|---|
| Lending records, balances, analytics, backups, import/export | Nothing | N/A | Never |
| Assistant chat with Local AI | Nothing. The model runs on your phone and works with no internet. | N/A | Never (only the one-time model download contacts Hugging Face) |
| Assistant chat with Gemini | Your message and the last few turns of the conversation, plus a system prompt with today's date. No ledger is uploaded to interpret a request. | Google Gemini, with your key | Only when you send a message |
| "Ask your ledger" answers | The question and the figures Daraza already calculated (which can include borrower names and amounts), so Gemini can word the reply. If the wording adds any amount of its own, Daraza shows its own sentence instead. | Google Gemini, with your key | Only when you ask a read-only question |
| Native speech recognition | Audio, handled by your phone's own recognition service | Your device's speech service (on-device where supported) | Only while you are speaking |
| Sarvam speech-to-text (optional) | Your recording | Sarvam, with your key | Only if you chose Sarvam or enabled the fallback |
| Sarvam text-to-speech (optional) | The reply text to be spoken | Sarvam, with your key | Only if enabled |

There is no analytics, advertising, crash-reporting or account system. The manifest requests `INTERNET` (optional Gemini and Sarvam features and the model download), `RECORD_AUDIO` (only while you record a message, never in the background), `POST_NOTIFICATIONS` (reminders) and `RECEIVE_BOOT_COMPLETED` (to rebuild reminders after a reboot). Cleartext HTTP is disabled, and `android:allowBackup` is `false`.

**API key vault (`SecureCredentialManager`)**

- Keys are encrypted with **AES-256-GCM** using a non-exportable key in the **Android Keystore**, with a fresh IV each time and the provider name as authenticated data. Only ciphertext is stored (DataStore). There is **no plaintext fallback**: if encryption is unavailable, saving fails.
- Keys are masked in the UI. To **show, copy, replace or delete** one you must pass the fingerprint or screen-lock prompt (`androidx.biometric`) or a Daraza **PIN**. A shown key hides itself after 30 seconds or when you leave the screen, and a copied key is flagged sensitive and cleared from the clipboard after 60 seconds.
- The PIN is verified with **PBKDF2-HMAC-SHA256** (iterations calibrated to the device, salt, constant-time comparison, escalating persisted lockouts). The PIN is only a gate; it is never used as an encryption key.
- Keys never go into logs, Room, plain files, backups, git or error messages.

**Honest limits.** The reveal gate is an app-level control. A rooted or otherwise compromised device can defeat any on-device protection. The Gemini and Sarvam calls go directly from the phone with *your* key, which is fine for a personal app but is not how a widely distributed product should hold shared keys. A backend proxy is recommended before any public release that ships keys for users.

---

## Your data: backup, export, import and sharing

**Encrypted backup and restore** (Settings → Backup & Restore)

- Creates a `.dzb` file of the whole database through Android's file picker (no broad storage permission). It is encrypted with **AES-256-GCM**; the key is derived from your passphrase (at least 8 characters) with **PBKDF2-HMAC-SHA256** (120,000 iterations) and a fresh random salt and nonce. There is no unencrypted fallback.
- Contains a SQLite snapshot plus a small versioned metadata file. API keys and credentials live outside the database and are **not** included.
- **Restore is validated before anything changes**: it decrypts into a temporary file, checks the format and database version, runs SQLite `PRAGMA integrity_check`, and only then, after you confirm, swaps the database in atomically. A wrong passphrase or damaged file fails without touching your live data. A restore replaces current data and cannot be undone from inside the app.
- Backups are **manual**. A backup saved only on the same phone does not protect against losing the phone, so copy it elsewhere. Details and next steps: [`docs/stage6-backup-recovery.md`](docs/stage6-backup-recovery.md).

**Excel and CSV** (Settings → Import & Export)

- Export borrowers, loans and repayments as `.xlsx` (three sheets: Borrowers, Loans, Repayments) or CSV (UTF-8 with BOM), with readable headings such as *Borrower Name*, *Principal (INR)*, *Interest Rate (%)* and *Outstanding Balance (INR)*, and values like *Yes/No*, *Fixed Term*, *30/360*.
- Import accepts both the readable headings and the older snake_case headings. Rows go through the same domain validation as manual entry. Existing matches are preserved and **never duplicated**, invalid rows are skipped and counted, and **no financial value is ever invented** for a missing amount, date or rate.
- The spreadsheet reader and writer are dependency-free (no Apache POI), with size limits and secure XML parsing on import.

**Sharing**

- Share a summary (from the borrower, loan and transaction screens) as a branded **PNG card** or as **plain text** through the Android share sheet. Images are written to the app cache and handed over through a `FileProvider`.

---

## Financial engine

The full contract is in **[FINANCIAL_ENGINE.md](FINANCIAL_ENGINE.md)**: formulas, rate conversion, day counts, compounding, allocation, overdue policy, rounding, dates, the ledger, schema and errors, with worked examples and every assumption listed. In short:

- Money is **`Long` paise**; floating point is never used for money. Display uses pure integer math with Indian grouping (`₹12,34,567.89`).
- Interest is computed with `BigDecimal` and exact rational rates, with one `HALF_UP` rounding policy at named boundaries.
- The engine replays a loan to **any date given explicitly** (never reads a clock), so results are reproducible.
- **One balance API** (`LoanBalanceCalculator`) feeds every screen, the assistant, exports and analytics. Nobody calculates interest anywhere else.
- A repayment's interest/principal split is **stored when recorded** and replayed as stored, so later configuration changes only affect the future.
- The ledger is **append-only** (enforced by database triggers); corrections are reversals, not edits. A loan is never settled by the passing of time, and interest never silently stops at maturity.
- Expected values were produced independently with exact rational arithmetic (`tools/financial-oracle/oracle.py`) and the suite was mutation-tested (breaking rounding, day-count or compounding dates makes tests fail).

---

## Languages

| Area | English | Hindi | Notes |
|---|---|---|---|
| App interface | Yes (default) | Yes | Switch in Settings → App language; over 1,020 resource strings in each (`1,029` English / `1,021` Hindi). Dates are locale-aware. |
| Assistant replies | Yes | Yes | Automatically uses pure Hindi (`कर्ज़`, `नियत अवधि`, `अनिश्चित अवधि`, `संग्रहीत`, `प्रारूप`) when typing Devanagari, choosing Hindi Reply/App language, or tapping `Speak: हिन्दी`; explicitly swapping back to `Speak: EN` respects English mode even for copied Devanagari prompts. |
| Speech input | Yes | Yes | **Hindi + English** (default), plus Hinglish, automatic detection, English and Hindi. |
| Spoken answers | Yes | Yes | Sarvam voice, or an installed Android voice. |

The assistant's internals also carry Bengali and Assamese language rows (Assamese speech output is not supported by Sarvam and falls back to an Android voice or text), but the Settings screen offers English and Hindi only.

---

## Technical stack

| Area | Choice |
|---|---|
| Language / UI | Kotlin 2.4, Jetpack Compose, Material 3 |
| Build | Android Gradle Plugin 9.5.3, Gradle 9.9.2 (Kotlin DSL, version catalog), KSP |
| Async / state | Coroutines, `StateFlow`, `ViewModel`, lifecycle-aware collection |
| Navigation | Navigation Compose (string routes) |
| Storage | Room 2.8 (SQLite, schema v4, exported JSON schemas), DataStore Preferences |
| Networking | OkHttp 4.12 (direct calls, no backend), kotlinx.serialization JSON |
| Security | Android Keystore (AES-256-GCM), `androidx.biometric`, PBKDF2 |
| On-device AI | llama.cpp (NDK 29, CMake, JNI), GGUF models downloaded from Hugging Face |
| Reminders | Local notifications and alarms, boot receiver |
| Speech | Android `SpeechRecognizer` and `TextToSpeech`; optional Sarvam REST APIs |
| DI | Manual (`AppContainer`), no Hilt |
| Tests | JUnit 4, kotlinx-coroutines-test, OkHttp MockWebServer (JVM); AndroidX Test, Room testing, Compose UI test (on-device) |

Dependency versions are pinned in [`gradle/libs.versions.toml`](gradle/libs.versions.toml). The Compose BOM is intentionally `2026.09.00`: newer Compose releases need `compileSdk 37.1`, which is not part of the SDK this project was set up against. Bump it together with the SDK platform.

---

## Architecture

Clean Architecture Lite, organized by feature. About 34,160 lines of Kotlin across 189 files in the main source set.

```
app/src/main/java/com/daraza/app/
├── DarazaApplication.kt, MainActivity.kt (FragmentActivity, for BiometricPrompt),
│   MainViewModel.kt, DarazaApp.kt         app shell, theme and language providers
├── AppContainer.kt                        composition root: the only place that knows implementations
├── core/
│   ├── common/                            AppContainer interface + LocalAppContainer
│   ├── designsystem/                      Spacing, Radius, Size tokens
│   ├── navigation/                        destinations, routes, nav host, bottom bar
│   └── platform/                          AppInfo (version/build facts)
├── domain/                                pure Kotlin: no Android, no Room, no clock
│   ├── model/                             Money, Borrower, Loan, InterestConfiguration, Repayment,
│   │                                      FinancialTransaction, LoanBalance, Portfolio, AppLanguage, ...
│   ├── finance/                           THE interest engine, balance calculator, allocator,
│   │                                      settlement, estimator, portfolio calculator, collection schedule
│   ├── validation/                        borrower, loan and interest-configuration validators
│   ├── error/                             DomainError, DomainResult
│   └── repository/                        repository interfaces
├── data/
│   ├── local/                             Room database (v4), entities, DAOs, audit triggers, migrations
│   ├── repository/                        Room-backed repositories + transactional LendingService
│   ├── backup/                            BackupService (.dzb), LedgerSpreadsheetService (CSV/XLSX)
│   └── notifications/                     reminder notifier and boot/alarm receiver
├── ai/
│   ├── provider/                          provider interfaces, settings, languages
│   ├── gemini/  sarvam/  http/            REST clients, retry policy, model fallback
│   ├── local/                             downloadable GGUF models, llama.cpp inference, auto-load provider
│   ├── security/                          credential vault, PIN, biometric gate, secure clipboard
│   ├── intent/                            Intents, IntentSchema, IntentRegistry, EntityExtractor,
│   │                                      GrammaticalRoleAnalyzer, KeywordIntent
│   ├── action/                            NluValidator, IntentValidator (facade), EntityResolver,
│   │                                      ContextManager, NameMatcher, Actions,
│   │                                      FinancialActionCoordinator, LedgerGateway
│   ├── query/                             LedgerQueryService
│   ├── speech/  voice/                    SpeechInputManager, recognizer config, TTS, recording
│   ├── conversation/                      local chat history
│   └── AssistantEngine.kt, AiServices.kt  concurrent NLU orchestration and wiring
├── feature/                               screens, ViewModels, immutable UiState
│   ├── dashboard/  analytics/  borrower/  loan/  repayment/  notifications/
│   ├── assistant/  ai/  settings/         assistant chat, AI and voice settings, backup, import/export
│   └── common/                            plain-language labels, shared LoanRow
├── ui/
│   ├── theme/                             colors, typography, shapes, DarazaTheme
│   └── components/                        reusable composables (cards, pill tabs, amounts, dialogs, ...)
└── util/                                  CurrencyFormatter, DateFormatter, AmountInput, SummaryShareHelper
```

Dependency direction: `feature → core / ui / domain`, `data → domain`, and only `AppContainer.kt` wires `data` into the `domain` interfaces. Features never import each other or `data`.

---

## Design decisions

1. **Money is `Long` paise.** `Money(amountInPaise, currencyCode)` is the only monetary type, with overflow-checked arithmetic.
2. **Financial logic is UI-independent.** `domain/` has no Android or Compose imports and is tested on the plain JVM.
3. **Repositories are interfaces in `domain/`.** Implementations can be swapped (real Room, fakes in tests) without touching features. The dashboard and analytics read `PortfolioRepository`, built from the Room tables and valued by the engine.
4. **No destructive migrations.** Every schema change needs a version bump, an explicit `Migration` in `DarazaMigrations`, regenerated JSON in `app/schemas/` and a migration test. `fallbackToDestructiveMigration()` is deliberately absent. Migrations 1→2 and 2→3 are tested.
5. **AI never mutates balances.** Gemini output is parsed and re-validated into a proposal; only your Confirm tap reaches the `FinancialActionCoordinator`, which calls the existing repositories idempotently.
6. **Replaceable providers.** `ConversationProvider`, `SpeechToTextProvider`, `TextToSpeechProvider` and the native speech engine are interfaces behind `AppContainer.ai`, so tests inject fakes.
7. **Offline core, opt-in network.** Lending features never need the network or the microphone. Keys are stored encrypted only; there is no Daraza server.
8. **Atomic mutations.** Every multi-record financial change is one Room transaction through `LendingService`; the UI never sees raw database errors (`DomainResult`).
9. **Centralized theming and language.** `MainViewModel` exposes the single authoritative theme, text-size and language streams; the splash screen is held until saved values load, so there is no wrong-theme flash.
10. **Low-end device friendliness.** No bundled fonts, vector drawables for all UI icons (the only bitmaps are the launcher icons and the dashboard logo), stable-key lazy lists, a lazily created database, no background services or polling, and only the `en` and `hi` resource locales packaged.

---

## Build, run and test

**Requirements:** JDK 17+ (JDK 21 recommended) and the Android SDK with platform 37 and build-tools. Create `local.properties` containing `sdk.dir=/path/to/Android/sdk` (Android Studio does this for you; the file is git-ignored).

```bash
export JAVA_HOME=/path/to/jdk21               # if no JDK is on your PATH

./gradlew :app:assembleDebug                  # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest              # JVM unit tests
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest   # on-device tests
./gradlew :app:lintDebug                      # Android lint
./gradlew :app:assembleRelease                # R8-shrunk, unsigned release APK
```

Install and launch on a device or emulator (Android 8.0+):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.daraza.app/.MainActivity
```

Or open the project in Android Studio and press Run.

> ⚠️ **Do not run `connected*` tasks against a phone that holds real data.** Gradle uninstalls the app after the run, which wipes its data. Always set `ANDROID_SERIAL` to an emulator or a spare device. To install a build on a real phone without losing data, use `adb install -r` as above.

### Tests

| Suite | Count | Covers |
|---|---|---|
| **JVM unit tests** | **633** (all passing) | `278` financial/schedule/validation tests (exact paise across all rate periods, partial periods, leap years, month-ends, rounding ties, overdue policy, allocation, settlement, rate changes, adjustments, collection reminders); `293` AI/NLU/security/speech tests (including modular `EntityExtractor`, `EntityResolver`, `ContextManager`, `GrammaticalRoleAnalyzer`, `IntentRegistry`, Hindi phonetic percent, month-before-day & `मैं→मई` ASR homophone dates, two-date what-if projections, projection-horizon repayment-date clarification & transparent accrued-interest/allocation-rule breakdowns, bare-number/word interest-rate follow-ups preserving prior loan principal, negated non-payment hypothetical projections & contrast-clause dates, broken/village English & verbless Hinglish `<Name> ko <Amount>` parsing, `<Name> ने मुझे/मेरे से <Amount> लिए` + Devanagari name preservation, multi-loan & multi-repayment clause splitting, rural `रुपये सैकड़ा` rate stripping & Hindi fractional rates, `हर 3 महीने` open-ended preservation, `HinglishPromptRegressionTest` covering pre-rate periods, rate-change target overrides, `agle 3 mahine` projections, Romanized `abhi` what-ifs, speaker-borrowed rejection, `dene hain` obligations, `repay kiye`/`adjust karo`, full payoff/close-loan shortcuts, Hindi full-payoff vs stale what-if & `FULL_PRINCIPAL` basis isolation, hypothetical rate comparison guard, same-day `do baar` duplicate protection, and the 5-step stateful demo sequence, foreign-currency & future-repayment safety guards, elongated phonetic matching, English `what if` / `what is` ASR hypothetical repayments, pure-Hindi `कर्ज़`/`नियत अवधि`/`अनिश्चित अवधि` tests, the `251`-case `nlu_corpus.json` suite, `68`-case device replay, Gemini/Sarvam MockWebServer tests, PIN & Keystore logic); `62` core/data/domain/util tests. |
| **On-device tests** | **294** `@Test` methods defined across `22` files (**109** verified passing in Phase 7 + **46** `AssistantFlowTest` + **41** `AiUiTest` + `LocalModelSmokeTest` + **68**-case `LocalModelEvalTest`) | Repositories on real SQLite (foreign keys, append-only triggers, atomic rollback, idempotent loan creation, reversal and replacement, settlement, maturity), migrations 1→2→3→4 validated against exported schemas, persistence across reopening, real Keystore and DataStore, ViewModel and assistant flows (`AssistantFlowTest`), CSV/XLSX round-trips and PNG sharing, Compose UI tests (`AiUiTest`, `WorkflowUiTest`, etc.), and live real-model GGUF smoke suites (`LocalModelSmokeTest`). Opt-in tools (`ScreenshotTour`, `NativeSpeechDeviceTest`, `RealAppSeed`, `LocalModelEvalTest`, `LocalModelSmokeTest`) are invoked explicitly via instrumentation arguments. |

In the `0.6.5` verification on an Android 17 `arm64-v8a` emulator (`Daraza_8GB`), `AssistantFlowTest` (`46/46`) and `LocalModelSmokeTest#smokeTestHinglishPromptAudit` (`11/11` each across `gemma-3-270m-it`, `qwen3-0.6b`, and `qwen3-1.7b`, covering `har mahine 1.5%`, full payoff shortcut, `agle 3 mahine` unpaid projection, rate-comparison no-auto-edit guard, `"Maine Rahul se paise liye"` rejection, `dene hain` obligation query, `loan close kar do` settlement prompt, `repay kiye ... adjust karo`, `2% se 1.5%` target override, `do baar 500` duplicate-payment choice, and immediate Hinglish `abhi` preview) passed prior to the Hindi full-payoff, allocation-breakdown, and bare-rate-reply refinements. Prior to the Hinglish prompt audit fixes, `smokeTestNegatedNonPaymentHypotheticals` (`5/5` x 3) and `smokeTestMoreNewRealWorldCases` (`23/23` x 3) passed on `Daraza_8GB`, and `AiUiTest` (`41/41`) passed prior to the `invalidFields` currency-carryover refinement (earlier in the session `smokeTestRealLocalModelsWithNewPhrases` `16/16` x 3 and `smokeTestAggressiveBrokenVillageEnglish` `14/14` x 3 also passed); the remaining suites among the `294` defined methods (such as `WorkflowUiTest`, which has a pre-existing expectation mismatch in `stage1AssistantAndSettingsStillWork` looking for the old Gemini welcome copy) were not re-run in this pass.

---

## Setting up the assistant (bring your own keys)

The assistant is optional. Skip this and the rest of Daraza works exactly the same.

1. **Gemini key (chat and understanding).** Create a key in Google AI Studio. In Daraza open **Settings → AI and voice → Google Gemini → Add API key**, paste it, then tap **Test connection**. The status changes to *Connected* only after a real request succeeds.
2. **Voice input.** Nothing to set up: Android's own recognition is used. Check **Settings → AI and voice → Voice and language** to see what your phone supports and to download an offline language pack if the phone offers one.
3. **Sarvam key (optional).** Add it under **Sarvam AI** for spoken answers, or if you want Sarvam to listen instead of (or as a fallback to) the phone's recognition.
4. **PIN (optional).** Set a Daraza PIN so you can still show or copy a saved key when a fingerprint is unavailable.

Free-tier keys are rate limited. If the primary Gemini model reports it is busy, Daraza tries the fallback models automatically.

---

## Verification status and known limits

Stated plainly so nobody has to guess:

- **Verified:** the financial engine against `tools/financial-oracle/oracle.py`; migrations 1→2, 2→3 and 3→4; **633 / 633** JVM unit tests (including `251 / 251` on `nlu_corpus.json`, `HinglishPromptRegressionTest`, and **68 / 68** `EvalCorpus v2.0` replay across `gemma-3-270m-it`, `qwen3-0.6b`, and `qwen3-1.7b`); **109 / 109** core persistence/assistant/UI/security instrumented tests from Phase 7; and on `Daraza_8GB` (`emulator-5554`), `AssistantFlowTest` (**46 / 46**) plus `LocalModelSmokeTest#smokeTestHinglishPromptAudit` (**11 / 11** across all three GGUF models) prior to the Hindi full-payoff, allocation-breakdown, and bare-rate-reply refinements, `smokeTestNegatedNonPaymentHypotheticals` (**5 / 5** x 3) and `smokeTestMoreNewRealWorldCases` (**23 / 23** x 3) prior to the Hinglish audit fixes, and `AiUiTest` (**41 / 41**) prior to the `invalidFields` currency-carryover refinement (`new_phrases` `16/16` x 3 and `broken_village_en` `14/14` x 3 passed earlier in the session).
- **Known test mismatch:** `WorkflowUiTest.stage1AssistantAndSettingsStillWork` expects the pre-Local-AI welcome copy (`"Add your Gemini key to start chatting"`).
- **Backup:** manual only. The Stage 6 notes list what still needs tests (corrupted or interrupted files, storage exhaustion, restore rollback, large datasets).
- **Release build:** unsigned, and no signing keys or secrets are in this repository.

---

## Release history

Development has used two overlapping "Stage" numbering schemes. The first (capability stages 1 to 4.1) shaped the app; the second is a later polish track whose commit messages reuse the numbers 1 to 8. This table lists commits in order so the two are not confused.

| Commit | Version | What it delivered |
|---|---|---|
| `781b34a` | | **Capability Stages 1 to 3:** project foundation and design system, the deterministic financial engine, and borrower / loan / repayment workflows |
| `7377874` | | MIT license |
| `e5d302c` | 0.4.1 | **Capability Stage 4 and 4.1:** Gemini assistant, Sarvam voice, encrypted key vault, confirmation-first actions, native Android speech with Hinglish |
| `4354893` | | Analytics dashboard |
| `7cffff7` | | Encrypted local backup and restore |
| `059737d`, `ef50e1c` | | New emerald cabinet logo, shown in the dashboard header |
| `75f309d` | | Polish track 1: fixed adaptive launcher icon and dashboard artwork |
| `4f05936` | 0.6.0 | Polish track 2: English and Hindi interface |
| `2acc189` | | Polish track 3: emerald fintech design system, vector icons, shared components, reference mockups |
| `24c3b2c` | | Polish track 4: assistant ledger intelligence (multi-loan totals, projections, edit-vs-create), Gemini model fallback, bilingual replies |
| `00b4e94` | | Polish track 5: PNG and text sharing, CSV and XLSX export and import |
| `5e3ae84` | | Polish track 6: redesigned navigation, Dashboard, Analytics and Settings |
| `6849664` | | Polish track 7: redesigned ledger, borrower, loan and repayment screens |
| `ce1328a` | | Polish track 8: readable spreadsheet headings with backward-compatible import |
| `27d9d58`, `68821ea` | | Collect Day and due-date notification engine, collection calendar, Reminders hub and notification settings |
| `b5ce257`, `49cf576` | 0.6.1 | "On the due date" loan summary; Cancel loan |
| `243f84d`, `ab049b7` | | Fixes for typing in the Cancel loan and Undo repayment reason fields |
| `2caef22`, `fe676a9`, `b92083b`, `e3ca9c4` | | On-device AI: downloadable models, llama.cpp runtime, model selection, local routing, what-if repayments and the partial-repayment interest basis (database v4) |
| `5dd726e` | | More robust assistant: interest per day / month / year, invented names discarded, keyword fallback for weak models |
| `e5d16cc`, `78b31fa` | | Follow-ups such as "what about Amit" keep the question; interest per week |
| `246133a` | | Benchmark of the real on-device models (50 phrases, recorded answers replayed in tests); fixes it found; verified model downloads with correct sizes |
| `78bfc41` | 0.6.2 | Three-page first-run onboarding (English and Hindi), shown once and persisted in preferences |
| `77d5d5b` | | Typed amount/rate precedence over garbled model output; speaker-word stripping from names |
| `0782e23`, `40db08c`, `96abe60` | | Local AI default with startup auto-load; expanded `EditProposalDialog`; `"Copy previous"` composer button; Hindi + English default speech mode; borrow-from-me & relative-month date fixes |
| `3020897` | | Wrapped maturity quick-choice pills in `CreateLoanScreen` using `FlowRow` |
| `7db8c2a`–`f531e79`, `9b78a87`, `929d209`, `dd2063b` | | **Incremental NLU Refactor (Phases 1–7):** extracted `EntityExtractor`, `EntityResolver`, `ContextManager`, `GrammaticalRoleAnalyzer`, `IntentRegistry`, and `NluValidator` behind `IntentValidator` facade; `251`-case JVM regression corpus (`v1.0`); `68`-case on-device GGUF eval (`v2.0`); [`docs/NLU_ARCHITECTURE.md`](docs/NLU_ARCHITECTURE.md) |
| `37f7330` | | Documentation sync (`README.md`, `FINANCIAL_ENGINE.md`) |
| `v0.6.3` | 0.6.3 | Release bump to `0.6.3` (`versionCode 9`) |
| `121b614` | | Grant/issue/extend/sanction/disburse verbs, Hindi phonetic percent & prompt-leak `18%` guards; pure Hindi replies/cards & `values-hi` terminology (`कर्ज़`, `नियत अवधि`, `अनिश्चित अवधि`, `संग्रहीत`, `प्रारूप`); explicit `Speak: EN` / `हिन्दी` toggle precedence with per-message Hindi flags; `अनिश्चित अवधि` word-boundary fix; `Bubble` avatar squeezing fix |
| `v0.6.4` | 0.6.4 | Hindi month-before-day date parsing (`अक्टूबर 13 तारीख तक`), release bump to `0.6.4` (`versionCode 10`), and English hypothetical/what-is ASR routing (`1a24b17`, `049308d`) |
| `v0.6.5` | 0.6.5 | Broken/village English & verbless Hinglish (`<Name> ko <Amount>`) parsing, Hindi/Hinglish/English no-interest (`कोई ब्याज नहीं`, `no interest`) `0%` extraction & `next week` relative dates, `<Name> ने (मुझे/मेरे से) ... लिए` + Devanagari name preservation, `और` & comma multi-loan & multi-repayment splitting, rural `रुपये सैकड़ा` rate stripping & Hindi fractional rates (`साढ़े तीन`, `सवा दो`, `पौने दो`), `हर <n> महीने` open-ended preservation, negated non-payment hypothetical projection routing (`"if Rekha doesn't pays me till August 2027..."`, `"अगर कोई भुगतान न हो ... कितना ब्याज बनेगा"`) & contrast-clause simulation dates (`"doesn't pay in Jan but pays 2000 in Feb"` → `28 Feb 2027`), Hinglish prompt audit fixes (`HinglishPromptRegressionTest`: pre-rate `har mahine X%`, `2% se 1.5%` target rate override, `agle 3 mahine` relative projection, Romanized `abhi` what-if, speaker-borrowed rejection, `dene hain` obligation query, `repay kiye`/`adjust karo` repayment preservation, full-payoff & `loan close` settlement prompts, rate-comparison no-auto-edit guard, `do baar` same-day duplicate choice), Hindi full-payoff vs stale what-if & `FULL_PRINCIPAL` basis isolation (`"रेखा ने मुझे आज पूरा पैसे लौटा दिए हैं"`), transparent accrued-interest & stored allocation-policy breakdown in partial-repayment/what-if prompts and cards (plus projection-horizon repayment-date clarification for `"What if Laxmi returns me 2000 rupees, how much interest I'll gain from her till June 17th 2027"`), bare-number/word interest-rate follow-up fix (`"I gave 5000 to Rakesh"` → `"6"` keeps `₹5,000.00` principal and sets `6%` rate), foreign currency & unambiguous future repayment safety guards (including scrubbing hallucinated `currency` / `COMPOUND` across choice carryover), `3+` vowel phonetic folding (`Poooja`→`Pooja`), conceptual question preservation (`GENERAL_QUESTION`), bringing all three local GGUF models to `68/68` on `EvalCorpus v2.0`, `23/23` on `more_new_cases`, `5/5` on `negated_no_pay`, and `11/11` on `hinglish_audit`, `LocalModelSmokeTest`, and release bump to `0.6.5` (`versionCode 11`) |

---

## Repository layout

```
.
├── app/                     the Android application (sources, resources, tests, exported Room schemas)
│   ├── src/sharedTest/      the assistant phrase corpus shared by the JVM and on-device tests
│   └── src/test/resources/
│       ├── corpus/          versioned 251-case JVM NLU regression corpus (nlu_corpus.json)
│       └── eval/            recorded answers of the real on-device models, replayed by a JVM test
├── docs/
│   ├── NLU_ARCHITECTURE.md      modular NLU pipeline, IntentSpec guide, and benchmarks
│   ├── local-ai-models.md       on-device model profiles and llama.cpp runtime configuration
│   ├── llama-android-research.md
│   └── stage6-backup-recovery.md  backup design, safety and limits
├── mockup/                  13 reference UI designs
├── tools/
│   ├── financial-oracle/    independent exact-arithmetic oracle used to produce expected engine values
│   └── voice-test-phrases.md  voice input measurement protocol
├── FINANCIAL_ENGINE.md      the financial contract
├── LICENSE
└── README.md
```

---

## License

[MIT](LICENSE) © 2026 NeeL21YT
