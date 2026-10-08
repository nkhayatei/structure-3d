import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../capture/capture_channel.dart';
import '../capture/camera_permission.dart';
import '../mesh/scan_processor.dart';
import '../model/scan_kind.dart';
import '../model/head_scan_profile.dart';
import 'head_cap_guide.dart';
import 'ar_camera_view.dart';
import 'theme.dart';
import 'viewer_screen.dart';
import 'scan_name_dialog.dart';
import 'capture_guidance_panel.dart';
import 'reconstruction_progress.dart';
import '../processing/cancellation.dart';

/// Live capture. Shows the native AR camera under Flutter chrome, a coverage
/// ring, and start/stop controls.
class CaptureScreen extends StatefulWidget {
  const CaptureScreen({
    super.key,
    this.kind = ScanKind.object,
    this.headProfile,
  });
  final ScanKind kind;
  final HeadScanProfile? headProfile;

  @override
  State<CaptureScreen> createState() => _CaptureScreenState();
}

class _CaptureScreenState extends State<CaptureScreen>
    with WidgetsBindingObserver {
  final _channel = CaptureChannel.instance;
  StreamSubscription<CaptureEvent>? _sub;
  double _coverage = 0;
  int _vertexCount = 0;
  double _depthFps = 0;
  int _keyframes = 0;
  int? _viewSectors;
  double? _largestViewGapDegrees;
  int _processedPhotos = 0;
  int _totalPhotos = 0;
  String? _reconstructionPhase;
  double? _nativeReconstructionFraction;
  bool _scanning = false;
  bool _cameraReady = false;
  bool _showReadyMessage = false;
  bool _recording = false;
  bool _recordStarting = false;
  bool _finishing = false;
  ProcessingCancellation? _reconstructionCancellation;
  bool _cancellingReconstruction = false;

  Future<void> _cancelFinishing() async {
    if (_reconstructionCancellation == null || _cancellingReconstruction) {
      return;
    }
    setState(() => _cancellingReconstruction = true);
    try {
      await _channel.cancelReconstruction();
      _reconstructionCancellation?.cancel();
    } catch (e) {
      if (mounted) {
        setState(() => _cancellingReconstruction = false);
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('توقف بازسازی انجام نشد: $e')),
        );
      }
    }
  }

  bool _starting = false;
  bool _torchSupported = false;
  bool _torchOn = false;
  bool _torchBusy = false;
  String? _preparedId;
  String? _captureName;
  ProcessStage? _processStage;
  String? _error;
  bool get _objectMode => widget.kind != ScanKind.environment;
  bool get _headMode => widget.kind == ScanKind.head;
  bool _planarSurfaces = false;
  CaptureGuidance _guidance = const CaptureGuidance();
  Timer? _guideExpiry;
  double _objectSizeMeters = 0.30;

  bool get _simulate => _channel.simulate;

  @override
  void initState() {
    super.initState();
    if (widget.headProfile != null) {
      _objectSizeMeters =
          widget.headProfile!.suggestedVolumeMeters.clamp(.30, .40);
    }
    WidgetsBinding.instance.addObserver(this);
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
      await _sub?.cancel();
      await _channel.start();
      _sub = _channel.events().listen((e) {
        if (!mounted) return;
        if (e.type == 'guidance' && e.guidance != null) {
          _guideExpiry?.cancel();
          setState(() => _guidance = e.guidance!);
          _guideExpiry = Timer(const Duration(milliseconds: 900), () {
            if (mounted) setState(() => _guidance = _guidance.expired);
          });
        } else if (e.type == 'error') {
          _guideExpiry?.cancel();
          setState(() {
            _error = e.status;
            _guidance = _guidance.expired;
            _cameraReady = false;
            _scanning = false;
          });
        } else if (e.type == 'ready') {
          unawaited(_refreshTorchSupport());
          setState(() {
            _cameraReady = true;
            _showReadyMessage = !_recording && !_recordStarting;
          });
          Future.delayed(const Duration(seconds: 2), () {
            if (mounted) setState(() => _showReadyMessage = false);
          });
        } else if (e.type == 'processing') {
          setState(() {
            _processedPhotos = e.frameCount;
            _totalPhotos = e.keyframes;
            _nativeReconstructionFraction = null;
            if (e.status.startsWith('photoTexture:')) {
              final phase = e.status.substring('photoTexture:'.length);
              final parts = phase.split(':');
              if (parts.first == 'dense' || parts.first == 'mobileGeometry') {
                _nativeReconstructionFraction =
                    reconstructionFraction(phase, parts.first);
              }
              if (parts.first == 'mobileGeometry' && parts.length == 3) {
                _processedPhotos = int.tryParse(parts[1]) ?? 0;
                _totalPhotos = int.tryParse(parts[2]) ?? 0;
              }
              _reconstructionPhase = switch (parts.first) {
                'texture' => 'در حال انتقال جزئیات عکس‌ها به سطح مدل...',
                'mesh' => 'در حال آماده‌سازی سطح سه‌بعدی...',
                'mobileGeometry' => 'در حال بازسازی عمق و سطح روی گوشی...',
                'dense' => 'در حال بازسازی عمق سطح روی گوشی...',
                'cached' => 'در حال بازکردن مدل و بافت ذخیره‌شده...',
                'complete' => 'در حال آماده‌سازی مدل با بافت عکس...',
                _ => 'در حال تطبیق عکس‌ها و آماده‌سازی بازسازی...',
              };
            }
          });
        } else {
          setState(() {
            _coverage = e.coverage;
            _vertexCount = e.vertexCount;
            _depthFps = e.depthFps;
            _keyframes = e.keyframes;
            _viewSectors = e.viewSectors;
            _largestViewGapDegrees = e.largestViewGapDegrees;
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

  Future<void> _refreshTorchSupport() async {
    try {
      final supported = await _channel.queryTorchSupport();
      if (mounted) setState(() => _torchSupported = supported);
    } catch (_) {
      /* This device/provider does not expose a torch. */
    }
  }

  Future<void> _toggleTorch() async {
    if (_torchBusy || _finishing) return;
    setState(() => _torchBusy = true);
    try {
      final on = await _channel.setTorch(!_torchOn);
      if (mounted) setState(() => _torchOn = on);
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('فلاش دوربین در حال حاضر قابل تغییر نیست.'),
          ),
        );
      }
    } finally {
      if (mounted) setState(() => _torchBusy = false);
    }
  }

  Future<void> _turnOffTorch() async {
    if (!_torchOn) return;
    try {
      await _channel.setTorch(false);
    } catch (_) {
      /* Closing the camera releases its torch. */
    }
    if (mounted) setState(() => _torchOn = false);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed) {
      unawaited(_turnOffTorch());
      _guideExpiry?.cancel();
      setState(() => _guidance = _guidance.expired);
    }
  }

  Future<void> _startRecording() async {
    if (_recording || _recordStarting) return;
    setState(() => _recordStarting = true);
    try {
      await _channel.startRecording(
        objectSizeMeters: _objectMode ? _objectSizeMeters : null,
        planarSurfaces: _planarSurfaces,
        kind: widget.kind,
        headProfile: widget.headProfile,
      );
      if (!mounted) return;
      setState(() {
        _recording = true;
        _showReadyMessage = false;
        _preparedId = null;
        _captureName = null;
        _vertexCount = 0;
        _keyframes = 0;
        _viewSectors = null;
        _largestViewGapDegrees = null;
        _processedPhotos = 0;
        _totalPhotos = 0;
        _reconstructionPhase = null;
        _nativeReconstructionFraction = null;
      });
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            e is PlatformException
                ? e.message ?? 'شروع ضبط ممکن نشد.'
                : 'شروع ضبط ممکن نشد: $e',
          ),
        ),
      );
    } finally {
      if (mounted) setState(() => _recordStarting = false);
    }
  }

  Future<void> _finish() async {
    if (_finishing) return;
    setState(() => _finishing = true);
    try {
      await _turnOffTorch();
      _preparedId ??= await _channel.prepareFinish();
      if (!mounted) return;
      _captureName ??= await showScanNameDialog(
        context,
        initialName: widget.headProfile?.name ?? '',
      );
      if (!mounted) return;
      if (_captureName == null) throw StateError('نام اسکن وارد نشد.');
      await _channel.setCaptureName(_preparedId!, _captureName!);
      final cancellation = ProcessingCancellation();
      setState(() => _reconstructionCancellation = cancellation);
      final raw = await _channel.finish();
      cancellation.check();
      raw.name = _captureName!;
      final scan = await ScanProcessor.process(
        raw,
        cancellation: cancellation,
        onStage: (stage) {
          if (mounted) setState(() => _processStage = stage);
        },
      );
      if (!mounted) return;
      cancellation.check();
      _reconstructionCancellation = null;
      await _sub?.cancel();
      if (!mounted) return;
      Navigator.of(context).pushReplacement(
        MaterialPageRoute(builder: (_) => ViewerScreen(scan: scan)),
      );
    } catch (e) {
      if (!mounted) return;
      final stopped = _preparedId != null ||
          (e is PlatformException &&
              e.details is Map &&
              e.details['captureStopped'] == true);
      if (stopped) await _channel.cancel();
      if (!mounted) return;
      setState(() {
        _finishing = false;
        _processStage = null;
        if (stopped) {
          _scanning = false;
          _recording = false;
          _cameraReady = false;
          _error = (e is PlatformException ? e.message : '$e') ??
              'بازسازی کامل نشد؛ تصاویر اسکن ذخیره شدند.';
        }
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            e is PlatformException
                ? e.message ?? 'بازسازی اسکن کامل نشد؛ عکس‌ها محفوظ‌اند.'
                : 'بازسازی اسکن کامل نشد: $e',
          ),
        ),
      );
    } finally {
      _reconstructionCancellation = null;
      _cancellingReconstruction = false;
    }
  }

  Future<void> _cancel() async {
    await _turnOffTorch();
    await _sub?.cancel();
    await _channel.cancel();
    if (mounted) Navigator.of(context).pop();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    if (_torchOn) unawaited(_channel.setTorch(false).catchError((_) => false));
    _sub?.cancel();
    _guideExpiry?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final screenSize = MediaQuery.sizeOf(context);
    final landscape = screenSize.width > screenSize.height;
    final guideReserve = MediaQuery.textScalerOf(context).scale(180) + 150;
    final targetColor = captureDistanceColor(_guidance);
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
                            if (_recording) {
                              _finish();
                            } else {
                              _begin();
                            }
                          },
                          child: Text(
                            _recording ? 'اتمام ثبت و پردازش' : 'تلاش دوباره',
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          if (_cameraReady && !_finishing && _objectMode)
            Center(
              child: IgnorePointer(
                child: Icon(
                  Icons.center_focus_strong,
                  size: 54,
                  color: targetColor,
                ),
              ),
            ),
          if (_cameraReady &&
              !_recording &&
              !_recordStarting &&
              !_finishing &&
              !_simulate)
            Positioned(
              left: Insets.l,
              right: landscape ? screenSize.width * .67 : Insets.l,
              top: MediaQuery.paddingOf(context).top + 72,
              bottom: MediaQuery.paddingOf(context).bottom +
                  (landscape ? 120 : guideReserve),
              child: Align(
                alignment: Alignment.topCenter,
                child: Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: Colors.black54,
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: SingleChildScrollView(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Text(
                          '${widget.kind.label}${_headMode ? ' · آزمایشی' : ''}',
                          style: const TextStyle(
                            color: Colors.white,
                            fontSize: 18,
                            fontWeight: FontWeight.bold,
                          ),
                        ),
                        if (_headMode)
                          Text(
                            '${widget.headProfile?.name ?? ''} · ${widget.headProfile?.ageLabel ?? ''}\n${widget.headProfile?.guidance ?? ''}',
                            textAlign: TextAlign.center,
                            style: const TextStyle(color: Colors.white70),
                          ),
                        if (_headMode)
                          TextButton.icon(
                            onPressed: () => Navigator.of(context).push(
                              MaterialPageRoute<void>(
                                builder: (_) => const HeadCapGuide(),
                              ),
                            ),
                            icon: const Icon(Icons.help_outline),
                            label: const Text('راهنمای کلاه SC20'),
                          ),
                        if (_objectMode) ...[
                          const SizedBox(height: 8),
                          Text(
                            'مرکز جسم را روی نشانگر قرار دهید\nمحدودهٔ ثبت: ${(_objectSizeMeters * 100).round()} × ${(_objectSizeMeters * 100).round()} × ${(_objectSizeMeters * 100).round()} سانتی‌متر',
                            textAlign: TextAlign.center,
                            style: const TextStyle(color: Colors.white),
                          ),
                          Slider(
                            value: _objectSizeMeters,
                            min: 0.1,
                            max: 1,
                            divisions: 18,
                            onChanged: (value) =>
                                setState(() => _objectSizeMeters = value),
                          ),
                          const Text(
                            'محدوده باید کل جسم را بپوشاند؛ بیرون آن حذف می‌شود',
                            style: TextStyle(color: Colors.white70),
                          ),
                          const Text(
                            'کل جسم در تصویر بماند؛ دور آن در دو ارتفاع حرکت کنید و بالا و پشت آن را هم ثبت کنید.',
                            textAlign: TextAlign.center,
                            style: TextStyle(color: Colors.white70),
                          ),
                          if (!_headMode)
                            const Text(
                              'جسم را روی سطح مات قرار دهید؛ سطح براق یا شیشه‌ای انعکاس جسم را وارد اسکن می‌کند. نور یکنواخت و پس‌زمینهٔ متفاوت از رنگ جسم کمک می‌کند.',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: Colors.white70),
                            ),
                          if (!_headMode &&
                              Theme.of(context).platform ==
                                  TargetPlatform.android)
                            SegmentedButton<bool>(
                              segments: const [
                                ButtonSegment(
                                  value: false,
                                  label: Text('منحنی / سوراخ‌دار'),
                                ),
                                ButtonSegment(
                                  value: true,
                                  label: Text('تخت / باکس'),
                                ),
                              ],
                              selected: {_planarSurfaces},
                              onSelectionChanged: (v) =>
                                  setState(() => _planarSurfaces = v.first),
                            ),
                          if (_headMode)
                            const Text(
                              'تمام کلاه در تصویر بماند و بخش بزرگی از کادر را پر کند؛ کدهای SC20 باید واضح و خوانا باشند. هدف ثابت و آزمون اولیه روی مانکن باشد.',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: Colors.amber),
                            ),
                          if (!_planarSurfaces)
                            const Text(
                              'جسم باید ثابت بماند؛ کاربرد بالینی هنوز اعتبارسنجی نشده است.',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: Colors.white70),
                            ),
                          if (Theme.of(context).platform ==
                              TargetPlatform.android)
                            const Text(
                              'عکس‌های چندزاویه روی همین گوشی بازسازی می‌شوند',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: Colors.white70),
                            ),
                        ],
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
                  if (_cameraReady && _torchSupported && !_simulate)
                    IconButton.filledTonal(
                      tooltip: _torchOn ? 'خاموش کردن فلاش' : 'روشن کردن فلاش',
                      onPressed: _finishing || _torchBusy ? null : _toggleTorch,
                      icon: Icon(
                        _torchOn ? Icons.flash_on : Icons.flash_off,
                        color: _torchOn ? Colors.amberAccent : Colors.white,
                      ),
                    ),
                  const Spacer(),
                  if (_cameraReady &&
                      (_recording || _recordStarting) &&
                      _objectMode &&
                      !_finishing)
                    Flexible(
                      flex: 4,
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 8,
                        ),
                        decoration: BoxDecoration(
                          color: Colors.black.withValues(alpha: .65),
                          borderRadius: BorderRadius.circular(12),
                          border: Border.all(color: targetColor, width: 2),
                        ),
                        child: Text(
                          'محدودهٔ ثبت\n${(_objectSizeMeters * 100).round()} × ${(_objectSizeMeters * 100).round()} × ${(_objectSizeMeters * 100).round()} cm',
                          textAlign: TextAlign.center,
                          style: TextStyle(
                            color: targetColor,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ),
                  if (_cameraReady && !_recording && !_recordStarting)
                    Flexible(
                      flex: 4,
                      child: CaptureCoverageChip(
                        coverage: _coverage,
                        verts: _vertexCount,
                        depthFps: _depthFps,
                        keyframes: _keyframes,
                        photos: _objectMode,
                        viewSectors: _headMode ? null : _viewSectors,
                        largestViewGapDegrees:
                            _headMode ? null : _largestViewGapDegrees,
                        simulated: _simulate,
                      ),
                    ),
                ],
              ),
            ),
          ),
          if (_cameraReady && !_finishing && !_simulate)
            Positioned(
              left: landscape ? screenSize.width * .67 : Insets.m,
              right: Insets.m,
              bottom:
                  MediaQuery.paddingOf(context).bottom + (landscape ? 16 : 130),
              child: IgnorePointer(
                child: CaptureGuidancePanel(
                  guidance: _guidance,
                  recording: _recording,
                ),
              ),
            ),
          if (!_cameraReady && _scanning)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 20,
                    vertical: 12,
                  ),
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.7),
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: const Text(
                    'در حال آماده‌سازی دوربین و ردیابی...',
                    style: TextStyle(
                      color: Colors.white,
                      fontSize: 16,
                      fontWeight: FontWeight.bold,
                    ),
                    textAlign: TextAlign.center,
                  ),
                ),
              ),
            ),
          if (_showReadyMessage && !_recording && !_recordStarting)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 24,
                    vertical: 16,
                  ),
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.7),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: const Text(
                    'Ready',
                    style: TextStyle(
                      color: Colors.greenAccent,
                      fontSize: 32,
                      fontWeight: FontWeight.bold,
                    ),
                  ),
                ),
              ),
            ),
          if (_finishing)
            Positioned.fill(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 24,
                    vertical: 16,
                  ),
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.7),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      _FinishingIndicator(
                        stage: _processStage,
                        processed: _processedPhotos,
                        total: _totalPhotos,
                        phase: _reconstructionPhase,
                        fraction: _nativeReconstructionFraction,
                      ),
                      if (_reconstructionCancellation != null) ...[
                        const SizedBox(height: 12),
                        OutlinedButton.icon(
                          onPressed: _cancellingReconstruction
                              ? null
                              : _cancelFinishing,
                          icon: const Icon(Icons.stop_circle_outlined),
                          label: Text(
                            _cancellingReconstruction
                                ? 'در حال انصراف...'
                                : 'انصراف از بازسازی',
                          ),
                        ),
                      ],
                    ],
                  ),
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
                    : SizedBox(
                        width: landscape ? screenSize.width * .30 : null,
                        child: _CaptureButton(
                          scanning: _scanning,
                          recording: _recording,
                          cameraReady: _cameraReady,
                          startPending: _recordStarting,
                          onStart: _startRecording,
                          onFinish: _finish,
                        ),
                      ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class CaptureCoverageChip extends StatelessWidget {
  const CaptureCoverageChip({
    super.key,
    required this.coverage,
    required this.verts,
    required this.depthFps,
    required this.keyframes,
    required this.photos,
    required this.simulated,
    this.viewSectors,
    this.largestViewGapDegrees,
  });
  final double coverage;
  final int verts;
  final double depthFps;
  final int keyframes;
  final bool photos;
  final bool simulated;
  final int? viewSectors;
  final double? largestViewGapDegrees;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
      decoration: BoxDecoration(
        color: Colors.black.withValues(alpha: 0.55),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (simulated)
            SizedBox(
              width: 18,
              height: 18,
              child: CircularProgressIndicator(
                value: coverage.clamp(0, 1),
                strokeWidth: 2.5,
                backgroundColor: Colors.white24,
              ),
            )
          else
            const Icon(
              Icons.scatter_plot,
              color: Colors.lightBlueAccent,
              size: 18,
            ),
          const SizedBox(width: 10),
          Flexible(
            child: Text(
              simulated
                  ? '${(coverage * 100).round()}%  ·  ${_fmt(verts)} pts'
                  : photos
                      ? '$keyframes عکس · ${_fmt(verts)} نقطه${viewSectors == null || !(largestViewGapDegrees?.isFinite ?? false) ? '' : '\nتخمین نماهای دور جسم: $viewSectors از 12 · فاصلهٔ جاافتاده: ${largestViewGapDegrees!.round()}°'}'
                      : '${_fmt(verts)} نقطه  ·  ${depthFps.toStringAsFixed(1)} فریم عمق/ثانیه',
              style: const TextStyle(fontSize: 13, color: Colors.white),
            ),
          ),
        ],
      ),
    );
  }

  static String _fmt(int n) =>
      n >= 1000 ? '${(n / 1000).toStringAsFixed(1)}k' : '$n';
}

