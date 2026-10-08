import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import 'package:vector_math/vector_math_64.dart' as vm;

import '../ar/ar_service.dart';
import '../export/export_service.dart';
import '../export/exporters.dart';
import '../mesh/dedrift.dart';
import '../mesh/scan_processor.dart';
import '../mesh/surface_quality.dart';
import '../model/scan.dart';
import '../model/scan_kind.dart';
import 'mesh_view.dart';
import 'theme.dart';

/// Post-capture: view the scan, read its measured dimensions, optimize it against
/// a triangle budget, and export/share/save. The viewport uses a shared canvas
/// renderer; surface assessment runs in an isolate.
class ViewerScreen extends StatefulWidget {
  const ViewerScreen({super.key, required this.scan});
  final Scan scan;

  @override
  State<ViewerScreen> createState() => _ViewerScreenState();
}

class _ViewerScreenState extends State<ViewerScreen> {
  late Scan _scan = widget.scan;
  final _export = ExportService();
  final _ar = ArService();
  bool _busy = false;
  ShadeMode _mode = ShadeMode.solid;
  late Future<SurfaceAssessment> _surface = compute(assessSurface, _scan.mesh);

  /// De-drift analysis of the current mesh — non-null when duplication is worth
  /// offering to fix (the "two toilets" case). Recomputed after any mesh change.
  double get _driftCell => _scan.objectSizeMeters == null
      ? .04
      : (_scan.objectSizeMeters! / 200).clamp(.0005, .003);
  DriftReport _analyzeDrift(MeshData mesh) => DeDrift.analyze(
        mesh,
        voxel: _scan.objectSizeMeters == null ? .05 : _driftCell,
      );
  late DriftReport _drift = _analyzeDrift(_scan.mesh);

