# Scanning references and applicability

## GeoPlanIT building/site review

[iPhone12 Pro LiDAR Apps for Scanning Buildings and Sites](https://www.geoplanit.co.uk/?p=5638),
Elliot Hartley, published 2020-11-10, updated 2020-12-22, is a first-hand application
review. It compares visible building/site scans and export workflows, including
3D Scanner App, Polycam, point-cloud apps and floor-plan apps. It does not supply
reconstruction source code, an SDK, infant head measurements or controlled
accuracy validation. Its historic pricing and application availability must not
be used as current purchasing information.

Useful to this project: an environment-mode output/workflow benchmark, retention
of source photographs, and separate treatment of point clouds, surface meshes and
exports. It cannot establish cranial accuracy or repair Android photo matching.
The article's iPhone LiDAR hardware also differs from the S24 Ultra capture path.

[Google's Depth API documentation](https://developers.google.com/ar/develop/depth)
describes depth from motion, optional fusion with supported hardware depth, and
imprecise measurements on surfaces with few features. Increasing smoothing or
closing a mesh is not evidence that an unseen surface was measured.

## Local comparison target, 2026-10-05

The user confirmed there is no captured SC20 head scan: the cloth cap has not
been made. Physical cap/head reconstruction remains unverified. Printed raster
decoder fixtures and ideal synthetic geometry checks are not a substitute.

Six saved Android packages were inventoried through metadata. The latest box
package is `scan_20261005_014228` (`box2`, 151 posed photos). Its original photo
report has 198,975 sampled points and 75,505 triangles, a supported camera-bearing
gap of 7.63 degrees, but the mesh includes the support table and a reflected image
below it. Reviewing three reference JPEGs and the actual geometry confirmed a
glossy tabletop. Point counts and orbital coverage do not grade visual fidelity.

The revised static-object path isolates a measured support plane only if it is
near-horizontal, below the aimed target, spans most of the selection, and has
far-field observations in all four quadrants. It removes both the table and
depth below it before TSDF integration and planar completion. It does not fit a
cuboid or synthesize hidden faces. Thin targets and incomplete support receive
no cut, and this operation is disabled for head-cap reconstruction. The reported
clearance is a removal band; it can omit a few millimetres at the contact line.

After the geometric cut, images with sufficient measured foreground and table
background seeds use OpenCV GrabCut to reject remaining background depth along
RGB boundaries. Labels only remove already measured depth, never create or fill
surface geometry. Views with insufficient seeds skip this step. Objects with
similar colours to the background can still be poorly separated. A bright or
reflective surface remains a difficult capture condition; this is not a guarantee
of arbitrary-object reconstruction accuracy.

The planar-patch sampler previously accepted matching RGB colours when the
source depth was zero. That allowed a fitted hull to extend a flat patch through
unmeasured pixels and caused conspicuous wings in the box comparison. Patch
vertices now require locally supported depth and metric agreement in at least
two source photos, in addition to colour agreement. A same-colour/zero-depth
regression fixture must produce zero added triangles. Head mode continues to
disable planar completion entirely.

All replays use the production native adapter on the phone, in distinct
`phone-replay-*` directories. Original photos and models are preserved. Desktop
inspection only reads and renders the recorded geometry.

## Qlone comparison, verified 2026-10-05

[Qlone's official FAQ](https://www.qlone.pro/faq) distinguishes mat-guided
on-phone scanning from its mat-free cloud reconstruction. It documents an AR
dome capture guide, merging two scan orientations, and mesh/texture editing
tools. Its public pages do not disclose the reconstruction implementation;
these workflow features cannot establish its proprietary algorithms or accuracy.
The mat-free result is not an appropriate performance comparison for this
project's requirement that all reconstruction runs on the phone.

Local implementation review: Structura stores/interpolates measured vertex
colours (`COLOR_0`); its current mesh/viewer/export path has no UV photographic
texture atlas. Improving visual detail needs a separately implemented atlas,
visibility/occlusion-aware camera selection and compatible rendering/export.
This must follow usable surface geometry: a texture cannot repair missing or
misplaced faces. Neither a Qlone-style texture pipeline nor marker-mat object
tracking has been implemented by this reference review.

For the user's three modes, static-object mat guidance, SC20 cap landmark
tracking and environment capture have different reference geometry. A stretchy
cap's marker IDs may aid correspondence; its printed spacing is not a rigid
metric reference. The actual cap/head path still needs a physical capture and
independent dimensional validation; a visually smooth result is insufficient.

### Face-rendering comparison, verified 2026-10-06

The current [developer App Store description](https://apps.apple.com/gb/app/qlone-3d-scanner/id1229460906)
documents 4K Photo mode, texture editing and face-scanning improvements in Photo
mode. [Qlone Dental Pro](https://www.qlone.pro/dental) is separately marketed
for face scans and dental CAD. These sources do not identify the proprietary
reconstruction code, renderer engine or a specific sensor used for the user's
face screenshot. A screenshot of skin detail does not independently establish
untextured surface accuracy or full-head coverage.

Structura's reviewed native reconstruction uses OpenCV feature matching, stereo
and depth fusion. `lib/ui/mesh_view.dart` uses a software surface renderer, and
`lib/ui/surface_rasterizer.dart` interpolates vertex colours. The glTF exporter
has COLOR_0 but no photographic TEXCOORD_0/baseColorTexture path. An AI coding
assistant does not itself supply a trained 3D reconstruction model at runtime.
A photographic UV atlas and compatible GPU viewer/export are separate missing
work, alongside improving measured coverage and camera/depth consistency. GPU
rendering alone cannot repair absent geometry. No texture or reconstruction
quality improvement is claimed by today's capture-guidance changes.