class _CaptureButton extends StatelessWidget {
  const _CaptureButton({
    required this.scanning,
    required this.recording,
    required this.cameraReady,
    this.startPending = false,
    required this.onStart,
    required this.onFinish,
  });

  final bool scanning;
  final bool recording;
  final bool cameraReady;
  final bool startPending;
  final VoidCallback onStart;
  final VoidCallback onFinish;

  @override
  Widget build(BuildContext context) {
    if (!recording && (!scanning || !cameraReady)) {
      return const SizedBox.shrink();
    }

    if (!recording) {
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            startPending
                ? 'در حال تثبیت و قفل فوکوس…'
                : 'برای شروع اسکن دکمه زیر را لمس کنید',
            style: const TextStyle(
              color: Colors.white,
              fontSize: 13,
              fontWeight: FontWeight.bold,
            ),
          ),
          const SizedBox(height: Insets.s),
          FloatingActionButton(
            onPressed: startPending ? null : onStart,
            backgroundColor: Colors.white,
            foregroundColor: Colors.red,
            child: startPending
                ? const SizedBox(
                    width: 24,
                    height: 24,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                : const Icon(Icons.fiber_manual_record, size: 34),
          ),
        ],
      );
    }

    return FloatingActionButton(
      onPressed: onFinish,
      backgroundColor: Colors.white,
      foregroundColor: Colors.black,
      shape: const CircleBorder(
        side: BorderSide(color: Color(0xFF4CC2FF), width: 4),
      ),
      child: const Icon(Icons.check, size: 34),
    );
  }
}

class _FinishingIndicator extends StatelessWidget {
  const _FinishingIndicator(
      {this.stage,
      this.processed = 0,
      this.total = 0,
      this.phase,
      this.fraction});

  final ProcessStage? stage;
  final int processed;
  final int total;
  final String? phase;
  final double? fraction;

  @override
  Widget build(BuildContext context) {
    final label = stage?.label ??
        phase ??
        (total > 0
            ? 'بازسازی عکس‌ها روی گوشی: $processed از $total'
            : 'در حال تطبیق عکس‌ها و اصلاح موقعیت دوربین...');
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        SizedBox(
          width: 240,
          child: ReconstructionProgress(
            value: stage == null
                ? fraction ?? (total > 0 ? processed / total : null)
                : null,
          ),
        ),
        const SizedBox(height: Insets.m),
        Text(
          label,
          style: const TextStyle(
            color: Colors.white,
            fontSize: 16,
            fontWeight: FontWeight.bold,
          ),
          textAlign: TextAlign.center,
        ),
      ],
    );
  }
}
