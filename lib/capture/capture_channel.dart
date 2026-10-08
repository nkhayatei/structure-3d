import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../model/scan.dart';
import '../model/scan_kind.dart';
import '../model/head_scan_profile.dart';
import '../io/openmvs_texture.dart';
import 'synthetic_scan.dart';

/// The Dart side of the native capture bridge.
///
/// Depth capture is platform-specific (ARKit on iOS, ARCore Depth on Android), so
/// only the *capture* is native — a thin plugin on each platform. Everything after
/// (viewer, editing, optimization, export) is shared Dart. This class is the whole
/// contract between the two.
///
/// Mesh/point data comes back as ONE binary blob per event (not per-vertex calls):
/// see [MeshCodec] for the layout. That keeps the channel cheap even at hundreds
/// of thousands of vertices.
class CaptureChannel {
  CaptureChannel._();
  static final CaptureChannel instance = CaptureChannel._();

  static const MethodChannel _method = MethodChannel('structura/capture');
  static const EventChannel _events = EventChannel('structura/capture/events');

  Stream<CaptureEvent>? _stream;

  /// Device-free test mode. When true, capture returns a SYNTHETIC raw scan
  /// (`SyntheticScan`) instead of talking to the native plugin — so the whole
  /// capture→process→view→export pipeline runs on a simulator / plain machine /
  /// in `flutter test`, with no LiDAR device. Off by default (real capture).
  /// The capture UI can flip this on when `querySupport()` reports no sensor, so
  /// the app is demonstrable everywhere and honestly labelled "Simulated".
  bool simulate = false;

  /// Whether this device can do depth capture at all, and at what quality.
  /// Called before showing the capture UI so we can guide the user honestly.
  Future<CaptureSupport> querySupport() async {
    try {
      final Map<Object?, Object?> r =
          await _method.invokeMethod('querySupport') as Map<Object?, Object?>;
      return CaptureSupport(
        supported: r['supported'] as bool? ?? false,
        quality: _qualityFromString(r['quality'] as String?),
        reason: r['reason'] as String?,
        supportsPhotoReconstruction:
            r['supportsPhotoReconstruction'] as bool? ?? false,
        supportsHeadCapScanning: r['supportsHeadCapScanning'] as bool? ?? false,
      );
    } on PlatformException catch (e) {
      return CaptureSupport(
        supported: false,
        quality: CaptureQuality.unknown,
        reason: e.message,
      );
    } on MissingPluginException {
      return const CaptureSupport(
        supported: false,
        quality: CaptureQuality.unknown,
        reason: 'Capture plugin not available on this platform build.',
      );
    }
  }

  /// Start a live capture session. Native begins pushing [CaptureEvent]s on the
  /// event stream (progress, incremental mesh chunks, coverage). In [simulate]
  /// mode there's no native session — the synthetic coverage stream drives the UI.
  Future<void> start({double voxelSizeMeters = 0.015}) {
    if (simulate) return Future<void>.value();
    return _method.invokeMethod('start', {'voxelSize': voxelSizeMeters});
  }

  Future<void> startRecording({
    double? objectSizeMeters,
    bool planarSurfaces = false,
    ScanKind kind = ScanKind.object,
    HeadScanProfile? headProfile,
  }) {
    if (simulate) return Future<void>.value();
    return _method.invokeMethod('startRecording', {
      if (kind != ScanKind.environment && objectSizeMeters != null)
        'objectSizeMeters': objectSizeMeters,
      'planarSurfaces': kind != ScanKind.head && planarSurfaces,
      'scanKind': kind.name,
      if (kind == ScanKind.head && headProfile != null)
        'headProfile': headProfile.toJson(),
    });
  }

  /// Pause without discarding accumulated geometry.
  Future<void> pause() =>
      simulate ? Future<void>.value() : _method.invokeMethod('pause');

  Future<bool> queryTorchSupport() async =>
      !simulate &&
      (await _method.invokeMethod<bool>('queryTorchSupport') ?? false);

  Future<bool> setTorch(bool enabled) async =>
      await _method.invokeMethod<bool>('setTorch', {'enabled': enabled}) ??
      false;

  /// Resume a paused session.
  Future<void> resume() =>
      simulate ? Future<void>.value() : _method.invokeMethod('resume');

