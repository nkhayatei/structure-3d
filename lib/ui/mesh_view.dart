import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import 'package:vector_math/vector_math_64.dart' as vm;

import '../model/scan.dart';
import 'camera_math.dart';
import 'surface_rasterizer.dart';

/// How the mesh is drawn in [MeshView].
enum ShadeMode { solid, wireframe, points, heatmap }

extension ShadeModeLabel on ShadeMode {
  String get label => switch (this) {
        ShadeMode.solid => 'Solid',
        ShadeMode.wireframe => 'Wire',
        ShadeMode.points => 'Points',
        ShadeMode.heatmap => 'Height',
      };
  IconData get icon => switch (this) {
        ShadeMode.solid => Icons.view_in_ar,
        ShadeMode.wireframe => Icons.grid_3x3,
        ShadeMode.points => Icons.grain,
        ShadeMode.heatmap => Icons.thermostat,
      };
}

/// Start from an actually captured camera bearing instead of an arbitrary
/// world direction that may expose the unobserved backside of an open scan.
({double yaw, double pitch}) initialSurfaceOrbit(Scan scan) {
  final report = scan.reconstructionReport;
  final camera = report?['previewCameraPosition'];
  final target = report?['center'];
  if (camera is List &&
      target is List &&
      camera.length == 3 &&
      target.length == 3 &&
      [...camera, ...target].every((v) => v is num && v.isFinite)) {
    final direction = vm.Vector3(
      (camera[0] as num).toDouble() - (target[0] as num).toDouble(),
      (camera[1] as num).toDouble() - (target[1] as num).toDouble(),
      (camera[2] as num).toDouble() - (target[2] as num).toDouble(),
    );
    if (direction.length > 1e-6) {
      return (
        yaw: math.atan2(direction.x, direction.z),
        pitch: math
            .asin((direction.y / direction.length).clamp(-1, 1))
            .clamp(-math.pi / 2 + .05, math.pi / 2 - .05)
      );
    }
  }
  return (yaw: .6, pitch: .5);
}

/// An interactive, dependency-light 3D view of a scan.
///
/// This is a **software renderer** (CustomPainter): it projects the mesh through
/// an orbit camera. Solid surfaces use a pixel depth buffer in a background
/// isolate; wireframes use canvas edges. No platform-specific GPU plugin, so
/// it runs identically on iOS + Android + the simulator, and a
/// `RepaintBoundary → toImage` gives us the Photos render for free.
///
/// It's tuned for the scan sizes people actually export (after Optimize, tens of
/// thousands of triangles). Above [maxTrianglesForSolid] it auto-drops to points
/// so the UI stays responsive; the real export is unaffected.
class MeshView extends StatefulWidget {
  const MeshView({
    super.key,
    required this.scan,
    this.mode = ShadeMode.solid,
    this.background = const Color(0xFF0A0C10),
  });

  final Scan scan;
  final ShadeMode mode;
  final Color background;

  /// Above this, solid/wire fall back to point rendering for responsiveness.
  static const int maxTrianglesForSolid = 200000;

  /// Preserve photo-atlas surfaces in the background rasterizer. Wireframes
  /// retain their smaller UI-thread budget; exports keep their full topology.
  static int triangleLimit(MeshData mesh, ShadeMode mode) =>
      mesh.photoTexture != null &&
              (mode == ShadeMode.solid || mode == ShadeMode.heatmap)
          ? 500000
          : maxTrianglesForSolid;

  @override
  State<MeshView> createState() => _MeshViewState();
}

class _MeshViewState extends State<MeshView> {
  // orbit camera state (held; no snap-back)
  double _yaw = 0.6;
  double _pitch = 0.5;
  // Zoom factor around a FOV-fit framing: 1.0 = the whole model just fits;
  // <1 zooms out, >1 zooms in. (Not a raw distance — the painter converts it to
  // a camera distance that always frames the bounding sphere.)
  double _distance = 1.0;
  vm.Vector2 _pan = vm.Vector2.zero();
  bool _interacting = false;

  // gesture bookkeeping
  double _startYaw = 0, _startPitch = 0, _startDist = 0;
  vm.Vector2 _startPan = vm.Vector2.zero();
  Offset _lastFocal = Offset.zero;

