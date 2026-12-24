# Audio input: counting pulses from the microphone or a cable

FieldTick can count radiation pulses from the phone's **audio input**. This covers three set-ups:

| Mode | What is connected | Accuracy |
|---|---|---|
| **Pulses** (`WIRED_PULSES`) | A counter's pulse or earphone output, through a cable into a USB-C audio adapter's mic input (or a 3.5 mm headset jack) | Best. Every pulse is counted up to ~2,000 cps, with dead-time correction. |
| **Microphone** (`ACOUSTIC`) | Nothing: the phone's microphone listens to a counter's speaker clicks | Approximate. Quiet places only; clicks merge above ~15 cps. |
| **Spectrum** (`PULSE_HEIGHT_SPECTRUM`) | A scintillator with a PMT or SiPM and a shaping preamplifier (a "sound-card MCA" front end such as Gamma Spectacular GS-PRO or Theremino) into a line input | Counts, plus a pulse-height spectrum with two-peak energy calibration. |

> **Safety.** Counts from an audio input are only as good as the counter, the cable and the set-up. They are **not a substitute for a calibrated dosimeter**. The dose rate is derived from a Cs-137 conversion factor and is labelled as an estimate.

## Modules

```
:core:audiopulse          pure JVM. DSP: AudioPulseProcessor (conditioning → PulseDetector →
                          dead time → intervals), PulseHeightAnalyzer, FeedbackGuard + FeedbackRules,
                          ThresholdCalibrator, NoiseFloor, SilenceDetector, Scope, TubePresets,
                          DeadTime, EnergyCalibration, PeakFinder.
                          Synthetic signals for tests and previews (Synthetic.kt).
:core:audiopulse-android  AudioRecordPcmSource (capture), AudioInputDevices (inputs, tick route),
                          SampleRatePlanner, AudioInputMonitor (setup screen engine),
                          AudioInputDriver / AudioInputConnection ("audio-input" DetectorDriver),
                          AudioInputTransport (adapter, see below).
:feature:audiopulse       Stateless setup screen (AudioPulseSetupScreen + UiState + Actions).
                          Reuses the Settings components.
```

The app includes these modules. `AudioInputDriver` is registered in the production driver registry, and the Connect sheet and audio setup screen use the Android input enumeration and `AudioRecordPcmSource` described below. The modules remain separate so the DSP can also be tested on the JVM; the current transport and app wiring are described near the end of this document.

## How counting works

`AudioPulseProcessor` runs on the capture thread, one sample at a time:

1. **Conditioning**:
   - Pulses and spectrum: a DC blocker (10 Hz and 5 Hz).
   - Microphone: a 4th-order Butterworth high-pass at 1.5 kHz, which removes wind rumble, hum and speech fundamentals.
2. **Baseline restorer** (signed modes): a slow first-order tracker (τ = 5 ms), held through pulses and their dead time. At high rates the AC coupling sinks the baseline by roughly rate × pulse area (−0.06 FS at 2,000 cps of 100 µs / 0.3 FS pulses); the restorer removes that shift. It deliberately does not track hum. A tracker fast enough to follow 50 Hz and its harmonics leaves a residual that looks like pulses, which the tests showed.
3. **Noise floor**: the 20th percentile of 0.5 ms chunk RMS over 1 s, computed only from samples outside pulses and dead time, then scaled to σ. Pulses barely move it even before the detector is armed: at 2,000 cps about 30 % of chunks are still pulse-free.
4. **Threshold**: k·σ (default k = 6 for pulses, 8 for the microphone, 5 for spectrum), never below a minimum level. A calibrated absolute threshold replaces it when the user applies one. Hysteresis releases at 0.5 T.
5. **Events**:
   - An event ends after 60 µs below the release level (3 ms in microphone mode). This merges the codec's ringing: decimation filters overshoot by about 9 % before and after a sharp edge.
   - The sign of an event is the sign at its **peak**, not at the first crossing. The first crossing can be the pre-ringing lobe; the tests caught this as a wrong polarity lock.