  /// Stop + finalize. Native fuses everything and returns the completed [Scan]
  /// (mesh + point cloud + quality). Also ends the event stream.
  Future<Scan> finish() async {
    if (simulate) {
      // A realistic noisy raw scan, so the rest of the pipeline runs for real.
      return SyntheticScan.room();
    }
    final Map<Object?, Object?> r =
        await _method.invokeMethod('finish') as Map<Object?, Object?>;
    return _scanWithTextureFromNative(r);
  }

  Future<String> prepareFinish() async {
    if (simulate) return 'simulated';
    final id = await _method.invokeMethod<String>('prepareFinish');
    if (id == null) throw StateError('Capture was not saved');
    return id;
  }

  Future<void> setCaptureName(String id, String name) => simulate
      ? Future<void>.value()
      : _method.invokeMethod<void>('setCaptureName', {'id': id, 'name': name});

  Future<List<PhotoCapture>> listPhotoCaptures() async {
    final result =
        await _method.invokeListMethod<Object?>('listPhotoCaptures') ?? [];
    return result.map((e) {
      final m = e! as Map<Object?, Object?>;
      return PhotoCapture(
        m['id']! as String,
        (m['frames']! as num).toInt(),
        name: m['name'] as String?,
        modelAvailable: m['modelAvailable'] as bool? ?? false,
        hasReconstruction: m['hasReconstruction'] as bool? ?? false,
        originalModelAvailable: m['originalModelAvailable'] as bool? ?? false,
        planarSurfaces: m['planarSurfaces'] as bool? ?? false,
        objectSizeMeters: (m['objectSizeMeters'] as num?)?.toDouble(),
        kind: scanKindFromName(m['scanKind'] as String?, hasObjectBounds: true),
      );
    }).toList();
  }

  Future<Uint8List?> capturePreview(String id) =>
      _method.invokeMethod<Uint8List>('capturePreview', {'id': id});

  Future<void> deleteSavedCapture(String id) =>
      _method.invokeMethod<void>('deleteSavedCapture', {'id': id});

  Future<Scan> loadSavedCapture(String id, {bool original = false}) async {
    final r = await _method.invokeMapMethod<Object?, Object?>(
      'loadSavedCapture',
      {'id': id, 'original': original},
    );
    if (r == null) throw StateError('No saved scan returned');
    return _scanWithTextureFromNative(r);
  }

  Future<Scan> reconstructSavedCapture(
    String id,
    double size, {
    bool planarSurfaces = false,
  }) async {
    final r = await _method.invokeMapMethod<Object?, Object?>(
      'reconstructSavedCapture',
      {'id': id, 'objectSizeMeters': size, 'planarSurfaces': planarSurfaces},
    );
    if (r == null) throw StateError('No reconstructed scan returned');
    return _scanFromNative(r);
  }

  static Scan _scanFromNative(Map<Object?, Object?> r) {
    final meshBlob = r['mesh'] as Uint8List?;
    final cloudBlob = r['pointCloud'] as Uint8List?;
    return Scan(
      name: r['name'] as String? ?? 'Scan',
      id: r['id'] as String? ??
          DateTime.now().microsecondsSinceEpoch.toString(),
      createdAt: DateTime.now(),
      quality: _qualityFromString(r['quality'] as String?),
      reconstructionReport: r['reconstructionReport'] is String
          ? jsonDecode(r['reconstructionReport'] as String)
              as Map<String, dynamic>
          : null,
      kind: scanKindFromName(
        r['scanKind'] as String?,
        hasObjectBounds: ((r['objectSizeMeters'] as num?)?.toDouble() ?? 0) > 0,
      ),
      headProfile: r['headProfile'] is Map
          ? HeadScanProfile.fromJson(
              Map<String, dynamic>.from(r['headProfile'] as Map),
            )
          : null,
      objectSizeMeters: ((r['objectSizeMeters'] as num?)?.toDouble() ?? 0) > 0
          ? (r['objectSizeMeters'] as num).toDouble()
          : null,
      mesh: meshBlob != null ? MeshCodec.decodeMesh(meshBlob) : _emptyMesh(),
      pointCloud: cloudBlob != null ? MeshCodec.decodeCloud(cloudBlob) : null,
      gravityAligned: r['gravityAligned'] as bool? ?? false,
    );
  }

