# Rapid typing in Android build 9

## What the Vivo recording shows

The supplied 24.67-second recording is 576 × 1280 at 30 frames per second. The top-row key centers are about 57 pixels apart. These three attempts provide both failing and successful paths from the same keyboard.

| First contact | Visible movement during the attempt | Characters added to the field |
| --- | --- | --- |
| 6.833 s | Y moved about 59 px right, O moved 49 px left, U stayed near its landing point | `u` at 7.267 s |
| 13.467 s | Y stayed still, O moved 38 px left and ended within O, U stayed still | `y` at 13.600 s, `yo` at 13.667 s, `you` at 13.833 s |
| 19.800 s | Y moved 27 px right. O moved from (473, 911) to (424, 925), crossing into I. U landed around (374, 947). | `y` at 19.900 s, `yu` at 20.267 s |

The contact indicators fade over several frames. The recording establishes the displayed positions and editor text. It does not expose Android pointer IDs, release timestamps or the installed version. The test uses the saved 0.3.3 build 8 as the baseline, scales coordinates by the measured key pitches and tests both separated and overlapping release schedules.

## Where build 8 lost O

The attached keyboard-view test delivered down, move and up events. O started on O and traveled less than the glide threshold. When the contact crossed the original key's movement margin, `LetterGestureView` permanently discarded it. Build 8 allowed a wider thumb roll only after a second finger had already landed. A sequential roll, or a roll that crossed the margin just before the next finger landed, lost its original key. The observed callbacks for the replay were Y and U, with zero glides. The missing O never reached word prediction or the editor. Build 8's earlier overlapping-thumb test placed the second finger down before the drift.

Build 9 keeps a short contact eligible when it rolls into an adjacent letter on the same row. It resolves the letter at its original down position, preserving the existing adaptive key selection and contact order. The extra allowance ends after 200 ms or 1.10 key widths of horizontal travel. A confirmed glide still takes precedence. The recognizer now checks motion samples batched by Android, including an excursion that leaves and returns to the starting key within one event. The change adds no timer to the tap-to-editor path.

## Measured results and final APK

Both emulator runs below used the same instrumentation binary, trajectories and seed. Each success means every letter arrived once, in order, and the final string including its space was exact.

| Android dispatcher → host editor | Saved build 8 | First candidate |
| --- | ---: | ---: |
| Centered taps, including overlapping and reversed releases | 192/192 | 192/192 |
| Roll into a neighbor, no overlap | 0/96 | 96/96 |
| Roll before the next finger lands | 0/96 | 96/96 |
| Roll after the next finger lands | 96/96 | 96/96 |
| Recording path ending in `yu`, separated / overlapping schedules | 0/48, 37/48 | 48/48, 48/48 |
| Recording path ending in `u` | 0/48 | 47/48 |
| Recording path correctly producing `you` | 48/48 | 48/48 |
| **All trials** | **373/672** | **671/672** |

For one full-speed recording replay, the injected sequence in milliseconds relative to first contact was Y down 0, Y up 118, O down 200, O moves 233 and 267, O up 284, U down 333, U up 449, Space down 454 and Space up 467. Build 8's field progressed through `y`, `yu`, `yu `. The first candidate's field progressed through `y`, `yo`, `you`, `you `. The local trace archive contains every injected event and observed edit from both full runs.

**A remaining failure changed the final APK.** In the first candidate one accelerated trial ended with `ou `. A separate attached-view test isolated a nearby failure mode. A batched historical sample at 1.07 key widths, followed by a release at 1.02 widths inside the neighboring slot, emitted one glide and zero letters. No native pointer trace exists for that individual `ou ` trial to establish its precise motion history. The packaged version defers glide recognition during that bounded same-row roll and continues collecting the path. Greater travel, a substantial diagonal movement or a sustained swipe can still establish a glide.

The complete matrix above belongs to the intermediate binary, SHA-256 `8aa113115d2c8458eababd767a0e7b968db8cc4fd419079fb0b336bfd6590144`. The packaged **0.3.4 (9)** binary has SHA-256 `80beeda6e451ee2ef603d084baeed3dab15338956aca583a7d72acff9d271c57`. Its 57 Android unit tests passed and its instrumentation tests compiled. At the user's request, installation and manual testing of the final APK are left to the user. A post-refinement Android runtime pass and a physical Vivo result are outstanding. These runs do not measure Gboard or human typing speed.

## Replaying through the Android editor

`KeyboardJourneyTest.rapidInputMatrixPreservesEveryEditorChange` uses Android's input dispatcher, the actual KothaKey IME and an ordinary editable field in the companion app. The IME runs with suggestions, adaptive touch and glide enabled. Autocorrection, automatic capitalization and personalized learning are disabled for this test. For each trial the test checks both the finished text and every distinct intermediate change, including the trailing space.

The default matrix runs 432 instances of `you` and 240 trials across 16 other inputs, including `yuu`, `book`, `minutes` and `keyboard`. Generated sequences use 16, 38 and 74 ms between landings. Recorded paths run at their measured timing and at 38/74 and 16/74 of that duration. The emulator-only test writes a trace of its own synthetic input. It does not enable keystroke logging in the keyboard.

Run on an isolated API 35+ emulator with KothaKey's debug APK and matching instrumentation APK installed. Set `serial` to the emulator shown by `adb devices`.

```sh
adb -s "$serial" shell am instrument -w \
  -e class 'com.kothakeys.keyboard.KeyboardJourneyTest#rapidInputMatrixPreservesEveryEditorChange' \
  com.kothakeys.keyboard.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$serial" exec-out run-as com.kothakeys.keyboard \
  cat files/rapid-input-build9.tsv > build9-replay.tsv
```

For a focused rerun of the path that lost Y, supply `-e rapidPattern RecordedU -e rapidTrialsPerCell 64 -e rapidNativeTrace true`. This requests 192 trials and adds native IME-window samples to the test-only trace `files/rapid-input-build9-RecordedU.tsv`, including pointer IDs, timestamps, batched positions and the framework resampling flag. The focused run is available for follow-up verification.

## iOS equivalent

The previous iOS extension, 0.3.2 (6), produced `y oi u` for the reconstructed roll in the simulator's editor. Its swipe recognizer could promote the short O movement to a swipe. The revised release policy and swipe recognizer consult the same short-roll geometry. On the iPhone 18 Pro simulator, 0.3.4 (9) passed both the rapid adjacent-release test and the deliberate swipe/undo test. A separate host replay of the release policy and commit queue improved from 384/768 to 768/768 exact sequences. Those 768 cases run the Swift logic outside UIKit. A physical iPhone was not tested.
