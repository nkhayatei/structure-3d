# Capture performance and platform contract

The Android object path now reconstructs posed RGB photos on the phone. It does
not use a server, PC photogrammetry service or COLMAP at runtime. Room capture
continues to use ARCore Raw Depth. Both paths return STM1/STC1 buffers in metres,
with Y up, to the shared Dart cleanup, viewer and exporters.

The application identifier is `com.scan3d.structura` on Android and iOS. Android
Kotlin packages, native JNI exports and device test/tool entry points use the
same namespace. Changing an application ID creates separate Android app storage.
For the connected development phone, both existing captures were copied directly
on-device into the new app; aggregate SHA-256 checksums matched before any replay.
The original app/data were retained during that migration. The owner subsequently
confirmed deletion of the 124-photo capture; it is no longer a comparison fixture.
iOS bundle settings were updated but cannot
be built or verified on this Windows host.
Both Android profile APKs built successfully; the renamed application passed
the same 124-photo native replay on the phone in 64.4 seconds. The focused
Flutter error/deletion tests and Kotlin capture primitives also passed.

## Android object capture

### 2026-10-04 surface revision: actual S24 Ultra comparison

The latest owner's capture, `scan_20261004_231910` / `bix blue`, contains 75
photos. It was replayed on the connected SM-S928B entirely inside the phone's
private app storage, at the same 0.30 m selection with planar completion enabled.
No source photos or models were transferred to the PC in this revision.

| Acquisition/output fact | Retained original | Revised photo alignment + extractor |
|---|---:|---:|
| Views with over 100 checked depth samples | 14 | 23 |
| Sampled consistent depth points | 5,065 | 20,982 |
| Native triangles | 12,911 | 24,936 |
| Connected native components | 15 | 91 |
| Largest component, fraction of triangles | 34.9% | 27.3% |
| Non-manifold native edges | 0 | 0 |
| Native replay time, seconds | 23.46 | 45.07 |

More recovered depth has **not** established better physical accuracy or a
complete connected box. The model remains fragmented. Seventeen consecutive
views have no geometric partners at the selection centre; its estimated distance
from those cameras is 4.5-7.8 cm. The supported camera-bearing gap is 303.5°;
recorded camera bearings alone have a 170.4° gap. These diagnostics must not be
interpreted as an exact percentage of reconstructed surface coverage. The
supported-feature partner fallback did not recover these missing views in this
capture. The final result `phone-replay-1791146282315` is retained as the latest
comparison output, and its original remains available through the rebuild UI.

Thirty-three focused Flutter tests passed (codec, cleanup, drift, surface facts,
rendering, saved rebuild errors/deletion); changed-file analysis has no errors
or warnings, with existing style/deprecation infos. On-device synthetic native
tests cover ideal measured curved depth, outward/closed analytic surfaces,
re-extraction, environment point-depth integration, zero-baseline rejection,
stereo revisits and a visible measured face when a selection centre is near.
The ideal synthetic sphere's 0.073 mm radial RMS is an algorithm fixture result,
**not** real-phone accuracy. Real environment capture, moving heads, neonatal
measurements and iOS hardware have not been validated by these tests.

### Acquisition and processing contract

Start the camera with `start`, wait for `ready`, then call `startRecording` with
`objectSizeMeters` (0.1-1 m; UI default 0.30 m). Keep the object centred in the
first views and choose a volume slightly larger than it. Move the camera around
an object that stays stationary. Rotation in place supplies no stereo baseline.

An ARCore translation-only anchor supplies a persistent, gravity-aligned scan
frame. RGB keyframes are captured independently of Raw Depth availability, at
most four per second, with a 1 cm movement or rotation gate, a two-frame worker
queue and a 160-photo budget. After the budget fills, a more diverse viewpoint
can replace a redundant image; the first eight target-seeding views are retained.
Pose records are committed after their JPEG and compacted/sorted at finish, so
replaced image slots cannot be reconstructed using old camera poses. Capacity
does not stop capture; the UI reports `refiningPhotoCoverage`. Camera Images are detached and closed promptly;
stride-aware YUV packing, JPEG encoding and file writes run on the worker.

Physical camera pixels/intrinsics stay unrotated for geometry. Each new photo
records its display quarter turn from the relative physical/display-oriented
ARCore poses and receives a JPEG EXIF orientation tag. OpenCV explicitly ignores
EXIF orientation for reconstruction. The app supplies an upright preview JPEG;
legacy photos can infer a quarter turn from gravity when sufficiently observable.
Orientation tag repair changes metadata, not the decoded reconstruction pixels.

After recording stops, the local C++/OpenCV engine places the selection from
supported capture viewing rays, estimates bounded photo depth with plane sweep
and four-path SGM, checks agreement across views and fuses a coloured TSDF.
SIFT features triangulate tracks and refine cameras/points within bounded metric
priors, including supported marker-centred captures. A supported marker aim may
retain AR poses when there are too few tracks for optional refinement. For
inconsistent/off-centre aims, selection comes from a supported foreground
feature-depth cluster, not a possibly wrong background Raw Depth pixel. Voxel
resolution is 2-8 mm. Normal/colour/index buffers cross the channel together.
Partners are selected across the entire recording by geometric overlap and
parallax, including revisits. Subpixel inverse-depth estimates need two agreeing
neighbours and a round-trip pixel check. Bilinear integration requires locally
measured support and rejects depth discontinuities. When a selection centre is
too close to support stereo, a cluster of at least eight bounded photo tracks
may supply a visible partner target; this does not change the selection volume
or the depth consistency gates.

The shared surface extractor is observed marching tetrahedra: four observed
corners per tetrahedron, consistent grid-edge vertices, interpolated colours and
area-weighted normals. Unknown space remains open. STM1 bit2 reports extraction
capacity truncation; the viewer preserves and displays this fact. Solid display
interpolates vertex colours/normals in a batched canvas draw and renders both
sides of measured surfaces. Height colouring is labelled as height, not accuracy.
The surface report assesses the displayed mesh in an isolate and includes
components, largest area fraction, open/non-manifold edges and acquisition facts.

The default curved/head setting disables planar completion. Use flat/box only
for supported planar objects. Head capture currently assumes a stationary rigid
target; see [clinical limitations and validation](CLINICAL-VALIDATION.md).

