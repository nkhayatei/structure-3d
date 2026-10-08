# Distance guidance and depth-stage progress — 2026-10-07

## Capture guidance (`crosshair-depth-v2`)

The previous computed-depth fallback discarded the actual depth image and then
queried DepthPoint hits. It also suppressed every sample until the distance was
steady for 500 ms, restarting that delay on a distance change. Capture immediately
invalidated the guide whenever either source missed one sample. Raw observations
with repeated timestamps were discarded after 700 ms even though ARCore reprojects
raw depth to the current camera. These paths explain guide dropouts independently
of the new photo-quality selector.

The new DepthSurfaceProbe is shared by production capture and the camera test:

- Map the displayed crosshair into depth-image coordinates using ARCore texture
  intrinsics and transformCoordinates2d. Read actual centre D16 pixels and check
  neighbouring agreement; missing foreground pixels cannot become a surrounding
  background median. Raw pixels also require confidence >=160.
- Accept raw depth acquired from a new tracked camera frame, including repeated
  observation timestamps. Reject computed depth older than 150 ms relative to the
  camera frame. Reject material disagreement between valid raw/computed samples.
- Return a valid live estimate immediately. The guide alone stabilizes the initial
  reference for 500 ms, checking displacement across the whole settling window.
- Brief holes retain the last reading for at most its existing 700 ms TTL, clear
  stability, and cannot establish a reference. Tracking loss or incompatible
  target surfaces still invalidate immediately.
- Never infer distance from lens diopters, InstantPlacement or table planes.
- Label missing depth as insufficient depth rather than claiming the crosshair
  is outside the subject. Save version/status/reprojection diagnostics in controls.

Observed old scan `scan_20261007_174619`: saved reference 2.5553849 m and locked
lens 4.608295 diopters. This is a suspicious discrepancy, not proof of physical
subject distance; lens position is not a distance sensor. The new estimates still
require an actual measured-distance camera test and are not clinical validation.

## OpenMVS depth-stage progress

Reproducible patch_android.py hooks existing completion points in SceneDensify:
initial depth maps, geometric-consistency passes, optional adjustment/filtering,
and fusion. The adapter counts completed work per pass and publishes monotonic
0..999 / 1000 progress to atomic JSON snapshots. The expected passes are frozen
before native code temporarily changes its optimization flags. JNI test fixtures
exercise the exact native counter and JSON writer without accessing saved scans.

The Kotlin watcher now forwards changes inside the dense phase, not just phase
transitions. Flutter shows n% plus a determinate bar. Percent measures completed
work units in the depth phase; it is not elapsed-time progress, remaining time,
or a percentage of all reconstruction stages. The UI floors the percent so 99.9%
does not claim completion before the worker moves to meshing. Other stages without
actual counters remain indeterminate.

## Verification and deployment state

Passed: host Kotlin primitive regressions, 10 Flutter guidance/progress tests,
focused Flutter analyze, ARM64 native compilation/link, profile APK and Android
instrumentation APK builds. After gg completed, the APK was installed on S24 Ultra;
installed base.apk SHA256 matches the artifact below. Device instrumentation:
DepthProgressTest and PhotoFrameSelectionTest both passed (OK, 2 tests).
The progress test exercises the actual native counter/atomic JSON writer, not a
fresh full reconstruction. The later live checks below supersede the initial
pending state. Physical accuracy has not passed verification; do not describe
this revision as calibrated.

APK: build/app/outputs/flutter-apk/structura-distance-and-progress.apk
SHA256: 53fa46921b16c6276995be3abfbe3dcb2725837a41cbd91b33a4fc8ad5100593

Device checks after processing completes (and user is ready for camera testing):
DepthProgressTest#completedNativeWorkProducesReadableProgress;
SharedFocusCameraTest#locksCurrentFocusWithoutLosingCalibratedPhotoOrDepth.
All reconstruction remains on the phone. No saved scans were deleted or canceled.

## Completed gg baseline

