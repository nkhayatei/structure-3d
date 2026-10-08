# Lightweight photo-texture path (updated 2026-10-08)

**Correction in 0.2.1+3:** the default object route is full OpenMVS at a 640 px
depth working resolution. The lightweight route below remains an explicitly
experimental option, following the failed bx1 surface-quality review. The normal
saved-object rebuild also selects full OpenMVS; the details option uses 960 px.
See [the on-phone comparisons and limits](S23-BX1-REGRESSION-20261008.md).

The saved-photo screen now offers **بازسازی سبک با بافت عکس** for static objects,
alongside **بازسازی کامل OpenMVS (سنگین)**. All processing remains on Android.
This is a lighter reconstruction workflow, not a claim of validated scan quality.

As of 0.2.0+2, finishing a new static-object capture automatically uses this
lightweight textured workflow when the ARM64 OpenMVS backend is available.
Reopening that saved model retains its photo texture. Automatic/manual cleanup
preserves textured topology; the normal viewer's GLB export copies the original
full-resolution native GLB. Other export formats are labeled as geometry without
photo texture. Head and environment processing routes are unchanged.

## Why the previous workflow is slow

The measured `tt` full run spent 733.324 seconds in depth/fusion, 443.831 in
refinement, 50.497 in meshing and 183.954 in texture/export. Refinement expanded
the selected 30 cm geometry to over one metre. A separate recovery exposed
another bottleneck: assigning texture views took 554.380 seconds; atlas
generation itself took only 14.648 seconds. The CPU workflow was estimating
depth for many images, then running iterative geometry and texture optimization.

## Changes

- The lightweight path uses the existing on-device calibrated stereo, foreground
  rejection and measured surface extraction. It skips OpenMVS depth/fusion,
  graph-cut meshing and iterative mesh refinement. It uses actual photo atlases
  and UVs, rather than substituting coloured points for texture.
- Calibration and feature matching run once. The native photo engine exports
  the camera poses used to build that same geometry for subsequent texturing.
  Photo resolution, original captures and the selected primary model are retained.