The photo-feature fallback searches every captured view for its target seed,
not just the first eight. A capture whose printed foreground becomes visible
later must not fail at centre selection solely because its initial frames have
no supported foreground tracks. The native regression test covers this case
and still rejects fewer than eight supported tracks. Reports include the chosen
`targetSeedView`. Multi-view surface evidence gates are unchanged.

The 124-frame package `scan_20261004_052237`, named `blue box`, failed both
capture-aim selection and the old first-eight feature seed. Its report retained
1,210 initial tracks and 519 refined tracks, but no supported target-depth
cluster in the first eight views. This motivated the full-view seed search.
The revised APK was installed and the same 124 photos replayed on the S24 Ultra.
The full-view search found ten supported target tracks in view 71 (photo 72),
and reconstruction completed in 64.6 seconds on the phone. The recovered model
`phone-replay-1791134193891` contains 26,057 vertices and 38,021 triangles and was
published as this capture's latest model. Native geometry and plain-error Flutter
tests also passed. No fresh source photos/model were transferred, and none of
this package was deleted. This resolves target selection, not full coverage:
review measured a 112.7-degree camera-bearing gap and 167 mesh components; the
largest component contains only 25.9% of triangles. The selection remains 15 cm.
The bounded 200k-point cloud and planar support set are sampled across **every**
view, rather than being exhausted by dense early frames. All accepted depth
continues to enter the TSDF irrespective of point-cloud sampling.

Camera refinement retains metric AR poses: rotation/translation priors have
weights 2500/10000, and trial steps are rejected if a camera centre moves over
2.5 cm or its rotation changes over 0.05 radians from capture. These are correction
limits, not an accuracy guarantee. Photo reports retain original/refined camera
path lengths and the largest centre correction for diagnosis.

When the stationary object remains on the capture marker, a robust intersection
of recorded image-centre viewing rays places the selection before photo
refinement. It needs at least six views, 2.5 cm camera spread, nonparallel rays,
and at least 60% consistent positive depths within a 1.5-5 cm aiming tolerance.
Otherwise the supported photo-feature seed remains the fallback. This estimates
the selection centre only: it never creates surfaces or relaxes multi-view stereo
checks. A camera orbit targeting a moving object is not a valid use of this seed.

`planarSurfaces` enables completion for flat objects such as a box. Per-view
holes need measured planar support and subsequent depth agreement. Global
patches need support from at least three source views, bounded convex hulls and
consistent photo colours; conflicting depth rejects a patch sample. Completion
can bridge actual holes inside that hull, so disable it for perforated or curved
objects. It does not generate a cuboid or an unseen opposite face. Fitted patch
sampling matches measured resolution to avoid triggering coarse mesh reduction.

The photo path rejects insufficient matching/depth evidence and preserves its
sources and error report. Its minimum evidence gates do **not** prove full 360
coverage or measurement accuracy. Missing, blurred or featureless views can
still produce incomplete, noisy surfaces. There is no live reconstruction or
accurate live coverage heatmap yet; the counter reports saved photo keyframes.

## Rebuild an existing scan on the phone

The home screen offers **بازسازی اسکن ذخیره‌شده** on Android. Select a saved
capture, review its first photo, set the object volume and planar option, then
choose **بازسازی روی گوشی**. Matching and reconstruction run in a native worker;
shared mesh cleanup runs in a Dart isolate. The UI reports processing progress
and opens the existing viewer. Sources and old output are preserved.
**نمایش آخرین مدل** opens the retained result without repeating photo matching;
the selected volume defaults to its recorded size rather than resetting to 15 cm.

`listPhotoCaptures`, `capturePreview`, `loadSavedCapture` and `reconstructSavedCapture` are optional
Android channel methods. Their availability is reported separately as
`supportsPhotoReconstruction`; other providers need not implement them. Saved
rebuilds write a unique `reconstruction_<timestamp>` subdirectory and a
`latest_reconstruction.json` pointer. A completed new capture writes the exact
native `mesh.stm1` and `cloud.stc1` beside its original photos.

Object cleanup uses selection-scaled welding and drift analysis/merge. Room
scale drift cells (4-5 cm) must not be applied to a small box. An overlap score
is a heuristic, not proof of a tracking fault. Model dimensions include any
support/noise inside the selection and are not calibrated object measurements.

## Room capture and iOS

Android object capture retains a live square point inset. Sparse tracking features
alone could leave it empty while photos continued saving. It now also samples
ARCore's estimated full-depth map, with sparse tracking as a fallback. Display
coordinates and texture intrinsics seed and unproject a fixed selection into
anchor coordinates. Valid depth from 8 cm is accepted for close objects. This is
approximate feedback, not the final photo surface or a coverage percentage.
A separate bounded 25,000-point store samples at most 80x80 depth pixels and
4,000 tracking features every 100 ms; it neither contributes to meshing nor gates
RGB keyframe selection. Unavailable depth/features do not invent geometry.
Its square projection preserves aspect ratio and fits the selected object scale.
Filtering, background rejection, fixed selection and anchor conversion are
checked in the Kotlin primitive test, including padded D16 rows and close-range
depth without sparse features. `PointPreviewTest` passes a synthetic depth map
through the production sampler and GL renderer on the SM-S928B. Live aggregate
logs then showed over 50 preview points; the owner confirmed seeing blue points.

The torch button is offered when the active camera supports flash. Android uses
ARCore `Config.FlashMode.TORCH/OFF` on the GL thread, keeping session settings.
The active SM-S928B camera metadata reported `android.flash.mode = TORCH` after
enabling it. Finish/cancel/pause and app inactivity turn it off. The shared channel
has an iOS 16+ adapter using ARKit's configurable capture device; it has not been
built or run in this Windows workspace.

Android room capture samples fresh Raw Depth and confidence with texture
intrinsics, tracks repeated observations in a bounded primitive voxel store,
and reuses preview GPU buffers. Its depth rate/point count do not establish
surface completeness. Sparse low-confidence depth is not made reliable by
simply collecting more of it.

