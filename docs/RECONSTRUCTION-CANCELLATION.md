# Reconstruction cancellation

Implemented on 2026-10-07. The Persian **انصراف از بازسازی** button is available
while rebuilding saved photos (including the experimental OpenMVS backend) and
while processing a newly finished capture. It disables itself during cancellation
and returns the user to usable controls without closing the application.

## Android execution and data preservation

Native photo, head and environment reconstruction execute in the private, bound
`:reconstruction` service process. Cancellation terminates only that process;
the main application remains alive. This also stops native OpenMVS computation,
rather than merely hiding its progress indicator. A subsequent reconstruction
can start in a fresh worker. Worker death is reported as an error, rather than
leaving the UI indefinitely busy.

Each attempt writes into a new child directory. Cancellation marks that attempt
as cancelled after worker death. Captured photos and previously selected model
files are retained. Partial output from the cancelled attempt is not selected
as a completed model. Reconstruction selection is committed after successful
native completion and an active-job check.

Dart mesh cleanup uses an owned isolate, terminated when its cancellation token
is triggered. Texture loading checks cancellation between asynchronous steps.
An image decode already in progress completes before its decoded resource is
released; it is not forcibly interrupted.

iOS currently reports no native cancellable worker for `cancelReconstruction`.
Dart cleanup cancellation is shared, but native iOS cancellation is not verified
or claimed as implemented by this Android service change.

## Verification

- Flutter analysis: no issues in the seven changed cancellation-related files.
- Dart tests: 18 passed, including cancelling active CPU work, cancelling during
  isolate startup, starting a subsequent job, texture and mesh regressions.
- Android profile APK and instrumentation package built successfully.
- S24 Ultra instrumentation: three tests passed in 28.795 seconds. Actual
  OpenMVS depth work stopped in 58.2 ms; a subsequent attempt stopped during
  preparation in 28.7 ms. Main-process PID remained alive and original model,
  selection-pointer and reference-photo hashes were unchanged. Tests also cover
  cancellation before binding and two consecutive environment worker jobs.
- Logs: `build/cancel-reconstruction-phone-tests.log`,
  `build/cancel-reconstruction-dart-tests.log`, and
  `build/cancel-reconstruction-final-analyze.log`.
- Final profile APK SHA-256:
  `ada2fb64494c2ba131080939e4fe6a5aebe4aebb71e1759009a2cb4ce2fbae5e`.
  This build moves the post-capture cancellation button into the centered
  processing overlay. The earlier cancellation-enabled APK is installed;
  installing this final layout revision is deferred while a phone reconstruction
  remains active and the user's interruption choice is pending. The installed
  saved-photo rebuild screen exposes the enabled cancellation button during the
  depth phase; a manual button-click verification remains pending that choice.

This change does not optimize reconstruction speed or establish model quality.
The prior 68-photo `tt` OpenMVS run took 23 minutes 21 seconds on S24 Ultra:
728.943 seconds depth/fusion, 41.707 seconds meshing, 410.658 seconds refinement,
and 200.180 seconds texture/export, plus preparation. Severe thermal status was
observed. See `OPENMVS-ANDROID.md` for the quality limitations of that result.

During development, installing an APK interrupted a then-active retry of `bbb`.
This was acknowledged to the user. Captured photos and older models remain;
another APK must not be installed over an active reconstruction without the
user's instruction to interrupt it.
