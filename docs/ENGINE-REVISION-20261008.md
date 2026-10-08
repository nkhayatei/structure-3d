# Engine revision 0.2.0+2 — local validation, 2026-10-08

Historical record: this APK was subsequently installed on an S23 Ultra. The real
`bx1` capture exposed unacceptable surface fragmentation. Its automatic lightweight
geometry choice is superseded by 0.2.1; see
[the bx1 regression investigation](S23-BX1-REGRESSION-20261008.md).

## Delivered changes

- A new ARM64 static-object capture finishes with the existing mobile stereo
  geometry + OpenMVS photo-texture workflow by default when that backend loads.
  It skips full OpenMVS dense reconstruction, graph-cut meshing and refinement.
  Head and environment routes remain separate. All runtime processing stays on
  the phone; the desktop tools below are development tests only.
- Finish/reopen now attaches the native UV map and photo atlases. Cleanup does
  not weld/decimate textured topology. The viewer's GLB export copies the original
  full-resolution native file, rather than re-exporting a neutral vertex-colored
  mesh. Non-GLB choices explicitly say that they export geometry without texture.
- Stage labels and real completed/total image counts are exposed during mobile
  geometry; texture generation remains indeterminate because no measured total
  is available. No fabricated whole-workflow percentage or completion time.
- Production SGM fills and consumes pixel-major costs directly, with identical
  96-depth/four-path arithmetic. Two volume allocations replace three; no image
  resolution reduction, threshold relaxation or synthetic hole filling.
- Photo-selection policy v2 rejects a severely soft near-repeat only when its
  pose and full-field appearance match an acceptable sharper retained view.
  Unique directions and changed appearance are preserved. Rejected new frames
  are not written; existing saved captures are not deleted.
- Mobile geometry's coverage/clipping diagnostics survive texturing. Directional
  coverage no longer treats a flat floor as evidence of a missing vertical half;
  non-finite samples are ignored.
- Obsolete mock capability handling, a truncated-export test reader and the
  unused Flutter counter test were repaired. Real app startup now has a smoke test.

## Measurements and checks

These are host measurements, not S24 Ultra timings or clinical accuracy.

| Check | Result |
| --- | --- |
| Flutter suite with native/photo fixtures enabled | 108 passed, zero skipped/failures |
| SGM | Bitwise equality on 60 random/flat/degenerate cases plus 640x480x96 |
| Same-run SGM wrapper vs direct path | 0.248464 s → 0.206638 s (about 17% for aggregation only) |
| Production volume storage at 640x480x96 | 353,894,400 → 235,929,600 bytes (33% less for these volumes only) |
| Complete production replay, same synthetic input/settings | 25.5762 s → 24.8505 s (2.84%, single sequential comparison) |
| Replay output | Mesh and cloud SHA-256 identical; 13,800 vertices, 27,004 faces |
| Native geometry | Known depth, revisits, zero-baseline rejection, support/reflection rejection, occlusion, marker IDs/rotations passed |
| Native environment mesher | 9,210 vertices, 18,256 valid nondegenerate faces |
| Texture integration | Finish/reopen/cleanup preserve texture and topology; GLB copy is byte-identical; missing GLB and mismatched UV fail explicitly |
| Real stored model display | Existing textured bbb and nn rendered through production viewer; valid output, no crash |
| Dart analysis | No errors or warnings; existing style-level infos remain, checked with `--no-fatal-infos` |

The nine-view RGB fixture is an ideal, stationary, printed box viewed from one
side, not a 360-degree real scan. Its complete reconstruction calls the actual
production photo engine. Existing local real captures have only selected reference
photos; no complete new real-camera reconstruction or phone texture run was done
in this revision. Rendering an existing model does not reconstruct its missing
surface. The old nn model still shows holes, and old bbb has rough boundaries.

The distance-guidance v5 change from the earlier revision still requires a real
20–30 cm camera test. This revision neither verifies nor claims to fix that
physical measurement. Head/cap and infant clinical accuracy remain unvalidated.

## Reproduce locally

Development prerequisites: Windows x64 C++ build tools/SDK, Clang, Python with
NumPy/Pillow, and official OpenCV 4.12.0 Windows development files. The test
OpenCV release is separate from the Android Maven dependency; it is not shipped
as a desktop processing service.

Official archive SHA-256:
`b753b14d880b9bc8d89d6acd3b665c040baec0211078435432fcae117db707af`.
[Official OpenCV 4.12.0 release](https://github.com/opencv/opencv/releases/tag/4.12.0).

```powershell
./tools/engine_validation/run_native_tests.ps1 -Python '<python-with-numpy-and-pillow>'
python tools/engine_validation/compare_replays.py build/engine-revision/box-before build/engine-revision/box-after --output build/engine-revision/replay-comparison.json
$env:STRUCTURA_NATIVE_FIXTURE = "$pwd/build/engine-revision/native-box.stm1"
$env:STRUCTURA_PHOTO_FIXTURE = "$pwd/build/engine-revision/box-after/photo_mesh.stm1"
flutter test --reporter expanded
flutter analyze --no-fatal-infos
./tools/run_capture_primitives_test.ps1
flutter build apk --profile --target-platform android-arm64
```

The before/after comparison uses the preserved pre-edit source snapshot in the
ignored `build/engine-revision/baseline` directory, not Git HEAD (which does not
represent the user's starting uncommitted engine). The repeatable native script
creates a new timestamped replay and does not overwrite old reconstruction results.

Logs are in `build/engine-revision/`: `native-suite.log`, `sgm-direct.log`,
`photo-geometry-test.log`, `native-mesher-test.log`, `replay-comparison.json`,
`flutter-tests-with-fixtures.log`, `texture-export-test.log`, `saved-viewer-tests.log`,
`analyze.log`, and `apk-build.log`.

## Next phone validation

Install this APK, make a new static-object scan with adequate even light, move
slowly around all visible sides at a steady distance, and keep the object fixed.
Normal Finish should now show geometry progress then photo texture preparation.
Check the final surface, orbit to look for holes/stretched edges, reopen the saved
model and export GLB to confirm the texture persists. Record actual capture count
and processing duration; the host tests cannot supply a phone completion estimate.

## Artifact

APK: build/app/outputs/flutter-apk/structura-0.2.0-engine-20261008.apk

Package: com.scan3d.structura; versionName 0.2.0; versionCode 2.
SHA-256: 526da65f816b8d8dd8c8ff0144645dc3cd6057b364ec6480fbd295e8d042eb43.
APK signature verified. Subsequently installed on S23 Ultra; actual bx1 surface
quality failed visual review. The original local tests did not establish phone scan quality.