6. **Gates**:
   - Minimum and maximum width.
   - **Undershoot / second edge**: an opposite-sign event right after a pulse (AC-coupling undershoot, the falling edge of a differentiated logic pulse) is rejected.
   - Once polarity is locked, a small same-sign event right after a big opposite excursion is treated as ringing and rejected.
7. **Polarity AUTO**: a peak-weighted vote over the first 12 pulses. Events right after another event weigh ¼. The lock flips if opposite-polarity crossings start to dominate, for example when a cable is swapped.
8. **Dead time** (non-paralysable), starting at the onset. It is at least the tube's own dead time (SBM-20: 190 µs; LND 7317: 40 µs) and 250 µs by default. Correction: `n = m / (1 − mτ)`. At a dead fraction ≥ 0.8 the interval is flagged saturated.
9. **Intervals** (default 1 s of *audio* time, not wall time). Each interval carries:
   - counts and pulse times;
   - live time (minus input gaps and echo blanking);
   - the corrected rate and its 1σ relative error `1/√N / (1 − mτ)`;
   - level (peak, RMS, clipped samples), threshold, σ and polarity;
   - flags: silent, saturated, own ticks detected, and the masked fraction in microphone mode.

### Microphone mode (acoustic)

Speech is the hard case. After a 1.5 kHz high-pass, voiced speech is a train of pitch pulses every 3–10 ms, and each pulse looks like a click. Three checks deal with it:

- **Impulsive**: the peak must be 4× the RMS of the 5 ms before it. A click rises out of quiet.
- **Tonality**: the normalised autocorrelation of the first 2 ms, at lags corresponding to 1.5–8 kHz, must be ≥ 0.5. A speaker click rings at the speaker's resonance, while a plosive, knock or rustle is broadband.
- **Isolation**: a click counts only if no other sound starts within τ before or after it (τ = 12 ms, enough for a 10 ms piezo beep plus room echo).
  - A second click inside an event (it fell below 30 % of the peak and rose above 60 % again) also fails isolation.
  - Every event makes ±τ around it *busy*, and busy time is taken out of the live time (`DeadTimeModel.LIVE_TIME`). For Poisson clicks, a random instant is free exactly as often as a click finds the input free, so counts ÷ free time is unbiased. This includes time masked by speech.

### Pulse-height analysis

`PulseHeightAnalyzer` keeps a ring buffer of the signal. One analysis window (300 µs) after each onset it measures the pulse:

- **Baseline**: the mean of the 150 µs before the trigger.
- **Pile-up**: the pulse is rejected if another crossing falls inside the window, or inside the window plus baseline span before it. It is also rejected if its width at half maximum differs from the running median by more than 50 %; that test is skipped when pulses are under 4 samples wide.
- **Clipping**: a clipped pulse is rejected.
- **Height**, by one of two estimators:
  - `PEAK`: parabolic interpolation of the maximum sample.
  - `AREA` (default): the baseline-corrected sum over the window, scaled to peak units by the median area/peak ratio of the first 64 pulses. For a band-limited pulse the sum does not depend on where the samples fall (sampling phase), which is what limits `PEAK` at 48 kHz.
- **Histogram**: 1024 channels by default, up to 16,384.
- **Calibration**:
  - Two peaks give a straight line (`EnergyCalibration.linear`).
  - A quadratic needs a third constraint: a third peak (`fit`) or zero offset (`quadraticThroughOrigin`). Two peaks never claim a quadratic.
  - `PeakFinder` refines a tapped peak: centroid and FWHM from moments over a straight background.

### Feedback: our own ticks

FieldTick plays one tick per count. If the microphone hears the phone speaker, or a TRRS adapter couples the headphone line into the mic line, each tick is counted again and plays another tick. This is a positive loop: the rate rises to 1/(1 − g) of the truth, or without bound for loop gain g ≥ 1.

Our ticks are short clicks, so no shape test can be trusted to reject them. The defences are:

1. **Rules** (`FeedbackRules`):
   - Ticks on the phone speaker with microphone mode or the built-in mic: **mute ticks**.
   - Wired headphones on the same adapter: **warn**.
   - Bluetooth earbuds or the watch: fine.
