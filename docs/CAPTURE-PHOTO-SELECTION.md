# Streaming photo selection on Android

Policy `capture-quality-v2` applies to the posed-photo object and marked-head
capture logger. It evaluates detached camera luminance on the existing RGB
worker before committing photos. The GL thread does not encode JPEGs or run
the quality calculation. A single object candidate may be in flight, preventing
slot decisions against an uncommitted previous candidate.

## Retention rules

- Preserve the existing pose/time gate, plus an occasional stationary probe
  for a sharper replacement after settling. Evaluate candidates at most every
  250 ms while moving and every 1.5 seconds when stationary.
- Measure central luminance/contrast and gradient/Laplacian evidence using
  fixed-size samples and 4x4 block averages. Reject nearly uniform clipped
  black/white images; a dark/white center with useful edges elsewhere survives.
- Softness alone never rejects a unique direction: smooth objects can produce
  the same metric as blur. It is a diagnostic and helps identify redundant
  lower-quality views. This is not an exhaustive bad-photo detector.
- Compare against every retained view from the first photo, not just when the
  160-photo capacity fills. A repeat requires both a near camera pose (at most
  8 mm translation / 3 degrees forward-direction difference) and strongly
  similar full-field luminance evidence. The full field preserves changes at
  the image edges; pose alone is insufficient.
- A substantially sharper repeated view can replace a non-seed photo. Protect
  the first eight matching seeds; append their improvements while capacity
  permits. At capacity, keep the existing angular/positional diversity policy.
- Version 2 also rejects a severely soft near-repeat within 20 mm / 4 degrees
  when its full-field appearance matches an already retained, sharper acceptable
  image. A changed appearance or a unique viewing direction still survives.
- In head mode, detect markers on an in-memory JPEG before deduplication. New
  marker IDs, or a detector failure, bypass visual deduplication while capacity
  permits. Accepted photos reuse this JPEG. No cap/clinical validation is claimed.
- Reject candidates before writing their image/pose. Count saved photos and
  update the last-saved pose only after the JPEG and pose write succeed. Preserve
  one posed image per final slot and consolidate replacement poses at finish.

Every new object's `manifest.json` records candidate, retained, exposure-rejected,
soft/redundant/capacity-rejected and replaced counts under `photoSelection`.
Per-photo trajectory entries include luminance, contrast, sharpness and suspected
softness. These are capture diagnostics, not reconstruction confidence or physical
measurement accuracy. The environment depth-fusion path is unaffected. iOS's
separate ARKit color-sampler path has not received or validated this Android
photo-logger policy.

## Verification and limits

`tools/run_capture_primitives_test.ps1` passed padded/pixel-strided luminance,
blank exposure, low-texture preservation, twenty repeated 32-view orbits,
changed central/edge evidence, a white image with an edge marker, preservation
of a unique soft view, sharper replacements and seed protection, alongside the
existing capture regressions.

`PhotoFrameSelectionTest` passed on S24 Ultra: 1,200 synthetic candidates retained
all 32 different directions and rejected 1,168 exact revisits. This simulates
candidate decisions; it is not five minutes of real camera use, camera FPS,
physical accuracy, or a measured end-to-end reconstruction speedup. A new real
scan is required to evaluate input quality, actual selection ratio and output.

Previous version 1 installed profile artifact: `build/app/outputs/flutter-apk/structura-capture-quality.apk`.
SHA-256: `22d682d81893d315191c6acb6605b6688cadcf53bc31d55210ce3590cebc9a9a`.
Build and device-test logs: `build/capture-quality-*-build.log` and
`build/capture-quality-phone-test.log`.
