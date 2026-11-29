# Adaptive touch

KothaKey uses the native key layout as the reference for each tap. All calculations run on the phone. Spacing, key caps and keyboard height use the existing platform views.

## What a tap does

1. A tap in the center 60% of a letter slot on both axes always selects that letter. Near a boundary the resolver compares distances to neighboring key centers, normalized by actual row height and key width. Keys farther away than 0.78 key widths or heights are ineligible.
2. At an ambiguous edge the keyboard weights neighboring letters using the current word. It first looks for the exact first one to six characters, then falls back to the last two characters or the last character. English, Bangla and Romanized Bangla have separate counts. Phonetic input supplies the Roman keystrokes before transliteration. The 99,666-byte shared table is derived from the bundled dictionaries, dialogue and phonetic spellings. The generator caps the extra three-to-six-character entries at 384 per language and retains at most five next characters per context.
3. With **Personalized learning** enabled, the keyboard updates per-key mean horizontal and vertical tap offsets. Only completed taps landing within 0.42 key widths and heights of their target contribute. Each mean has at most 48 effective samples. The influence grows with evidence and is capped at 8% of one key dimension per axis. The profiles distinguish geometry such as orientation and keyboard height. Persistent records contain aggregate offsets, sample counts and layout/key identifiers. Training uses no microphone, network service, touch trails or message history.