2. **`FeedbackGuard`**:
   - The audio engine reports when it plays each tick (`AudioInputConnection.onOwnTick(nanos)`, mapped to capture frames through `AudioRecord.getTimestamp`).
   - The guard histograms the lag from ticks to pulses. Independent pulses spread evenly; echoes pile up at the route latency L.
   - Once a bin stands out (z ≥ 6 and 4× the expected count), pulses within ±3 ms of tick + L are rejected as `OWN_TICK`, and that time leaves the live time.
   - It relearns after route changes (30 s half-life).

### Silence is never "0 cps"

Android delivers **zeros, not an error**, in several cases:
- the microphone privacy toggle is off;
- another app holds the microphone;
- some adapters are unplugged.

`SilenceDetector` checks for RMS below −110 dBFS for 1.5 s. It and the platform's `isClientSilenced` both stop readings: the connection then emits only a `LinkDiagnostic`, so the app's no-data watchdog fires.

An interval with almost no live time also gives no reading. A saturated interval gives a lower-bound reading with 100 % error plus a diagnostic.

## Accuracy on synthetic signals (unit tests)

Signals come from `SyntheticSignal`:
- analogue pulses rendered 4× oversampled;
- a Blackman-sinc anti-alias FIR;
- AC coupling, noise, clipping and 16-bit quantisation.

The tests compare against the **realised** event count.

**Pulses** (MightyOhm-like: 100 µs, 0.3 FS logic pulses; SBM-20 190 µs tube dead time; 20 Hz coupling; noise 1e-4):

| true rate | counted / emitted | raw error | corrected error |
|---|---|---|---|
| 0.5 cps (240 s) | 118 / 118 | 0.00 % | +0.01 % |
| 5 cps | 581 / 581 | 0.00 % | +0.12 % |
| 50 cps | 2,964 / 2,968 | −0.8 % | +0.4 % |
| 500 cps | 13,347 | −10.8 % | +0.3 % |
| 2,000 cps | 26,233 | −34.2 % | −2.1 % |

Other wired cases:
- Negative pulses: learned and all counted.
- A 1 ms logic pulse through a 1 kHz coupling corner (differentiated into a + and a − spike): AUTO locks positive and counts each pulse once (625 of 618; the excess is within noise).
- Pulses at 10× noise σ: all 583 counted.
- Noise with heavy hum (0.02 FS): 0 false counts.
- Hum right at the threshold (0.002 FS) gives 19 false counts in 30 s with the adaptive threshold, and 0 after "calibrate threshold". That is why the calibration exists.

**Microphone** (3.2 kHz ringing click with a −10 dB echo at 2.5 ms, or a 10 ms 3.125 kHz piezo beep; room noise 5e-4):

| | 0.5 cps | 5 cps | 15 cps |
|---|---|---|---|
| speaker click, corrected error | −0.7 % | +4.1 % | +5.3 % |
| 10 ms beep, corrected error | +1.2 % | −1.5 % | −4.3 % |

All within 3σ.

| interference (no clicks), 90 s | false CPM with checks | without checks |
|---|---|---|
| speech, 0.1 FS | 0 | 11.3 |
| speech, 0.3 FS | 0.7 | 12.0 |
| wind, 0.05 FS RMS | 0 | 0 |
| wind, 0.3 FS RMS (mic clips 0.5 %) | 10.7, **flagged saturated** | 25.3 |

- Clicks during continuous speech: 51 % of the time masked; corrected rate −10.8 % (statistical error ±10 %, 105 counts). Unbiased, but slower.

**Feedback** (ticks on the phone speaker, 150 ms route latency, true 1.03 cps):
- Ticks not reported to the guard: **7.7 cps**, a runaway.
- With the guard: 1.09 cps; lag learned as 151 ms; 85 echoes rejected.

**Spectrum** (CR-RC pulses with τ = 30 µs, FWHM ≈ 73 µs; negative polarity; Cs-137 + K-40; 7.5 % intrinsic FWHM at 662 keV; 300 cps):

