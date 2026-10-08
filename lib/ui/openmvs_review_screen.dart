import 'package:flutter/material.dart';
import 'package:share_plus/share_plus.dart';
import '../model/scan.dart';
import 'mesh_view.dart';

class OpenMvsReviewScreen extends StatefulWidget {
  const OpenMvsReviewScreen({
    super.key,
    required this.scan,
    required this.directory,
  });
  final Scan scan;
  final String directory;
  @override
  State<OpenMvsReviewScreen> createState() => _OpenMvsReviewScreenState();
}

class _OpenMvsReviewScreenState extends State<OpenMvsReviewScreen> {
  ShadeMode _mode = ShadeMode.solid;
  bool get _hasTexture =>
      widget.scan.reconstructionReport?['textureAvailable'] != false;
  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: Text('${widget.scan.name} • مدل آزمایشی')),
        body: Column(
          children: [
            Expanded(child: MeshView(scan: widget.scan, mode: _mode)),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                for (final mode in ShadeMode.values)
                  IconButton(
                    tooltip: mode.label,
                    color: _mode == mode ? Colors.lightBlueAccent : null,
                    onPressed: () => setState(() => _mode = mode),
                    icon: Icon(mode.icon),
                  ),
              ],
            ),
            Padding(
              padding: const EdgeInsets.all(12),
              child: Text(
                _hasTexture
                    ? '${widget.scan.mesh.triangleCount} مثلث • بافت عکس • نتیجهٔ آزمایشی\nسطوح فاقد بافت عکس، خاکستری‌اند.'
                    : '${widget.scan.mesh.triangleCount} مثلث • هندسهٔ ذخیره‌شده\nبافت‌گذاری کامل نشده؛ شکل اولیه برای بررسی نمایش داده می‌شود.',
                textAlign: TextAlign.center,
              ),
            ),
            if (widget.scan.reconstructionReport?['refinementRejected'] ==
                    true ||
                widget.scan
                        .reconstructionReport?['restoredUnrefinedGeometry'] ==
                    true)
              const Padding(
                padding: EdgeInsets.symmetric(horizontal: 16),
                child: Text(
                  'هندسهٔ اولیه نمایش داده می‌شود؛ کامل بودن سطح هنوز نیاز به بررسی دارد.',
                  textAlign: TextAlign.center,
                ),
              ),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 20),
              child: FilledButton.icon(
                onPressed: !_hasTexture
                    ? null
                    : () => Share.shareXFiles(
                          [XFile('${widget.directory}/textured.glb')],
                        ),
                icon: const Icon(Icons.share),
                label: const Text('خروجی مدل با بافت عکس (GLB)'),
              ),
            ),
          ],
        ),
      );
}
