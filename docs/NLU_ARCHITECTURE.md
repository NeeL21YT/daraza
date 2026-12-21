# Daraza NLU Architecture

> Modular, confirmation-first Natural Language Understanding pipeline for English, Hindi (Devanagari), and Hinglish lending records.

---

## 1. Pipeline Overview

Daraza keeps **one structured LLM inference call per user turn** while running deterministic extraction and Hindi/Hinglish grammatical-role analysis concurrently on `Dispatchers.Default`. Validation, borrower/loan resolution, multi-turn carryover, and ledger safety live entirely in deterministic Kotlin code—the LLM never computes balances or interest, and never writes to Room.

```text
                         User utterance
                               |
              +----------------+----------------+
              |                                 |
              v                                 v
   Concurrent Pre-Extraction              One LLM Call
   (EntityExtractor +                    (Gemini BYOK or
    GrammaticalRoleAnalyzer)              Local GGUF llama.cpp
              |                           via compactLocalPrompt)
              +----------------+----------------+
                               |
                               v
                      IntentParser + Repair
                     (KeywordIntent read-only
                      fallback when needed)
                               |
                               v
                       NluValidator / Facade
              +----------------+----------------+
              |                                 |
              v                                 v
       EntityResolver                    ContextManager
  (Exact, Fuzzy, Phonetic,          (PendingProposal, Follow-ups,
   Devanagari Transliteration,       Active Borrower/Topic,
   Multi-Match Disambiguation)       History-Lock Rules)
              |                                 |
              +----------------+----------------+
                               |
                               v
                IntentRegistry + Domain Validation
          (Required Fields, LoanValidator, RateValidator)
                               |
          +--------------------+--------------------+
          |                                         |
          v                                         v
  Read-Only Answer /                       ProposedAction Card
  Clarification Choices                 (Requires Explicit Confirm
  (LedgerQueryService)                    -> FinancialActionCoordinator
                                          -> Room Transaction)
```

---

## 2. Component Inventory & File Sizes

The incremental refactor extracted responsibilities out of the monolithic `IntentValidator.kt` (`3,580` lines at baseline commit `96abe60`) into cohesive components while preserving the existing `IntentValidator` facade signature for `AiServices` and tests.