| fs | estimator | 1461/662 ratio error | offset c0 | FWHM 662 (true 7.5 %) | FWHM 1461 (true 5.05 %) |
|---|---|---|---|---|---|
| 48 kHz | PEAK | −0.6 % | −7.0 keV | 9.4 % | 6.3 % |
| 48 kHz | AREA | −0.1 % | −1.6 keV | 7.6 % | 5.0 % |
| 96 kHz | AREA | +0.03 % | +0.3 keV | 7.9 % | 4.8 % |
| 192 kHz | AREA | −0.1 % | −1.6 keV | 8.2 % | 5.0 % |

FWHM comes from `PeakFinder` (truncation-corrected moments) on 30–60 s spectra, so it is good to about ±0.5 %.

- At 48 kHz the area estimator removes the sampling-phase broadening (9.4 % → 7.6 %) and the offset that the peak estimator shows. At 96 and 192 kHz both estimators agree within statistics.
- Pile-up rejection: 4 % of pulses at 200 cps, 44 % at 3,000 cps. The 662 keV centroid moves by 1.4 %.

The driver passes the `DetectorConformanceSuite` for all three modes (see "Conformance").

## Limits

- **Microphone mode above its range shows "no data", not a high value.**
  - When clicks merge, almost every instant is within τ of a click, so the live time drops below 10 % of the interval. Such an interval gives no reading, only the diagnostic "too little live time", so the app's no-data warning and then its alarm fire.
  - The useful range ends at about 15–40 cps true rate (τ = 12 ms). Use a cable for anything stronger.
  - Wired mode instead emits a lower-bound reading with 100 % error at its dead-time limit (≈ 3,000 cps with τ = 250 µs).
- **Geiger tubes themselves paralyse** at very high fields: counts can *fall* as the field rises. No audio processing can see that. This is one more reason this is not a dosimeter.
- **Microphone mode depends on the click sound.** A counter whose click reaches the microphone as a broadband transient rather than a ringing tone fails the tonality check. The connection then emits a diagnostic ("many clicks rejected as not speaker-like") when such rejects outnumber counts over 10 s. The check can be lowered or switched off (`minTonality`); real counters need to be checked on device.
- **Clicks during speech** are counted only in the quiet gaps. The rate stays unbiased (masked time is out of the live time) but needs longer to settle. More than 50 % masked gives a diagnostic.
- **Hum at the threshold** leaks false counts with the adaptive threshold; "calibrate threshold" fixes it (see the tests).

## Hardware

- **Phones without a jack** (Pixel) need a USB-C audio adapter **with a microphone input**: a 4-pole TRRS (CTIA) socket with a DAC/ADC inside. Passive and cheap adapters may have no mic.
  - The Android USB headset spec requires 1 input channel; AOSP's USB audio page lists rates up to 48 kHz.
  - Capture at 96 or 192 kHz over a dongle is unverified. A USB audio interface (sound card) is the way to get line inputs and high rates.
- **Levels:**
  - Phone mic inputs clip at tens of mV. MightyOhm measured about 40 mVpp on an iPhone and fed its 3 V PULSE output through an RC divider.
  - Use an attenuator, for example 10 kΩ in series and 1 kΩ to ground (about −21 dB). The ThresholdCalibrator reports CLIPPING when it is needed.
- **Mic pin load:** a pulse source on the mic contact must be **AC coupled**, with a series capacitor, and present **≥ 1 kΩ DC** to ground.
  - Mic bias is 1.8–2.9 V (CDD 7.8.2.1). Below about 70 Ω the phone sees a headset button press (HEADSETHOOK); 210–680 Ω map to volume keys.
- **Pulse outputs:**
  - The MightyOhm kit's PULSE header gives a 100 µs active-high pulse at about 3 V (its piezo beeps 10 ms at 3.125 kHz per count).
  - The GQ GMC-300E Plus has a 3.5 mm "analog data output" of 0–1 V for a computer microphone input.
- **Scintillator front ends** shape pulses to about 100 µs (GS-PRO, Theremino; Theremino says pulses shorter than 50 µs are attenuated by sound cards). Use the highest sample rate the interface really supports.

## Android specifics