  @override
  void initState() {
    super.initState();
    final orbit = initialSurfaceOrbit(widget.scan);
    _yaw = orbit.yaw;
    _pitch = orbit.pitch;
  }

  @override
  void didUpdateWidget(MeshView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.scan.id != widget.scan.id) {
      final orbit = initialSurfaceOrbit(widget.scan);
      _yaw = orbit.yaw;
      _pitch = orbit.pitch;
      _distance = 1;
      _pan = vm.Vector2.zero();
    }
  }

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onScaleStart: (d) {
        setState(() => _interacting = true);
        _startYaw = _yaw;
        _startPitch = _pitch;
        _startDist = _distance;
        _startPan = _pan.clone();
        _lastFocal = d.localFocalPoint;
      },
      onScaleUpdate: (d) {
        setState(() {
          if (d.pointerCount >= 2) {
            // pinch → zoom (factor around the fit framing); two-finger drag → pan
            _distance = (_startDist * d.scale).clamp(0.3, 6.0);
            final dp = d.localFocalPoint - _lastFocal;
            _pan = _startPan + vm.Vector2(dp.dx, dp.dy) * 0.002 / _distance;
          } else {
            // one finger → orbit
            final dp = d.localFocalPoint - _lastFocal;
            _yaw = _startYaw + dp.dx * 0.01;
            _pitch = (_startPitch + dp.dy * 0.01).clamp(
              -math.pi / 2 + 0.05,
              math.pi / 2 - 0.05,
            );
          }
        });
      },
      onScaleEnd: (_) => setState(() => _interacting = false),
      child: ClipRRect(
        borderRadius: BorderRadius.circular(16),
        child: Stack(
          children: [
            Positioned.fill(
              child: Builder(
                builder: (context) {
                  final painter = _MeshPainter(
                    scan: widget.scan,
                    mode: widget.mode,
                    yaw: _yaw,
                    pitch: _pitch,
                    distance: _distance,
                    pan: _pan,
                    background: widget.background,
                    interacting: _interacting,
                  );
                  final surface = widget.mode == ShadeMode.solid ||
                      widget.mode == ShadeMode.heatmap;
                  final points = widget.mode == ShadeMode.points ||
                      widget.scan.mesh.isEmpty ||
                      widget.scan.mesh.triangleCount >
                          MeshView.triangleLimit(widget.scan.mesh, widget.mode);
                  return points ||
                          (surface &&
                              !widget.scan.mesh.isEmpty &&
                              widget.scan.mesh.triangleCount <=
                                  MeshView.triangleLimit(
                                      widget.scan.mesh, widget.mode,))
                      ? _DepthSurface(painter: painter)
                      : CustomPaint(painter: painter);
                },
              ),
            ),
            Positioned(
              bottom: 12,
              right: 12,
              child: _ViewSnapButtons(
                currentYaw: _yaw,
                currentPitch: _pitch,
                onSnap: (y, p) {
                  setState(() {
                    _yaw = y;
                    _pitch = p;
                    _pan = vm.Vector2.zero();
                    _distance = 1.0;
                  });
                },
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Keep one raster task in flight and coalesce gesture updates. The expensive
/// pixel/depth work never blocks Flutter's UI isolate.
class _DepthSurface extends StatefulWidget {
  const _DepthSurface({required this.painter});
  final _MeshPainter painter;
  @override
  State<_DepthSurface> createState() => _DepthSurfaceState();
}

class _DepthSurfaceState extends State<_DepthSurface> {
  ui.Image? _image;
  _MeshPainter? _displayed;
  (_MeshPainter, Size)? _pending;
  (_MeshPainter, Size)? _last;
  bool _running = false;
  Object? _error;

  void _queue(_MeshPainter painter, Size size) {
    if (size.isEmpty) return;
    final last = _last;
    if (last != null && last.$2 == size && !painter.shouldRepaint(last.$1)) {
      return;
    }
    _last = (painter, size);
    _pending = (painter, size);
    if (_running) return;
    _running = true;
    WidgetsBinding.instance.addPostFrameCallback((_) => _render());
  }

  Future<void> _render() async {
    while (mounted && _pending != null) {
      final (painter, size) = _pending!;
      _pending = null;
      try {
        final resolution = surfaceRasterSize(
          size,
          View.of(context).devicePixelRatio,
          interacting: painter.interacting,
        );
        final width = resolution.$1, height = resolution.$2;
        final pointFrame = painter.mode == ShadeMode.points ||
            painter.scan.mesh.isEmpty ||
            painter.scan.mesh.triangleCount >
                MeshView.triangleLimit(painter.scan.mesh, painter.mode);
        final mesh = painter.scan.mesh;
        // Point frames do not need atlas data; photo surfaces do not need the
        // dense cloud. Keep both out of unnecessary isolate message copies.
        final frameMesh = pointFrame
            ? MeshData(
                positions: mesh.positions,
                indices: mesh.indices,
                normals: mesh.normals,
                colors: mesh.colors,
              )
            : mesh;
        final bytes = await compute(
          rasterizeSurface,
          SurfaceFrameRequest(
            frameMesh,
            width,
            height,
            painter.yaw,
            painter.pitch,
            painter.distance,
            painter.pan.x,
            painter.pan.y,
            painter.mode == ShadeMode.heatmap,
            detailCloud: pointFrame || mesh.photoTexture == null
                ? painter.scan.pointCloud
                : null,
            pointsOnly: pointFrame,
            detailTolerance: surfaceDetailTolerance(painter.scan),
          ),
        );
        final image = await _rgbaImage(bytes, width, height);
        if (!mounted) {
          image.dispose();
          break;
        }
        final old = _image;
        setState(() {
          _image = image;
          _displayed = painter;
          _error = null;
        });
        old?.dispose();
      } catch (error) {
        if (mounted) setState(() => _error = error);
      }
    }
    _running = false;
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
        builder: (context, constraints) {
          final size = constraints.biggest;
          _queue(widget.painter, size);
          final painter = _displayed;
          if (_error != null) {
            return const Center(
              child: Text('نمایش سطح کامل نشد؛ دوباره مدل را باز کنید.'),
            );
          }
          if (painter == null) {
            return ColoredBox(
              color: widget.painter.background,
              child: const Center(child: CircularProgressIndicator()),
            );
          }
          return CustomPaint(
            painter: _MeshPainter(
              scan: painter.scan,
              mode: painter.mode,
              yaw: painter.yaw,
              pitch: painter.pitch,
              distance: painter.distance,
              pan: painter.pan,
              background: painter.background,
              surfaceImage: _image,
            ),
          );
        },
      );

  @override
  void dispose() {
    _image?.dispose();
    super.dispose();
  }
}

/// Use physical display pixels after a gesture ends, with a bounded memory cost.
/// Gesture frames stay smaller; the final request is coalesced into a sharp frame.
(int, int) surfaceRasterSize(
  Size size,
  double pixelRatio, {
  bool interacting = false,
}) {
  final cap = interacting ? 720.0 : 1440.0;
  final scale = math.min(pixelRatio, cap / math.max(size.width, size.height));
  return (
    math.max(1, (size.width * scale).round()),
    math.max(1, (size.height * scale).round())
  );
}

double surfaceDetailTolerance(Scan scan) {
  final voxel = scan.reconstructionReport?['voxelSizeMeters'];
  return voxel is num && voxel.isFinite && voxel > 0
      ? voxel.toDouble().clamp(.001, .004)
      : .002;
}

Future<ui.Image> _rgbaImage(Uint8List bytes, int width, int height) {
  final completer = Completer<ui.Image>();
  ui.decodeImageFromPixels(
    bytes,
    width,
    height,
    ui.PixelFormat.rgba8888,
    completer.complete,
  );
  return completer.future;
}

class _ViewSnapButtons extends StatelessWidget {
  const _ViewSnapButtons({
    required this.currentYaw,
    required this.currentPitch,
    required this.onSnap,
  });
  final double currentYaw;
  final double currentPitch;
  final void Function(double yaw, double pitch) onSnap;

  @override
  Widget build(BuildContext context) {
    Widget btn(String label, double y, double p) {
      // Normalize yaw difference to handle multiple rotations
      double dy = (currentYaw - y) % (math.pi * 2);
      if (dy > math.pi) dy -= math.pi * 2;
      if (dy < -math.pi) dy += math.pi * 2;

      final isActive = dy.abs() < 0.05 && (currentPitch - p).abs() < 0.05;

      return InkWell(
        onTap: () => onSnap(y, p),
        child: Container(
          width: 36,
          alignment: Alignment.center,
          padding: const EdgeInsets.symmetric(vertical: 6),
          decoration: BoxDecoration(
            color: isActive
                ? const Color(0xFF4CC2FF)
                : Colors.black.withOpacity(0.6),
            borderRadius: BorderRadius.circular(6),
            border: Border.all(
              color: isActive ? Colors.transparent : Colors.white24,
            ),
          ),
          child: Text(
            label,
            style: TextStyle(
              fontSize: 9,
              fontWeight: FontWeight.bold,
              color: isActive ? Colors.black : Colors.white,
            ),
          ),
        ),
      );
    }

    final pi = math.pi;
    final topPitch = pi / 2 - 0.05;
    final botPitch = -pi / 2 + 0.05;

    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.end,
      children: [
        Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            btn('UP', 0, topPitch),
            const SizedBox(width: 4),
            btn('FRONT', 0, 0),
            const SizedBox(width: 4),
            btn('LEFT', -pi / 2, 0),
          ],
        ),
        const SizedBox(height: 4),
        Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            btn('DOWN', 0, botPitch),
            const SizedBox(width: 4),
            btn('BACK', pi, 0),
            const SizedBox(width: 4),
            btn('RIGHT', pi / 2, 0),
          ],
        ),
      ],
    );
  }
}