Capture scan_20261007_174619, name gg, output openmvs-1791384855524 completed on
2026-10-07 using the previous capture-quality APK. Report copied (metadata only) to
build/gg-openmvs-final-report.json. totalSeconds 2477.4759 (41m17s), denseSeconds
2259.28 (37m39s), meshSeconds 59.6928, textureSeconds 85.3205; 125 input/depth-reference
frames, 104 usable maps according to its native log, 1,725,162 cloud points,
107,411 vertices, 212,260 triangles, 4 texture atlases. Its active mask ratio .99664
means almost all pixels were processed; ROI masking provided little work reduction.
Native log recorded outlier map durations 5m29.567s and 10m29.662s. Their precise
cause is not established. Thermal status was 0 at the diagnostic snapshot (does
not prove the entire run was free of thermal/scheduling effects).

After installation, textured.glb is still present (34,547,128 bytes), and the final
report remains intact. No scan was canceled or deleted. The new guide/progress
APK does not claim a faster full OpenMVS engine; no fresh speed or quality
comparison has been run for this revision.

## Selected-subject safeguards and live-camera investigation

The user reported 270 cm with the subject approximately 30 cm away. A production
screenshot placed the reticle just beside the box on its background. That can
explain a background reading, but does not establish the cause of every error.

Object/head recording now discards the pre-recording distance reference and waits
for the captured object's selection in the scan-anchor coordinate system. Current
depth rays outside that selected volume are rejected before filtering/reference
locking. With a tracked selection, nine samples inside a small reticle region are
checked. A supported computed foreground cluster can survive a foreground/background
edge; missing or isolated center values cannot become the surrounding background
median. General preview and raw-depth checks remain strict. This is an approximate
selection safeguard, not independent confirmation of computed-depth accuracy.

Live checks on S24 Ultra (the physical 30 cm estimate came from the user):

- First check: computed center 1957 mm, raw confidence insufficient; autofocus
  failed. File build/distance-close-subject-live-test.log. Failed.
- Second check: black view, INSUFFICIENT_LIGHT, no depth. Focus lock held across
  236 frames, but the depth test failed. The user confirmed the phone faced the
  floor and they had not noticed the test started. Excluded as a subject-range test.
  File build/distance-close-subject-second-live-test.log.
- Third check: screenshot confirms reticle on the barcode, TRACKING. Computed
  center 606 mm, no confident raw samples, and AF lock failed (HAL AF state 5,
  NOT_FOCUSED_LOCKED, trigger not armed). File
  build/distance-close-subject-third-live-test.log. Failed; not a 30 cm accuracy pass.
- Fourth check: maximum tracked translation 0.0932 m, no confident raw pixels,
  no central confident tracking features. Computed depth drifted from 1985 mm to
  1181 mm; final accepted range was 1.179 m. Focus lock held across 199 frames with
  lens positions 5.618 -> 5.495 diopters. Test failed for no stable reference, not
  focus. Some current computed frames had approximately -1 ms age and were wrongly
  rejected by the initial timestamp check. File
  build/distance-close-subject-fourth-live-test.log.

SharedFocusCamera now cancels a pre-existing FOCUSED_LOCKED/NOT_FOCUSED_LOCKED
state before waiting for passive focus. It still requires confirmed focus and
does not force an unfocused plane to qualify. The interactive test also records
maximum camera translation and central confident SLAM-feature depths for diagnosis.
The camera tests do not reconstruct or delete saved captures.

Latest installed artifact: build/app/outputs/flutter-apk/structura-distance-subject.apk
SHA256: 84968ecdab74e52b200142575e724e3f130c54d92c5c9a123ee46aa2efbba9c5
Profile and instrumentation builds passed. This identifies the previous focus
revision, superseded by the measured-support revision below;
the previous installation was
19af82c387599c8d9a4a4b101c18cfdab1e77ddabd583645ec59379588385a12.

## Measured-support revision (subject-supported-depth-v3)