The iOS provider uses ARKit scene reconstruction and sceneDepth on iOS 14+
LiDAR devices, with the same channel/blob conventions and fixed object selection.
It has not been compiled or run in this Windows workspace. The portable photo
engine contains Android JNI only behind `__ANDROID__`; an iOS photo/pose adapter,
OpenCV linking and Xcode/device validation are still required. Photo rebuilding
is **not** advertised as supported on iPhone yet. Google's ARCore iOS SDK does
not supply the Android Depth API in place of ARKit.

## Device storage and optional diagnostics

Captures live in the app's private `files/scan_...` directories on the phone.
`prepareFinish` freezes capture and flushes source writes without reconstructing.
The UI then requires a scan name, persists it as `capture_name.json`, and calls
`finish` to reconstruct. Stable timestamp directory identifiers stay independent
of user names; saved lists, viewer and exports carry the display name. If
reconstruction fails, named sources remain available for rebuilding.
The saved-capture screen can delete its selected package after a dialog names it.
This removes that package's source photos, poses and reconstruction variants;
other packages and separately exported files remain. Native deletion validates
the identifier and parent path, rejects package symlinks and walks without
following nested links. Deletion is blocked during saved-model processing or
while a live capture view is attached. Disposable cache fixtures test removal
and preservation on the phone; the Flutter widget test checks cancellation,
selection-specific deletion and list refresh.
`build/capture-diagnostics` is a developer desktop copy. Finishing a scan does
not automatically transfer it over ADB; phone-only scanning/rebuilding needs no
such transfer. Only copy private sources/models when their owner authorizes it:

```powershell
python tools/inspect_capture.py latest --pull-only --all-rgb
```

This skips captures without final manifest, cloud and mesh. Omit `--pull-only`
for diagnostic analysis (NumPy/Pillow), or use `--offline` for already copied
artifacts. Desktop replay/COLMAP tools are development diagnostics, not app
backends. They must not be substituted for the on-device path.

## Validation and remaining limits

The 88-photo `scan_20261004_042732` retained 37.6 seconds and used a 15 cm cube.
Its mesh bounds were approximately 14.5 x 15.0 x 8.7 cm, touching the selection
limits on two axes. The pose-derived largest bearing gap around the estimated
centre was 226 degrees; neither a complete captured orbit nor a closed box is
established. The viewer previously culled one triangle winding, hiding open scan
surfaces from some viewpoints. It now renders both sides, with a synthetic pixel
test verifying both windings. This preserves measured surfaces but cannot restore
geometry outside the selected volume or angles absent from the photos.

With explicit owner permission, only reference photos 0, 44 and 87 were copied
for viewing. They show a clear upright printed blue/white box. No photo
reconstruction ran on the desktop. A 30 cm on-phone replay produced 120,438
triangles, but still 506 components and only 15.7% of triangles in the largest
component; larger bounds alone do not establish better box fidelity. Originals
and both replay variants were preserved.

An unchanged 15 cm diagnostic replay measured a 95.3 cm maximum camera-centre
correction and increased camera-path length from 2.27 m to 3.56 m. This exposed
an excessively weak pose prior in joint photo optimisation. The bounded metric
refinement above replaces it. The native synthetic geometry test includes noisy
feature observations that demand a large camera correction and verifies both
centre/rotation limits. A direct pose calibration check on all 88 frames measured
1.76 cm median aiming residual and 58 views within 3 cm, with 18.9 cm median
viewing depth. The Kotlin adapter's camera-centre/direction conversion agreed
with ARCore Pose to under 0.000001 m/radians, ruling out matrix conversion as
the cause of the metre-scale joint-refinement displacement.

The intermediate aim-centred replay with bounded joint refinement produced
48,661 triangles, 5,208 boundary edges and 135 components, compared with
75,974 triangles, 10,271 boundary edges and 447 components in the original.
It remained fragmented, with only 18.8% of triangles in its largest component.
The final path preserves measured AR cameras when capture aim is supported;
its phone comparison follows below. These metrics do not establish box fidelity.

The final measured-camera replay `phone-replay-1791080059516` ran entirely on
the SM-S928B in 107.2 seconds for 88 photos. It preserved the camera path exactly
(maximum refinement shift zero), selected an 18.85 cm typical viewing depth and
produced 45,528 triangles, 5,041 boundary edges, 26 non-manifold edges and 138
components. The largest component contained 19.4% of triangles; separate planar
patches contribute to this topology statistic. Blue-colour support was present
but its bounds are not calibrated box dimensions. The result still includes
fragmentation/support-surface noise, and neither a complete closed box nor visual
360 fidelity has been established. It was published as the package's latest
reconstruction for owner comparison, retaining the original and prior variants.
No runtime speed improvement is claimed: this replay was slower than the
original 65.5-second run, despite skipping the feature stage. Capture speed was
not remeasured. The final Android APK built and was installed preserving scans;
focused naming/deletion/two-sided rendering and synthetic geometry checks passed.

The fresh `scan_20261004_032101` was reviewed entirely on the SM-S928B.
It retained 160 RGB frames over 51.8 seconds. Camera bearings around the estimated
target centre have an approximately 106-degree gap; this is a pose-derived coverage
indicator, not visual confirmation of the object's unseen faces. The previous
160-frame capture cutoff could omit movement made after the pool filled. The new
streaming selector keeps replacing redundant views while protecting seed frames;
its capacity/replacement behaviour passed the Kotlin primitive checks, but needs
a fresh physical capture to validate coverage.

All 160 existing JPEGs needed 90-degree display orientation tags. Device tests
confirmed that adding EXIF rotation preserves decoded raw pixels and produces an
upright preview. Future capture writes display orientation on the phone while
OpenCV explicitly ignores EXIF for calibrated reconstruction.

The same fresh package was replayed on the phone with per-view stratified sampling
in 138.695 seconds (native reconstruction 137.36 seconds), producing
`phone-replay-1791074380258`. All 160 views contributed to the bounded point pool.
The original mesh had 46,723 triangles, 8,519 boundary edges and 290 connected
components; the replay had 57,679 triangles, 11,967 boundary edges and 381
components. These measurements show persistent fragmentation, not established
visual improvement. Neither fresh photos nor model were transferred to the PC,
and no visual-fidelity claim is made from aggregate metadata. The original model
is retained, with separate buttons to open the latest reconstruction and compare
the original without repeating the expensive reconstruction.