/// Canvas overlays, wireframes and points. Solid frames arrive from the depth
/// rasterizer, also used for off-screen Photos snapshots.
class _MeshPainter extends CustomPainter {
  _MeshPainter({
    required this.scan,
    required this.mode,
    required this.yaw,
    required this.pitch,
    required this.distance,
    required this.pan,
    required this.background,
    this.surfaceImage,
    this.interacting = false,
  });

  final Scan scan;
  final ShadeMode mode;
  final double yaw, pitch, distance;
  final vm.Vector2 pan;
  final Color background;
  final ui.Image? surfaceImage;
  final bool interacting;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawRect(Offset.zero & size, Paint()..color = background);
    final m = scan.mesh;
    if (m.isEmpty && (scan.pointCloud?.isEmpty ?? true)) {
      _drawEmpty(canvas, size);
      return;
    }

    // Fit: centre on the model and frame it by its bounding radius.
    final (bmin, bmax) =
        m.isEmpty ? _cloudBounds(scan.pointCloud!) : m.bounds();
    final center = (bmin + bmax) * 0.5;
    final radius = math.max(1e-3, (bmax - bmin).length * 0.5);

    // Camera: orbit around the centre. Distance is derived from the FOV so the
    // bounding sphere just fills the frame at zoom `distance == 1`, then divided
    // by `distance` as a zoom factor.
    const fovY = 45 * math.pi / 180;
    final aspect = size.width / math.max(1, size.height);
    final fitDist = CameraMath.fitDistance(radius, fovY, aspect);
    final camDist = fitDist / distance.clamp(0.3, 6.0);
    final eye = center +
        vm.Vector3(
              math.cos(pitch) * math.sin(yaw),
              math.sin(pitch),
              math.cos(pitch) * math.cos(yaw),
            ) *
            camDist;
    final view = CameraMath.lookAt(eye, center, vm.Vector3(0, 1, 0));
    final proj = CameraMath.perspective(
      fovY,
      aspect,
      camDist * 0.01,
      camDist * 4 + radius * 4,
    );
    final mvp = proj.multiplied(view);

