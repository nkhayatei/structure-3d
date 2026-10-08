# Experimental OpenMVS Android backend

This opt-in backend reconstructs saved static-object photos entirely on Android.
In 0.2.1 it also supplies the default ARM64 object-capture surface and normal
saved-object rebuild, with a 640 px working depth budget. Explicit comparisons
preserve a capture's selected model. Results are saved in
`files/<scan>/openmvs-<timestamp>/`.

Performance remains experimental. See [OPENMVS-PERFORMANCE.md](OPENMVS-PERFORMANCE.md)
for the measured latency, the Android OpenMP build correction, and the distinction
between a successful runtime check and a verified end-to-end speed-up.
The alternative phone workflow and measured texture bottleneck are described in
[MOBILE-RECONSTRUCTION.md](MOBILE-RECONSTRUCTION.md).

## Pipeline

1. Read original JPEGs, image intrinsics and metric AR camera poses on the phone.
2. Match photo features and apply the existing bounded pose refinement.
3. Serialize a real OpenMVS MVSI scene with camera coordinates, tracks and the
   selected object volume in AR-world metres.
4. Estimate and fuse multi-view depth with a two-thread CPU budget.
5. Reconstruct a surface, optionally refine it, choose photo views and construct
   UV texture atlases. Depth gap interpolation is disabled in the prototype.
6. Save a textured GLB plus geometry, dense points, per-face UV coordinates,
   PNG atlases and diagnostic reports. Preview uses the actual photo atlas with
   perspective-correct UV interpolation; it does not substitute vertex colours.

The standalone preview preserves mesh topology so its UV mapping remains valid.
The existing Flutter cleanup/optimisation pipeline is deliberately not run on
the textured result. A neutral geometry copy is available for comparing surface
shape without photo texture hiding defects.

## Reproducible build

Pinned upstream commits are in `tools/openmvs/sources.json`. The prototype uses
OpenMVS **2.3.0**, rather than an unpinned develop checkout. Dependencies and
generated libraries live under ignored build directories. On the Windows build
host, with Android SDK/NDK and Flutter already installed:

```powershell
C:/flutter/bin/flutter.bat build apk --profile --target-platform android-arm64
./tools/build_openmvs_android.ps1
C:/flutter/bin/flutter.bat build apk --profile --target-platform android-arm64
```

