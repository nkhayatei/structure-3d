# Surface reconstruction and clinical readiness

All reconstruction remains on the phone. A successful mesh export, a fine voxel
spacing, and an attractive render are not evidence of measurement accuracy.
No clinical accuracy or neonatal use has been validated in this project.

## Implemented engineering changes

The object photo engine selects overlapping cameras by target parallax and
camera geometry across the whole recording, including revisited views. It still
requires two independent depth agreements, now with a round-trip reprojection
check. Inverse-depth peaks are refined between the sampled planes; agreement
depths are combined with a median. Projective TSDF integration interpolates
locally measured depth only with at least three valid corners and rejects depth
discontinuities. It does not close missing surfaces by assuming a head shape.
Supported photo tracks also refine centred captures against bounded metric AR
priors. Captures without enough tracks retain their supported AR aim instead
of failing solely because optional camera refinement cannot run.

The shared photo/environment TSDF extractor uses conforming marching
tetrahedra, interpolated edge crossings and shared vertices. Each tetrahedron
requires four observed finite samples; unobserved space stays open. Near-zero
grid samples are canonicalised consistently across incident edges. Synthetic
checks require a fully observed sphere to have exactly two faces per edge and
outward normals. Capacity truncation is retained as an explicit mesh flag and
shown in the surface report, separately from display/cleanup decimation.

The curved/head capture setting disables planar completion. It is a static-object
engineering mode, suitable for developing against phantoms/mannequins; it does
not track a moving infant's head. The environment path uses ARCore Raw Depth;
its shared surface extractor and viewer are also tested independently. Curved
and flat geometry require different completion settings.

Surface topology is assessed in a Dart isolate for the displayed mesh, on both
mobile platforms: connected components, largest component by surface area,
boundary edges, non-manifold edges, and invalid triangles. Photo reports also
retain supported camera-bearing gaps and points close to the selection boundary.
These are diagnostic facts, not a confidence percentage or a clinical pass.
The colour display previously labelled Confidence is now correctly labelled
Height; no arbitrary green surface is presented as measured confidence.

The synthetic native regression covers camera revisits, metric plane depth,
zero-baseline rejection, occlusion, supported planar completion, and measured
sphere depth fused without planar completion. Its numerical errors evaluate
the algorithm with ideal synthetic inputs, not a real phone's clinical accuracy.

## Evidence and limitations

[ARCore Raw Depth documentation](https://developers.google.com/ar/develop/java/depth/raw-depth)
distinguishes measured/confident raw pixels from smoothed full depth, and notes
that textureless surfaces can have zero confidence. Raw Depth support alone does
not establish a precision suitable for cranial measurements.

[Smartphone Photogrammetric Assessment for Head Measurements](https://pmc.ncbi.nlm.nih.gov/articles/PMC10648760/)
evaluates a coded-cap workflow on a mannequin, with repeated measurements and a
reference 3D scanner. That work uses a different acquisition/reconstruction
system, including cloud processing. Its accuracy results cannot be transferred
to this app, this phone, or an unmarked moving head. The app will retain its
on-phone processing requirement.

## Required validation before neonatal clinical use

1. Define the clinical measurements and acceptable errors with the clinical
   team, including complete-head coverage and permissible missing regions.
2. Validate camera calibration, metric scale, reconstruction, and exports on
   traceable rigid phantoms. Use curved head phantoms as well as flat objects.
3. Compare reconstructed surfaces and derived measurements with a calibrated
   reference scanner. Report bias, repeatability, absolute surface error
   quantiles, missing surface area and failure rates. Do not rescale a model to
   fit the reference and then claim its original scale was accurate.
4. Repeat across operators, Android/iPhone devices, distances, lighting, skin
   appearances, hair and occlusions. Preserve raw captures, settings and software
   versions for every validation run, subject to the applicable data permissions.
5. Develop and validate object-relative motion tracking/compensation or an
   acquisition method that meets the motion tolerance. AR world camera poses
   assume stationary geometry; the present static-photo mode is insufficient for
   an unconstrained moving infant. Unsupported reconstruction must fail or show
   incomplete evidence rather than produce a guessed closed skull.
6. Validate repeatable anatomical landmarks and the actual clinical indices
   separately from meshing. Bounding-box dimensions are not cranial indices.
7. Validate the iOS acquisition path on actual hardware, including calibration
   and depth semantics. The shared viewer/report code does not by itself validate
   an iPhone sensor or establish Android/iOS measurement equivalence.

Real clinical use remains outside the verified capabilities of the current build.