Android retains calibration in private preferences excluded from Android backup and device transfer. Turning learning off or clearing learned typing discards the Android profile, including unflushed samples. iOS stores aggregate calibration in the keyboard extension’s protected Application Support directory, excluded from backup. The companion changes a reset identifier immediately. The extension discards the invalid profile and removes its old file on the next activation or eligible tap. The touch model requires no Full Access permission. [Apple keyboard container access](https://developer.apple.com/documentation/uikit/configuring-open-access-for-a-custom-keyboard)

The measured English table gives `h` a weight of 50/100 after an initial `t` and no weight to `g`. On the centerline between two equal-width keys, put the center of G at 0 and H at 1. The ordinary midpoint is 0.50. The contextual boundary moves to 0.425 before personalization. A tap at 0.45 consequently types G without context and H after T. A centered tap on G types G in either case. This is a local adjustment to a boundary, so even a very likely H cannot take a tap on a distant key.

Alphabet input receives adaptive scoring in ordinary text fields. Literal entry remains available for controls, symbols, number pads, secure fields, address fields and fields that disable keyboard assistance. Bangla combining marks remain input keys. Committed taps, long holds, glides and accessibility actions follow distinct input paths. Offline character prediction does not replace the existing word correction or phonetic engines.

## Accuracy and latency

A deterministic replay used 42,516 synthetic taps at three keyboard sizes, in four typing modes. Each stage saw the same tap positions. The contextual and personal runs each used their own previously chosen letters as the next prefix, including mistakes. The fixture supplied word boundaries and used separate draws for calibration and evaluation. Each training sample used the detected key. The intended letter was used only to score evaluation taps. The replay measures visible alphabet slots and their internal gutters. Native tests cover the uncovered inset beside the home row.

| Correct taps | Taps | Original rectangular slots | Geometry | With context | With personalization |
| --- | ---: | ---: | ---: | ---: | ---: |
| English | 14,868 | 13,665 | 13,704 | 13,846 | 13,887 |
| Banglish | 10,296 | 9,386 | 9,404 | 9,520 | 9,587 |
| Phonetic Bangla | 8,424 | 7,724 | 7,734 | 7,832 | 7,887 |
| Direct Bangla | 8,928 | 8,181 | 8,181 | 8,304 | 8,327 |
| **All modes** | **42,516** | **38,956** | **39,023** | **39,502** | **39,688** |

The final model recovered 732 taps over rectangular slots, a 20.6% reduction in simulated errors. The preceding 0.3.1 adaptive table scored 39,622 on this same replay. The longer prefixes in 0.3.2 recovered another 66. Kotlin and Swift returned identical decisions for every stage on every tap.

All 2,196 deliberate central taps on uncommon spellings survived every stage. With a consistent personal offset, calibration gained 242 correct taps over context alone (9,449 versus 9,207). With broad random noise after calibration under a different posture, it lost 52 (8,482 versus 8,534). This is one reason the learned offset is capped.

The 95th-percentile time to look up the character weights and choose a key on the development Mac was 1.8 microseconds on the JVM and 0.9 microseconds in optimized Swift. These figures exclude touchscreen delivery, editor callbacks and rendering. The serialized profiles for 24 synthetic layouts totaled 30,803 bytes on Android and 48,373 bytes on iOS. Whole-device battery drain, human typing speed, long-term learning and a head-to-head comparison with Gboard remain unmeasured.

## Runtime checks

### Rapid two-thumb typing

Android 0.3.2 build 6 reproduced both missing-letter variants in attached-view instrumentation. In three recording-like sequences, pointer 1 landed on O while pointer 0 was on Y. Android delivered both the down and the up for O. When O moved or lifted near I, the old movement check discarded the contact before key selection. The editor-facing callbacks received Y and U. A second sequence made U drift toward Y and lift before O. It produced `yo`. The supplied phone frames show the text and sampled touch indicators, but do not contain Android pointer events.

Build 7 retains the original letter for a short overlapping thumb roll. The allowance applies when a press starts in the native letter slot interior, overlaps another letter, lasts at most 200 ms, and stays within 1.10 key widths of touchdown on the same row. A contact that leaves the permitted area, a system cancellation, and a single-finger glide retain their existing handling. Completed contacts wait for earlier presses so reverse release order and Android pointer-ID reuse preserve input order. The resolver uses the original position and the text committed by earlier contacts. The same ordering supports ordinary punctuation, numbers, Shift and editor actions.

A separate delayed-input fixture delivered a 48 ms Y press with an old event timestamp. The previous hold timer fired immediately and typed its number alternate, `6`. The custom letter timer now starts when the view receives the down event. The existing genuine-hold test still exercises the number alternate.

Build 7 also lost an occasional Space under repeated rapid typing. Two instrumented cases isolated a related problem with the deferred Android button click. A completed Space could disappear when the next gesture was canceled, and two overlapping contacts on Space produced only one physical click. Android 0.3.3 build 8 commits ordinary Space and Backspace taps through the same ordered release path as letters. Each finger has its own tap and drag state. Space still supports cursor movement and a long press for the language chooser. Backspace repetition stops when the initiating contact ends.

`KeyboardGridTouchTest` traces known synthetic contacts through key resolution and click callbacks. The production APK does not log characters or touch paths. `KeyboardJourneyTest.overlappingYouReachesEditorExactlyOncePerContact` injects through Android's input dispatcher with suggestions, adaptive touch and glide enabled and autocorrection disabled. The test compares every change in the host editor against the expected sequence. Its 32 groups cover centered taps, O drift, U drift, both release orders and reuse of a lifted finger's ID.

On the isolated Android emulator, build 8 passed 57 unit tests and all 35 selected runtime tests (29 attached-view cases and six editor journeys). Five fresh runs of the editor stress case preserved all 160 instances of `you `, including all 640 intermediate text changes. The first two letters landed 12 or 23 ms apart. The editor also accepted a tapped completion, generated words from single-finger glides, and undid a boundary correction. Manual testing on the Vivo is pending. The APK SHA-256 is `d6c488b26849eb1f1506b20299a6e54e2ffae777284ccc05da43e19ab7f23c29`.

On the iPhone 18 Pro simulator, version 0.3.2 build 6 passed a native keyboard-extension journey covering adjacent releases on O and U, repeated taps on one key, canceled drags, row gaps, symbols and direct Bangla input. XCTest generated an extra zero-duration contact when asked for staggered starts. The final native overlap fixture therefore starts both fingers at the same timestamp and verifies that each intended letter appears exactly once. A separate check exercises the production queue with distinct touchdown timestamps and reversed releases to verify order. Physical iPhone input remains unverified.

### Word correction

In English, the editor retains `are yuu` while the user is typing. With autocorrection enabled, Space commits `are you ` and an immediate Backspace restores `are yuu`. On Android, a distant single-letter substitution in a three-letter word is eligible only with a frequent candidate, a clear score lead, and repeated evidence for the preceding word and candidate in the offline corpus. Explicitly accepted spellings remain protected. The offline predictor tests on both platforms cover valid words, weak context, personal vocabulary, rejected corrections and Banglish.

## Reproduction

Run from the repository root with the Android toolchain and Xcode installed. Seed 19073 was used for model development. The results above use seed 93181. Each runner reports per-mode totals and scoring latency.

```sh
python3 scripts/touch-language.py
python3 scripts/touch-evaluation.py --seed 93181 > /tmp/kotha-taps.tsv
zsh scripts/measure-prediction.sh android-touch /tmp/kotha-taps.tsv /tmp/kotha-android.tsv --typed-context
zsh scripts/measure-prediction.sh ios-touch /tmp/kotha-taps.tsv /tmp/kotha-ios.tsv --typed-context
cmp /tmp/kotha-android.tsv /tmp/kotha-ios.tsv
```

Omit `--typed-context` to supply the intended prefix at every tap and isolate individual character decisions. The Android runner uses the Kotlin compiler artifacts cached by the project's Gradle build.

## Research and data provenance

Google’s published mobile-keyboard research describes learning user-specific key-center offsets and the accuracy trade-off as evidence accumulates. KothaKey uses bounded means and keeps central taps literal. Its small offline character table supplies the language signal at ambiguous edges. [Spatial model personalization in Gboard](https://research.google/pubs/spatial-model-personalization-in-gboard/) · [The Machine Intelligence Behind Gboard](https://research.google/blog/the-machine-intelligence-behind-gboard/)

The generated table ships with the existing frequency-data attribution and CC BY-SA 4.0 terms. Regenerate it after changing the source datasets. [Dataset notice](../shared/wordfreq-NOTICE.txt) · [License](../shared/wordfreq-LICENSE.txt)