- The shared OpenMVS texture optimizer now evaluates its Potts messages using
  source potentials once per edge rather than once per pair of candidate labels.
  Visibility/outlier selection, smoothness objective, convergence, source photos
  and seam leveling remain in place. Label sets beyond the mobile limit of 160
  retain the generic implementation. The checked patch applies to pinned upstream
  [LBP.h](https://github.com/cdcseacave/openMVS/blob/ce03889e2055a3d6cbcae9dd5a93b5eeea94b909/libs/Math/LBP.h)
  and [SceneTexture.cpp](https://github.com/cdcseacave/openMVS/blob/ce03889e2055a3d6cbcae9dd5a93b5eeea94b909/libs/MVS/SceneTexture.cpp).
- Full OpenMVS mesh refinement is now off by default. Explicit developer calls
  can still request it, with the existing deformation guard.
- A SHA-256 fingerprint includes original JPEG bytes, calibration, trajectory,
  selection size, planar-surface setting, resolution and workflow version. Only complete lightweight
  results with matching fingerprints and texture files are reused. Changing
  photos with unchanged file size/timestamp must invalidate the cache.
- Geometry is checkpointed before texturing. A failed attempt records `failed`
  and its error; the saved-result button can open retained geometry without UVs.
  The viewer labels unfinished texture and disables textured GLB sharing.
- The input fingerprint is persisted before extraction. If matching geometry
  completed but texturing failed, a new attempt copies that geometry/calibration
  to an independent output and resumes texturing. The failed attempt is retained.
- Photo SGM keeps all 96 hypotheses/four paths. Production now directly fills
  and consumes the pixel-major volume, removing both transposes and the third
  cost-volume allocation. The old depth-major wrapper remains for regression
  verification. Sixty random/flat/tiny fixtures and a 640x480x96 case were
  bitwise identical to the scalar reference. See ENGINE-REVISION-20261008.md
  for the separate aggregation and complete-reconstruction host measurements.
- Reconstruction errors appear at the top and are scrolled into view.

## Verification and limits

### Retrieved `bbb` failure

After reconnecting the S24 Ultra, Android's crash buffer identified the failure
at 2026-10-07 03:20:43: SIGSEGV/null pointer in `MVS::Mesh::SaveOBJ`, after
2,130 seconds of worker uptime. This was a native exporter crash, not a reported
low-memory kill. The run had 235,329 faces and generated one atlas. Upstream
`TextureMesh` deliberately releases `faceTexindices` when there is only one
atlas, whereas this pinned version of `SaveOBJ` unconditionally indexed it.

The checked upstream patch now handles implicit atlas zero. The adapter also
materializes that mapping before export, rejects incomplete/out-of-range atlas
and UV maps, and closes the preview UV file before entering other exporters.
An Android regression fixture exercises actual OBJ/GLB writers with both one
and two atlases, and checks invalid atlas rejection. The crash evidence is in
`build/bbb-native-crash.log`. This regression and cache tests passed on the phone.

The first lightweight device attempt produced geometry in approximately eight
minutes, then aborted in OpenMVS global seam leveling: an incident face patch
was missing from a vertex/patch correction map. A symbolized crash identifies
`GlobalSeamLeveling` and `unordered_map::at`; see `build/bbb-mobile-native-crash.log`.
The checked patch now includes all incident vertex/patch pairs and their shared
adjacency constraints, including fans meeting only at a vertex. This fixes the
missing map rather than replacing its correction with an arbitrary value.
The saved geometry can be retested without repeating depth extraction.

The actual upstream LBP generic and optimized implementations produced identical
labels/energies on 100 integer-cost graphs over eight iterations. Floating costs,
undefined label zero, sparse unordered candidate sets, and labels 160/161/200
were also exercised. A host microbenchmark on 4,000 nodes/64 labels/three passes
measured 0.343195 seconds versus 0.0115066 seconds (approximately 30x).
**This is not an Android or end-to-end speed measurement.**

The actual mobile mesh reader passed position/topology preservation and malformed
input tests. Thirteen Dart raster/texture tests passed; targeted Dart analysis is
clean. Android device tests for cache invalidation, original-file preservation and
the complete lightweight workflow are provided in `MobileReconstructionTest`.
The S24 Ultra reconnected. Three native exporter/SGM/cache regression tests passed.
On the phone, a 640x480x96 SGM fixture produced identical costs, measuring
2.261188 seconds before versus 0.610286 after (about 3.7x for aggregation only).
The ARM64 profile APK and Android instrumentation package build successfully.

No scan was deleted or reconstructed on the desktop. The on-phone `bbb` geometry
recovery passed, including original-file hashes and complete-output reuse:
`openmvs-1791335595960` contains 47,178 vertices, 71,857 triangles, one embedded
photo atlas and a valid GLB. Texture/export took 8.024 seconds; the complete
resume operation took 8.187 seconds. Reopening identical output took 0.068
seconds. **These are resume/reuse timings, not a fresh scan reconstruction.**
Its original extraction took 486.608 seconds before the SGM optimization.

Local validation checked exact mesh/UV lengths, finite/in-range indices, all
coordinates inside the 25 cm selection, and embedded GLB photo images. The
production renderer opened the phone-produced output. The ashtray is recognisable
but table fragments and holes remain. Neither successful export nor sharper UV
texture establishes complete or accurate geometry.

### Fresh optimized phone run

`openmvs-1791335617234` reconstructed all 79 `bbb` photographs from scratch with
the 25 cm selection and planar completion disabled. Extraction/preparation took
311.070 seconds, texture/export 8.192 seconds, total 319.409 seconds (5 min 19 s).
It produced 199,701 sampled points, 40,009 vertices, 69,841 triangles and one
embedded photo atlas; peak worker RSS was 976,204 KiB. The reconstruction/cache
test passed in 319.892 seconds and reuse took 0.109 seconds. Original saved
model/pointer hashes remained unchanged. The separate on-phone GLB/UV/cloud
validation test also passed. This is a fresh-run timing, not a resume timing.

The earlier 486.608-second extraction used planar completion; the newer run
disables it for this hollow object. They are not an isolated end-to-end SGM
comparison. The direct 640x480x96 phone fixture above isolates aggregation.
These results do not establish sub-minute processing or guaranteed scan quality.

The production viewer rendered the new phone-computed mesh locally, and the
phone UI showed `bbb` with 69,841 triangles. The export is intact, but holes and
background table fragments remain, with approximately 108 degrees of largest
camera-bearing gap. Additional geometry/coverage work is still required.
The multi-mode phone smoke test stopped without tapping after the UI changed
to another scan; it is **not** counted as passed. No post-fix crash was present
in the crash buffer from 04:13:35 onward; the subsequently open viewer had
634,728 KiB RSS. This is limited observation, not a universal stability claim.

Logs: `build/mobile-profile-build.log`, `build/mobile-analyze.log`,
`build/mobile-dart-tests.log`, `build/mobile-android-test-build.log`.

Built and installed APK: `build/app/outputs/flutter-apk/structura-mobile-preview.apk`
(188,724,791 bytes). SHA-256:
`f54f2fd861df965a9652cc282a3605c70cf5b1fefd370d4e7f32a7ceb7b68564`.
Its packaged ARM64 OpenMVS library was byte-compared with the freshly compiled
and stripped native adapter. Phone regressions and recovery use this APK.

Device evidence: `build/mobile-phone-regressions.log`,
`build/bbb-mobile-resume-test.log`, `build/bbb-mobile-model-validation.log`,
`build/bbb-mobile-local-render.log`. The first failed lightweight run is retained
in `build/bbb-mobile-phone-test.log`; it is not counted as a passing test.
Fresh-run evidence: `build/bbb-mobile-fresh-test.log`,
`build/bbb-mobile-glb-phone-test.log`, `build/bbb-mobile-fresh-validation.log`,
`build/bbb-mobile-fresh-render.log`. The installed phone APK SHA-256 was checked
against the saved APK and matched the hash above.
