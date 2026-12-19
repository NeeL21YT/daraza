# Voice input measurement protocol (Stage 4.1)

Daraza makes **no accuracy claim** for voice input. Accuracy depends on the phone's recognition service, the language pack, the
microphone, the speaker and the room. This file is how to measure it on a real phone, with a real voice, so any claim made later
is backed by numbers.

## How to run a session

1. Settings → AI and voice → Voice and language. Pick the engine and language under test (see the matrix below).
2. Assistant tab → microphone. Say the phrase once, naturally, at normal speed, about 20 cm from the phone.
3. **Do not edit.** Read the text in the box ("Here is what I heard") and record it exactly in the table, with the script it came
   out in (Latin, Devanagari or mixed).
4. Press send and record what Gemini proposed (intent, borrower, amount, rate, date). **Do not confirm** unless you want the entry.
5. Repeat each phrase 3 times, in a quiet room and once with background noise.

Record per phrase: *transcript exactly as heard*, *word errors* (substitutions + deletions + insertions), *numbers correct?*
(amount heard right), *name correct?*, *intent correct?* (what Daraza proposed), *time to first partial*, *time to final*.

Accuracy that matters for money is: **amount correct, name correct, intent correct**. A transcript with a wrong word but a
correct card is fine. A perfect-looking transcript with a wrong amount is not, and is why the confirmation card always shows the
amount in rupees before anything is saved.

## Phrases

| # | Language | Phrase | Expected intent | Expected key facts |
|---|----------|--------|-----------------|--------------------|
| 1 | Hinglish | Rahul ko paanch hazaar rupaye diye. | CREATE_LOAN (rate missing, Daraza asks) | Rahul, ₹5,000 |
| 2 | English | Rahul paid me two thousand rupees today. | RECORD_REPAYMENT | Rahul, ₹2,000, today |
| 3 | Hinglish | Aaj Suresh ne teen hazaar diye. | RECORD_REPAYMENT | Suresh, ₹3,000, today |
| 4 | Hinglish | Maine Priya ko 10000 rupaye udhaar diye. | CREATE_LOAN (rate missing) | Priya, ₹10,000 |
| 5 | English | Show my overdue loans. | GET_OVERDUE_LOANS | none |
| 6 | Hinglish | Rahul ko kitna paisa dena baaki hai? | GET_OUTSTANDING_BALANCE | Rahul |
| 7 | Hinglish | Rahul ko five thousand diye. | CREATE_LOAN | Rahul, ₹5,000 |
| 8 | Hinglish | Mohan ne two thousand rupees wapas kiye. | RECORD_REPAYMENT | Mohan, ₹2,000 |
| 9 | Hinglish | Aaj ten thousand ka loan add karo. | CREATE_LOAN (borrower missing, Daraza asks) | ₹10,000, today |
| 10 | Hinglish | Interest two percent monthly rakho. | follow-up to a loan question | 2% per month |
| 11 | Hinglish | Rahul ka outstanding balance batao. | GET_OUTSTANDING_BALANCE | Rahul |
| 12 | Hindi (Devanagari) | राहुल ने दो हज़ार रुपये दिए। | RECORD_REPAYMENT | Rahul, ₹2,000 |
| 13 | Hindi (Devanagari) | प्रिया को पाँच हज़ार रुपये उधार दिए, दो प्रतिशत मासिक। | CREATE_LOAN | Priya, ₹5,000, 2% monthly |
| 14 | Bengali | রাহুলকে পাঁচ হাজার টাকা ধার দিয়েছি। | CREATE_LOAN | Rahul, ₹5,000 |
| 15 | Assamese | ৰাহুলক পাঁচ হাজাৰ টকা ধাৰ দিলোঁ। | CREATE_LOAN | Rahul, ₹5,000 |
| 16 | English | How much interest did I earn this month? | GET_INTEREST_SUMMARY | this month |

## Test matrix

Run the phrases above for each combination the phone supports. Mark combinations the phone cannot run as "n/a (reason)".

| Engine setting | Language setting |
|----------------|------------------|
| Automatic | Hindi + English (Hinglish) |
| Automatic | Automatic |
| Automatic | English / Hindi / Bengali / Assamese |
| Prefer on-device | Hinglish / Hindi / English (with the language pack installed, then with airplane mode on) |
| Prefer phone speech service | Hinglish |
| Sarvam Saaras v4 (needs a key) | Hinglish (uses Saaras `codemix` mode) / Automatic / each language |

## Results template

Copy one block per device and Android version. Leave blank what was not measured.

```
Device / Android:
Recognition service (Settings → Apps → Default apps → Voice input):
On-device available? (Settings shows it)     Installed packs:
Engine / language:                           Date:

phrase | transcript as heard (script) | WER words wrong / total | amount ok | name ok | intent ok | t_first_partial | t_final
```

## What the automated tests do and do not prove

`NativeSpeechDeviceTest` runs on a real device against the phone's real recognition service. It proves capability detection,
that a session starts, is cancelled and releases the microphone, and that failures are classified. It cannot speak, so it says
nothing about accuracy. The JVM tests (`SpeechInputTest`) prove which Android extras are sent at each Android version, which
engine is chosen, and that duplicate, late and cancelled callbacks cannot deliver text or leave a microphone open.