| Component | File | Lines | Responsibility |
|---|---|---|---|
| **Facade** | [IntentValidator.kt](../app/src/main/java/com/daraza/app/ai/action/IntentValidator.kt) | 123 | Compatibility entry point delegating validation to `NluValidator`; retains `ProposedAction.toInterpretation()` and sentinel IDs (`NEW_BORROWER`, `NEW_LOAN`, `UPDATE_PENDING`). |
| **Orchestrator** | [AssistantEngine.kt](../app/src/main/java/com/daraza/app/ai/AssistantEngine.kt) | 230 | Executes `PreExtractedSignals` concurrently (`async(Dispatchers.Default)`) with the single provider call, repairs/parses structured JSON, recovers verbless Hinglish loan statements & conceptual finance questions when small models misclassify them (while preserving valid `GENERAL_QUESTION` replies), and dispatches to `IntentValidator` and `LedgerQueryService`. |
| **Validator Core** | [NluValidator.kt](../app/src/main/java/com/daraza/app/ai/action/NluValidator.kt) | 1,600 | Applies grammatical-role guards (create vs repay vs future promise vs what-if vs edit), rejects explicit non-INR currencies and unambiguous future repayments safely while guarding against spurious model `currency` hallucinations on INR text, delegates to `ContextManager` / `EntityResolver`, checks `IntentRegistry`, enforces domain rules (`LoanValidator`, `InterestConfigurationValidator`), and exposes typed `NluValidationResult` (`ValidationStatus` + `IntentSpec` + `ExtractedEntities` + `GrammaticalRoleAnalysis`). |
| **Entity Extractor** | [EntityExtractor.kt](../app/src/main/java/com/daraza/app/ai/intent/EntityExtractor.kt) | 1,197 | Stateless parsers for amounts (rupees, `k`/`lakh`/`hazaar`, Devanagari digits), foreign currency detection, rates (including Hindi/Hinglish/English no-interest `"कोई ब्याज नहीं"` / `"no interest"` -> `0%`) and rate periods, interest types and compounding separation, dates (English/Hinglish/Hindi day-month & month-day forms, word days, guarded `मैं→मई` ASR homophone, unambiguous future repayment dates, and two-date what-if payment/projection extraction), relative durations (`next week`/`अगले हफ्ते` onwards), loan types (word-boundary Hindi cues), and interest principal basis. |
| **Grammar Analyzer** | [GrammaticalRoleAnalyzer.kt](../app/src/main/java/com/daraza/app/ai/intent/GrammaticalRoleAnalyzer.kt) | 382 | Determines `MoneyDirection` (`SPEAKER_TO_PERSON`, `PERSON_TO_SPEAKER`, `UNKNOWN`), `UtteranceTense` (`COMPLETED`, `FUTURE_PROMISE`, `HYPOTHETICAL`, `QUERY`, `EDIT_OR_REQUEST`), Hindi postposition cues (`ko`, `ne`, `mere se`, `from me`), verbless `<Name> ko <Amount> <Rate/Terms>` Hinglish loan cues, English person-to-speaker repayment cues (`give/gives/giving/send/sends me/us/back` and guarded `<Name> giving <amount>`), and guarded `"what is"` ASR hypotheticals. |
| **Entity Resolver** | [EntityResolver.kt](../app/src/main/java/com/daraza/app/ai/action/EntityResolver.kt) | 401 | Resolves borrower/loan targets (`QueryTarget`), exact/fuzzy/cross-script matching, similar-name disambiguation, open-loan selection, and clarification builders. |
| **Context Manager** | [ContextManager.kt](../app/src/main/java/com/daraza/app/ai/action/ContextManager.kt) | 1,014 | Explicit `ConversationContext` and `PendingTurnOutcome`; manages active borrower/topic carryover, portfolio-scope clearing, prompt-leak rate guards, explicit Devanagari name preservation, two-date what-if date resolution, and pending-proposal text overrides without hijacking unrelated turns. |
| **Intent Registry** | [IntentRegistry.kt](../app/src/main/java/com/daraza/app/ai/intent/IntentRegistry.kt) | 268 | Declarative `IntentSpec` catalog for all 17 `IntentType` operations (required/optional entities, field constraints, clarification order, validation rules, read-only vs confirmation flag) and `missingRequiredFields(...)`. **Never auto-expanded into `IntentSchema.compactLocalPrompt`.** |
| **Phonetic / Script Matcher** | [NameMatcher.kt](../app/src/main/java/com/daraza/app/ai/action/NameMatcher.kt) | 274 | Cross-script Devanagari-to-Latin normalization, phonetic folding (collapsing 3+ elongated letters before digraph rules so e.g. `"Poooja"` matches `"Pooja"`), word-boundary matching, and fuzzy edit distance with initial-sound protection (e.g., `"Riya"` vs `"Priya"`). |
| **Intent Schemas & Fallback** | [Intents.kt](../app/src/main/java/com/daraza/app/ai/intent/Intents.kt), [IntentSchema.kt](../app/src/main/java/com/daraza/app/ai/intent/IntentSchema.kt), [KeywordIntent.kt](../app/src/main/java/com/daraza/app/ai/intent/KeywordIntent.kt) | 504 total | Typed JSON models (`IntentType`, `Entities`, `Interpretation`, `IntentParser`), tuned cloud & `compactLocalPrompt` prompts, and read-only keyword/conceptual fallback (`isConceptualQuestion`). |
| **DI & Execution** | [AiServices.kt](../app/src/main/java/com/daraza/app/ai/AiServices.kt), [FinancialActionCoordinator.kt](../app/src/main/java/com/daraza/app/ai/action/FinancialActionCoordinator.kt), [Actions.kt](../app/src/main/java/com/daraza/app/ai/action/Actions.kt), [LedgerGateway.kt](../app/src/main/java/com/daraza/app/ai/action/LedgerGateway.kt) | 650 total | Service wiring, duplicate/version-safe proposal execution, typed `ProposedAction` models, and ledger read/write boundary. |

---

## 3. Financial Safety & Architectural Invariants

