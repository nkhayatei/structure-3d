import 'dart:async';

import 'package:flutter/material.dart';

import '../capture/capture_channel.dart';
import '../capture/camera_permission.dart';
import '../mesh/scan_processor.dart';
import '../model/scan.dart';
import 'ar_camera_view.dart';
import 'theme.dart';
import 'viewer_screen.dart';

/// Live capture. Shows the native AR camera under Flutter chrome, a coverage
/// ring, and start/stop controls.
class CaptureScreen extends StatefulWidget {
  const CaptureScreen({super.key});

  @override
  State<CaptureScreen> createState() => _CaptureScreenState();
}

class _CaptureScreenState extends State<CaptureScreen> {
  final _channel = CaptureChannel.instance;
  StreamSubscription<CaptureEvent>? _sub;
  double _coverage = 0;
  int _vertexCount = 0;
  bool _scanning = false;
  bool _cameraReady = false;
  bool _showReadyMessage = false;
  bool _recording = false;
  bool _finishing = false;
  bool _starting = false;
  ProcessStage? _processStage;
  String? _error;

  bool get _simulate => _channel.simulate;

  @override
  void initState() {
    super.initState();
    // Simulated mode has no native surface — start immediately.
    if (_simulate) {
      _begin();
    }
  }

  Future<void> _begin() async {
    if (_starting || _scanning) return;
    _starting = true;

    if (!_simulate) {
      final granted = await ensureCameraPermission();
      if (!granted) {
        if (!mounted) return;
        setState(() {
          _error = 'Camera permission is required to scan.';
          _starting = false;
        });
        return;
      }
    }

    try {
      await _channel.start();
      _sub = _channel.events().listen((e) {
        if (!mounted) return;
        if (e.type == 'ready') {
          setState(() {
            _cameraReady = true;
            _showReadyMessage = true;
          });
          Future.delayed(const Duration(seconds: 2), () {
            if (mounted) setState(() => _showReadyMessage = false);
          });
        } else {
          setState(() {
            _coverage = e.coverage;
            _vertexCount = e.vertexCount;
          });
        }
      });
      if (!mounted) return;
      setState(() {
        _scanning = true;
        _starting = false;
        _error = null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _error = 'Could not start camera: $e';
        _starting = false;
      });
    }
  }

