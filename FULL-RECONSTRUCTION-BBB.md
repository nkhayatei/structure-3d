# Full OpenMVS reconstruction: bbb

The improved full result on the S24 Ultra is the baseline, not the lighter
TSDF/photo-texture workflow. All reconstruction below runs on the phone.
Downloaded meshes are used only for inspection and the production-viewer render.

## Preserved baseline

- Capture: `scan_20261005_144827`, bbb, 79 photos, 0.25 m capture volume.
- Successful user result: `openmvs-1791336246749`.
- Total: 970.8406 seconds (16 minutes 10.84 seconds).
- Dense depth: 864.127 seconds; graph-cut mesh: 33.3868 seconds;
  texture/export: 51.9688 seconds.
- 118,162 vertices, 235,933 faces; longest edge: 235.606 mm.
- Mesh refinement was already off, so this deformation was not RefineMesh.

## Changes

1. Remove extreme graph-cut bridge faces before photo texturing. The threshold
   is six times the 95th-percentile edge length, with a 10 mm floor. If more
   than 1% of faces would be removed, skip this operation. Rebuild adjacency
   before deleting unreferenced vertices. Do not smooth or move measured points,
   decimate the model, fill holes, or discard small measured components.
2. Project the entire oriented capture volume into each reference camera. Pad
   its convex projection by at least 32 pixels / 8% of image width. Use the
   existing OpenMVS segmentation-mask machinery for depth estimation only;
   restore full-photo visibility for texturing. A volume intersecting the
   near plane retains the entire frame. The bbb masks alone exclude only about
   1.9% of pixels, so this is not the principal speed improvement for this scan.
3. Cache reference-pixel smoothness and depth-prior factors once per hypothesis,
   retaining the original arithmetic order, NCC samples, iteration count and
   geometric consistency passes. A native reference switch verifies actual
   ScorePixel outputs bitwise on 10,000 textured multi-view hypotheses.
4. For bounded captures with at least 60 photos and 100 stable target tracks,
   choose depth-reference photos by sparse-track support and angular novelty.
   Stable anchors must appear in at least four original photos. Keep at least
   32 / 50% of calibrated photos and at least 99.5% two-view anchor support;
   every omitted viewing direction must
   remain within 8 degrees of a retained direction. Add photos until these
   requirements hold; fall back to all photos when they cannot be met.
   Remove discarded view references from sparse tracks and preserve original
   image indices. Restore every original calibrated photo for final texturing.
   A further v3 safeguard retains **all** depth references if stable anchors
   represent less than 60% of target tracks. The 34-reference tt experiment
   lost measured regions with only 725 stable anchors / 1,780 tracks (40.7%);
   the tested bbb ratio is 7,142 / 9,424 (75.8%). Native fixtures check the
   actual replay counts and preservation of a weak-anchor 60-camera scene.
5. Keep the visible reconstruction activity's screen awake until job completion
   or cancellation, restoring the previous window flag afterward. CPU wake
   protection lasts for the job rather than silently expiring at 20 minutes.
   A background activity still follows normal Android scheduling policies.

Four depth workers were trialed but reverted: they did not deliver a useful
speed improvement on this phone. OpenMP, OpenCV and PatchMatch remain bounded
to two workers. Two exploratory full trials were deliberately stopped by the
developer; their failure logs are not completed performance measurements.
The final phone benchmark uses a visible activity and checks screen-flag cleanup.

## Conservative correction of the existing full result

Result `openmvs-1791338057806` reuses the already computed phone geometry and
rebuilds its texture. It completed in 48.6587 seconds, which is **not** a fresh
depth reconstruction time.

- Removed 227 extreme faces and 29 unreferenced vertices.
- Retained 118,133 vertices and 235,706 faces.
- All retained coordinates match the baseline bit-for-bit.
- Longest edge fell from 235.606 mm to 12.642 mm.
- Original models, texture files and the primary saved-model selection were
  verified unchanged by the phone recovery test.

## Fresh selected-reference benchmark

The first selection trial (`openmvs-1791339137055`) retained 71 of 79 depth
references, requiring 99% two-view and 95% three-view support for all target
tracks. It took 873.1294 seconds (14 minutes 33.13 seconds), only 10.06% faster
than the full baseline. Dense depth took 771.515 seconds. It removed 219 extreme
faces and retained 116,163 vertices / 231,772 triangles.

The production viewer rendered this result successfully. Sampled bidirectional
vertex distances against the corrected baseline had medians about 0.46 mm,
95th percentiles about 1.14 / 1.11 mm, and more than 99.6% within 3 mm. These
compare computed outputs, not physical or clinical accuracy. Rare two/three-photo
tracks forced too many references to remain.

The stable-anchor v2 fresh result is `openmvs-1791380433446`:

- Total 530.8048 seconds (8 minutes 50.80 seconds), **45.33% faster** than the
  preserved full baseline. Input preparation 21.1951 seconds, dense 442.762,
  mesh 25.8072, texture/export 40.8854 seconds.
- 49/79 depth references; all 79 photos remain available for texture.
- 7,142 stable anchors out of 9,424 target tracks. Two-view anchor coverage
  99.5099%; three-view coverage 87.7905% (diagnostic, not a selection requirement).
- 1,449,664 dense points, 112,127 vertices, 223,638 faces, one 2048 texture atlas.
  Peak worker RSS 1,024,540 KiB versus 1,365,876 KiB for the 71-reference trial.
- Removed 179 extreme bridge faces. Longest edge 13.402 mm, compared with
  235.606 mm in the untouched baseline. Fresh stochastic reconstruction changes
  coordinates; the bitwise preservation claim applies only to geometry recovery.
- Compared with the corrected baseline, 8,000 sampled vertices in each direction
  had median nearest-vertex distances 0.513 / 0.510 mm and 95th percentiles
  1.331 / 1.374 mm. 99.34% / 99.03% were within 3 mm. These are output comparisons,
  not physical measurement accuracy.
- The actual production viewer rendered the textured model successfully. The
  ashtray body and photo texture remain recognizable, and the giant bridge is
  gone. Cropped table edges and small surface defects remain; this is not a
  perfect watertight object or a clinically validated scan.
- Both Android tests passed, including the 10,000 depth-score comparisons,
  full worker completion, unchanged primary-file hashes, and restoration of
  the previous keep-screen-on flag. No fresh timing uses cached geometry.

Local diagnostics: `build/capture-diagnostics/scan_20261005_144827/openmvs-1791380433446/`.
Phone test: `build/bbb-full-target-v2-fresh-test.log`.

Build artifact: `build/app/outputs/flutter-apk/structura-full-target-preview.apk`.
The measured v2 APK SHA-256 was
`54fa84611e90fe083a5d04a4bd6104d4a49048d51c5a3eebcc00091492eade5e`.
The final v3 safeguard APK SHA-256 is
`fa1c1271b7180a892a9af756449d0b5e2c57418bfd593a8ecd91671b35a28b32`.
Its packaged native library was checked against the freshly stripped build.
Native changes are in `openmvs_target_budget.h` / `openmvs_bridge.cpp`.
The upstream depth-cost optimization is reproducible through
`tools/openmvs/patch_android.py` against the pinned OpenMVS checkout.
