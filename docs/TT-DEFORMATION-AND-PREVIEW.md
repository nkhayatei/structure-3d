# tt: deformation and preview memory investigation (2026-10-07)

## Fresh reconstruction with the guarded engine

Final result `openmvs-1791381674331` was reconstructed from the original phone
photos, using the original 0.3 m capture volume. It finished in **754.770 seconds
(12 minutes 34.77 seconds)**, 47.46% faster than the 1,436.659-second reported
full result below. This is a fresh full reconstruction, not geometry recovery.

- 68/68 depth references retained. Only 725 of 1,780 target tracks are stable
  four-photo anchors, so v3's minimum 60% anchor-share guard disables reference
  reduction for this capture. All original photos also remain for texture.
- Preparation 23.459 s; dense depth 632.812 s; mesh 35.103 s;
  texture/export 63.251 s. Refinement remains off.
- 1,352,659 cloud points, 130,479 vertices, 258,428 triangles, three 2048 atlases.
  Worker peak RSS 1,529,392 KiB. Native cleanup removed 2,147 extreme bridge
  faces without smoothing measured coordinates. Longest mesh edge is 18.554 mm,
  versus 969.480 mm in the old refined output.
- Model spans are 0.244 / 0.300 / 0.255 m. Compared with the previous unrefined
  recovery, 8,000 sampled vertices in each direction have median nearest-vertex
  distances about 0.426 mm and 95th percentiles 5.319 / 5.399 mm. These compare
  stochastic outputs, not physical/clinical measurement accuracy.
- Two native/worker Android tests passed: sparse-anchor fallback preserves
  evidence, 10,000 cached depth scores match the reference bitwise, original
  primary-file hashes remain unchanged, and the window awake flag is restored.
  A separate saved-output test validated embedded GLB photo texture and UVs.
- The production viewer renders the completed result. Giant stretched spikes
  are gone, but background fragments, missing surfaces and uneven geometry
  remain. This capture is still not a clean complete object scan.
- The final tt result was opened on S24 Ultra. Points, Wire, Height and Solid
  were exercised twice, with application PID 19995 unchanged in all eight
  samples. Sampled RSS ranged from 533,508 to 658,892 KiB. The app remained in
  the final Solid preview. This short check does not prove long-session stability.
  Screenshots and samples: `build/tt-target-v3-preview-smoke/`.

An earlier v2 experiment, `openmvs-1791380991146`, selected 34/68 references and
finished in 375.575 seconds. Its 818,419-point model lost measured regions:
sampled old-to-new distances had p95 29.2 mm and only 67.9% within 3 mm.
It is retained as a diagnostic trial, **not** the recommended final tt result.
This failure prompted the automatic weak-anchor guard. The bbb capture has
75.8% stable anchors and retains the successful faster reference selection.

Diagnostics: `build/capture-diagnostics/scan_20261006_045447/openmvs-1791381674331/`,
`build/tt-full-target-v3-fresh-test.log`, and `build/tt-full-target-v3-render.log`.
Installed profile APK SHA-256:
`fa1c1271b7180a892a9af756449d0b5e2c57418bfd593a8ecd91671b35a28b32`.

## Earlier reported result

The reported result is `scan_20261006_045447/openmvs-1791326619950`.
It completed on S24 Ultra in 1,436.659 seconds with 68 photos, 1,311,826 dense
points, 262,330 refined triangles and 32 source texture atlases. This result
does not meet the static-object reconstruction quality goal.

## Observed deformation

The phone's preserved `unrefined.ply` was compared with its final STM mesh.
No photo reconstruction was performed on the PC. The same production viewer
rendered the already computed result and reproduced the long grey spikes.

| Measurement | Before mesh refinement | After mesh refinement |
|---|---:|---:|
| X/Y/Z span (metres) | 0.248 / 0.299 / 0.298 | 1.100 / 0.965 / 0.531 |
| Vertices outside the selected 0.3 m volume (+1 mm) | 0 | 468 |
| Longest edge (metres) | 0.278 | 0.969 |
| Faces with an edge longer than 3 cm | 872 | 5,044 |