  Future<void> _startRecording() async {
    if (_recording) return;
    try {
      await _channel.startRecording();
      setState(() => _recording = true);
    } catch (e) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Could not start sensor: $e')));
    }
  }

  Future<void> _finish() async {
    setState(() => _finishing = true);
    await _sub?.cancel();
    try {
      final raw = await _channel.finish();
      final scan = await ScanProcessor.process(
        raw,
        onStage: (stage) {
          if (mounted) setState(() => _processStage = stage);
        },
      );
      if (!mounted) return;
      Navigator.of(context).pushReplacement(
        MaterialPageRoute(builder: (_) => ViewerScreen(scan: scan)),
      );
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _finishing = false;
        _processStage = null;
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Could not finish the scan: $e')),
      );
    }
  }

  Future<void> _cancel() async {
    await _sub?.cancel();
    await _channel.cancel();
    if (mounted) Navigator.of(context).pop();
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: Colors.black,
      body: Stack(
        children: [
          Positioned.fill(
            child: ArCameraView(
              placeholder: _simulate,
              onCreated: _simulate ? null : _begin,
            ),
          ),

          if (_error != null)
            Positioned.fill(
              child: ColoredBox(
                color: Colors.black54,
                child: Center(
                  child: Padding(
                    padding: const EdgeInsets.all(Insets.l),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Text(
                          _error!,
                          textAlign: TextAlign.center,
                          style: const TextStyle(color: Colors.white70),
                        ),
                        const SizedBox(height: Insets.m),
                        FilledButton(
                          onPressed: () {
                            setState(() => _error = null);
                            _begin();
                          },
                          child: const Text('Try again'),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),

          SafeArea(
            child: Padding(
              padding: const EdgeInsets.all(Insets.m),
              child: Row(
                children: [
                  IconButton.filledTonal(
                    onPressed: _finishing ? null : _cancel,
                    icon: const Icon(Icons.close),
                  ),
                  const Spacer(),
                  if (_cameraReady) _CoverageChip(coverage: _coverage, verts: _vertexCount),
                ],
              ),
            ),
          ),

          if (!_cameraReady && _scanning)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
                  decoration: BoxDecoration(
                    color: Colors.black.withOpacity(0.7),
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: const Text(
                    'لطفا صبر کنید در حال فعالسازی دوربین عمق سنج...',
                    style: TextStyle(color: Colors.white, fontSize: 16, fontWeight: FontWeight.bold),
                    textAlign: TextAlign.center,
                  ),
                ),
              ),
            ),

          if (_showReadyMessage)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 16),
                  decoration: BoxDecoration(
                    color: Colors.black.withOpacity(0.7),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: const Text(
                    'Ready',
                    style: TextStyle(color: Colors.greenAccent, fontSize: 32, fontWeight: FontWeight.bold),
                  ),
                ),
              ),
            ),

          if (_finishing)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 16),
                  decoration: BoxDecoration(
                    color: Colors.black.withOpacity(0.7),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: _FinishingIndicator(stage: _processStage),
                ),
              ),
            ),

          SafeArea(
            child: Align(
              alignment: Alignment.bottomCenter,
              child: Padding(
                padding: const EdgeInsets.only(bottom: Insets.l),
                child: _finishing
                    ? const SizedBox.shrink()
                    : _CaptureButton(
                        scanning: _scanning,
                        recording: _recording,
                        cameraReady: _cameraReady,
                        onStart: _startRecording,
                        onFinish: _finish,
                        verts: _vertexCount,
                      ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _CoverageChip extends StatelessWidget {
  const _CoverageChip({required this.coverage, required this.verts});
  final double coverage;
  final int verts;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
      decoration: BoxDecoration(
        color: Colors.black.withOpacity(0.55),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          SizedBox(
            width: 18,
            height: 18,
            child: CircularProgressIndicator(
              value: coverage.clamp(0, 1),
              strokeWidth: 2.5,
              backgroundColor: Colors.white24,
            ),
          ),
          const SizedBox(width: 10),
          Text('${(coverage * 100).round()}%  ·  ${_fmt(verts)} pts',
              style: const TextStyle(fontSize: 13, color: Colors.white)),
        ],
      ),
    );
  }

  static String _fmt(int n) => n >= 1000 ? '${(n / 1000).toStringAsFixed(1)}k' : '$n';
}

class _CaptureButton extends StatelessWidget {
  const _CaptureButton({
    required this.scanning,
    required this.recording,
    required this.cameraReady,
    required this.onStart,
    required this.onFinish,
    required this.verts,
  });

  final bool scanning;
  final bool recording;
  final bool cameraReady;
  final VoidCallback onStart;
  final VoidCallback onFinish;
  final int verts;

  @override
  Widget build(BuildContext context) {
    if (!scanning || !cameraReady) {
      return const SizedBox.shrink();
    }

    if (!recording) {
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const Text(
            'برای شروع اسکن دکمه زیر را لمس کنید',
            style: TextStyle(color: Colors.white, fontSize: 13, fontWeight: FontWeight.bold),
          ),
          const SizedBox(height: Insets.s),
          FloatingActionButton(
            onPressed: onStart,
            backgroundColor: Colors.white,
            foregroundColor: Colors.red,
            child: const Icon(Icons.fiber_manual_record, size: 34),
          ),
        ],
      );
    }

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          verts == 0 
              ? 'گوشی را در محیط حرکت دهید تا سنسور عمق‌سنج فعال شود...' 
              : 'به آرامی حرکت کنید تا تمام سطوح اسکن شوند',
          style: const TextStyle(color: Colors.white, fontSize: 13, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: Insets.s),
        FloatingActionButton(
          onPressed: onFinish,
          backgroundColor: Colors.white,
          foregroundColor: Colors.black,
          shape: CircleBorder(side: BorderSide(color: const Color(0xFF4CC2FF), width: 4)),
          child: const Icon(Icons.check, size: 34),
        ),
      ],
    );
  }
}

class _FinishingIndicator extends StatelessWidget {
  const _FinishingIndicator({this.stage});

  final ProcessStage? stage;

  @override
  Widget build(BuildContext context) {
    final label = stage?.label ?? 'در حال ساخت مدل سه‌بعدی...';
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const CircularProgressIndicator(color: Colors.white),
        const SizedBox(height: Insets.m),
        Text(
          label,
          style: const TextStyle(color: Colors.white, fontSize: 16, fontWeight: FontWeight.bold),
          textAlign: TextAlign.center,
        ),
      ],
    );
  }
}