1. **Single LLM call per turn**: Classification and entity extraction stay in one structured JSON call (`AssistantEngine`), paired concurrently with `PreExtractedSignals`.
2. **Compact local prompt stability**: `IntentSchema.compactLocalPrompt` is curated manually for small 270M-1.7B GGUF models; `IntentRegistry` entries are used for Kotlin validation, tests, and documentation—never concatenated automatically into local prompts.
3. **Deterministic financial math**: `PortfolioCalculator` and the domain engine compute all interest, balances, and repayment allocations to exact paise.
4. **Confirmation-first mutations**: Mutating intents produce an interactive `ProposedAction` confirmation card and only mutate Room after explicit user approval through `FinancialActionCoordinator` -> domain repositories.
5. **History lock preserved**: Once a loan has repayments or adjustments (`hasFinancialHistory`), principal and maturity changes via `EDIT_LOAN` are rejected and users are directed to reversal/explicit workflows; only forward-dated interest rate edits are permitted.
6. **Ambiguity and tense safety**: Uncertain borrower matches (`Rahul Sharma` vs `Rahul Verma`), phonetic near-misses (`Laxmi` vs `Lakshmi`), and future repayment promises (`"Woh kal lauta dega"`) trigger `Understanding.Clarify` rather than silent selection or completed-repayment mutations.
7. **Cloud vs Local isolation**: Conversations routed to local GGUF inference stay on-device and never upload user text to Gemini.

---

## 4. How to Add a New Intent

Adding an intent follows a schema-first workflow without writing a separate parser per phrase:

1. **Add enum & schema fields (if needed)**:
   - Add the new enum value (with `changesData` set accurately) in [Intents.kt](../app/src/main/java/com/daraza/app/ai/intent/Intents.kt).
   - If the intent needs a new shared entity, add it to `Entities` in `Intents.kt` and add a pure deterministic extractor helper in `EntityExtractor.kt` (wire it into `ExtractedEntities`).
2. **Register an `IntentSpec`**:
   - Add an `IntentSpec` entry in [IntentRegistry.kt](../app/src/main/java/com/daraza/app/ai/intent/IntentRegistry.kt) specifying `description`, `requiredEntities`, `optionalEntities`, `fieldConstraints`, `clarificationOrder`, `validationRules`, `isReadOnly`, and `requiresConfirmation`.
3. **Update prompts selectively**:
   - Document the intent in `IntentSchema.systemPrompt` (Gemini) and, only if essential for local small-model dispatch, add a concise tag in `IntentSchema.compactLocalPrompt` while checking latency/token budget.
   - If read-only, consider adding safe keyword rules in `KeywordIntent.kt` for offline/malformed recovery.
4. **Wire validation & execution**:
   - Add a branch in `NluValidator.kt` using `IntentRegistry.missingRequiredFields(...)`, existing domain validators (`LoanValidator`, `BorrowerValidator`, `RepaymentValidator`, `InterestConfigurationValidator`), and `EntityResolver`.
   - If mutating, add a `ProposedAction` variant in `Actions.kt` and execute it through `FinancialActionCoordinator.kt` inside a repository transaction.
5. **Add corpus & unit coverage**:
   - Add focused unit tests (`IntentValidatorTest` / `NluValidator`) and reviewed English/Hindi/Hinglish cases (including missing fields and negative/ambiguity cases) to [nlu_corpus.json](../app/src/test/resources/corpus/nlu_corpus.json) and [EvalCorpus.kt](../app/src/sharedTest/java/com/daraza/app/ai/EvalCorpus.kt).

---

## 5. Verification & Benchmark Results

### 5.1 Baseline (`96abe60`) vs Final (`main`)

| Metric | Baseline (`96abe60`) | Final Architecture |
|---|---|---|
| `IntentValidator.kt` size | 3,580 lines | 119 lines (facade) + modular packages |
| JVM unit test suite (`:app:testDebugUnitTest`) | 586 / 586 passing | 633 / 633 passing (`0` failed, `0` skipped) |
| Versioned JSON regression corpus (`nlu_corpus.json`, `v1.0`) | Not present | 251 / 251 (100% outcome, 55/55 entity, 14/14 missing-field, 168/168 grammar, 4/4 malformed recovery, 0 unsafe mutations) |
| Curated device evaluation suite (`EvalCorpus`) | `v1.0`: 54 read-only phrases | `v2.0`: 68 phrases (English, Hindi, Hinglish + 14 grammatical-role/direction/tense/ambiguity/mutation safety cases) |
| Instrumented Android suite (`Daraza_8GB`) | 109 / 109 passing | `0.6.5`: `AssistantFlowTest` (`46/46`) + `LocalModelSmokeTest#smokeTestHinglishPromptAudit` (`11/11` x 3 GGUF models) passing prior to the Hindi full-payoff, allocation-breakdown, and bare-rate-reply refinements; `smokeTestNegatedNonPaymentHypotheticals` (`5/5` x 3) & `smokeTestMoreNewRealWorldCases` (`23/23` x 3) passing prior to Hinglish audit fixes; `AiUiTest` (`41/41`) passing prior to `invalidFields` carryover refinement; earlier session `new_phrases` (`16/16` x 3) & `broken_village_en` (`14/14` x 3); Phase 7 (`109/109`) |