    // light comes from just above the camera (a headlight)
    final lightDir = (center - eye).normalized();

    final w = size.width, h = size.height;
    final panPx = Offset(pan.x * w * 0.25, pan.y * h * 0.25);

    // Project a world point → screen (with pan). Returns null if behind camera.
    // Depth sorting uses _vertZ directly, so this only needs the 2D result.
    Offset? project(vm.Vector3 p) {
      final clip = mvp.transform(vm.Vector4(p.x, p.y, p.z, 1));
      if (clip.w <= 1e-6) return null;
      final ndcX = clip.x / clip.w;
      final ndcY = clip.y / clip.w;
      final sx = (ndcX * 0.5 + 0.5) * w + panPx.dx;
      final sy = (1 - (ndcY * 0.5 + 0.5)) * h + panPx.dy;
      return Offset(sx, sy);
    }

    final tris = m.triangleCount;
    final forcePoints = tris > MeshView.triangleLimit(m, mode);

    if (surfaceImage != null) {
      final image = surfaceImage!;
      canvas.drawImageRect(
        image,
        Rect.fromLTWH(0, 0, image.width.toDouble(), image.height.toDouble()),
        Offset.zero & size,
        Paint()..filterQuality = FilterQuality.medium,
      );
    } else if (mode == ShadeMode.points || m.isEmpty || forcePoints) {
      if (scan.pointCloud != null && !scan.pointCloud!.isEmpty) {
        _paintPointsFast(
          canvas,
          scan.pointCloud!,
          mvp,
          w,
          h,
          panPx,
          mode,
          center,
          radius,
        );
      } else {
        _paintPoints(canvas, m, null, project);
      }
    } else {
      _paintTriangles(canvas, m, mvp, lightDir, project, w, h);
    }

