import 'package:flutter/material.dart';

import '../capture/capture_channel.dart';
import '../capture/camera_permission.dart';
import '../model/scan.dart';
import '../model/scan_kind.dart';
import 'head_cap_guide.dart';
import 'head_profile_dialog.dart';
import 'capture_screen.dart';
import 'photo_rebuild_screen.dart';
import 'theme.dart';

/// Landing screen. Queries what capture the device can do and says so honestly,
/// then routes into a session. Recent scans list will hang off here once
/// persistence lands.
class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  CaptureSupport? _support;
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _check();
  }

  Future<void> _check() async {
    // ARCore Session creation requires camera permission.
    // Without it, querySupport fails and the 'New Scan' button stays disabled.
    await ensureCameraPermission();

    final s = await CaptureChannel.instance.querySupport();
    if (mounted) {
      setState(() {
        _support = s;
        _loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = _support;
    return Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(Insets.l),
          child: ListView(
            children: [
              const SizedBox(height: Insets.l),
              Text('Structura',
                  style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                        fontWeight: FontWeight.w700,
                        letterSpacing: -0.5,
                      )),
              const SizedBox(height: Insets.xs),
              Text(
                'Scan structures with your phone. View in 3D, clean, and export.',
                style: Theme.of(context)
                    .textTheme
                    .bodyLarge
                    ?.copyWith(color: Colors.white70),
              ),
              const SizedBox(height: Insets.l),
              if (_loading)
                const Center(child: CircularProgressIndicator())
              else ...[
                _DeviceCard(support: s),
                const SizedBox(height: Insets.l),
                for (final kind in ScanKind.values) ...[
                  SizedBox(
                      width: double.infinity,
                      child: FilledButton.icon(
                        onPressed: (s?.supported ?? false) &&
                                (kind != ScanKind.head ||
                                    (s?.supportsHeadCapScanning ?? false))
                            ? () => _startCapture(kind)
                            : null,
                        icon: Icon(switch (kind) {
                          ScanKind.head => Icons.face,
                          ScanKind.environment => Icons.home_outlined,
                          ScanKind.object => Icons.view_in_ar_outlined,
                        }),
                        label: Text(kind.label),
                      )),
                  const SizedBox(height: Insets.s),
                ],
                TextButton.icon(
                  onPressed: () => Navigator.of(context).push(
                      MaterialPageRoute<void>(
                          builder: (_) => const HeadCapGuide())),
                  icon: const Icon(Icons.help_outline),
                  label: const Text('طرح کلاه و راهنمای نشانگرها'),
                ),
                if (!(s?.supportsHeadCapScanning ?? false))
                  const Text(
                      'اسکن کلاه نشانگردار در این نسخه برای این دستگاه فعال نیست.',
                      style: TextStyle(color: Colors.white54, fontSize: 12)),
                if (s?.supportsPhotoReconstruction ?? false) ...[
                  const SizedBox(height: Insets.s),
                  SizedBox(
                    width: double.infinity,
                    child: OutlinedButton.icon(
                      onPressed: () => Navigator.of(context).push(
                          MaterialPageRoute<void>(
                              builder: (_) => const PhotoRebuildScreen())),
                      icon: const Icon(Icons.auto_fix_high),
                      label: const Text('بازسازی اسکن ذخیره‌شده'),
                    ),
                  ),
                ],
                if (!(s?.supported ?? false)) ...[
                  const SizedBox(height: Insets.s),
                  Text(
                    s?.reason ?? 'This device can’t do depth capture.',
                    style: const TextStyle(color: Colors.white54, fontSize: 13),
                  ),
                  const SizedBox(height: Insets.s),
                  // With no depth sensor (simulator / non-Pro / desktop), you can
                  // still run the FULL pipeline on a realistic simulated scan —
                  // honestly labelled, so the app is demonstrable everywhere.
                  SizedBox(
                    width: double.infinity,
                    child: OutlinedButton.icon(
                      onPressed: _startSimulatedCapture,
                      icon: const Icon(Icons.view_in_ar_outlined),
                      label: const Text('Try a simulated scan'),
                    ),
                  ),
                ],
                const SizedBox(height: Insets.m),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _startCapture(ScanKind kind) async {
    final granted = await ensureCameraPermission();
    if (!granted) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('Camera permission is required to scan.'),
        ),
      );
      return;
    }
    CaptureChannel.instance.simulate = false;
    if (!mounted) return;
    final profile =
        kind == ScanKind.head ? await showHeadProfileDialog(context) : null;
    if (!mounted || (kind == ScanKind.head && profile == null)) return;
    Navigator.of(context).push(
      MaterialPageRoute(
          builder: (_) => CaptureScreen(kind: kind, headProfile: profile)),
    );
  }

  void _startSimulatedCapture() {
    CaptureChannel.instance.simulate = true;
    Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => const CaptureScreen()),
    );
  }
}

/// Honestly reports the capture quality the device supports — never dresses up a
/// depth-from-motion phone as LiDAR.
class _DeviceCard extends StatelessWidget {
  const _DeviceCard({required this.support});
  final CaptureSupport? support;

  @override
  Widget build(BuildContext context) {
    final q = support?.quality ?? CaptureQuality.unknown;
    final ok = support?.supported ?? false;
    final (icon, tint, title, sub) = switch (q) {
      CaptureQuality.lidar => (
          Icons.sensors,
          const Color(0xFF4CC2FF),
          'LiDAR ready',
          'Dedicated depth sensor — cleanest scans.'
        ),
      CaptureQuality.depthFromMotion => (
          Icons.motion_photos_on,
          const Color(0xFFFFB454),
          'Depth (motion)',
          'Object photos reconstruct on this phone. Room capture uses ARCore depth.'
        ),
      CaptureQuality.unknown => (
          Icons.help_outline,
          Colors.white38,
          ok ? 'Depth capture' : 'No depth capture',
          ok ? 'Ready to scan.' : 'This device lacks a supported depth API.'
        ),
    };
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(Insets.m),
        child: Row(
          children: [
            Icon(icon, color: tint, size: 34),
            const SizedBox(width: Insets.m),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(title,
                      style: const TextStyle(
                          fontSize: 16, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 2),
                  Text(sub,
                      style:
                          const TextStyle(color: Colors.white60, fontSize: 13)),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