  @override
  Widget build(BuildContext context) {
    final m = _scan.mesh;
    final c = _scan.pointCloud;

    // Calculate dimensions from either the mesh or the point cloud
    vm.Vector3 dims = vm.Vector3.zero();
    if (m.isEmpty && c != null && !c.isEmpty) {
      double minX = double.infinity,
          minY = double.infinity,
          minZ = double.infinity;
      double maxX = double.negativeInfinity,
          maxY = double.negativeInfinity,
          maxZ = double.negativeInfinity;
      for (int i = 0; i < c.count; i++) {
        final x = c.positions[i * 3],
            y = c.positions[i * 3 + 1],
            z = c.positions[i * 3 + 2];
        if (x < minX) minX = x;
        if (y < minY) minY = y;
        if (z < minZ) minZ = z;
        if (x > maxX) maxX = x;
        if (y > maxY) maxY = y;
        if (z > maxZ) maxZ = z;
      }
      dims = vm.Vector3(maxX - minX, maxY - minY, maxZ - minZ);
    } else {
      dims = m.dimensions();
    }

    final isPointCloudOnly = m.isEmpty;
    final countLabel = isPointCloudOnly ? 'Points' : 'Triangles';
    final countValue = isPointCloudOnly ? (c?.count ?? 0) : m.triangleCount;
    final viewGap =
        (_scan.reconstructionReport?['largestSupportedViewGapDegrees'] as num?)
            ?.toDouble();
    return Scaffold(
      appBar: AppBar(
        title: Text(_scan.name, maxLines: 1, overflow: TextOverflow.ellipsis),
        actions: [
          IconButton(
            onPressed: _busy ? null : _showExportSheet,
            icon: const Icon(Icons.ios_share),
            tooltip: 'Export / Share',
          ),
        ],
      ),
      body: Column(
        children: [
          if (_scan.kind == ScanKind.head)
            const Padding(
              padding: EdgeInsets.all(Insets.s),
              child: Text('سطح بیرونی کلاه · آزمایشی · اندازه‌گیری بالینی نیست',
                  style: TextStyle(color: Colors.amber),
                  textAlign: TextAlign.center),
            ),
          if (viewGap != null && viewGap > 90)
            const Padding(
              padding: EdgeInsets.symmetric(
                  horizontal: Insets.m, vertical: Insets.s),
              child: Text(
                'نماهای کافی برای تأیید مدل کامل ۳۶۰ درجه ثبت نشده است؛ گزارش سطح را بررسی کنید.',
                textAlign: TextAlign.center,
                style: TextStyle(color: Colors.amber),
              ),
            ),
          // 3D viewport — interactive software-rendered mesh (orbit/pan/zoom),
          // with a shade-mode selector overlaid top-right.
          Expanded(
            child: Stack(
              children: [
                Positioned.fill(
                  child: Container(
                    margin: const EdgeInsets.all(Insets.m),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(16),
                      border: Border.all(color: Colors.white10),
                    ),
                    child: MeshView(scan: _scan, mode: _mode),
                  ),
                ),
                Positioned(
                  top: Insets.l,
                  right: Insets.l,
                  child: _ModeSelector(
                    mode: _mode,
                    onChanged: (m) {
                      if (isPointCloudOnly &&
                          (m == ShadeMode.solid || m == ShadeMode.wireframe)) {
                        showDialog(
                          context: context,
                          builder: (ctx) => AlertDialog(
                            backgroundColor: const Color(0xFF14171F),
                            title: const Text(
                              'این اسکن سطح پیوسته ندارد',
                              style: TextStyle(color: Colors.white),
                            ),
                            content: const Text(
                              'برای این اسکن فقط نقاط ثبت شده‌اند و شواهد کافی برای ساخت سطح پیوسته موجود نیست.\n\n'
                              'برای جسم ثابت، عکس‌های چندزاویه را از بخش بازسازی اسکن ذخیره‌شده دوباره پردازش کنید. در حالت محیط، نماهای بیشتری از قسمت‌های ناقص ثبت کنید.',
                              style: TextStyle(
                                color: Colors.white70,
                                height: 1.5,
                                fontSize: 13,
                              ),
                              textAlign: TextAlign.justify,
                            ),
                            actions: [
                              TextButton(
                                onPressed: () => Navigator.pop(ctx),
                                child: const Text('متوجه شدم'),
                              ),
                            ],
                          ),
                        );
                        return; // Do not change mode
                      }
                      setState(() => _mode = m);
                    },
                  ),
                ),
              ],
            ),
          ),
          // stats + honest quality label
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Insets.m),
            child: Row(
              children: [
                _Stat(label: 'Quality', value: _scan.quality.label),
                _Stat(label: countLabel, value: _fmt(countValue)),
                _Stat(
                  label: 'Model bounds',
                  value:
                      '${dims.x.toStringAsFixed(2)}×${dims.y.toStringAsFixed(2)}×${dims.z.toStringAsFixed(2)} m',
                ),
              ],
            ),
          ),
          const SizedBox(height: Insets.m),
          if (!m.isEmpty)
            FutureBuilder<SurfaceAssessment>(
              future: _surface,
              builder: (context, snapshot) {
                final facts = snapshot.data;
                if (facts == null) return const SizedBox.shrink();
                return TextButton.icon(
                  icon: const Icon(Icons.analytics_outlined),
                  label: Text(
                    'سطح: ${facts.components} بخش · بزرگ‌ترین بخش ${(facts.largestAreaFraction * 100).round()}٪',
                  ),
                  onPressed: () => _showSurfaceFacts(facts),
                );
              },
            ),
          // De-drift banner — only when the scan looks duplicated (the "two
          // toilets" case). Honest: says what it found and what a fix would do.
          if (_drift.doubled)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Insets.m),
              child: Container(
                padding: const EdgeInsets.all(Insets.s),
                decoration: BoxDecoration(
                  border: Border.all(
                    color: Colors.orangeAccent.withOpacity(0.4),
                  ),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Row(
                  children: [
                    const Icon(
                      Icons.content_copy,
                      size: 18,
                      color: Colors.orangeAccent,
                    ),
                    const SizedBox(width: Insets.s),
                    Expanded(
                      child: Text(
                        _drift.summary,
                        style: const TextStyle(fontSize: 12, height: 1.3),
                      ),
                    ),
                    const SizedBox(width: Insets.s),
                    TextButton(
                      onPressed: _busy ? null : _fixDoubling,
                      child: const Text('Merge'),
                    ),
                  ],
                ),
              ),
            ),
          if (_drift.doubled) const SizedBox(height: Insets.m),
          // View in AR — place/walk the scan at real scale (iOS AR Quick Look).
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Insets.m),
            child: SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: _busy ? null : _viewInAR,
                icon: const Icon(Icons.view_in_ar),
                label: const Text('View in AR — real scale'),
              ),
            ),
          ),
          const SizedBox(height: Insets.m),
          // optimize controls
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Insets.m),
            child: Row(
              children: [
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: _busy ? null : _autoClean,
                    icon: const Icon(Icons.auto_fix_high),
                    label: const Text('Optimize'),
                  ),
                ),
                const SizedBox(width: Insets.s),
                Expanded(
                  child: FilledButton.icon(
                    onPressed: _busy ? null : _showExportSheet,
                    icon: const Icon(Icons.share),
                    label: const Text('Export'),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: Insets.l),
        ],
      ),
    );
  }

  Future<void> _autoClean() async {
    if (_scan.mesh.photoTexture != null) {
      _toast('مدل بافت‌دار آماده است؛ جزئیات عکس و سطح حفظ شدند.');
      return;
    }
    setState(() => _busy = true);
    // Runs the same pipeline as the post-capture pass, on a background isolate
    // (ScanProcessor.reclean → compute()), so a big mesh never janks the UI.
    final cleaned = await ScanProcessor.reclean(
      _scan.mesh,
      triangleBudget: 150000,
      objectSizeMeters: _scan.objectSizeMeters,
      preserveTopology: _scan.reconstructionReport?['surfaceExtraction'] ==
          'observedMarchingTetrahedra',
    );
    if (!mounted) return;
    setState(() {
      _scan.mesh = cleaned;
      _surface = compute(assessSurface, cleaned);
      _drift = _analyzeDrift(cleaned);
      _busy = false;
    });
    _toast('Optimized to ${_fmt(cleaned.triangleCount)} triangles');
  }

  /// Merge drift-doubled geometry (the "two toilets" fix). Fuses the overlapping
  /// copies into one surface, then re-analyzes so the banner clears when resolved.
  Future<void> _fixDoubling() async {
    if (_scan.mesh.photoTexture != null) {
      _toast('برای اصلاح هندسهٔ مدل بافت‌دار، بازسازی عکس‌ها را انجام دهید.');
      return;
    }
    setState(() => _busy = true);
    final before = _scan.mesh.vertexCount;
    final merged = DeDrift.merge(_scan.mesh, cell: _driftCell);
    if (!mounted) return;
    setState(() {
      _scan.mesh = merged;
      _surface = compute(assessSurface, merged);
      _drift = _analyzeDrift(merged);
      _busy = false;
    });
    _toast(
      'Merged duplicates: ${_fmt(before)} → ${_fmt(merged.vertexCount)} vertices',
    );
  }

  /// Place/walk the scan at real scale via AR Quick Look. Honest failure messages
  /// (no AR support, USDZ export failed) rather than a silent no-op.
  void _showSurfaceFacts(SurfaceAssessment facts) {
    final report = _scan.reconstructionReport;
    final gap = (report?['largestSupportedViewGapDegrees'] as num?)?.toDouble();
    final boundary = (report?['selectionBoundaryFraction'] as num?)?.toDouble();
    final voxel = (report?['voxelSizeMeters'] as num?)?.toDouble();
    final frames = report?['frames'] as num?;
    final supported = report?['viewsWithDepth'] as num?;
    final supportCut = report?['supportPlane'] as Map?;
    final contactBand = (supportCut?['clearanceMeters'] as num?)?.toDouble();
    final lines = <String>[
      'نوع اسکن: ${_scan.kind.label}',
      if (_scan.headProfile != null)
        'فرد: ${_scan.headProfile!.name} · سن هنگام ثبت: ${_scan.headProfile!.ageLabel}\n${_scan.headProfile!.guidance}',
      if (_scan.kind == ScanKind.head)
        'کدهای دارای تطبیق سه‌نما: ${(report?['supportedCapIds'] as List?)?.length ?? 0} از ۴۹؛ نواحی دارای تطبیق: ${(report?['supportedCapRegions'] as List?)?.length ?? 0} از ۹. این اعداد درصد پوشش سطح نیستند.',
      'بخش‌های جدا: ${facts.components}',
      'سهم بزرگ‌ترین بخش از مساحت: ${(facts.largestAreaFraction * 100).toStringAsFixed(1)}٪',
      'لبه‌های باز: ${facts.boundaryEdges}',
      'لبه‌های دارای بیش از دو وجه: ${facts.nonManifoldEdges}',
      'مثلث‌های نامعتبر: ${facts.invalidTriangles}',
      if (frames != null && supported != null)
        'نماهای دارای عمق کافی برای سطح: $supported از $frames عکس',
      if (report?['supportPlaneRemoved'] == true)
        'سطح زیر جسم و داده‌های پایین‌تر از آن حذف شده‌اند.${contactBand == null ? '' : ' حدود ${(contactBand * 1000).toStringAsFixed(1)} میلی‌متر از ناحیهٔ تماس با سطح نیز ممکن است حذف شده باشد.'}',
      if ((report?['interpolatedVoxels'] as num? ?? 0) > 0)
        'برخی شکاف‌های کوچک با درون‌یابی بین داده‌های اطراف ترمیم شده‌اند؛ این بخش‌ها اندازه‌گیری مستقیم نیستند.',
      if (_scan.mesh.extractionTruncated)
        'استخراج سطح به سقف ظرفیت رسیده است؛ ممکن است بخشی از مدل حذف شده باشد.',
      if (gap != null)
        'بزرگ‌ترین فاصلهٔ زاویه‌ای نماهای مؤثر: ${gap.toStringAsFixed(1)} درجه',
      if (voxel != null)
        'گام شبکه: ${(voxel * 1000).toStringAsFixed(1)} میلی‌متر (دقت اندازه‌گیری نیست)',
      if (gap != null && gap > 45)
        '\nپوشش نماها ناقص است؛ از زاویه‌های جاافتاده هم عکس بگیرید.',
      if (boundary != null && boundary > .03)
        '\n${(boundary * 100).round()}٪ نقاط نزدیک مرز ثبت‌اند؛ احتمال بریده‌شدن جسم وجود دارد. محدوده را بزرگ‌تر کنید و همین عکس‌ها را دوباره بازسازی کنید.',
      '\nلبهٔ باز می‌تواند مرز طبیعی سطح یا بخش ثبت‌نشده باشد. این گزارش دقت بالینی یا کامل‌بودن سر را تأیید نمی‌کند.',
    ];
    showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('گزارش سطح و پوشش'),
        content: SingleChildScrollView(child: Text(lines.join('\n'))),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('بستن'),
          ),
        ],
      ),
    );
  }

  Future<void> _viewInAR() async {
    setState(() => _busy = true);
    try {
      if (!await _ar.isSupported()) {
        _toast('AR isn’t available on this device');
        return;
      }
      await _ar.viewInAR(_scan);
    } on ArException catch (e) {
      _toast(e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _showExportSheet() {
    showModalBottomSheet<void>(
      context: context,
      backgroundColor: const Color(0xFF14171F),
      shape: const RoundedRectangleBorder(
        borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
      ),
      builder: (ctx) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const SizedBox(height: Insets.s),
            const Text(
              'Export to…',
              style: TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: Insets.s),
            for (final f in (_scan.mesh.photoTexture == null
                ? ExportService.offered
                : [
                    ExportFormat.glb,
                    ...ExportService.offered.where((f) => f != ExportFormat.glb)
                  ]))
              ListTile(
                leading: const Icon(Icons.description_outlined),
                title: Text(f.label),
                subtitle: _scan.mesh.photoTexture == null
                    ? null
                    : Text(f == ExportFormat.glb
                        ? 'مدل با بافت کامل عکس'
                        : 'هندسه بدون بافت عکس'),
                trailing: const Icon(Icons.chevron_right),
                onTap: () {
                  Navigator.pop(ctx);
                  _doExport(f);
                },
              ),
            const Divider(height: 1),
            ListTile(
              leading: const Icon(Icons.photo_library_outlined),
              title: const Text('Save render to Photos'),
              subtitle: const Text('Saves a snapshot of the 3D view'),
              onTap: () {
                Navigator.pop(ctx);
                _saveToPhotos();
              },
            ),
            const SizedBox(height: Insets.s),
          ],
        ),
      ),
    );
  }

  Future<void> _doExport(ExportFormat f) async {
    setState(() => _busy = true);
    try {
      await _export.shareToTools(_scan, f);
    } catch (e) {
      _toast('Export failed: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _saveToPhotos() async {
    setState(() => _busy = true);
    try {
      final png = await renderScanToPng(_scan);
      await _export.saveRenderToPhotos(png);
      _toast('Saved render to Photos');
    } catch (e) {
      _toast('Save failed: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _toast(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  static String _fmt(int n) =>
      n >= 1000 ? '${(n / 1000).toStringAsFixed(1)}k' : '$n';
}

class _Stat extends StatelessWidget {
  const _Stat({required this.label, required this.value});
  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    return Expanded(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: const TextStyle(color: Colors.white38, fontSize: 12),
          ),
          const SizedBox(height: 2),
          Text(
            value,
            style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
          ),
        ],
      ),
    );
  }
}

/// A compact vertical toggle for the four shade modes, floated over the viewport.
class _ModeSelector extends StatelessWidget {
  const _ModeSelector({required this.mode, required this.onChanged});
  final ShadeMode mode;
  final ValueChanged<ShadeMode> onChanged;

  @override
  Widget build(BuildContext context) {
    return Container(
      decoration: BoxDecoration(
        color: Colors.black.withOpacity(0.5),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: Colors.white12),
      ),
      padding: const EdgeInsets.all(4),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final m in ShadeMode.values)
            Tooltip(
              message: m.label,
              child: IconButton(
                visualDensity: VisualDensity.compact,
                iconSize: 20,
                color: m == mode ? const Color(0xFF4CC2FF) : Colors.white54,
                onPressed: () => onChanged(m),
                icon: Icon(m.icon),
              ),
            ),
        ],
      ),
    );
  }
}