- **Audio source:**
  - `UNPROCESSED` when `AudioManager.getProperty(PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)` is `"true"`. CDD 5.11: no AGC or high-pass; ±10 dB from 100 Hz to 7 kHz, but ±30 dB from 7 to 22 kHz.
  - Otherwise `VOICE_RECOGNITION`. CDD 5.4.2: AGC and noise reduction off by default; flat only from 100 Hz to 4 kHz.
  - Raw 100 µs pulse *shapes* are therefore not guaranteed on phone inputs. Counting only needs the edge; spectrometry should use a USB audio interface.
- **Device and identity:** `AudioRecord.setPreferredDevice` selects the picked input.
  - `AudioInputDevices.stableDeviceKey` derives the saved identity from the input kind, device type and USB address (with product name/id fallback), rather than relying on Android's short-lived numeric `AudioDeviceInfo.id`. A replugged adapter can therefore reconnect to the same saved target without confusing it with another adapter that reused the old id.
  - If the system routes elsewhere, returns no routed device, or the device is removed, the source reports `Lost`. The driver maps that to `TransportEvent.Detached`; a wired session never silently falls back to the phone's own microphone. The session uses audio-specific backoff and waits for the selected adapter to return.
  - Bluetooth SCO microphones are excluded: 8–16 kHz and voice-processed.
- **Rate:** counting asks for 48 kHz (44.1 kHz as fallback). Every device must capture 44.1/48 kHz for all sources (CDD 5.4.1). Spectrum asks for 192, 176.4, 96, 88.2, then 48 kHz, filtered by `AudioDeviceInfo.getSampleRates()` (empty = any).
- **Encoding:** float, falling back to 16-bit. Overruns are detected through `getTimestamp` and reported as lost frames, which become dead time.
- **Permissions:** `RECORD_AUDIO` is declared in `:core:audiopulse-android`'s manifest and requested by the app's audio setup/Connect flow. Remembered audio targets also check it before auto-resume.
- **Foreground service:** type **`microphone`** plus `FOREGROUND_SERVICE_MICROPHONE`.
  - Since Android 14 a microphone FGS cannot be *started* while the app is in the background (a `SecurityException` at creation), nor from BOOT_COMPLETED.
  - So an audio-input session must start from the foreground (the setup screen or the Live screen), or from a notification action.
  - Android 17's background-audio hardening is about playback, focus and volume; capture is not in its impacted-API list.
- **Privacy indicator:** the green status-bar dot shows while capturing, which is expected. With the global mic toggle off, apps receive silence; see "Silence is never 0 cps".

## Conformance

`AudioInputWiredConformanceTest`, `AudioInputAcousticConformanceTest` and `AudioInputSpectrumConformanceTest` run the full `DetectorConformanceSuite` (13 tests each) against a `FakePcmSource` that streams synthetic PCM on virtual time.

- The fault hooks map as follows:
  - `injectGarbage` → random 16-bit PCM through `AudioInputTransport.inject`;
  - `truncateNextFrame` → a half block, as an overrun would deliver;
  - `dropLink` → `PcmSourceEvent.Lost` (unplug).
- **Subset:** only the BLE advertisement test is adapted. The kit gained `open val discoveredByBleScan = true`; the audio tests set it to false, so the test checks that the driver's matcher claims **no** BLE advertisement. The alternatives were worse:
  - marking the driver a simulator would tag real data as simulated;
  - inventing an advertisement would let it claim BLE devices.

  Everything else runs unchanged: GATT placeholder validity, handshake, honesty, units, commands, diagnostics, link loss, abort, garbage, truncation and close.
- Capabilities:
  - `LIVE_COUNT_RATE`, `INTERVAL_COUNTS`, `PULSE_EVENTS`, `DEVICE_UNCERTAINTY` (the Poisson error with dead-time amplification), `DIAGNOSTICS`, `FIRMWARE_INFO` (component "dsp", not updatable);
  - plus `SPECTRUM` and `SPECTRUM_RESET` in spectrum mode.