  static Future<Scan> _scanWithTextureFromNative(
      Map<Object?, Object?> r) async {
    final scan = _scanFromNative(r);
    final directory = r['textureDirectory'];
    if (directory is String && directory.isNotEmpty) {
      await attachOpenMvsTexture(scan, directory);
    }
    return scan;
  }

  Future<bool> openMvsAvailable() async {
    if (simulate) return false;
    try {
      return await _method.invokeMethod<bool>('openMvsAvailable') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<({Scan scan, String directory})> reconstructOpenMvs(
    String id,
    double size, {
    bool loadOnly = false,
    bool mobileSurface = false,
    int maxResolution = 960,
    bool planarSurfaces = false,
  }) async {
    final r = await _method.invokeMapMethod<Object?, Object?>(
      loadOnly ? 'loadOpenMvs' : 'reconstructOpenMvs',
      {
        'id': id,
        'objectSizeMeters': size,
        'mobileSurface': mobileSurface,
        'maxResolution': maxResolution,
        'planarSurfaces': planarSurfaces,
      },
    );
    if (r == null || r['directory'] is! String) {
      throw StateError('No OpenMVS result');
    }
    return (scan: _scanFromNative(r), directory: r['directory'] as String);
  }

  /// Discard the session entirely.
  Future<bool> cancelReconstruction() async => simulate
      ? false
      : (await _method.invokeMethod<bool>('cancelReconstruction') ?? false);

  Future<void> cancel() =>
      simulate ? Future<void>.value() : _method.invokeMethod('cancel');

  /// Live events during capture (coverage %, incremental mesh, frame count). In
  /// [simulate] mode, a synthetic coverage ramp drives the progress ring so the
  /// capture screen behaves exactly as it would with a real sensor.
  Stream<CaptureEvent> events() {
    if (simulate) return _simulatedEvents();
    return _stream ??= _events
        .receiveBroadcastStream()
        .map((dynamic e) => CaptureEvent.fromMap(e as Map<Object?, Object?>))
        .handleError((Object err) {
      if (kDebugMode) debugPrint('capture event error: $err');
    });
  }

  /// A coverage ramp 0→1 over ~3.5s, ~6 updates/sec, mimicking a live scan.
  Stream<CaptureEvent> _simulatedEvents() async* {
    const steps = 20;
    yield CaptureEvent(
      type: 'ready',
      coverage: 0,
      frameCount: 0,
      vertexCount: 0,
    );

    for (var i = 1; i <= steps; i++) {
      await Future<void>.delayed(const Duration(milliseconds: 175));
      final t = i / steps;
      yield CaptureEvent(
        type: 'progress',
        coverage: t,
        frameCount: i * 10,
        vertexCount: (t * 12000).round(),
      );
    }
  }

  static CaptureQuality _qualityFromString(String? s) => switch (s) {
        'lidar' => CaptureQuality.lidar,
        'depthFromMotion' => CaptureQuality.depthFromMotion,
        _ => CaptureQuality.unknown,
      };

  static MeshData _emptyMesh() =>
      MeshData(positions: Float32List(0), indices: Uint32List(0));
}

/// What capture this device can do, surfaced before the user starts.
class CaptureSupport {
  const CaptureSupport({
    required this.supported,
    required this.quality,
    this.reason,
    this.supportsPhotoReconstruction = false,
    this.supportsHeadCapScanning = false,
  });
  final bool supported;
  final CaptureQuality quality;

  /// Human-readable reason when [supported] is false (no ToF, ARCore missing…).
  final String? reason;
  final bool supportsPhotoReconstruction;
  final bool supportsHeadCapScanning;
}

class PhotoCapture {
  const PhotoCapture(
    this.id,
    this.frames, {
    this.name,
    this.modelAvailable = false,
    this.hasReconstruction = false,
    this.originalModelAvailable = false,
    this.planarSurfaces = false,
    this.objectSizeMeters,
    this.kind = ScanKind.object,
  });
  final String id;
  final String? name;
  String get displayName => name ?? id;
  final int frames;
  final bool modelAvailable;
  final bool hasReconstruction;
  final bool originalModelAvailable;
  final bool planarSurfaces;
  final double? objectSizeMeters;
  final ScanKind kind;
}

/// A live update during a capture session.
class CaptureEvent {
  CaptureEvent({
    required this.type,
    required this.coverage,
    required this.frameCount,
    required this.vertexCount,
    this.keyframes = 0,
    this.depthFps = 0,
    this.status = 'scanning',
    this.incrementalMesh,
    this.headMarkersVisible = 0,
    this.headMarkersSeen = 0,
    this.headRegionsSeen = 0,
    this.viewSectors,
    this.largestViewGapDegrees,
    this.guidance,
  });

  final String type;

  /// 0..1 rough scanned-coverage estimate (drives the progress ring).
  final double coverage;
  final int frameCount;
  final int vertexCount;
  final double depthFps;
  final String status;
  final int headMarkersVisible, headMarkersSeen, headRegionsSeen;

  /// Camera bearings relative to the live estimated target; not surface completeness.
  final int? viewSectors;
  final double? largestViewGapDegrees;
  final CaptureGuidance? guidance;

  /// How many posed color keyframes have been captured so far. More keyframes →
  /// more of the final mesh gets real color (vs. neutral grey). Surfaced so the
  /// capture UI can nudge the user to cover the space ("keep moving to colour it").
  final int keyframes;

  /// Optional incremental mesh preview (decimated) for the live overlay.
  final MeshData? incrementalMesh;

  factory CaptureEvent.fromMap(Map<Object?, Object?> m) {
    final blob = m['preview'] as Uint8List?;
    return CaptureEvent(
      type: m['type'] as String? ?? 'progress',
      coverage: (m['coverage'] as num?)?.toDouble() ?? 0,
      frameCount: (m['frameCount'] as num?)?.toInt() ?? 0,
      vertexCount: (m['vertexCount'] as num?)?.toInt() ?? 0,
      keyframes: (m['keyframes'] as num?)?.toInt() ?? 0,
      depthFps: (m['depthFps'] as num?)?.toDouble() ?? 0,
      status: m['status'] as String? ?? 'scanning',
      headMarkersVisible: (m['headMarkersVisible'] as num?)?.toInt() ?? 0,
      headMarkersSeen: (m['headMarkersSeen'] as num?)?.toInt() ?? 0,
      headRegionsSeen: (m['headRegionsSeen'] as num?)?.toInt() ?? 0,
      viewSectors: (m['viewSectors'] as num?)?.toInt(),
      largestViewGapDegrees: (m['largestViewGapDegrees'] as num?)?.toDouble(),
      guidance: m['type'] == 'guidance' ? CaptureGuidance.fromMap(m) : null,
      incrementalMesh: blob != null ? MeshCodec.decodeMesh(blob) : null,
    );
  }
}

/// Measured live guidance. Missing/expired depth never implies a safe distance.
class CaptureGuidance {
  const CaptureGuidance({
    this.distanceMeters,
    this.referenceMeters,
    this.minMeters,
    this.maxMeters,
    this.state = 'waiting',
    this.focusState = 'auto',
    this.source,
    this.stable = false,
  });
  final double? distanceMeters, referenceMeters, minMeters, maxMeters;
  final String state, focusState;
  final String? source;
  final bool stable;

  factory CaptureGuidance.fromMap(Map<Object?, Object?> map) {
    double? number(String key) {
      final value = (map[key] as num?)?.toDouble();
      return value != null && value.isFinite && value > 0 ? value : null;
    }

    final distance = number('distanceMeters');
    var state = map['distanceState'] as String? ?? 'waiting';
    if (distance == null &&
        ['good', 'tooClose', 'tooFar', 'measuring'].contains(state)) {
      state = 'waiting';
    }
    return CaptureGuidance(
      distanceMeters: distance,
      referenceMeters: number('distanceReferenceMeters'),
      minMeters: number('distanceMinMeters'),
      maxMeters: number('distanceMaxMeters'),
      state: state,
      focusState: map['focusState'] as String? ?? 'auto',
      source: map['distanceSource'] as String?,
      stable: map['distanceStable'] as bool? ?? false,
    );
  }
  CaptureGuidance get expired => CaptureGuidance(
        referenceMeters: referenceMeters,
        minMeters: minMeters,
        maxMeters: maxMeters,
        focusState: 'unknown',
      );
}

/// Binary layout for mesh/cloud blobs crossing the channel.
///
/// Little-endian. A tiny header then packed buffers. This is intentionally simple
/// (no protobuf dep) and symmetric with the native encoders in the plugins.
///
/// MESH blob:
///   magic  u32  0x53544D31 ('STM1')
///   vCount u32
///   iCount u32
///   flags  u32   bit0 = has normals, bit1 = has colors, bit2 = truncated
///   positions  vCount*3  f32
///   normals    vCount*3  f32   (if bit0)
///   colors     vCount*4  u8    (if bit1)
///   indices    iCount    u32
///
/// CLOUD blob:
///   magic  u32  0x53544331 ('STC1')
///   pCount u32
///   flags  u32   bit0 = has colors, bit1 = has confidence
///   positions  pCount*3  f32
///   colors     pCount*4  u8    (if bit0)
///   confidence pCount     f32   (if bit1)
class MeshCodec {
  static const int meshMagic = 0x53544D31;
  static const int cloudMagic = 0x53544331;

  static MeshData decodeMesh(Uint8List blob) {
    final bd = ByteData.sublistView(blob);
    var o = 0;
    final magic = bd.getUint32(o, Endian.little);
    o += 4;
    if (magic != meshMagic) {
      throw const FormatException('bad mesh blob magic');
    }
    final vCount = bd.getUint32(o, Endian.little);
    o += 4;
    final iCount = bd.getUint32(o, Endian.little);
    o += 4;
    final flags = bd.getUint32(o, Endian.little);
    o += 4;
    final hasNormals = flags & 0x1 != 0;
    final hasColors = flags & 0x2 != 0;

    final positions = Float32List(vCount * 3);
    for (var i = 0; i < positions.length; i++) {
      positions[i] = bd.getFloat32(o, Endian.little);
      o += 4;
    }
    Float32List normals = Float32List(0);
    if (hasNormals) {
      normals = Float32List(vCount * 3);
      for (var i = 0; i < normals.length; i++) {
        normals[i] = bd.getFloat32(o, Endian.little);
        o += 4;
      }
    }
    Uint8List colors = Uint8List(0);
    if (hasColors) {
      colors = Uint8List(vCount * 4);
      for (var i = 0; i < colors.length; i++) {
        colors[i] = bd.getUint8(o);
        o += 1;
      }
    }
    final indices = Uint32List(iCount);
    for (var i = 0; i < iCount; i++) {
      indices[i] = bd.getUint32(o, Endian.little);
      o += 4;
    }
    return MeshData(
      positions: positions,
      indices: indices,
      normals: normals,
      colors: colors,
      extractionTruncated: flags & 0x4 != 0,
    );
  }

  static PointCloud decodeCloud(Uint8List blob) {
    final bd = ByteData.sublistView(blob);
    var o = 0;
    final magic = bd.getUint32(o, Endian.little);
    o += 4;
    if (magic != cloudMagic) {
      throw const FormatException('bad cloud blob magic');
    }
    final pCount = bd.getUint32(o, Endian.little);
    o += 4;
    final flags = bd.getUint32(o, Endian.little);
    o += 4;
    final hasColors = flags & 0x1 != 0;
    final hasConf = flags & 0x2 != 0;

    final positions = Float32List(pCount * 3);
    for (var i = 0; i < positions.length; i++) {
      positions[i] = bd.getFloat32(o, Endian.little);
      o += 4;
    }
    Uint8List colors = Uint8List(0);
    if (hasColors) {
      colors = Uint8List(pCount * 4);
      for (var i = 0; i < colors.length; i++) {
        colors[i] = bd.getUint8(o);
        o += 1;
      }
    }
    Float32List conf = Float32List(0);
    if (hasConf) {
      conf = Float32List(pCount);
      for (var i = 0; i < pCount; i++) {
        conf[i] = bd.getFloat32(o, Endian.little);
        o += 4;
      }
    }
    return PointCloud(positions: positions, colors: colors, confidence: conf);
  }
}