    // Draw professional 3D axis indicator in the bottom-left corner
    _drawAxis(canvas, size, yaw, pitch);
    if (forcePoints && mode != ShadeMode.points) {
      _hint(
        canvas,
        size,
        'مدل بزرگ است؛ پیش‌نمایش به صورت نقاط نمایش داده می‌شود',
      );
    }
  }

  // ── triangle rasterization via painter's algorithm ──────────────────────────

  void _paintTriangles(
    Canvas canvas,
    MeshData m,
    vm.Matrix4 mvp,
    vm.Vector3 lightDir,
    Offset? Function(vm.Vector3) project,
    double w,
    double h,
  ) {
    final wire = mode == ShadeMode.wireframe;
    final heat = mode == ShadeMode.heatmap;

    // Build per-triangle records with a depth key, then sort back-to-front.
    final count = m.triangleCount;
    final order = List<int>.generate(count, (i) => i);
    final depth = Float32List(count);

    for (var t = 0; t < count; t++) {
      final ia = m.indices[t * 3],
          ib = m.indices[t * 3 + 1],
          ic = m.indices[t * 3 + 2];
      final az = _vertZ(m, ia, mvp);
      final bz = _vertZ(m, ib, mvp);
      final cz = _vertZ(m, ic, mvp);
      depth[t] = (az + bz + cz) / 3;
    }
    order.sort((a, b) => depth[b].compareTo(depth[a])); // far → near

    final fill = Paint()..style = PaintingStyle.fill;
    final projected = Float32List(count * 6);
    final shaded = Int32List(count * 3);
    var drawn = 0;
    final (minimum, maximum) = m.bounds();
    final heightRange = math.max(1e-9, maximum.y - minimum.y);
    final stroke = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 0.6
      ..color = const Color(0xFF4CC2FF).withOpacity(0.55);

    for (final t in order) {
      final ia = m.indices[t * 3],
          ib = m.indices[t * 3 + 1],
          ic = m.indices[t * 3 + 2];
      final pa = _vert(m, ia), pb = _vert(m, ib), pc = _vert(m, ic);
      final sa = project(pa);
      final sb = project(pb);
      final sc = project(pc);
      if (sa == null || sb == null || sc == null) continue;

      // Captured surfaces can be open or have inconsistent winding. Render
      // both sides so orbiting the scan does not hide the observed geometry.
      final area =
          (sb.dx - sa.dx) * (sc.dy - sa.dy) - (sc.dx - sa.dx) * (sb.dy - sa.dy);
      if (area.abs() < 1e-6) continue;

      if (wire) {
        final path = Path()
          ..moveTo(sa.dx, sa.dy)
          ..lineTo(sb.dx, sb.dy)
          ..lineTo(sc.dx, sc.dy)
          ..close();
        canvas.drawPath(path, stroke);
        continue;
      }

      // face normal (world) → lambert with the headlight
      final n = (pb - pa).cross(pc - pa);
      final nl = n.length;
      // Interpolate measured vertex colours and smooth normals across each
      // triangle. Batch the sorted triangles into one canvas draw call.
      for (final corner in [(ia, sa), (ib, sb), (ic, sc)]) {
        final (vertex, screen) = corner;
        var normal = n;
        if (m.hasNormals) {
          normal = vm.Vector3(
            m.normals[vertex * 3],
            m.normals[vertex * 3 + 1],
            m.normals[vertex * 3 + 2],
          );
        }
        final length = m.hasNormals ? normal.length : nl;
        final lambert = m.hasColors && !heat
            ? 1.0
            : length < 1e-9
                ? .5
                : .35 + .65 * (normal.dot(lightDir) / length).abs();
        final Color base;
        if (heat) {
          final height =
              ((m.positions[vertex * 3 + 1] - minimum.y) / heightRange).clamp(
            0.0,
            1.0,
          );
          base = HSVColor.fromAHSV(1, 240 * (1 - height), 1, 1).toColor();
        } else if (m.hasColors) {
          base = Color.fromARGB(
            255,
            m.colors[vertex * 4],
            m.colors[vertex * 4 + 1],
            m.colors[vertex * 4 + 2],
          );
        } else {
          base = const Color(0xFFBFC7D2);
        }
        projected[drawn * 2] = screen.dx;
        projected[drawn * 2 + 1] = screen.dy;
        shaded[drawn++] = Color.fromARGB(
          255,
          (base.red * lambert).clamp(0, 255).toInt(),
          (base.green * lambert).clamp(0, 255).toInt(),
          (base.blue * lambert).clamp(0, 255).toInt(),
        ).value;
      }
    }
    if (!wire && drawn > 0) {
      final vertices = ui.Vertices.raw(
        ui.VertexMode.triangles,
        Float32List.sublistView(projected, 0, drawn * 2),
        colors: Int32List.sublistView(shaded, 0, drawn),
      );
      canvas.drawVertices(vertices, BlendMode.src, fill);
    }
  }

  // ── point rendering (cloud, or mesh verts as fallback) ─────────────────────

  // Extremely fast, allocation-free point renderer
  void _paintPointsFast(
    Canvas canvas,
    PointCloud cloud,
    vm.Matrix4 mvp,
    double w,
    double h,
    Offset panPx,
    ShadeMode mode,
    vm.Vector3 center,
    double radius,
  ) {
    final dot = Paint()..style = PaintingStyle.fill;
    final hasColor = cloud.colors.isNotEmpty;
    final pos = cloud.positions;
    final col = cloud.colors;

    final m0 = mvp.storage[0],
        m4 = mvp.storage[4],
        m8 = mvp.storage[8],
        m12 = mvp.storage[12];
    final m1 = mvp.storage[1],
        m5 = mvp.storage[5],
        m9 = mvp.storage[9],
        m13 = mvp.storage[13];
    final m3 = mvp.storage[3],
        m7 = mvp.storage[7],
        m11 = mvp.storage[11],
        m15 = mvp.storage[15];

    final isHeatmap = mode == ShadeMode.heatmap;

    final stride = math.max(1, (cloud.count / 50000).ceil());
    for (var i = 0; i < cloud.count; i += stride) {
      final i3 = i * 3;
      final x = pos[i3], y = pos[i3 + 1], z = pos[i3 + 2];

      final clipW = m3 * x + m7 * y + m11 * z + m15;
      if (clipW <= 1e-6) continue;

      final clipX = m0 * x + m4 * y + m8 * z + m12;
      final clipY = m1 * x + m5 * y + m9 * z + m13;

      final ndcX = clipX / clipW;
      final ndcY = clipY / clipW;

      final sx = (ndcX * 0.5 + 0.5) * w + panPx.dx;
      final sy = (1 - (ndcY * 0.5 + 0.5)) * h + panPx.dy;
      if (!sx.isFinite ||
          !sy.isFinite ||
          sx < -2 ||
          sy < -2 ||
          sx > w + 2 ||
          sy > h + 2) {
        continue;
      }

      if (isHeatmap) {
        // Physical height only; this is not an accuracy/confidence estimate.
        final normalizedY = ((y - center.y) / (radius * 1.5) + 0.5).clamp(
          0.0,
          1.0,
        );
        dot.color = HSVColor.fromAHSV(
          1.0,
          240 * (1 - normalizedY),
          1.0,
          1.0,
        ).toColor();
      } else if (hasColor) {
        final i4 = i * 4;
        dot.color = Color.fromARGB(255, col[i4], col[i4 + 1], col[i4 + 2]);
      } else {
        dot.color = const Color(0xFF4CC2FF);
      }

      canvas.drawRect(Rect.fromLTWH(sx, sy, 2.0, 2.0), dot);
    }
  }

  void _paintPoints(
    Canvas canvas,
    MeshData m,
    PointCloud? cloud,
    Offset? Function(vm.Vector3) project,
  ) {
    final dot = Paint()..style = PaintingStyle.fill;
    if (cloud != null && !cloud.isEmpty) {
      // Fallback if called directly, but we use _paintPointsFast now
      return;
    }
    // mesh vertices
    for (var v = 0; v < m.vertexCount; v++) {
      final s = project(_vert(m, v));
      if (s == null) continue;
      dot.color = m.hasColors
          ? Color.fromARGB(
              255,
              m.colors[v * 4],
              m.colors[v * 4 + 1],
              m.colors[v * 4 + 2],
            )
          : const Color(0xFF8FB7CC);
      canvas.drawCircle(s, 1.0, dot);
    }
  }

  // ── helpers ────────────────────────────────────────────────────────────────

  vm.Vector3 _vert(MeshData m, int i) => vm.Vector3(
        m.positions[i * 3],
        m.positions[i * 3 + 1],
        m.positions[i * 3 + 2],
      );

  double _vertZ(MeshData m, int i, vm.Matrix4 mvp) {
    final v = mvp.transform(
      vm.Vector4(
        m.positions[i * 3],
        m.positions[i * 3 + 1],
        m.positions[i * 3 + 2],
        1,
      ),
    );
    return v.w.abs() < 1e-6 ? 0 : v.z / v.w;
  }

  (vm.Vector3, vm.Vector3) _cloudBounds(PointCloud c) {
    final min = vm.Vector3.all(double.infinity);
    final max = vm.Vector3.all(double.negativeInfinity);
    for (var i = 0; i < c.count; i++) {
      final x = c.positions[i * 3],
          y = c.positions[i * 3 + 1],
          z = c.positions[i * 3 + 2];
      if (x < min.x) min.x = x;
      if (y < min.y) min.y = y;
      if (z < min.z) min.z = z;
      if (x > max.x) max.x = x;
      if (y > max.y) max.y = y;
      if (z > max.z) max.z = z;
    }
    return (min, max);
  }

  void _drawEmpty(Canvas canvas, Size size) {
    final tp = TextPainter(
      text: const TextSpan(
        text: 'No geometry',
        style: TextStyle(color: Colors.white24),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(
      canvas,
      Offset((size.width - tp.width) / 2, (size.height - tp.height) / 2),
    );
  }

  void _hint(Canvas canvas, Size size, String text) {
    final tp = TextPainter(
      text: TextSpan(
        text: text,
        style: const TextStyle(color: Colors.white38, fontSize: 11),
      ),
      textDirection: TextDirection.ltr,
    )..layout(maxWidth: size.width - 24);
    tp.paint(canvas, Offset(12, size.height - tp.height - 10));
  }

  // Professional 3D axis indicator in bottom left corner
  void _drawAxis(Canvas canvas, Size size, double yaw, double pitch) {
    final cx = 40.0;
    final cy = size.height - 40.0;
    final length = 20.0;

    // Create a mini view matrix purely for the camera's rotation
    final eye = vm.Vector3(
      math.cos(pitch) * math.sin(yaw),
      math.sin(pitch),
      math.cos(pitch) * math.cos(yaw),
    );
    final view = CameraMath.lookAt(eye, vm.Vector3.zero(), vm.Vector3(0, 1, 0));

    Offset proj(vm.Vector3 p) {
      final v = view.transform(vm.Vector4(p.x, p.y, p.z, 0));
      return Offset(cx + v.x * length, cy - v.y * length);
    }

    final o = proj(vm.Vector3.zero());
    final px = proj(vm.Vector3(1, 0, 0));
    final py = proj(vm.Vector3(0, 1, 0));
    final pz = proj(vm.Vector3(0, 0, 1));

    final paint = Paint()
      ..strokeWidth = 2.0
      ..style = PaintingStyle.stroke;

    // X - Red
    paint.color = Colors.redAccent;
    canvas.drawLine(o, px, paint);

    // Y - Green
    paint.color = Colors.greenAccent;
    canvas.drawLine(o, py, paint);

    // Z - Blue
    paint.color = Colors.blueAccent;
    canvas.drawLine(o, pz, paint);

    void drawText(String text, Offset p, Color color) {
      final tp = TextPainter(
        text: TextSpan(
          text: text,
          style: TextStyle(
            color: color,
            fontSize: 10,
            fontWeight: FontWeight.bold,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, p - Offset(tp.width / 2, tp.height / 2));
    }

    drawText('X', px, Colors.redAccent);
    drawText('Y', py, Colors.greenAccent);
    drawText('Z', pz, Colors.blueAccent);
  }

  // camera math
  @override
  bool shouldRepaint(_MeshPainter old) =>
      old.yaw != yaw ||
      old.pitch != pitch ||
      old.distance != distance ||
      old.pan != pan ||
      old.mode != mode ||
      old.interacting != interacting ||
      old.surfaceImage != surfaceImage ||
      old.background != background ||
      old.scan.mesh != scan.mesh;
}

/// Render a scan to a PNG off-screen (fixed 3/4 camera) for "Save to Photos".
/// Uses the same painter, so what you save matches what you see.
Future<Uint8List> renderScanToPng(
  Scan scan, {
  Size size = const Size(1200, 1200),
  Color background = const Color(0xFF0A0C10),
  ShadeMode mode = ShadeMode.solid,
  double? yaw,
  double? pitch,
}) async {
  final orbit = initialSurfaceOrbit(scan);
  final viewYaw = yaw ?? orbit.yaw, viewPitch = pitch ?? orbit.pitch;
  ui.Image? surface;
  final pointFrame = mode == ShadeMode.points ||
      scan.mesh.isEmpty ||
      scan.mesh.triangleCount > MeshView.triangleLimit(scan.mesh, mode);
  if (pointFrame ||
      ((mode == ShadeMode.solid || mode == ShadeMode.heatmap) &&
          !scan.mesh.isEmpty &&
          scan.mesh.triangleCount <= MeshView.triangleLimit(scan.mesh, mode))) {
    final mesh = scan.mesh;
    final frameMesh = pointFrame
        ? MeshData(
            positions: mesh.positions,
            indices: mesh.indices,
            normals: mesh.normals,
            colors: mesh.colors,
          )
        : mesh;
    final bytes = await compute(
      rasterizeSurface,
      SurfaceFrameRequest(
        frameMesh,
        size.width.toInt(),
        size.height.toInt(),
        viewYaw,
        viewPitch,
        1,
        0,
        0,
        mode == ShadeMode.heatmap,
        detailCloud:
            pointFrame || mesh.photoTexture == null ? scan.pointCloud : null,
        pointsOnly: pointFrame,
        detailTolerance: surfaceDetailTolerance(scan),
      ),
    );
    surface = await _rgbaImage(bytes, size.width.toInt(), size.height.toInt());
  }
  final recorder = ui.PictureRecorder();
  final canvas = Canvas(recorder);
  final painter = _MeshPainter(
    scan: scan,
    mode: mode,
    yaw: viewYaw,
    pitch: viewPitch,
    distance: 1.0,
    pan: vm.Vector2.zero(),
    background: background,
    surfaceImage: surface,
  );
  painter.paint(canvas, size);
  final picture = recorder.endRecording();
  final image = await picture.toImage(size.width.toInt(), size.height.toInt());
  final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
  image.dispose();
  picture.dispose();
  surface?.dispose();
  return bytes!.buffer.asUint8List();
}
