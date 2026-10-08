# S23 Ultra bx1 regression and correction

Capture: `scan_20261008_144937`, name `bx1`, 55 posed photographs,
30 cm selection volume, Samsung SM-S918B. All reconstruction in this investigation
runs on the phone. The user authorized copying models, reports and exactly three
reference photographs: frames 0, 27 and 54. No additional photographs were copied.
Independent comparison outputs preserve the original models and selection pointer.

## Observed failure

Version 0.2.0 automatically selected the project's stereo/TSDF surface and used
OpenMVS only for texturing. This was a substantive change in geometry provider,
not merely a faster configuration of the full OpenMVS pipeline. The synthetic
regressions and export tests did not validate the quality of an actual S23 scan.
The phone result and production-viewer renders confirm that bx1 has a fragmented
surface; a sharp texture cannot repair it.

The original result, `openmvs-1791460209072`, took 159.673 seconds including
156.091 seconds of geometry preparation. Pose correction reached 24.9992 mm,
close to its 25 mm hard limit. Planar completion was enabled. Its supported
camera bearings have a largest gap of 312 degrees; this is evidence of incomplete
angular coverage, not a measurement of unseen surfaces or clinical accuracy.

Focus was actually locked at record start (`camera2SingleAfTrigger`,
`focusStateAtStart=locked`). The recording UI hid the focus indicator. The RGB
distance probe initially measured 0.18565 m, then lost reliable central tracks.
Do not interpret a missing distance as a failed focus lock, or use lens diopters
as a calibrated distance sensor.

## Changes in 0.2.1+3

* Restore full OpenMVS depth estimation, graph-cut surface reconstruction and
  photo-atlas texturing for default ARM64 stationary-object completion. The
  ordinary saved-object rebuild button uses the same full pipeline. Its working
  depth-image budget is 640 pixels; the explicit details option retains 960.
  Original photographs and the textured GLB remain separate from the memory-limited
  preview. Mesh refinement remains disabled because prior runs stretched edges.
* Keep the custom lightweight surface as an explicitly experimental option.
  Do not silently select it for a normal object scan. Head/environment paths
  retain their existing, separate implementations.
* Initialize ordinary photo feature tracks from a consensus of calibrated ray
  pairs: at least 8 mm baseline, 0.01 rad parallax, three supported observations,
  60% support and at most 8 px initial reprojection error. Up to 32 hypotheses
  sample the ranked pair range. Previously the whole match union was triangulated
  before accepting median errors up to 50 px and observations up to 100 px; a
  repeated printed label could therefore distort camera optimization. Head-cap
  initialization is unchanged. Final refinement's 2.5 px rejection stays in place.
* RGB guidance v6 refreshes a reference whose valid corners have left the
  reticle. Previously those corners could hold an unusable reference for 45 s.
  Previously triangulated landmarks can maintain range at rest only with six
  fresh, forward/backward-consistent image tracks and current reprojection checks.
  Blank images and old measurements cannot refresh range. The 700 ms TTL remains.
* Show the measured focus-lock state during recording, independently from range.
  Retain the animated distance arrow and locked reference band. Unknown range
  uses a neutral indication and no number; measured in-range tracking is green
  and out-of-range/lost tracking is red. No guessed distance or fake green state.
* Show measured native dense-stage progress as `n%` during normal capture
  completion as well as saved-model rebuilding. Counts from OpenMVS are not
  labeled as photograph counts, and elapsed time never drives the percentage.

## Independent phone comparisons

| Result | Configuration | Total time | Visual assessment |
| --- | --- | --- | --- |
| `openmvs-1791460209072` | 0.2.0 custom stereo/TSDF + OpenMVS texture, planar completion | 159.673 s | Fragmented, unacceptable |
| `phone-replay-1791461418067` | Custom surface, pose refinement off, planar completion off | 123.246 s | Fragmented, unacceptable |
| `openmvs-1791461613080` | Full OpenMVS, 640 px, old feature initialization, mesh refinement off | 281.706 s | More continuous but still distorted; not accepted |
| `openmvs-1791462164382` | Full OpenMVS, 640 px, calibrated-ray consensus initialization | 235.611 s | Front label/surface clearer, but edges/background still distorted; not accepted as a complete usable object |

Changing both pose refinement and planar completion in the second comparison
does not isolate either variable. The last two runs differ in feature initialization;
the 640 px budget and disabled mesh-refinement settings are identical.

## Verification and limits

Local native tests exercise the actual photo engine and reject inconsistent-ray
unions and zero-baseline tracks. A repeated-label synthetic regression recovers
the known 3D points and preserves true camera positions before bundle adjustment.
Production OpenCV tracker host tests check stationary rejection, reacquisition,
range continuity at rest and blank-image rejection. These are synthetic tests,
not physical S23 range-accuracy measurements. Flutter regressions cover the full
pipeline route, visible lock state, guide colors, textured finish/reopen and export.

109 Flutter tests passed with native mesh fixtures enabled. Seven Android tests
passed on SM-S918B without opening the camera: three production RGB-probe tests,
streaming photo selection, cancellation-before-binding, environment-worker reuse
and cache validation. Native C++ geometry/outlier tests and the production engine
synthetic replay passed. Static analysis has no errors/warnings, with existing
style infos remaining. Profile APK built and version 0.2.1/code 3 was confirmed
installed. These passes establish the tested behavior, not an excellent scan.

The robust-input full replay used 514 sparse tracks, 489 inside the target volume,
and produced 241562 dense points / 56734 triangles / two texture atlases. The old
full replay used 476 sparse tracks, 244 in the target volume. The time reduction
from 281.706 to 235.611 seconds is one sequential comparison, not a statistically
established performance guarantee. Originals and selected-model pointer passed
the phone replay's before/after hash checks. The latest successful comparison is
available through the app's saved OpenMVS result button, without overwriting the
original selected model.

Logs and copied comparisons are under `build/engine-revision/` and
`build/capture-diagnostics/scan_20261008_144937/`. No elapsed time from this one
55-photo capture is a promise for larger scans. The photo-quality selector remains
v2; it did not reject any bx1 photograph, so its blur/redundancy effectiveness is
not established by this capture. A camera retest and new capture are still needed.

The bundled native library is pinned OpenMVS 2.3.0. It is not the current develop
checkout's newer `CreateStructure`/`ExtractKeyframes` implementation. Upstream
documentation was checked again:
[Usage](https://github.com/cdcseacave/openMVS/wiki/Usage),
[Building](https://github.com/cdcseacave/openMVS/wiki/Building).
The current frontend uses metric AR camera poses and the project's photo-feature
initialization. No result here establishes complete 360-degree geometry, head
measurements or clinical suitability.