### 5.2 On-Device GGUF Replay (`EvalCorpus v2.0`, 68 Curated Cases)

Executed on Android emulator `Daraza_8GB` (`sdk_gphone16k_arm64`, Android `17 (API 37)`, `arm64-v8a`, `8039 MB` RAM) using `llama.cpp` via `NativeLlama` JNI (`n_ctx=2048`, `n_batch=256`, greedy `temp=0`, `threads=4`, `max_tokens=256`).

Raw model accuracy (exact intent / structured entities from the GGUF alone) is reported separately from end-to-end Daraza pipeline accuracy (`AssistantPhraseEvalTest`):

| Model (Quantization File, Artifact Size) | Raw Intent | Raw Exact Entities | Invalid JSON | Empty | Invented Names | End-to-End Daraza (`v2.0`) | Grammar & Safety (`14` cases) | Median / p95 / Mean Latency | Peak Memory (Native / PSS) | Timeouts / Crashes |
|---|---|---|---|---|---|---|---|---|---|---|
| `gemma-3-270m-it` (`gemma-3-270m-it.gguf`, 253,115,424 B) | 13 / 68 | 4 / 68 | 10 / 68 | 0 | 9 | **68 / 68** | 14 / 14 | 1,949 ms / 4,474 ms / 2,165 ms | 556 MB / 623 MB | 0 / 0 |
| `qwen3-0.6b` (`qwen3-0.6b.gguf`, 639,446,688 B) | 27 / 68 | 13 / 68 | 1 / 68 | 0 | 1 | **68 / 68** | 14 / 14 | 2,065 ms / 2,583 ms / 2,160 ms | 1,090 MB / 1,623 MB | 0 / 0 |
| `qwen3-1.7b` (`qwen3-1.7b.gguf`, 1,834,426,016 B) | 35 / 68 | 16 / 68 | 0 / 68 | 0 | 0 | **68 / 68** | 14 / 14 | 5,760 ms / 7,005 ms / 5,887 ms | 2,234 MB / 3,905 MB | 0 / 0 |

Baseline (`96abe60`, `EvalCorpus v1.0`, 54 read-only phrases) median latencies & pipeline floors were: `gemma-3-270m-it` (`2,074 ms`, floor `53/54`), `qwen3-0.6b` (`2,414 ms`, floor `54/54`), `qwen3-1.7b` (`7,060 ms`, floor `54/54`).

---

## 6. Known Limitations

- **Hallucinated JSON fields on INR utterances**: When the user's utterance contains no foreign currency cue, Daraza ignores spurious `currency` values hallucinated by small models (lifting `gemma-3-270m-it` from `67/68` to `68/68` on `EvalCorpus v2.0` and fixing `history_lock_priya_principal_blocked` on `qwen3-0.6b`), while still deterministically rejecting explicit non-INR amounts (`$500`, `USD`, `EUR`, etc.).
- **Malformed JSON safety for mutations**: `KeywordIntent` intentionally recovers read-only queries (`GET_*`, `EXPLAIN_INTEREST`) from malformed/non-JSON outputs and declines to synthesize financial mutations from malformed model responses without valid structured extraction.
- **Historical loan edit lock**: Principal amount and due-date changes on loans with existing repayments or adjustments remain blocked in `EDIT_LOAN` to preserve append-only ledger integrity; only forward-dated interest rate changes are proposed automatically.
- **Hardware coverage**: On-device GGUF timing and memory measurements (`v2.0`) were captured on the 8 GB `arm64-v8a` Android 17 emulator (`Daraza_8GB`); physical mid-range/low-RAM hardware will differ depending on memory bandwidth and thermal throttling.

