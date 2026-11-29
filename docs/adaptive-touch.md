# Adaptive touch

KothaKey uses the native key layout as the reference for each tap. All calculations run on the phone. Spacing, key caps and keyboard height use the existing platform views.

## What a tap does

1. A tap in the center 60% of a letter slot on both axes always selects that letter. Near a boundary the resolver compares distances to neighboring key centers, normalized by actual row height and key width. Keys farther away than 0.78 key widths or heights are ineligible.
2. For an ambiguous tap the keyboard uses the last one or two typed character codes in the current word. A separate table for the beginning of a word distinguishes an initial `t` from the end of a word like `cat`. English, Bengali and Romanized Bengali use separate counts. Phonetic mode uses the original Roman keystrokes. The shared 72,029-byte table is derived from the bundled dictionaries and dialogue. It contains up to five likely next characters per context.
3. With **Personalized learning** enabled, the keyboard updates per-key mean horizontal and vertical tap offsets. Only completed taps landing within 0.42 key widths and heights of their target contribute. Each mean has at most 48 effective samples. The influence grows with evidence and is capped at 8% of one key dimension per axis. The profiles distinguish geometry such as orientation and keyboard height. Persistent records contain aggregate offsets, sample counts and layout/key identifiers. Training uses no microphone, network service, touch trails or message history.

Android retains calibration in private preferences excluded from Android backup and device transfer. Turning learning off or clearing learned typing discards the Android profile, including unflushed samples. iOS stores aggregate calibration in the keyboard extension’s protected Application Support directory, excluded from backup. The companion changes a reset identifier immediately. The extension discards the invalid profile and removes its old file on the next activation or eligible tap. The touch model requires no Full Access permission. [Apple keyboard container access](https://developer.apple.com/documentation/uikit/configuring-open-access-for-a-custom-keyboard)

The measured English table gives `h` a weight of 50/100 after an initial `t` and no weight to `g`. On the centerline between two equal-width keys, put the center of G at 0 and H at 1. The ordinary midpoint is 0.50. The contextual boundary moves to 0.425 before personalization. A tap at 0.45 consequently types G without context and H after T. A centered tap on G types G in either case. This is a local adjustment to a boundary, so even a very likely H cannot take a tap on a distant key.

Alphabet input receives adaptive scoring in ordinary text fields. Literal entry remains available for controls, symbols, number pads, secure fields, address fields and fields that disable keyboard assistance. Bangla combining marks remain input keys. Committed taps, long holds, glides and accessibility actions follow distinct input paths. Offline character prediction does not replace the existing word correction or phonetic engines.

## Evidence

The baseline is the existing rectangular letter slot. Each replay sends the same points, measured in relative key dimensions, to the baseline and each successive stage. Separate random draws train and evaluate the profiles. Intended labels are used only for scoring, never to train a profile. The evaluation supplies the intended prefix at each tap to isolate touch decisions. It measures single-character error on synthetic inputs. It does not measure whole-message speed, physical-thumb accuracy or the keyboard's energy use.

| Replay, correct taps | Taps | Existing slots | Geometry | With context | With personalization |
| --- | ---: | ---: | ---: | ---: | ---: |
| Near-center motor noise | 10,080 | 10,064 | 10,065 | 10,072 | 10,063 |
| Broad boundary noise | 10,080 | 8,196 | 8,224 | 8,435 | 8,410 |
| Consistent personal offset | 10,080 | 9,033 | 9,038 | 9,220 | 9,440 |
| Intentional uncommon spellings, centered | 2,196 | 2,196 | 2,196 | 2,196 | 2,196 |
| Separately trained neutral user | 10,080 | 9,347 | 9,384 | 9,493 | 9,488 |
| **Total** | **42,516** | **38,836** | **38,907** | **39,416** | **39,597** |

The default evaluation covers three screen sizes and four typing modes. The near-center and broad-boundary groups intentionally switch to unbiased taps after biased calibration. Freezing the profile during these tests exposes the cost of a posture change. Personalization helped most with consistent aim. On the near-center group it missed one more tap than the original keyboard. Against context alone it lost 25 on broad boundary noise and gained 220 with a consistent offset.

A separate development seed (19073) compared maximum learned offsets of 8%, 10%, 12% and 16%. Reducing the cap from 16% to 8% recovered 88 correct characters across 32,436 development taps. The table above uses seed 71413, which was held back during refinement. The results support a reduction in simulated mistaps. A head-to-head comparison with Gboard or a representative human typing study would require separate measurements.

## Runtime checks

The signed Android debug APK and iOS Simulator app are version 0.3.1, build 5. The Android suite passed 55 host unit tests. Twelve emulator touchscreen tests dispatched real Android MotionEvents through attached keyboard views, covering overlapping thumbs, displaced release, one-shot Shift, Space and Backspace order, cancellation, glides, alternate-key holds, Bengali keys, protected input and accessibility clicks.

The iPhone 18 Pro simulator exercised the keyboard extension in a host editor with Full Access off. Centered T and G produced `tg`. After Backspace, a tap 94% across G produced `th`. The companion and embedded extension passed the simulator build and signature checks. Physical iPhone typing, energy consumption and long-term learning across iOS extension launches remain unmeasured.

## Reproduction

Run from the repository root. The Android runner uses the Kotlin compiler artifacts cached by the project's Gradle build. The Swift runner uses the Xcode toolchain.

```sh
python3 scripts/touch-language.py
python3 scripts/touch-evaluation.py > /tmp/kotha-taps.tsv
zsh scripts/measure-prediction.sh android-touch /tmp/kotha-taps.tsv /tmp/kotha-android.tsv
zsh scripts/measure-prediction.sh ios-touch /tmp/kotha-taps.tsv /tmp/kotha-ios.tsv
cmp /tmp/kotha-android.tsv /tmp/kotha-ios.tsv
```

Android and Swift produced identical decisions in all four stages for each of the 42,516 taps. A host run measured 95th-percentile lookup and scoring at 4.8 microseconds on the JVM and 1.3 microseconds in optimized Swift. The 24 synthetic calibration banks occupied 30,773 bytes in the Android serialization and 48,321 bytes in iOS JSON.

The runners exercise the production resolvers. The reported latency covers character lookup and key selection on the host CPU. It excludes native input delivery, rendering, storage and editor callbacks.

## Research and data provenance

Google’s published mobile-keyboard research describes learning user-specific key-center offsets and the accuracy trade-off as evidence accumulates. KothaKey uses bounded means and keeps central taps literal. Its small offline character table supplies the language signal at ambiguous edges. [Spatial model personalization in Gboard](https://research.google/pubs/spatial-model-personalization-in-gboard/) · [The Machine Intelligence Behind Gboard](https://research.google/blog/the-machine-intelligence-behind-gboard/)

The generated table ships with the existing frequency-data attribution and CC BY-SA 4.0 terms. Regenerate it after changing either source dataset. [Dataset notice](../shared/wordfreq-NOTICE.txt) · [License](../shared/wordfreq-LICENSE.txt)