The first APK build generates the OpenCV prefab package configuration. The
native script then builds `libstructura_openmvs.so` and copies it, together with
upstream notices, into Android packaging directories. The final APK includes it.
The dependency list was checked against the upstream
[Building guide](https://github.com/cdcseacave/openMVS/wiki/Building) on 2026-10-06:
Eigen, OpenCV, CGAL and Boost are required. Ceres is needed for the newer native
SfM module, which is not used by this 2.3.0 prototype. The build additionally
uses vcglib and JPEG/PNG support for the pinned library implementation. A checked
vcpkg overlay selects CGAL's officially supported Boost.Multiprecision exact
number backend, avoiding GMP/MPFR and the failed Windows MSYS build toolchain.
This retains exact predicates rather than replacing them with floating-point
approximations; performance still needs phone measurement. See the
[CGAL dependency manual](https://doc.cgal.org/latest/Manual/thirdparty.html).
The verified build uses OpenCV 4.12.0 (the application's Android prefab),
Eigen 5.0.1, Boost 1.92.0, CGAL 6.2.1, libjpeg-turbo 3.2.0 and libpng 1.6.58,
with Android NDK 28.2.13676358 and CMake 3.22.1. These libraries are compiled
for Android ARM64; installing desktop Windows binaries is insufficient.
Only arm64 Android is implemented here. Bounded OpenMP is included. CUDA, the desktop viewer, Python,
SIFTGPU and iOS/Metal are not included. `patch_android.py` records checked
compatibility changes applied to the pinned build checkout.
These include ARM64 pointer-width detection, Bionic type/console compatibility,
recoverable Boost exception handling and self-contained PNG image URIs in GLB.
Module quote-include paths avoid shadowing Android's system `strings.h`.

OpenMVS is **AGPL-3.0**, including upstream additional notice requirements;
bundling it does not make it MIT software. The APK contains the upstream licence
and copyright notices. Public distribution requires corresponding source and
compliance with the licences of OpenMVS and its dependencies.

## Phone verification

`OpenMvsReplayTest` prepares and reconstructs a saved capture on the actual phone.
It verifies the MVSI header, a textured GLB with UV attributes, a nonempty mesh,
and hashes of original models and the selection pointer. Use an explicit capture
ID and its original volume size. Example:

```powershell
adb shell am instrument -w -r -e class com.scan3d.structura.OpenMvsReplayTest#reconstructSavedPhotosOnDevice -e scan scan_20261006_013611 -e size 0.3 -e resolution 960 -e refine true com.scan3d.structura.test/androidx.test.runner.AndroidJUnitRunner
```

`tools/pull_photo_replay.py <scan> --openmvs` copies only a completed result for
local viewing and analysis. It does not reconstruct on the desktop. The app's
saved-photo rebuild screen has separate experimental rebuild and saved-result
preview buttons when the native library is available.

## Interpretation

Actual image coverage, sharpness, target motion and calibration still constrain
the result. A pleasing texture is not evidence of geometrical accuracy. The `nn`
capture has incomplete angular coverage and cannot establish a complete 360°
surface. Head mode is excluded from this experiment until cap tracking and
motion compensation are validated. No clinical accuracy has been established.

Global verified sparse tracks are retained for selecting overlapping views;
at least 40 tracks must separately support the selected target volume. Surface
fusion remains cropped to that volume. The absolute view-score floor is disabled
because that heuristic scales with sparse track density; native relative scores,
angle/area filters, photometric depth estimation and consistency across at least
two views are retained. `view_selection.json` records the pairing diagnostics.
On the 53-photo `nn` input, best overlap scores were 0.00625–1.43974, all below
the desktop default floor of 2.0, which rejected every pair before estimation.

`photo_report.json` records engine elapsed time (excluding input preparation),
image budget and the **whole process** peak resident memory, not an isolated
OpenMVS allocation count. Build and phone test results must be recorded before
this backend is described as verified or as improving reconstruction quality.
The next build also records `denseSeconds`, `meshSeconds`, `refineSeconds` and
`textureSeconds` for profiling; geometry saving is included in its preceding
stage. The rebuild screen shows elapsed minutes/seconds while reconstruction
runs. This is elapsed time, not a completion estimate or a percentage.

## Verification record (2026-10-06)

- Flutter analysis of the integration/model/texture files: no issues.
- Texture rasterizer and mesh tests: 23 passed, including UV orientation,
  perspective-correct sampling and near-plane clipping.
- Native ARM64 engine: all 51 CMake/Ninja build steps passed. A compile-time
  assertion verifies that CGAL uses its exact Boost backend.
- Final Android profile APK and instrumentation package: built and installed on
  S24 Ultra. The APK contains the 5,774,696-byte stripped OpenMVS library and
  upstream notices. APK SHA-256:
  `9219bc7c98f8620d5d22a1b6ac302fb1ec43ad63416fab2679fcb60ce0a7f0b4`.
  Native ELF load segments have 16 KB alignment; runtime dependencies include
  OpenCV and the Android shared C++ runtime, with no GMP or desktop DLLs.
- On S24 Ultra, `prepareCalibratedInputOnDevice` passed in 8.141 seconds: 53 nn
  photos, 164 cropped multi-view tracks, 0.3 m selection, the same capture-aim
  centre as the original reconstruction. All five original model/pointer hashes
  were unchanged after preparation.
- The input adapter now retains all 404 global tracks, with 164 independently
  verified inside the target volume. Two initial full-engine tests failed before
  estimation because all view scores were below the absolute default floor.
  With relative pairing retained and the absolute floor disabled, actual
  960 x 540 depth estimation runs on S24 Ultra. This is not yet evidence of
  improved final geometry or texture quality.
- Full `nn` geometry/texture pipeline completed entirely on S24 Ultra:
  1,496,974 dense points, 105,807 vertices, 210,710 triangles and four 2048-pixel
  atlases. Engine time 1,631 seconds; total preparation/engine time 1,639.125
  seconds. Whole-process peak RSS was 1,412,580 KiB (about 1.35 GiB).
- The first artifact assertion exposed an 8-bit atlas count accidentally streamed
  as a character. Its numerical cast is fixed. A second integration defect was
  found: OpenMVS releases the input cloud during meshing, so STM/STC output must
  persist the cloud **before** `ReconstructMesh`. This order is fixed and the
  report retains the actual dense count. The first result's metadata was
  normalized against its UV header; its cloud was restored from its preserved
  phone `dense.ply`, entirely on the phone, without rerunning reconstruction.
- Completed-result validation passed on S24 Ultra in 0.722 seconds. It checks
  GLB embedding/UV attributes, atlas count and PNG signatures, mesh/UV face count,
  and nonempty cloud/report count. The recovery test also verifies that its
  mesh and GLB bytes were not changed. All five original `nn` model/selection
  hashes remain identical to the pre-test values.
- Desktop inspection rendered only already phone-computed geometry. Actual
  texture/topology preview passed; its 480 x 720 raster took 198 ms on this PC,
  **not a phone performance measurement**. Textured solid/height previews allow
  up to 500,000 faces in the background rasterizer; wire/legacy modes retain
  their previous 200,000-face limit. This prevents the 210,710-face photo mesh
  from silently switching to points.
- Visual review: skin photo detail is clearer, but background bedding and grey
  unsupported texture patches remain. It is not a complete acceptable foot
  model. Boundary edges dropped from 13,085 in the prior selected model to 268,
  but graph-cut connectivity is not evidence of accurate unseen surfaces.
- The corrected engine completed `tt` (68 printed-box photos) entirely on the
  phone: 1,339,046 retained dense points, 132,285 vertices, 263,530 triangles,
  and 29 source atlases at 2048 pixels. Engine time 1,381.51 seconds; total time
  1,401.473 seconds (23 minutes 21 seconds). Whole-process peak RSS was
  2,558,312 KiB. Native phase timestamps show 728.943 seconds for depth/fusion/
  cloud saving, 41.707 seconds for meshing, 410.658 seconds for refinement/
  mesh saving, and 200.180 seconds for texture/export. This CPU prototype is
  too slow for routine use and has not been optimized.
  During texturing, `dumpsys thermalservice` reported global thermal status 3
  (Android `THERMAL_STATUS_SEVERE`), and `dumpsys meminfo` reported 1,304,499 KiB
  PSS / 1,432,888 KiB RSS. Severe thermal throttling is an additional observed
  constraint; these snapshots do not isolate its contribution to elapsed time.
- The `tt` output exposed two preview/verification integration limits: the
  former 16-atlas cap rejected 29 atlases, and reading the entire 254,541,300-byte
  GLB exhausted the instrumentation managed heap. The preview now plans decoded
  atlas dimensions before decoding, permits up to 128 atlases, and keeps RGBA
  within 32 MiB. For `tt`, preview atlases are 512 pixels; the source PNGs/GLB
  remain 2048 pixels and unchanged. Pixel-centre UV scaling preserves alignment.
  A 17-atlas regression test verifies budget, UVs and unmodified source files.
  Ten atlas/rasterizer tests passed, and analysis of the changed files is clean.
- Streaming GLB verification passed on S24 Ultra in 3.228 seconds without
  reconstructing the scene. All four `tt` original model hashes match the
  snapshot taken during processing; the selection pointer is absent in both.
  Production-viewer rendering of phone-computed `tt` passed locally. Visual
  inspection **failed the quality goal**: large unsupported grey triangles,
  background surfaces and only a partial recognisable box remain. These are
  geometry defects, not just preview-resolution defects. This result does not
  establish acceptable static-object or head-scanning quality.
- The first on-phone preview attempt ended with Android `LOW_MEMORY` at
  23:07:28 (lmkd reported about 7.5 GB RSS at termination). The exact allocation
  stage was not instrumented, so this is not proof that atlas decoding alone
  caused it. The preview budget was reduced from 128 to 32 MiB, its RGBA copy
  removed, and decode progress logging added. Ten regression/rasterizer tests
  pass, but a successful real-phone preview is still required.
- The installed profile APK SHA-256 is now
  `101ceb58761d99deb82d8a670053757a819668a0cf36fcd83a34430f0ec1269f`.
  It includes elapsed-time UI and native per-stage timing fields. The native
  stripped library is 5,775,096 bytes. The earlier 128-MiB preview APK is
  superseded. A user-started `bbb` reconstruction is currently running
  (`openmvs-1791317541362`, 79 photos, 12,722 global / 9,424 target tracks,
  0.25-metre selection); do not interrupt it to install another APK.