- **No `DOSE_RATE`**: the app derives µSv/h from `DetectorProfile.cpsPerMicroSvH` and labels it estimated. That is how "derived dose rate" maps onto the API.
  - Counting modes use the tube preset or custom factor.
  - **Spectrum mode never uses a tube factor.** It takes the user's scintillator sensitivity (`AudioInputSettings.scintillatorSensitivity`, cps per µSv/h for Cs-137). There is no safe default: a Geiger factor would turn a scintillator's background into constant false alarms, and a guess the other way would under-report. Without the sensitivity, a spectrum session refuses to start (`DetectorRejectedException` at the handshake), and the setup screen marks the row as required.
- **Uncalibrated spectra:**
  - Before the two-peak calibration, `ReadSpectrum` returns `calibration = [0, 1]`, which means "energy = channel number" (`AudioInputConnection.UNCALIBRATED`). `DetectorSpectrum` has no flag for this, so the app must treat exactly this value as uncalibrated: no keV axis and no isotope hints.
  - `SpectrumInfo.calibrationDegree` is 1 for the linear two-peak fit, and 2 only with a three-peak quadratic.
- Identity: `serial = "<stable input key>:<mode>:<tube or label>"`, for example `usb-headset:7:adapter-a:wired_pulses:sbm20`. The stable key includes the adapter identity, so backgrounds of two counters on the same adapter don't mix and a different adapter does not inherit the first counter's storage key.

## Current transport and app wiring

The transport refactor is complete for audio input. `AudioInputDriver` declares `LinkProfile.AudioInput`; it is registered in `AppGraph.DRIVERS`, and audio devices are discovered separately from BLE scans. `AudioInputTransport` is a self-sourcing `DetectorTransport` adapter: the connection pulls PCM from its `PcmSource`, while writes and reads reject because an audio input has no byte channel to write or read. Link loss is reported through `TransportEvent.Disconnected`.

The app includes the following wiring:

- **Registry and discovery:** `AppGraph` registers `AudioInputDriver()`. The Connect sheet's Audio tab lists `AudioInputDevices.changes()` and starts a persisted `Target.Audio` with the stable device key.
- **Permission flow:** the setup and Connect flows request `RECORD_AUDIO`; a denied request links to settings. Auto-resume checks the permission required by the selected transport instead of applying the Bluetooth gate to audio or LAN targets.
- **Foreground service:** the manifest declares `connectedDevice|location|microphone` and `FOREGROUND_SERVICE_MICROPHONE`. The service starts the microphone foreground type only for an audio session started with foreground visibility and permission.
- **Setup screen:** `AudioPulseSetupScreen` is hosted under Settings › Device. Its view model maps `AudioInputMonitor.state` to the setup UI and persists `AudioInputSettings` through the detector-config store.
- **Session:** `AppGraph` creates `AudioRecordPcmSource` for the selected stable device and `AudioInputTransport`. The session keeps the concrete transport required by `AudioInputDriver` and adds a second link listener for detach/permission events. Audio detach uses `AudioBackoff`, not the USB attach-wait policy; unrelated Bluetooth, USB-serial and LAN callbacks do not abort it.
- **Feedback and diagnostics:** tick feedback uses `AudioInputConnection.onOwnTick(nanos)`; the detector-details screen renders `ReadDiagnostics`. Audio-specific diagnostic labels remain a localization follow-up.
- **Live screen and diagnostics:** the existing detector-details and Live screens render the driver's diagnostics and spectrum capability. `SPECTRUM` enables the spectrum path when the selected audio mode supports it. Uncalibrated spectra continue to hide the keV axis and isotope hints for `calibration == [0, 1]`.

Remaining implementation notes:

- Two-peak calibration currently takes a connection restart, which **clears the histogram and the learned pulse shape**. Applying calibration to a running analyser remains a small API improvement; until then, the app hides the keV axis and isotope hints for the uncalibrated `[0, 1]` calibration.
- Audio-specific diagnostic keys still need localized labels in the detector-details string tables.
- The hardware checks below are still required, especially actual adapter sample rates, acoustic counter behavior, feedback routing and high-rate pulse-height captures.
- The conformance tests use synthetic PCM and virtual time; they are not a substitute for testing a physical audio adapter or counter.

## Needs on-device verification