On 2026-10-04 the production photo engine ran on the connected SM-S928B using
the saved 65-photo box capture `scan_20261003_044308`. Android instrumentation
passed finite geometry, colour layout, index range and multi-view evidence
checks in 52.918 seconds after planar completion was added. This was processing
of existing photos, not a fresh capture-speed or 360-coverage test. The final
At the owner's request all 30 phone packages, cached exports and five desktop
diagnostic packages were subsequently deleted to prepare a fresh capture.

The two existing local diagnostic photo sets produced identifiable printed box
surfaces, but retained noise and missing/thin opposite faces. They do not justify
a claim of a finished high-quality 360 scan. New anchored photo capture requires
a fresh physical box scan to establish that result. The recorded Raw Depth
paths had very sparse reliable target evidence; fixing sampling alone was not
sufficient. Persistent anchor coordinates and independent RGB keyframing address
separate capture defects.

`PhotoReplayTest` runs the production adapter and JNI on the phone, preserving
originals in a unique `phone-replay-<timestamp>` subdirectory. Example:

```powershell
adb shell am instrument -w -r -e class com.scan3d.structura.PhotoReplayTest -e scan scan_20261003_044308 -e size 0.15 com.scan3d.structura.test/androidx.test.runner.AndroidJUnitRunner
```

`test/native_photo_geometry_test.cpp` checks known metric plane depth, rejection
of zero baseline, bounded planar completion and depth occlusion rejection using
the production implementation. `test/photo_capture_pipeline_test.dart` validates
colour/geometry through decoding, cleanup and GLB/glTF export when an existing
explicit development fixture is supplied via `STRUCTURA_PHOTO_FIXTURE`. These
structural tests do not grade visual fidelity.

`tools/run_capture_primitives_test.ps1` checks the Kotlin voxel, object bounds and
YUV packing primitives. `test/native_mesher_test.cpp` exercises the room TSDF
and STM1 encoder. Focused object/export/drift checks pass. The opposing-winding
normal fixture and minimal-cube decimation fixture were corrected to test
consistent geometry and a densely tessellated surface. The broader suite still
has unverified coverage/splat fixtures, camera-math types and the stale MyApp
widget test; do
not report the entire suite or iOS runtime as validated.

References:

- [ARCore Pose and persistent coordinate frames](https://developers.google.com/ar/reference/java/com/google/ar/core/Pose)
- [ARCore Raw Depth](https://developers.google.com/ar/develop/java/depth/raw-depth)
- [ARCore camera conventions](https://developers.google.com/ar/reference/java/com/google/ar/core/Camera)
- [OpenCV Android package and performance](https://opencv.org/blog/enhanced-opencv-for-android-support-arm-performance-gains/)
- [ARCore iOS SDK](https://github.com/google-ar/arcore-ios-sdk)

### 2026-10-05: measured support isolation and planar depth gate

Reviewed metadata for six saved packages and inspected three JPEGs and the
actual geometry of `scan_20261005_014228` (`box2`, 151 frames). The glossy table
and a virtual reflected box were entering the selected volume. The 7.63-degree
supported camera-bearing gap shows this capture had an orbit; it does not certify
complete/accurate surface measurements. Older `bix blue` has only 14 sufficiently
supported views out of 75 and a 302.98-degree gap in its existing report.

The static-object engine now cuts below a conservatively measured support plane
and uses measured foreground/background seeds for RGB boundary segmentation.
Cap/head mode bypasses both operations. Planar patches also require positive,
locally supported source depth in two views; same RGB colour with zero depth no
longer extends a patch through unknown regions. This fixes the large flat wings
observed in an intermediate replay, without synthesizing a cuboid or hidden face.

Final replay `phone-replay-1791163580292` ran entirely on SM-S928B: 141.074 s,
196,650 sampled points, 13,158 vertices, 18,228 triangles, 150 supported views.
The filter rejected 1,053,556 support-plane depth observations and 265,050
background observations (these are repeated per-image pixels, not unique 3D
points). Two planar patches remained. The support clearance was 3 mm; contact
geometry can be omitted. Real surface holes, roughness and a thin erroneous
protrusion remain: this is not an excellent/complete model or clinical validation.

The final geometry/depth-zero regression test passed on the phone; five Android
checks (geometry, cap codes and identity metadata) passed before the final planar
gate change, and the changed geometry check passed again afterwards. Thirteen
focused Flutter checks passed. The normal profile APK was rebuilt, verified to
exclude the developer geometry-test library and installed with data-preserving
`install -r -t`. The final replay is the latest model of `box2`; its original
model and previous latest pointer are preserved. The desktop comparison uses
identical target centre, 30 cm framing, viewpoint and stored vertex colours.

The user confirmed that the physical SC20 cloth cap has not been made, so there
is no real head/cap scan to validate. No patient/head photographs were transferred.
See `SCANNING-REFERENCES.md` for the GeoPlanIT review and its limited applicability.

### 2026-10-05: d1 / b2 solid surfaces and box2 holes

The owner clarified `d1` and `b2` and authorized complete local copies. Preserved
snapshots are under `build/capture-diagnostics/scan_20261005_012944/device-snapshot-20261005-104906`
and `scan_20261005_013237/device-snapshot-20261005-104911`. These scans depict a
white paper roll on a basin, with a metal fixture/background. Reconstruction
remains on SM-S928B; desktop tools only read/render already generated models.

Static-object stereo initially increased from 320 to 480 pixels wide. Verified
single-pixel depth footprints now survive TSDF sampling without sampling across
depth edges or unknown holes. A bilateral pass only denoises observed TSDF
voxels. Foreground segmentation uses measured target seeds and a 256-pixel mask,
including when no support plane can be fitted. The marker-head path bypasses
these object filters and retains its existing stereo/fusion behavior.

The viewer now uses a real pixel depth buffer with clipped, perspective-correct
triangles in an asynchronous worker. Centroid face sorting previously let distant
faces paint over closer surfaces. It starts at a recorded source-camera bearing
when available. Native indexed photo meshes skip a second quantization/weld that
collapsed small faces. These changes preserve measured topology, not inferred
closed surfaces. Exports of rendered images use the same renderer.

| Replay (480-pixel stereo) | Frames / supported views | Points | Native vertices / triangles | Native seconds |
|---|---:|---:|---:|---:|
| d1 `phone-replay-1791188995835` | 56 / 55 | 119,554 | 9,791 / 14,220 | 118.665 |
| b2 `phone-replay-1791190391007` | 52 / 52 | 129,751 | 16,299 / 27,540 | 85.6301 |

These curved-object replays disable planar completion. Their earlier supported
view gaps are about 308 and 300 degrees: they do not demonstrate full surface
coverage. The new roll surfaces are cleaner/recognizable but retain body holes
and some fixture geometry. A normal APK with these changes was installed and
the verified d1/b2 outputs selected, preserving previous latest pointers and
every original photograph/model. Twenty-one focused Flutter checks passed;
native geometry regression passed on the phone before the subsequent resolution
change. The whole project suite and iOS runtime are not validated.

An Android partial wake lock now scopes local reconstruction, expires after
20 minutes and releases in `finally` on success/error. The system-level release
test passed; `dumpsys power` confirmed the tag during an actual b2 replay. That
replay passed in 85.755 s wall time versus 85.6301 s native time. Earlier long
wall times coincided with screen/AOD dozing and no CPU suspend blocker, which
suggests suspension contributed. This is not a controlled performance benchmark
and does not establish protection against deep device-idle Doze, which ignores
wake locks. No global battery setting or idle whitelist was changed.

The owner then reported a central hole in `box2`. Its latest phone pointer was
`reconstruction_1791190054914`, different from the previously selected developer
replay. Copied and rendered that actual latest model, without changing its
pointer. The large central deficit is visible in both its cloud and solid mesh;
changing display cannot repair it. Its 151 photos span the object, with a
7.63-degree supported bearing gap, so camera-bearing coverage alone is insufficient.
The sources are only 640x480. Across repeated per-view pixels, 14,269,516 raw
stereo candidates fall to 3,508,758 after geometric consistency, then 850,898
after support/background isolation. These totals do not localize the cause to
one face, certify accuracy, or prove the acquisition is the only defect.

The next capture change selects the highest compatible CPU image resolution
(up to 1920x1440, 30-fps configs, same rear camera/depth-sensor usage), before
resuming or creating anchors, with compatibility fallback. Autofocus and Depth
are retained. Object feature images retain up to 1280 pixels; stereo retains up
to 640; old images are never upsampled. Head feature/stereo limits stay 640/320.
Compilation passed. Actual camera frame/calibration test, the 640-pixel box2
replay and final installation are pending device reconnection. Higher input
resolution alone is not a demonstrated solution for low-texture surface holes.

Primary API references: [ARCore camera configuration](https://developers.google.com/ar/develop/java/camera-configs),
[Session camera-config lifecycle](https://developers.google.com/ar/reference/java/com/google/ar/core/Session),
[Android wake locks](https://developer.android.com/develop/background-work/background-tasks/awake/wakelock),
[device-idle Doze restrictions](https://developer.android.com/training/monitoring-device-state/doze-standby).

### 2026-10-05: bbb measured surface investigation

The user deleted older scans and supplied `bbb`, `scan_20261005_144827`.
Its actual latest pointer was `reconstruction_1791213801124`; the root report
is an older reconstruction. Reviewed that latest geometry, capture metadata
and three reference images. The subject is a shallow ashtray with cigarette
ends on a wood table. Preserve its genuine central cavity; random rim/wall
perforations are defects. No scan, original model or latest pointer was deleted.

The 79 source images are 640x480, recorded over 27.315 seconds, with a
104.415-degree largest camera-bearing gap. This describes acquisition, not
accuracy, and does not explain all surface holes. The captured aim lies below
the tabletop, so the old plane search missed it and retained table geometry.
The new static-object fallback requires a near-horizontal measured plane with
broad four-quadrant annular support, bounded residuals, and independent raised
central foreground in all four quadrants. Bare table, narrow raised top and
one-sided support are rejected. Head/cap bypasses this object-only fallback.

Single unknown TSDF samples may be interpolated only if all six neighbors have
at least three measurements and three bracket estimates agree. A frozen single
pass cannot grow across adjacent voids or unseen faces. Reports disclose
`interpolatedVoxels` and bracket span; the viewer identifies interpolation.

| bbb reconstruction | Points | Vertices / triangles | Native seconds | Observed result |
|---|---:|---:|---:|---|
| Original latest | 199,365 | 54,355 / 97,317 | 313.591 | Table retained, holed object |
| `phone-replay-1791214941359` | 193,635 | 13,242 / 22,105 | 350.928 | Table mostly removed; fragmented walls |
| `phone-replay-1791215853495`, captured poses | 153,788 | 13,370 / 19,566 | 336.321 | More fragments; no solution from disabling refinement |

The first replay interpolated only one voxel; the second four. These did not
establish a useful complete model. The first measured plane has offset
-0.124084 m and clearance 2.5 mm. Feature-based pose correction moved a camera
up to 20.9424 mm. The controlled captured-pose replay was visibly worse, so
production retains pose refinement; head always forces it. Reconstruction
remained on S24 Ultra; desktop tools only render saved geometry.

`PhotoReplayTest -e refine false` enables the pose ablation. Explicit
`-e fusionReview true` creates four separate meshes from the same checked depth
on the phone: 4 mm voxels, shorter fusion band, both, and no TSDF denoising.
Their settings and structural checks are preserved separately, without
automatically selecting a result or changing normal production behavior.

The actual S24 Ultra camera-config test acquired a 1920x1080 CPU frame with
matching intrinsics, same rear camera and preserved depth capability. Pixels
were not saved or transferred. New capture can use this configuration; old
bbb photos cannot gain missing detail. Object capture now shows occupied
camera-bearing sectors out of 12 and the largest missing angle from retained
photo positions. After 30 photos, gaps over 60 degrees give orbit guidance.
This is an estimate of views, not percentage surface completion or accuracy.

Native support-plane/isolated-gap geometry and wake-lock release checks passed
on the phone; Kotlin capture/coverage checks passed on desktop. Twenty-three
focused Flutter checks passed. An explicit real bbb fixture also passed native
mesh cleanup, retained colour and GLB/glTF export checks. This validates the
output path, not physical fidelity. Full-suite, iOS-device and clinical accuracy
remain unclaimed; the SC20 cap has not been made.

The four fusion variants in `phone-replay-1791216751553` passed their native
structural checks and were rendered with the production viewer at a common
source-camera bearing. All remained visibly perforated. Coarser voxels reduced
detail without restoring missing walls; shorter integration and disabling
denoising did not solve the defect. Therefore neither the normal voxel size
nor integration band was changed based on these unsuccessful comparisons.

The next correction protects bounded, independently checked raised target
depth from RGB background classification. Centre-only colour seeds can model
white contents while excluding a dark shell. A valid measured plane and at
least 8 mm additional clearance are required for the extra foreground seeds;
an image mask never creates depth. Support/background seed decisions also
prefer the geometrically checked depth over the initial stereo estimate.
The native phone regression uses a dark raised shell, white contents and an
identically coloured dark tabletop, verifies all three labels, leaves missing
depth missing, and preserves a checked rim measurement when initial stereo
places it on the table. This regression and the existing geometry checks passed
on the S24 Ultra in 3.487 seconds.

The final existing-source replay `phone-replay-1791217561970` passed on-device
JNI checks in 357.728 s wall / 356.748 s native. It retained 199,635 sampled
points and extracted 38,383 vertices / 67,763 triangles; production cleanup
retained 38,326 / 67,744. Foreground rejections fell from 1,914,636 to 834,025
repeated depth pixels with the same cameras, stereo maps and support plane.
Only 11 isolated voxels were interpolated. The restored dark ring is visibly
more coherent; the tabletop wings and holed walls remain. This is an improved
rough surface, not a complete usable-quality model or physical accuracy claim.

Phone topology review reports 9,039 boundary edges, zero non-manifold edges,
216 components and a 0.957558 largest-component triangle fraction, compared
with 11,559 / 278 / 0.847283 originally. Table geometry can also connect faces;
these facts do not prove object completeness. The actual native dimensions
are 0.200622 x 0.049886 x 0.247621 m, including residual background geometry.
The final real-mesh colour/GLB/glTF export regression also passed.

Selected this explicitly reviewed replay as bbb's latest model, with old pointer
`latest_reconstruction_before_surface_20261005_193712.json` preserved on phone
and locally. None of the unsuccessful intermediate comparisons was selected.
The final normal profile APK excludes `structura_geometry_test`, SHA256
`86f6877d7e5b7ffb8793132cd73ab02d026d13906c17ca3db0703d486ada7f6a`;
the Flutter APK alias is synchronized. The before/after production-viewer sheet
is `build/capture-diagnostics/bbb-surface-comparison.png` (same recorded bearing,
each view uses the application's model framing). Fixed 25 cm framing across
four views is preserved separately as `mesh.png` under each model directory.

The remaining existing-data limitations need an actual new physical capture
to evaluate the installed 1920x1080 configuration and higher-resolution
feature path. Retain bbb as a reference, complete an orbit and a higher-angle
pass, and use the 12-sector guidance as acquisition feedback. A new capture
is necessary for this comparison, not a promise that resolution/coverage alone
will produce an accurate or complete scan. No clinical/head/cap claim is made.

The normal APK was installed with `adb install -r -t` and MainActivity launched
successfully after reconstruction/review completed. bbb's selected pointer was
read back and verified. All sources and earlier models remain available.

### 2026-10-05: rejected bbb result and original-model rollback

The owner explicitly rejected bbb and reported that the actual "Show original"
output is better than "Show latest". The previous original label was wrong:
`reconstruction_1791213801124` was an earlier 640-pixel reconstruction, not the
root original used by `loadSavedCapture(original: true)`. The exact original
is the root model, with 480-pixel stereo, 56,195 vertices and
102,988 native triangles. Earlier improvement claims are not an acceptance
decision and must not be used as evidence of usable quality.

The phone's root `photo_mesh.stm1` and `mesh.stm1` aliases are byte-identical,
SHA256 `0f10b0bb1b005fe4d87bdbb9fbc8925bd66a51ff5ab5a5c1e725bce42504dab9`.
The original loader prefers the photo alias; the local inspection uses the
identical mesh alias. Their 14:51 timestamps and checksum were verified during
the separate replay, so the absent local photo alias does not mean it was absent
on the phone.

At rollback, the phone's latest pointer had independently changed to
`reconstruction_1791226241597`. Its report enables planar completion, contains
six planar patches and 48,928 triangles. Preserved this rejected pointer as
`latest_reconstruction_rejected_20261005_223547.json`, and removed it from
selection by renaming, without deleting any source or reconstructed model.
With no active pointer, "Show latest" resolves to the exact original model.
`tools/restore_original_phone_model.py` verifies the original binary, preserves
the rejected selection, and checks that the original remains byte-identical.

Two concrete implementation defects are under separate device verification:
stereo previously chose the best disparity outside the world selection before
discarding it; calibrated ray/AABB intersection now constrains the cost search
itself. Also, planar replacement previously removed a measured face based only
on its centroid. Replacement now requires all three vertices to lie in supported
patch cells, within 2.5 mm of the plane, with geometric normal agreement within
15 degrees. Sloping rim and partially covered faces remain measured geometry.
These are correctness changes, not a claim of complete object reconstruction.

No developer replay in this follow-up may automatically replace the restored
original. Compare every candidate with the exact root original using equal
viewpoint/framing, and require visual evidence rather than triangle count or
component fraction. Planar completion is a separate setting and is not suitable
as an automatic cure for arbitrary curved objects.

Follow-up verification: native ray-volume and planar-face-preservation geometry
regressions passed on S24 Ultra in 2.151 s. Seven focused Flutter checks passed,
including an explicit original mesh colour/GLB/glTF fixture, object/head settings,
failure retention and selected-scan deletion. Targeted Dart analysis found seven
existing style infos, no errors or warnings. No full-suite claim is made.

`phone-replay-1791229887745` explicitly exercised planar completion with both
corrections on the phone. It passed structural JNI checks in 564.866 s wall /
564.641 s native, extracted 47,178 vertices / 71,857 triangles, and retained
45,260 / 71,801 after production cleanup. Its production rendering still has
perforated walls and foreground/background fragments. The exact original is
visibly preferable, so this candidate was NOT selected. Correctness tests did
not establish an acceptable visual result or a speed improvement. This replay
used planar=true as a regression experiment, not the new default=false; the
default reconstruction has not been visually validated by this replay.

Preserved a correctly labelled comparison as
`build/capture-diagnostics/bbb-original-vs-experiment.png`; both images use the
same recorded camera bearing and the production viewer's per-model framing.
Four fixed-selection-framing views are saved separately as each `mesh.png`.

Installed and launched the normal profile APK with saved data preserved, SHA256
`1ab5a2f306ff3ede8b571e09c13e877743bfeb06971266747590e75f6c424659`.
Verified that it excludes the geometry test library, that the Flutter APK alias
is identical, that no active latest pointer exists, and that the phone's original
model checksum still matches the preserved source. No photo/model was deleted.
The restored original remains the fallback for both latest/original viewing.

### 2026-10-06: nn physical capture review

The owner reports a better result from scanning their own foot in low light,
using static-object mode. Phone metadata confirms `nn` is
`scan_20261006_013611`, kind=object, 53 photos in 15.586 seconds. Installed APK
checksum exactly matches the last normal build above, updated 2026-10-05 at
23:02:08; versionName/code remain 0.1.0/1. Archived that exact existing APK in
`build/verified-builds/20261005-230208/app-profile.apk` for reproducibility.
No installation, reconstruction, model selection or deletion was performed.

This actual new capture uses calibrated 1920x1080 RGB and 640x360 stereo,
calibrated ray-volume search, pose refinement, support-plane removal, and
planar completion=false. Native processing took 104.231 seconds; output has
181,755 sampled points and 36,341 triangles (36,266 after production cleanup).
These counts describe data, not fidelity. The original/current model aliases
and cloud aliases are byte-identical; no newer reconstruction pointer exists.

Reviewed only three reference photos (0, 26, 52), the production viewer's solid
and point modes, and four fixed-volume views. Foot and toe shapes are recognizable
and the owner's positive comparison is valuable. Substantial ankle/side holes,
missing surfaces and background fragments remain; the visible improvement
does not establish a closed or dimensionally accurate model. The source photos
show dorsal/oblique views rather than the sole. The report's 261.445-degree
camera bearing gap is around the capture's world-Y axis, not percentage missing
foot surface, and should not be used as a surface-completion score.

Capture resolution and planar settings differ from the rejected bbb model, but
so do subject, path and light. This observational review does not prove that any
single software correction caused the improvement, or that low illumination
improves reconstruction. Preserve this physical example as a separate reference,
with local findings in its `review.json` and original phone data unchanged.

### 2026-10-06: confirmed focus lock and capture-distance guidance

Record now waits for the actual camera's confirmed focus lock. On S24 Ultra,
changing ARCore AUTO to FIXED moved the lens from 3.8910506 to 1.0 diopters;
that is not a freeze of the current close-subject focus. The Android path uses
ARCore SharedCamera and Camera2 single AF START/CANCEL requests instead.
Only the initial request before ARCore.resume is repeating; no application
repeating request is submitted while ARCore is active.

START follows three stationary focused metadata frames. Three confirmed
FOCUSED_LOCKED frames are required before recording begins. An unfocused lock
is cancelled and retried at most twice within the same four-second deadline.
Failure returns a retry message; the record button shows progress while waiting.
Post-lock sensor timestamps, fresh metadata and stationary locked lens state
gate photos/depth capture. Focus changes or interruption stop further acquisition
and instruct the owner to finish this scan before starting another. Unsupported
camera control is explicitly labelled unavailable rather than reported locked.

Guidance uses the screen-centre ray with display rotation and calibrated depth
intrinsics. The primary sampler requires confidence >=160/255, adequate support
in a 7x7 window, three central agreeing pixels and IQR <=max(15 mm,4% of depth).
Raw depth and confidence are acquired from the same Frame. Their timestamps
must not be assumed equal: actual phone metadata shows different timestamps.
Reprojected raw samples expire 700 ms after the last new observation.

The first phone trials obtained raw depth but no adequately confident central
surface. Rather than weakening that test, a separately labelled computed-depth
path uses only ARCore DepthPoint hits. The centre and at least two nearby rays
must agree within max(15 mm,4%); background outliers are discarded, not averaged
into the centre. Computed depth must be fresh, locally consistent and stable for
500 ms. Plane/feature/InstantPlacement hits and lens position never supply a
surrogate distance. The UI identifies this source as an ARCore depth estimate.

The reference locks at recording start when stable, or at the first subsequent
stable surface. Subject-anchor bounds reject unrelated surfaces. EMA filtering,
8 mm hysteresis, a band of +/-max(25 mm,12%) and explicit invalid/tracking-lost
states keep guidance from flashing between warnings. Native measurements expire
after 700 ms; missing event delivery clears the UI after 900 ms, including its
focus claim. This is a relative standoff band, not an optical depth-of-field
calibration or an independent verification of centimetre/clinical accuracy.

The final interactive SharedFocusCameraTest passed on S24 Ultra in 37.329 s.
RGB remained calibrated 1920x1080. Lens metadata was 4.255319 diopters before
and after locking, with 228 distinct confirmed sensor frames during an eight-
second hold. The strict raw-centre sampler rejected every candidate in this
trial. Computed-depth validation accepted 22 samples, established a 0.29088366 m
reference and emitted six good-band feedback events. These facts establish
working focus/guide feedback, not continuous coverage or ruler-calibrated
distance accuracy. Failed earlier trials remain an acquisition limitation;
low texture, poor light, insufficient motion or aiming off the subject can
still leave distance unavailable. No pictures or scans were saved by the test.

Thirteen focused Flutter tests passed, including narrow-screen/text-scale
guidance layouts; targeted Dart analysis reports no issues. Kotlin primitive
checks passed for confidence/strides, central holes, mixed surfaces, consensus,
distance-source retention, hysteresis, expiry and tracking loss. The normal
profile and Android test APKs built successfully. iOS focus/device configuration
and confident LiDAR guidance source were also updated, but have not been built
or tested on an iPhone/Xcode from this Windows workspace. Head-mode availability
on iOS has not been added by these changes. SharedCamera's documented hardware-
depth-sensor restriction also remains relevant to other Android devices.

Installed with data preserved and returned to MainActivity. The final APK and
Flutter alias match SHA256
`83c788aeb826695b36de72fb3446a4a0c64359ea4590be69bd60de2b6d3c0445`.
The normal APK excludes the geometry test library. A reproducible copy and the
phone test result are in `build/verified-builds/20261006-focus-distance/`.
Original nn/bbb model hashes above are unchanged; newer scan folders
`scan_20261006_023206` and `scan_20261006_024056` were left intact. No existing
model selection or reconstruction was changed in this focus/guidance work.

API references: [ARCore shared camera](https://developers.google.com/ar/reference/java/com/google/ar/core/SharedCamera),
[Camera2 autofocus](https://developer.android.com/reference/android/hardware/camera2/CaptureResult),
[ARCore Frame depth/confidence](https://developers.google.com/ar/reference/java/com/google/ar/core/Frame),
[ARCore DepthPoint](https://developers.google.com/ar/reference/java/com/google/ar/core/DepthPoint),
[Apple lens-position focus lock](https://developer.apple.com/documentation/avfoundation/avcapturedevice/setfocusmodelocked(lensposition:completionhandler:)).

### 2026-10-06: compact recording interface

During recording, the preparation instructions, coverage/photo counters,
point-preview caption and long text above the finish button are hidden. The
object/head capture-volume dimensions remain in a small bordered card, alongside
the compact distance panel and normal camera/finish controls. Native point
rendering remains visible. Starting a record also hides the preparation controls
while focus confirmation is pending, preventing edits to the already-submitted
capture volume. The transient Ready message cannot cover an active recording.

The reticle, size-card border/text and distance-card border/text use current
guidance: valid/stable surface or a good distance is green, near/far or uncertain
surface association is orange, actual AR tracking loss or changed focus is red,
and unavailable measurements remain neutral. Historical photo counts no longer
determine the reticle's colour.
The recording distance panel keeps the approximate-distance caption, short
distance/error instruction and reference band; its extra focus/source footer is
hidden visually, with focus state retained in accessibility semantics. Before
recording, the full preparation and focus information remain available.

All fourteen focused Flutter checks passed, including narrow layouts, green/red
border/number rendering and uncertain-surface feedback. Targeted Dart analysis
reports no issues. The normal Android profile build completed successfully.

The distance guide's first surface anchor is not the centre of the subject.
Comparing subsequent surface points with only one capture-volume side rejected
valid views near opposite corners. Android now admits the full volume diagonal
(sqrt(3) times its side, plus 3 cm); environment mode permits movement between
different surfaces. Invalid coordinates and distant unrelated points remain
rejected. A missing depth sample or lost AR tracking clears the old association
flag, preventing an earlier mismatch from remaining latched after recovery.
This is a geometric association heuristic, not a visual subject-identity tracker.
An association failure is now surfaceUncertain with orange feedback and no
distance reading; it no longer accuses the user of aiming off the subject.

Host Kotlin regressions passed for opposite corners at two volume sizes,
unrelated surfaces, environment movement and invalid coordinates. The same
diagonal/state logic was applied to iOS source; it has not been built or tested
on iPhone from this Windows workspace. A new physical orbit scan is still needed
to evaluate this association change in real capture conditions. Focus locking,
depth confidence thresholds and reconstruction geometry were not changed.

Installed successfully with `adb install -r`, then launched MainActivity. The
installed APK, normal output and Flutter alias match SHA256
`9e358246c298c1d55081ec3d864a05748c007c61acc8723a8bc910537d2129e3`.
The exact APK and focused validation logs are archived in
`build/verified-builds/20261006-compact-target-guide/`. Saved scans were not
deleted, rebuilt or replaced during this installation.

### 2026-10-06: photographic surface colour and display detail

Measured RGB surfaces no longer receive a second artificial Lambert light in
the software rasterizer or canvas fallback. Grey and analytical height views
retain shading. Settled viewer frames use physical display pixels up to a
1440-pixel longest side; gesture frames remain capped at 720 and coalesce into
a full-resolution frame after release. This improves display sampling, not
captured photo or mesh resolution.

The solid viewer and saved PNG project measured point-cloud RGB onto existing
visible mesh pixels. A separate perspective-correct camera-depth buffer admits
only samples within the reconstruction voxel tolerance (1–4 mm, default 2 mm).
A 1.25-pixel footprint and nearest-support score preserve local colour detail;
samples behind unrelated surfaces or over transparent holes do not draw. Low
or non-finite confidence samples are skipped when confidence is available.
Work is limited to 350,000 sampled points. This is measured colour detail, not a
photographic UV atlas, a new surface, or a guarantee of continuous photo texture.
Sparse/inconsistent cloud colours can still look grainy.

glTF/GLB now converts stored sRGB bytes to linear float COLOR_0 and uses optional
KHR_materials_unlit for coloured meshes. Uncoloured meshes retain normal PBR
shading; compatible consumers avoid double lighting. The point-detail overlay
is a viewer/PNG feature, not a texture baked into exported GLB. A UV photographic
atlas remains missing. Reference:
[Khronos unlit material specification](https://github.com/KhronosGroup/glTF/tree/main/extensions/2.0/Khronos/KHR_materials_unlit).

All 27 focused renderer/camera/mesh/export tests passed, including unchanged
hole alpha, rejected foreground/rear colours, small measured marks, orbit colour
constancy, physical display resolution and linear GLB colour values. Targeted
analysis has no errors or warnings; 77 informational style/deprecation findings
remain. Saved nn and bbb meshes were read and rendered without reconstructing
photos; tagged images preserve the earlier comparison images. Original nn
raster time was 150 ms, bbb 112 ms and nn's active reconstruction 176 ms at
480x720 on this computer; these are not phone frame-rate measurements.

The Android profile build succeeded and was installed with data preserved.
Solid rendering of saved nn was observed on S24 Ultra. Existing mesh/cloud files
and reconstruction selection remained unchanged. Before-install phone view
included an in-memory optimized mesh; phone screenshots alone are not a matched
geometry comparison. The tagged desktop comparisons use identical saved inputs.
Model holes and incomplete coverage remain visible; geometry quality has not
been repaired by this renderer update. No iPhone build/test was performed.

Installed APK, normal output and Flutter alias match SHA256
`f8cf954c42346dbd2ddd376f2dff590593658b23a6dd8f8384b03f9ea115c8bf`.
The exact APK and verification logs are archived in
`build/verified-builds/20261006-surface-detail/`.
