import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../capture/capture_channel.dart';
import '../mesh/scan_processor.dart';
import '../model/scan_kind.dart';
import 'viewer_screen.dart';
import '../io/openmvs_texture.dart';
import 'openmvs_review_screen.dart';
import '../processing/cancellation.dart';
import 'reconstruction_progress.dart';

/// Reuse the original photos on the phone; no new capture or transfer required.
class PhotoRebuildScreen extends StatefulWidget {
  const PhotoRebuildScreen({super.key});

  @override
  State<PhotoRebuildScreen> createState() => _PhotoRebuildScreenState();
}

class _PhotoRebuildScreenState extends State<PhotoRebuildScreen> {
  final _channel = CaptureChannel.instance;
  List<PhotoCapture> _captures = [];
  PhotoCapture? _selected;
  Uint8List? _preview;
  bool _loading = true;
  bool _working = false;
  bool _openMvsAvailable = false;
  bool _planarSurfaces = false;
  double _size = .15;
  String? _error;
  String _status = 'در حال تطبیق عکس‌ها و اصلاح موقعیت دوربین...';
  double? _progress;
  StreamSubscription<CaptureEvent>? _events;
  Timer? _elapsedTimer;
  Stopwatch? _reconstructionClock;
  ProcessingCancellation? _cancellation;
  bool _cancelling = false;
  final _scroll = ScrollController();
  void _revealError() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _scroll.hasClients) {
        _scroll.animateTo(
          0,
          duration: const Duration(milliseconds: 250),
          curve: Curves.easeOut,
        );
      }
    });
  }

  Future<void> _cancelReconstruction() async {
    if (_cancellation == null || _cancelling) return;
    setState(() {
      _cancelling = true;
      _status = 'در حال توقف بازسازی...';
    });
    try {
      await _channel.cancelReconstruction();
      _cancellation?.cancel();
    } catch (e) {
      if (mounted) {
        setState(() {
          _cancelling = false;
          _error = 'توقف بازسازی انجام نشد: $e';
        });
      }
    }
  }

  bool _wasCancelled(Object e) =>
      e is ProcessingCancelled ||
      (e is PlatformException && e.code == 'reconstruction_cancelled');

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      _channel.simulate = false;
      final openMvsAvailable = await _channel.openMvsAvailable();
      final captures = await _channel.listPhotoCaptures();
      if (!mounted) return;
      setState(() {
        _openMvsAvailable = openMvsAvailable;
        _captures = captures;
        _loading = false;
      });
      if (captures.isNotEmpty) await _select(captures.first);
    } catch (e) {
      if (mounted) {
        setState(() {
          _loading = false;
          _error = e is PlatformException
              ? e.message ?? 'فهرست اسکن‌های ذخیره‌شده خوانده نشد.'
              : '$e';
        });
      }
    }
  }

  Future<void> _select(PhotoCapture capture) async {
    setState(() {
      _selected = capture;
      _preview = null;
      _error = null;
      _size = (capture.objectSizeMeters ?? .15).clamp(.1, 1);
      _planarSurfaces = capture.kind != ScanKind.head && capture.planarSurfaces;
    });
    try {
      final preview = await _channel.capturePreview(capture.id);
      if (mounted && _selected?.id == capture.id) {
        setState(() => _preview = preview);
      }
    } catch (e) {
      if (mounted && _selected?.id == capture.id) {
        setState(() => _error = '$e');
      }
    }
  }

  Future<void> _deleteSelected() async {
    final capture = _selected;
    if (capture == null || _working) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('حذف اسکن انتخاب‌شده؟'),
        content: Text(
          '${capture.displayName}\n${capture.id}\n\nعکس‌ها و مدل‌های مربوط به این اسکن از حافظه برنامه حذف می‌شوند. این کار قابل برگشت نیست.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('انصراف'),
          ),
          TextButton(
            style: TextButton.styleFrom(
              foregroundColor: Theme.of(context).colorScheme.error,
            ),
            onPressed: () => Navigator.pop(context, true),
            child: const Text('حذف اسکن'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || _working) return;
    setState(() {
      _working = true;
      _error = null;
      _progress = null;
      _status = 'در حال حذف اسکن...';
    });
    try {
      await _channel.deleteSavedCapture(capture.id);
      if (!mounted) return;
      setState(() {
        _captures.removeWhere((c) => c.id == capture.id);
        _selected = null;
        _preview = null;
      });
      if (_captures.isNotEmpty) await _select(_captures.first);
      if (!mounted) return;
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('اسکن حذف شد.')));
    } catch (e) {
      if (mounted) setState(() => _error = 'حذف اسکن انجام نشد: $e');
    } finally {
      if (mounted) setState(() => _working = false);
    }
  }

  Future<void> _rebuild() async {
    final capture = _selected;
    if (capture == null || _working) return;
    final cancellation = _cancellation = ProcessingCancellation();
    _cancelling = false;
    setState(() {
      _working = true;
      _error = null;
      _progress = null;
      _status = 'در حال تطبیق عکس‌ها و اصلاح موقعیت دوربین...';
    });
    _channel.simulate = false;
    _events = _channel.events().listen((e) {
      if (!mounted || e.type != 'processing' || _cancelling) return;
      setState(() {
        _status = 'بازسازی روی گوشی: ${e.frameCount} از ${e.keyframes} عکس';
        _progress = e.coverage;
      });
    });
    try {
      final raw = await _channel.reconstructSavedCapture(
        capture.id,
        _size,
        planarSurfaces: _planarSurfaces,
      );
      final scan = await ScanProcessor.process(
        raw,
        cancellation: cancellation,
        onStage: (stage) {
          if (mounted && !_cancelling) {
            setState(() {
              _status = stage.label;
              _progress = null;
            });
          }
        },
      );
      await _events?.cancel();
      cancellation.check();
      if (!mounted) return;
      _cancellation = null;
      setState(() => _working = false);
      await Navigator.of(
        context,
      ).push(MaterialPageRoute<void>(builder: (_) => ViewerScreen(scan: scan)));
    } catch (e) {
      await _events?.cancel();
      if (mounted) {
        setState(() {
          _working = false;
          _error = _wasCancelled(e)
              ? 'بازسازی لغو شد؛ عکس‌ها و مدل‌های قبلی محفوظ‌اند.'
              : e is PlatformException
                  ? e.message ?? 'بازسازی این اسکن کامل نشد؛ عکس‌ها محفوظ‌اند.'
                  : '$e';
        });
      }
    } finally {
      _cancellation = null;
      _cancelling = false;
      await _events?.cancel();
      _events = null;
    }
  }

  Future<void> _rebuildOpenMvs({
    bool loadOnly = false,
    bool mobileSurface = false,
    int maxResolution = 960,
  }) async {
    final capture = _selected;
    if (capture == null || _working) return;
    final cancellation = _cancellation = ProcessingCancellation();
    _cancelling = false;
    setState(() {
      _working = true;
      _error = null;
      _progress = null;
      _status = 'در حال آماده‌سازی عکس‌ها...';
    });
    await _events?.cancel();
    if (!loadOnly) {
      _reconstructionClock = Stopwatch()..start();
      _elapsedTimer = Timer.periodic(const Duration(seconds: 1), (_) {
        if (mounted) setState(() {});
      });
    }
    _events = _channel.events().listen((event) {
      if (!mounted || _cancelling || !event.status.startsWith('openmvs:')) {
        return;
      }
      final phase = event.status.substring(8);
      if (phase.startsWith('dense:')) {
        setState(() {
          _status = 'در حال بازسازی عمق سطح...';
          _progress = reconstructionFraction(phase, 'dense');
        });
        return;
      }
      if (phase.startsWith('mobileGeometry:')) {
        final parts = phase.split(':');
        final completed = int.tryParse(parts[1]);
        final total = int.tryParse(parts[2]);
        setState(() {
          _status = 'ساخت هندسه روی گوشی: ${parts[1]} از ${parts[2]} عکس';
          _progress = completed != null && total != null && total > 0
              ? completed / total
              : null;
        });
        return;
      }
      final label = switch (phase) {
        'mobileGeometry' => 'در حال ساخت هندسهٔ سبک روی گوشی...',
        'resumingGeometry' => 'ادامهٔ بافت‌گذاری از سطح ذخیره‌شده...',
        'cached' =>
          'در حال بازکردن خروجی همین عکس‌ها؛ پردازش تکراری لازم نیست...',
        'preparing' => 'در حال تطبیق عکس‌ها و آماده‌سازی هندسه...',
        'loading' => 'در حال خواندن عکس‌های کالیبره‌شده...',
        'dense' => 'در حال بازسازی عمق سطح...',
        'mesh' => 'در حال ساخت سطح سه‌بعدی...',
        'refine' => 'در حال اصلاح جزئیات سطح...',
        'texture' => 'در حال انتقال بافت عکس‌ها به مدل...',
        'complete' => 'در حال آماده‌سازی نمایش مدل...',
        _ => 'در حال بازسازی روی گوشی...',
      };
      setState(() {
        _status = label;
        _progress = phase == 'dense' ? 0 : null;
      });
    });
    try {
      final result = await _channel.reconstructOpenMvs(
        capture.id,
        _size,
        loadOnly: loadOnly,
        mobileSurface: mobileSurface,
        maxResolution: maxResolution,
        planarSurfaces: _planarSurfaces,
      );
      cancellation.check();
      if (result.scan.reconstructionReport?['textureAvailable'] != false) {
        await attachOpenMvsTexture(
          result.scan,
          result.directory,
          cancellation: cancellation,
        );
      }
      _elapsedTimer?.cancel();
      _reconstructionClock?.stop();
      if (!mounted) return;
      _cancellation = null;
      setState(() => _working = false);
      await Navigator.of(context).push(
        MaterialPageRoute<void>(
          builder: (_) => OpenMvsReviewScreen(
            scan: result.scan,
            directory: result.directory,
          ),
        ),
      );
    } catch (e) {
      if (mounted) {
        setState(
          () => _error = _wasCancelled(e)
              ? 'بازسازی لغو شد؛ عکس‌ها و مدل‌های قبلی محفوظ‌اند.'
              : e is PlatformException
                  ? e.message
                  : '$e',
        );
        _revealError();
      }
    } finally {
      _elapsedTimer?.cancel();
      _elapsedTimer = null;
      _reconstructionClock = null;
      _cancellation = null;
      _cancelling = false;
      await _events?.cancel();
      _events = null;
      if (mounted) setState(() => _working = false);
    }
  }

  Future<void> _openSaved({bool original = false}) async {
    final capture = _selected;
    if (capture == null || _working) return;
    setState(() {
      _working = true;
      _error = null;
      _progress = null;
      _status = 'در حال آماده‌سازی مدل ذخیره‌شده...';
    });
    try {
      final raw = await _channel.loadSavedCapture(
        capture.id,
        original: original,
      );
      final scan = await ScanProcessor.process(raw);
      if (!mounted) return;
      setState(() => _working = false);
      await Navigator.of(
        context,
      ).push(MaterialPageRoute<void>(builder: (_) => ViewerScreen(scan: scan)));
    } catch (e) {
      if (mounted) {
        setState(() {
          _working = false;
          _error = '$e';
        });
      }
    }
  }

  @override
  void dispose() {
    _elapsedTimer?.cancel();
    _events?.cancel();
    _scroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: !_working,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('بازسازی اسکن ذخیره‌شده'),
          automaticallyImplyLeading: !_working,
        ),
        body: Padding(
          padding: const EdgeInsets.all(20),
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : ListView(
                  controller: _scroll,
                  children: [
                    if (_error != null) ...[
                      Text(
                        _error!,
                        style: const TextStyle(color: Colors.orangeAccent),
                      ),
                      const SizedBox(height: 16),
                    ],
                    const Text(
                      'عکس‌های اصلی روی همین گوشی پردازش می‌شوند. اسکن قبلی محفوظ می‌ماند.',
                    ),
                    const SizedBox(height: 16),
                    if (_captures.isEmpty)
                      const Text('اسکنی با حداقل سه عکس ذخیره‌شده پیدا نشد.')
                    else ...[
                      DropdownButton<PhotoCapture>(
                        isExpanded: true,
                        value: _selected,
                        items: _captures
                            .map(
                              (c) => DropdownMenuItem(
                                value: c,
                                child: Text(
                                  '${c.displayName} · ${c.kind.label} · ${c.frames} عکس',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ),
                            )
                            .toList(),
                        onChanged: _working
                            ? null
                            : (c) {
                                if (c != null) _select(c);
                              },
                      ),
                      TextButton.icon(
                        onPressed: _working || _selected == null
                            ? null
                            : _deleteSelected,
                        style: TextButton.styleFrom(
                          foregroundColor: Theme.of(context).colorScheme.error,
                        ),
                        icon: const Icon(Icons.delete_outline),
                        label: const Text('حذف اسکن انتخاب‌شده'),
                      ),
                      if (_preview != null)
                        Image.memory(
                          _preview!,
                          height: 200,
                          fit: BoxFit.contain,
                        ),
                      const SizedBox(height: 16),
                      Text('محدودهٔ جسم: ${(_size * 100).round()} سانتی‌متر'),
                      Slider(
                        value: _size,
                        min: .1,
                        max: 1,
                        divisions: 18,
                        onChanged:
                            _working ? null : (v) => setState(() => _size = v),
                      ),
                      const Text('محدوده را کمی بزرگ‌تر از جسم انتخاب کنید.'),
                      if (_selected?.kind != ScanKind.head)
                        CheckboxListTile(
                          contentPadding: EdgeInsets.zero,
                          title: const Text('تکمیل سطوح تخت (مثل باکس)'),
                          subtitle: const Text(
                            'برای اجسام خمیده یا دارای سوراخ خاموش کنید.',
                          ),
                          value: _planarSurfaces,
                          onChanged: _working
                              ? null
                              : (v) => setState(() => _planarSurfaces = v!),
                        ),
                      const SizedBox(height: 16),
                      if (_selected?.modelAvailable ?? false)
                        OutlinedButton.icon(
                          onPressed: _working ? null : () => _openSaved(),
                          icon: const Icon(Icons.view_in_ar),
                          label: const Text('نمایش آخرین مدل'),
                        ),
                      if ((_selected?.hasReconstruction ?? false) &&
                          (_selected?.originalModelAvailable ?? false))
                        OutlinedButton.icon(
                          onPressed: _working
                              ? null
                              : () => _openSaved(original: true),
                          icon: const Icon(Icons.compare_arrows),
                          label: const Text('نمایش مدل اولیه برای مقایسه'),
                        ),
                      FilledButton.icon(
                        onPressed: _working
                            ? null
                            : _openMvsAvailable &&
                                    _selected?.kind == ScanKind.object
                                ? () => _rebuildOpenMvs(maxResolution: 640)
                                : _rebuild,
                        icon: const Icon(Icons.auto_fix_high),
                        label: const Text('بازسازی روی گوشی'),
                      ),
                      if (_openMvsAvailable &&
                          _selected?.kind == ScanKind.object)
                        FilledButton.icon(
                          onPressed: _working
                              ? null
                              : () => _rebuildOpenMvs(mobileSurface: true),
                          icon: const Icon(Icons.photo_library_outlined),
                          label:
                              const Text('بازسازی سبک با بافت عکس (آزمایشی)'),
                        ),
                      if (_openMvsAvailable &&
                          _selected?.kind == ScanKind.object)
                        OutlinedButton.icon(
                          onPressed: _working ? null : () => _rebuildOpenMvs(),
                          icon: const Icon(Icons.science_outlined),
                          label:
                              const Text('بازسازی کامل OpenMVS (جزئیات بیشتر)'),
                        ),
                      if (_openMvsAvailable &&
                          _selected?.kind == ScanKind.object)
                        OutlinedButton.icon(
                          onPressed: _working
                              ? null
                              : () => _rebuildOpenMvs(loadOnly: true),
                          icon: const Icon(Icons.image_outlined),
                          label: const Text('نمایش خروجی ذخیره‌شدهٔ OpenMVS'),
                        ),
                    ],
                    if (_working) ...[
                      const SizedBox(height: 20),
                      ReconstructionProgress(value: _progress),
                      const SizedBox(height: 12),
                      Text(_status),
                      if (_cancellation != null)
                        OutlinedButton.icon(
                          onPressed: _cancelling ? null : _cancelReconstruction,
                          icon: const Icon(Icons.stop_circle_outlined),
                          label: Text(
                            _cancelling
                                ? 'در حال انصراف...'
                                : 'انصراف از بازسازی',
                          ),
                        ),
                      if (_reconstructionClock != null)
                        Text(
                          'زمان سپری‌شده: '
                          '${_reconstructionClock!.elapsed.inMinutes} دقیقه و '
                          '${_reconstructionClock!.elapsed.inSeconds % 60} ثانیه',
                        ),
                    ],
                  ],
                ),
        ),
      ),
    );
  }
}