- Example Phone with the Google USB-C to 3.5 mm adapter:
  - is the mic input present;
  - `getSampleRates()`;
  - `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`;
  - the actual capture rate (does a 96 or 192 kHz request get resampled from 48 kHz? Compare `requested_rate` and `actual_rate` in diagnostics, and look at a pulse's rise time in the scope);
  - the input clip level in mVpp;
  - mic bias behaviour with a 1 kΩ + capacitor load.
- Overrun detection via `getTimestamp` with the screen off; check that the FGS keeps capture running on GrapheneOS.
- `isClientSilenced` and the zeros when toggling the mic in quick settings: no readings, and the no-data warning appears.
- Unplugging the adapter mid-session gives `Lost`/`Detached`, not a silent fallback to the built-in mic. Replugging the same adapter reconnects the saved target even when Android assigns a new numeric device id; plugging in a different adapter does not satisfy that target.
- Acoustic mode next to real counters (MightyOhm piezo, GMC speaker, others) in a quiet room and an office:
  - the **tonality** of each counter's click (NOT_A_CLICK rejects in diagnostics);
  - false CPM with speech;
  - the count against the counter's display.
- The feedback guard with ticks on the phone speaker (route latency differs per device); TRRS crosstalk with wired earphones on the same adapter.
- PHA with a GS-PRO or another sound-card front end on a USB audio interface at 96/192 kHz: Cs-137 + K-40 positions and FWHM.

## Sources

| Fact | Source | Licence |
|---|---|---|
| MightyOhm PULSE header (100 µs active high), SBM-20, scale factor 0.0057 µSv/h/CPM, piezo 3.125 kHz × 10 ms | mightyohm.com usage instructions; firmware geiger.c (Jeff Keyzer, mirrored at github.com/olincollege/olin-eclipse-ballooning) | site: unspecified; firmware GPLv3 (facts only) |
| iPhone mic ≈ 40 mVpp clip, RC divider, Geiger Bot | mightyohm.com/blog/2012/03/how-to-use-geiger-bot-with-the-mightyohm-geiger-counter | blog |
| GMC-300E Plus 3.5 mm analog data output, 0–1 V | GQ GMC-300E Plus user guide rev 2.13 | vendor doc |
| SBM-20 dead time ≥ 190 µs | pocketmagic.net/?p=4761 (datasheet transcription) | blog |
| LND 7317 dead time ≥ 40 µs | lndinc.com/products/geiger-mueller-tubes/7317 | vendor |
| 334 CPM/µSv/h (LND 7317) | Safecast bGeigieNanoKit `NanoConfig.h` | no licence detected (fact only) |
| SBM-20 175.43 / J305 153.8 / SI-29BG 122 CPM per µSv/h, ranges | sites.google.com/site/diygeigercounter (gm-tubes-supported); ESPGeiger docs (GPL-3, facts); radmon.org forum | various (facts only) |
| Sound-card MCA pulses ≈ 100 µs, 192 kHz preferred, ≈ 7 % FWHM | theremino.com gamma spectrometry pages (GPLv3 software, docs); gammaspectacular.com GS-PRO-V5 | facts only |
| Impulse/ImpulseQt: window peak detection, shape "distortion" rejection, 1–5 point calibration | github.com/ssesselmann/impulse (GPL-3), ImpulseQt (MIT) | read for facts, no code copied |
| Geiger Bot: RMS + threshold + delay window, echo filter caps 600 CPM | sites.google.com/site/geigerbot/docs | facts only |
| CDD 5.4.1, 5.4.2, 5.11, 7.8.2.1; headset spec | source.android.com (Android 16 CDD; plug headset spec) | Apache-2.0 / CC-BY docs |
| FGS type `microphone`, while-in-use start restriction | developer.android.com FGS service types and background-start restrictions; Android 15 and 17 behaviour changes | CC-BY docs |
| Mic toggle → silent audio | developer.android.com/training/permissions/explaining-access | CC-BY docs |
| Dead-time models | G. F. Knoll, *Radiation Detection and Measurement*, ch. 4 | textbook |
| Biquad coefficients | R. Bristow-Johnson, *Audio EQ Cookbook* | public |

No GPL code was copied. GPL projects were read for facts only, and all code here is original (Apache-2.0).