The observed errors were already present in the computed D16 center in millimeters;
changing the UI unit conversion cannot fix them. Numeric computed range guidance
now requires at least three local raw measurements with confidence >=128 agreeing
with its axial distance within max(3 cm, 10%). A raw hole at the exact center is
allowed if its neighbours support the computed surface. An entirely unmeasured
computed patch, including the 606/1181/1985 mm live-test cases above, cannot
establish/display a numeric range or a green reference. The status is
unconfirmedComputedDepth; after the 700 ms reading TTL the UI says the subject's
depth is uncertain. This intentionally rejects unsupported numbers; it does not
claim to have recovered the actual 30 cm range in this scene. Photo capture remains
independent of depth guidance.

The computed timestamp check allows at most 5 ms positive image-clock skew and
still rejects depth older than 150 ms or from a future frame beyond that small
skew. Regression tests cover the observed skew boundary, stale depth, all-zero
confidence, two insufficient support pixels, opposing foreground/background
depths, valid padded-buffer support and a missing center with supported neighbours.
Host primitive regressions and profile/instrumentation builds passed.

Installed v3 artifact SHA256 (matched to the device's base.apk):
8ed83181f04b2851487335a7acb52f001319d4d4aca3ba51881be177ec185bb1.
Device DepthProgressTest and PhotoFrameSelectionTest both passed (2 tests, .198 s);
log build/distance-subject-final-device-tests.log. They verify native progress
serialization and photo selection, not distance accuracy or a new full rebuild.

Production preview after installation confirms unconfirmedComputedDepth with
meters=null/source=null/reference=null in ArCameraView logs, while the camera view
is visible and the distance panel displays a dash (build/distance-v3-preview.png).
No recording/reconstruction was started for this preview check. This verifies
rejection of unsupported range in the actual capture path; no accepted physical
30 cm measurement has yet been demonstrated for the current scene.

## Follow-up: unknown distance during object recording

The user reported persistent uncertainty at 20--30 cm, also after Record. The
exclusive-ARCore diagnostic (same photo configuration, no SharedFocusCamera)
still returned no confident raw pixels after 25 s. Computed center was 3798 mm,
tracked translation .0435 m, central confident features zero. This comparison
did not fix distance and does not show that the shared-camera control alone is
the cause. The instrumentation's PASS only confirms the diagnostic ran with a
calibrated camera image; it deliberately makes no physical accuracy assertion.
Files build/distance-exclusive-camera-live-test.log and
build/distance-exclusive-camera-screen.png. Installed AR runtime 1.56.262080393.

Experimental object capture scan_20261007_192316 contained 100 saved JPEG photos
despite missing guidance depth. Only the count was read; no images were copied
for this check. The user authorized stopping this experimental recording for
the comparison. No saved scan was deleted or reconstructed.

Recording guidance for missing/uncertain range now states that distance is
unknown and photo recording continues. Tracking/focus failures retain their own
stop/failure messages. Before recording, it says the range sensor lacks sufficient
subject data. This corrects the misleading indefinite-wait wording; it does not
manufacture a successful depth reading or imply measured surface completeness.

Related primary documentation:
https://developers.google.com/ar/reference/java/com/google/ar/core/Config.DepthMode
https://developers.google.com/ar/reference/java/com/google/ar/core/SharedCamera
https://developers.google.com/ar/develop/java/depth/raw-depth
ARCore issue 1781 reports a metric-map revision problem on S24 Ultra, but concerns
plane/world poses and has not been established as the cause of this D16 failure:
https://github.com/google-ar/arcore-android-sdk/issues/1781

## RGB triangulated object-distance fallback (v4)

The user requires stationary-object scanning without a printed scale card. Added
PhotoSurfaceProbe with a single worker, one pending luminance snapshot at most,
<=640 px image width and <=6.25 snapshot attempts/s. Forward/backward pyramidal
Lucas--Kanade tracking follows each small inter-frame displacement, retaining
original rays/poses for the accumulated two-view baseline. Matching only the
distant reference directly initially failed the synthetic texture; sequential
tracking fixes that failure instead of relaxing geometric acceptance.

PhotoSurfaceGeometry intersects calibrated CPU-image rays in camera-pose metric
space. It requires baseline >=8 mm, parallax >=1.25 degrees, positive depth,
small ray separation, reprojection <=1.5 px at working resolution, and at least
six consistent foreground correspondences near the reticle. Pure rotation,
inconsistent matches and unsupported depth do not become numeric readings.
Measurements expire after 700 ms and must still project near the current reticle.
The source is photoTriangulatedSurface. This depends on ARCore's metric poses;
it is independent of its smoothed D16 depth, not independent of ARCore's tracking
scale or a clinically calibrated measurement.

For object recording, this supported surface can establish the guide's reference
without trusting an incorrect smoothed-depth inset selection. It then uses the
locked guide anchor to reject another surface. This does not alter photo-mesh
reconstruction, model geometry, head-marker design or environment fusion.

Host geometry checks passed. On S24 Ultra, PhotoSurfaceProbeTest passed the
synthetic textured plane at 0.29999977 m with 32 consistent correspondences;
four gradual steps to a 3 cm camera baseline, combined test processing ~81.8 ms.
The translated-pose/no-image-parallax case produced no surface. Test total .18 s.
This is synthetic correctness/performance, not actual camera accuracy or FPS.
Log build/distance-rgb-synthetic-device-test.log. Live box verification follows.
The revised guidance UI passed 8 layout/state tests and focused analyze.

Installed APK: build/app/outputs/flutter-apk/structura-rgb-distance.apk
SHA256, matched to phone base.apk:
a818c6120549695800b01738b8d0a28f91aff5890fee8ab39300d29f2f5c4ae2.
Host tests additionally passed camera translation with yaw and changing calibrated
focal length, invalid correspondence/scan line, backward intersection and tiny
baseline rejection. No physical 20--30 cm success is claimed from the synthetic result.


## Live RGB test and anchor revision (v5)

The user-authorized 40-second box test of v4 failed: 4 photo surface polls,
last accepted range 0.20148101 m, no stable reference and zero good guide events.
No confident raw-center samples. Computed center reached 13.049 m in preview
and ended at 9.891 m; these unsupported estimates were not shown as valid range.
Focus held for 189 distinct frames. Log: build/distance-rgb-box-live-test.log.
The screenshot was obtained after the test closed, so it does not verify reticle
alignment during this run. The earlier 4.793759 m translation diagnostic used
a cached world position; it cannot be treated as actual physical camera travel.

Review against https://developers.google.com/ar/reference/java/com/google/ar/core/Pose
identified a real defect in the new RGB fallback: world coordinates from old
frames were compared to the current frame. ARCore explicitly allows the world
coordinate system to change and requires anchors for positions kept across frames.
V5 keeps one reference-camera Anchor, converts every captured camera pose into
its local coordinate system, triangulates there, and transforms an accepted local
surface through the current anchor pose before range/reticle checks. The anchor
is detached on reset/close; measurements keep the existing 700 ms expiry.
The test harness translation diagnostic now uses an anchor too.
This addresses coordinate rebasing, not metric scale drift or unsupported depth.
The physical cause of the old erroneous smoothed depth remains unproven.

Added device regression for a simultaneous 4 m translation and rotation of
world coordinates: unchanged local camera baseline, reprojection and 30 cm range.
Geometry rejection logs now report parallax, ray-gap, intersection-range and
reprojection failures separately. Both device regressions passed on S24 Ultra
in 0.184 s (build/distance-rgb-anchor-device-test.log). Host primitives passed.
No additional camera-image accuracy is inferred from those synthetic regressions.

V5 profile APK: build/app/outputs/flutter-apk/structura-rgb-anchor-distance.apk
SHA256: 4d21916eb1f75a35e4565752d4bb55665469a83a1701831f0b8f28c1ac2dea23.
Installed successfully; installed base.apk SHA256 matches the artifact. The user
reported that another physical test is not currently possible. Live verification
of v5 therefore remains outstanding after the failed v4 test. No physical-range
success is claimed. No existing scan was deleted or reconstructed in this revision.
