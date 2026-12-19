# Stage 4 and 4.1: Assistant, voice and secure keys

Stage 4 added a conversational assistant (Google Gemini, with the user's own key), optional Sarvam speech, and an encrypted key
vault. Stage 4.1 made **Android's own speech recognition** the primary voice input and added Hinglish support. This document says
what exists, how it is built, what was verified and, just as important, what has **not** been verified.

## 1. What a user can do

- Type or speak: *"Give Rahul ₹5,000 at 2% monthly"*, *"Rahul ne do hazaar diye"*, *"How much does Priya owe me?"*.
- Every change (add borrower, create loan, record repayment) appears first as a **confirmation card** with Confirm, Edit and
  Cancel. Nothing is saved before Confirm. The card shows figures from the Stage 2 engine (for a repayment: the interest and
  principal split and what is still owed).
- Ask questions about the ledger. The numbers always come from the local engine; Gemini only words the answer.
- Voice input works **without any Sarvam key**, using the phone's own speech recognition. Sarvam is optional.
- Keep several conversations, reopen or delete them. Add, test, show, copy, replace and delete API keys behind fingerprint, screen
  lock or a Daraza PIN.
- Manual lending (borrowers, loans, repayments, ledger) is untouched and works with no internet and no keys.

## 2. The one rule

```
typed text / speech ─► Gemini (understands) ─► IntentParser ─► IntentValidator ─► proposal card
                                                                        │ user taps Confirm
                                                    FinancialActionCoordinator ─► existing repositories ─► Stage 2 engine ─► Room
```

- Gemini never touches Room, SQL, balances or repayment splits. It returns JSON that is parsed, type-checked and then
  **re-validated against the real ledger**. Missing details are re-derived locally; the model's own `missing_fields` is advisory.
- Speech output is only ever text placed in the input box. It cannot start an action.
- `FinancialActionCoordinator.confirm` is the single path from a proposal to a write, and only the Confirm button calls it.

## 3. Architecture (what lives where)

| Package | Responsibility |
|---|---|
| `ai/provider` | Provider interfaces, `AiError`/`AiResult`, language table, non-secret settings (`AiProviderSettings`) |
| `ai/gemini` | `GeminiConversationProvider`: request building, response validation, error classification |
| `ai/sarvam` | `SarvamSpeechToTextProvider` (Saaras v4), `SarvamTextToSpeechProvider` (Bulbul v4 Flash), WAV validation |
| `ai/security` | `SecureCredentialManager`, AES-256-GCM cipher, Keystore key, PIN (PBKDF2), reveal gate, BiometricPrompt wrapper |
| `ai/intent` | Intent model, `IntentParser`, structured-output schema and system prompt (incl. Hinglish) |
| `ai/action` | `IntentValidator`, `FinancialActionCoordinator`, `LedgerGateway`, name matching, proposal types |
| `ai/query` | `LedgerQueryService` (read-only answers), `AmountGuard` |
| `ai/conversation` | Local chat history (Room) |
| `ai/speech` | **Stage 4.1**: `SpeechInputManager`, provider selection, recognizer settings per Android version, error mapping |
| `ai/voice` | Sarvam recorder (WAV), playback, Android TTS fallback, `SpeechOutput` |
| `feature/assistant`, `feature/ai` | Chat UI, confirmation cards, settings screens |

`AiServices` bundles these and is reached through `AppContainer.ai`, so tests can substitute fakes without changing any screen.

## 4. Providers and verified API facts

Facts below come from the providers' own documentation, read on 12/19/2026. They were **not** exercised against the live
services (no keys were available), so the request shapes are covered by mock-server tests, not by live calls.

**Gemini** (`generativelanguage.googleapis.com/v1beta`)
- `POST /models/{model}:generateContent`, key in the `x-goog-api-key` header (never in a URL).
- Default model `gemini-3.8-flash` (stable at the time of writing); also offered: `gemini-3.6-flash`, `gemini-3.5-flash-lite`; any
  model id can be typed. The id is read from settings on every request.
- Structured output uses `responseMimeType: application/json` plus `responseJsonSchema`, with `thinkingLevel: LOW` for Gemini 3
  models. Because these optional fields were not verifiable offline, if Google rejects them the request is retried **once** in
  plain JSON mode. Every response is validated before use.
- Connection test = one real minimal `generateContent` call (proves key, model and generate access), not just a model listing.

**Sarvam** (`api.sarvam.ai`, header `api-subscription-key`)
- STT: `POST /speech-to-text`, multipart, model `saaras:v4`, at most 30 s (the recorder stops at 29.5 s). Hinglish uses mode `codemix`.
- TTS: `POST /text-to-speech`, JSON `{text, language_code, model: "bulbul:v4-flash", speaker?}`, ≤ 2,500 characters, base64 WAV.
- **Assamese is not supported by Sarvam TTS.** It is refused locally; Daraza then uses an installed Android voice or shows text
  only, and says so. It never claims speech succeeded.
- Sarvam documents no key-check endpoint, so "Test connection" makes a tiny real TTS request (a few characters of credit).

## 5. Secure key vault

- Keys are encrypted with AES-256-GCM using a non-exportable Android Keystore key; a fresh random IV every time; the provider name
  is bound in as authenticated data so a ciphertext cannot be moved between providers. Only ciphertext and IV are stored.
- Plaintext keys never go to SharedPreferences, DataStore, Room, files, logs or conversation history. A key pasted into the chat
  is neither sent nor stored.
- Corrupt data, a missing or invalidated Keystore key, or a failed decryption means "enter the key again". There is no plaintext
  fallback.
- The status **Connected** is only ever stored after a successful live test. Saving, replacing or changing the model resets it.
- Show / copy / replace / delete require fingerprint or screen lock (API 30+), or the optional **Daraza PIN**: 4–8 digits,
  PBKDF2WithHmacSHA256 with a per-device calibrated iteration count (120k–600k), random salt, constant-time comparison, escalating
  lockouts (30 s, 2 min, 10 min, 30 min, 1 h) that persist across restarts. The PIN is never used as an encryption key.
- A shown key hides again after 30 s or when the screen stops. Copy marks the clip sensitive and clears it after 60 s.

**Honest limits.** This gate is an app-level check, not hardware-bound decryption: the app decrypts internally for each request
without asking, as required. Keystore protects keys *at rest*; a compromised phone or process can still read a key while it is in
use. The PIN lockout uses the wall clock, so changing the clock could shorten a lockout. A backend proxy would be the right design
before wide public distribution (the Gemini docs say the same). This is acceptable for the MVP.

## 6. Stage 4.1: native speech input

### 6.1 Verified Android API surface (from the project's SDK, `android-37.0/data/api-versions.xml`)

| Capability | Minimum API | Used how |
|---|---|---|
| `SpeechRecognizer.createSpeechRecognizer`, partial results | 8 | default engine |
| `createOnDeviceSpeechRecognizer`, `isOnDeviceRecognitionAvailable` | 31 | guarded by `Build.VERSION.SDK_INT >= 31` |
| `checkRecognitionSupport`, `triggerModelDownload`, `EXTRA_BIASING_STRINGS`, `EXTRA_MASK_OFFENSIVE_WORDS` | 33 | language probing, model download, financial vocabulary hints |
| `EXTRA_ENABLE_LANGUAGE_DETECTION`, `EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES`, `EXTRA_ENABLE_LANGUAGE_SWITCH`, `EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES`, `onLanguageDetection`, `DETECTED_LANGUAGE` | 34 | automatic and Hinglish modes |
| `EXTRA_LANGUAGE_SWITCH_MAX_SWITCHES`, `..._INITIAL_ACTIVE_DURATION_TIME_MILLIS` | 35 | **deliberately not set** (no measurement justifies a value) |

Minimum SDK stays **26**. Names differ slightly from the Stage 4.1 brief (for example `EXTRA_ENABLE_LANGUAGE_SWITCH`, not
`EXTRA_LANGUAGE_SWITCH_ALLOWED`); the SDK's real names are used. Unit tests assert exactly which extras are sent at API
26/30/31/33/34/35.

### 6.2 Behaviour

- **Engines** (Settings → Voice and language): *Automatic* (phone speech service, else on-device), *Prefer on-device*, *Prefer
  phone speech service*, *Sarvam Saaras v4*. Unavailable engines are shown with the reason and cannot be selected.
- **Languages**: Hindi + English (Hinglish, the default), Automatic, English, Hindi, Bengali, Assamese. On Android 13+ the phone
  is asked what it supports and unsupported languages are hidden; on-device languages whose pack is missing offer **Download**.
  On older Android, or if the service will not answer, languages are labelled "cannot be confirmed" and never promised.
- **Hinglish**: recognised as Hindi with English allowed (and language switching requested on API 34+, if the service honours it).
  Transcripts are kept **exactly as produced**: Devanagari, Latin or mixed. They are not translated or transliterated.
- **Gemini** reads Hinglish through the system prompt (number words, "udhaar", "byaj", "baaki", "wapas", "jama", "aaj/kal", and the
  key distinction *"X ko … diye" = loan given* versus *"X ne … diye" = repayment received*), with examples taken from the brief.
- **Review before sending**: partial words show live; the final text goes into the input box, editable; "Use what I heard" restores
  the original after edits; a sent message keeps what was originally heard next to what was sent. If recognition fails after some
  words were heard, those words are kept in the box.
- **Sarvam is never used by surprise.** It runs only if chosen, or if the user switched on the labelled fallback *and* a key exists.
  The screen says "Using Sarvam: audio is sent to Sarvam" while it is active, and a one-tap "Use Sarvam this time" is offered on errors.
- **One recognizer at a time**; it is destroyed the moment a session ends. Late or duplicate callbacks are ignored. Listening
  is cancelled when the screen stops. A "listening" indicator and timer appear **only** while the microphone is open; while the
  recogniser is starting it says "Starting the microphone…" with no recording dot.
- **Errors handled**: no service, no permission, network, no match, speech timeout, busy, language unsupported / pack missing,
  service disconnected, too many requests, audio, plus Sarvam errors. Each has a plain message and "Type instead".
- **Offline**: on-device recognition is offered when the phone has it. Whether it works offline depends on an installed language
  pack. Daraza never claims every recogniser works offline.

## 7. Verification

Counts are from the final clean run on 12/19/2026.

| Check | Result |
|---|---|
| JVM unit tests | 513, 0 failures |
| Instrumented tests (emulator, Android 17 / API 37) | 251 (+3 opt-in tools not counted). In the full run, 250 passed; the one failure was a stale expectation in a test (the default speech language changed to Hinglish), fixed and that class re-run: 16 of 16 pass. The full suite was not re-run after that one-line test fix. |
| Lint | 0 errors (only dependency-update and platform-attribute advisories) |
| `assembleDebug`, `assembleRelease` (R8) | succeed |

What the tests cover: Gemini and Sarvam request/response handling against a mock server (invalid key, rate limit, timeouts,
malformed JSON, cancellation, retries); credential encryption on the real Keystore, tampering, key loss, PIN lockout across
restarts; intent parsing and validation; ambiguous borrowers and loans; create loan, reject, edit, partial repayments, duplicate
confirmation (concurrent), partial failure and retry, all on real Room; read-only questions leaving the database untouched; the
amount guard against invented figures; migrations 1→2→3; full UI flows; speech provider selection, per-version extras, session
lifecycle, duplicate callbacks, cancellation, timeouts and Sarvam fallback; and a real-service device test.

On the emulator the real Android recognition service was observed: it reports itself available, the on-device recogniser reports
`hi-IN` supported but not installed (only `en-US` installed), a real session reaches *Listening* in about 100 ms, and **Cancel
released the microphone** (the system microphone indicator disappeared).

## 8. Not verified (please read)

- **No live calls to Gemini or Sarvam** were made (no keys). Behaviour is verified against documented request/response shapes with a
  mock server. Optional Gemini fields (`responseJsonSchema`, `thinkingLevel`) and Sarvam `codemix` mode have a plain fallback
  but have not been seen working live. Voice, speaker names for Sarvam TTS were taken from the docs and may not suit every language.
- **No recognition accuracy was measured.** I cannot speak into a phone from here and had no Sarvam key. No Gboard-equivalent
  accuracy is claimed. `tools/voice-test-phrases.md` has the phrase list, the test matrix and a results template for real measurement.
- **Hindi / Hinglish / Bengali / Assamese quality, language detection and switching, and offline behaviour** depend on each phone's
  recognition service and could only be checked structurally (above) on one emulator. Not tested on low-end hardware or other
  Android versions. Automatic detection on the emulator's default service could not be confirmed (it did not answer the support query).
- **Not run on the physical phone connected for earlier stages.** Gradle's instrumented-test runner uninstalls the app afterwards,
  which would have deleted that phone's real Daraza data, so I did not run it there without asking. Install the debug build and check
  Settings → Voice and language: it shows what that phone supports. To run the device test safely there, use
  `adb install -r` for both APKs and `adb shell am instrument -w -e class com.daraza.app.ai.NativeSpeechDeviceTest com.daraza.app.test/androidx.test.runner.AndroidJUnitRunner`.
- Local assistant wording (cards, clarifications, errors) is English only; Gemini's replies follow the user's language.
- Rate-limit headers and exact Sarvam/Gemini error bodies were taken from docs; real error bodies may differ in detail.

## 9. Decisions worth knowing

- Native recognition does not enforce a financial vocabulary; hints are best-effort and the confirmation card shows the amount
  in rupees so a misheard number is visible before saving.
- New borrowers named in a loan request are created together with the loan in two idempotent steps (deterministic borrower id,
  loan id = proposal id), so a retry after a partial failure reuses the borrower.
- The assistant sends Gemini only the last few chat messages, and for a ledger question only the figures for that question: no
  phone numbers, addresses, notes or whole ledger.
- Conversation history stores chat text and small proposal documents only. No keys, no audio.
- Database v3 adds `conversations` and `conversation_messages` (additive migration, schema exported).