This establishes that refinement introduced large deformations. It does not
establish that the initial mesh is accurate: its long unsupported faces and
background capture remain concerns.

The native adapter now checks refined vertices against the pre-refinement
bounds, allowing a small per-axis margin (2 mm or 2% of the original span,
whichever is larger). Escaped or nonfinite vertices reject the entire refined
candidate; the preserved original mesh is loaded before generating fresh UVs
and texture. Reports record rejection and escaped-vertex count. This is an
expansion guard, not proof of clinical accuracy or an in-volume quality test.

The recovery path writes a separate result from the preserved unrefined geometry,
with newly computed UVs/texture. It reuses calibration and dense-cloud files and
does not estimate depth or refine the mesh again. The original result and the
capture's selected model remain unchanged. Native recovery runs in the same
cancellable reconstruction service as other jobs.

## Observed preview crash

Android recorded the application exit at 02:09 as `LOW_MEMORY`. lmkd reported
7,433,604 KiB RSS at termination. Atlas decode logs reached 32/32 before the
failure. Atlas preview RGBA was bounded to 32 MiB, so this alone is not evidence
that atlas decoding caused the multi-gigabyte spike.

The point display path recorded one Canvas rectangle per point without a point
budget, including the automatic fallback for large wireframe meshes. For this
result that means more than 1.3 million graphics commands per frame. This is a
specific unbounded display-list/GPU allocation path; its causal contribution
still requires verification on the phone.

Point and large-mesh fallback previews now rasterize points to a fixed-size RGBA
image in a background isolate, with a per-pixel depth buffer. The Canvas receives
one image, retaining every measured input point for depth testing. The emergency
direct-Canvas path is limited to 50,000 sampled points and skips offscreen values.
Point requests omit atlas buffers, and textured surface requests omit the unused
dense cloud from isolate messages. Exported geometry and source texture files
are not reduced. Physical-height coloring remains available.

## Checks

- Thirteen Dart raster/texture tests passed, including a 1,311,826-point input,
  order-independent nearest-point color, clipping and UV regressions.
- Analysis of the new raster/test/review files is clean. `mesh_view.dart` retains
  nine pre-existing deprecation/const information-level diagnostics.
- Native geometry-guard test ran on S24 Ultra: millimetre corrections accepted;
  the actual tt spike coordinates and nonfinite vertices rejected.
- Native library, profile APK and instrumentation package built successfully.
- Final APK installed using `--no-streaming` after an earlier streamed transfer
  stalled. No active phone reconstruction was interrupted by this installation.
- Phone-only recovery completed in 573.782 seconds in the instrumentation test.
  Native texture generation took 572.291 seconds. This is not an end-to-end
  speed improvement: depth and mesh estimation were skipped, and the candidate
  geometry differs from the original refined result.
- The separate recovered result is `openmvs-1791329235789`: 127,288 vertices,
  253,429 triangles and five atlases. Every vertex remains inside the selected
  0.3 m volume (+1 mm). The recovery test verified unchanged hashes for the
  original mesh/cloud, source output, UVs and selected-model pointer.
- Actual S24 Ultra preview exercised Points, Wire, Height and Solid twice.
  All eight samples retained application PID 28616; sampled RSS ranged from
  637,680 to 743,368 KiB. No application restart occurred. This smoke test used
  the recovered five-atlas result, not the previous 32-atlas result, and sampled
  RSS does not establish the peak between samples or long-session stability.
- Phone screenshots confirm that the large refinement spikes are gone, but
  background points, unsupported surfaces and distorted texture are still
  present. Neither the model-quality goal nor acceptable reconstruction time
  has been achieved. The bounded point preview is verified for this test;
  the earlier low-memory crash is not proven universally resolved.

Diagnostics: `build/capture-diagnostics/scan_20261006_045447/`,
`build/tt-recovery-phone-test.log`, `build/tt-render-tests.log`, and
`build/tt-refinement-guard-test.log`, and `build/tt-preview-smoke/` (phone
  screenshots and memory samples).
