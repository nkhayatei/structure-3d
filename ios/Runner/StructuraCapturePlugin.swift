import Foundation
import Flutter
import ARKit
import AVFoundation

/// iOS capture bridge — ARKit LiDAR Scene Reconstruction.
///
/// Implements the `structura/capture` MethodChannel + `structura/capture/events`
/// EventChannel that lib/capture/capture_channel.dart talks to. Depth mesh comes
/// from `ARMeshAnchor`s (requires a LiDAR device); on finish() we fuse them into:
///   • an STM1 mesh blob — world-space positions + normals + per-vertex colors
///     sampled from the camera image,
///   • an STC1 point-cloud blob — world-space points from `sceneDepth`, colored,
///     with per-point confidence,
/// both decoded by the Dart `MeshCodec` and then cleaned by `ScanProcessor`.
///
/// Wiring: register in AppDelegate:
///   StructuraCapturePlugin.register(with: registrar(forPlugin: "Structura")!)
@available(iOS 14.0, *)
final class StructuraCapturePlugin: NSObject, FlutterPlugin, ARSessionDelegate {

  private var eventSink: FlutterEventSink?
  private var session: ARSession?
  private var meshAnchors: [UUID: ARMeshAnchor] = [:]
  private var frameCount = 0
  private var recording = false
  private var captureName = "Scan"
  private var scanKind = "environment"
  private var readyEmitted = false
  private var captureStartedAt: TimeInterval?
  private var lastProgressAt: TimeInterval = 0
  private var depthFrameCount = 0
  private var objectSizeMeters: Float?
  private var objectCenter: SIMD3<Float>?
  private var focusState = "auto"
  private var lockedLensPosition: Float?
  private var pendingFocusResult: FlutterResult?
  private var focusOperation = 0
  private var guidanceDistance: Float?
  private var guidanceReference: Float?
  private var guidancePoint: SIMD3<Float>?
  private var guidanceUpdatedAt: TimeInterval = -1
  private var guidanceSteadySince: TimeInterval = -1
  private var guidancePrevious: Float = 0
  private var guidanceState = "waiting"
  private var lastGuidanceEventAt: TimeInterval = 0

  /// The most recent frame, kept so finish() can fuse a depth point cloud and, as
  /// a fallback, sample colors. Cleared on finish/cancel so we never pin buffers.
  private var lastFrame: ARFrame?

  /// A sparse ring of posed keyframes captured through the WHOLE scan, so vertex
  /// coloring can draw on views of the whole space — not just wherever the camera
  /// happened to point at finish(). Without this, only the last frame's field of
  /// view got real color and the rest of the export came out grey (the exact
  /// grey-scan problem we set out to fix). Bounded, sampled by travel distance.
  private var keyframes: [ColorSampler] = []
  private var lastKeyframePosition: SIMD3<Float>?
  private let maxKeyframes = 24
  private let keyframeSpacingMeters: Float = 0.35

  static func register(with registrar: FlutterPluginRegistrar) {
    let instance = StructuraCapturePlugin()
    let method = FlutterMethodChannel(name: "structura/capture",
                                      binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(instance, channel: method)
    let events = FlutterEventChannel(name: "structura/capture/events",
                                     binaryMessenger: registrar.messenger())
    events.setStreamHandler(instance)
  }

  // MARK: - MethodChannel

  func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "querySupport":
      result(querySupport())
    case "queryTorchSupport":
      result(torchDevice()?.hasTorch == true)
    case "setTorch":
      do {
        let enabled = (call.arguments as? [String: Any])?["enabled"] as? Bool ?? false
        result(try setTorch(enabled))
      } catch {
        result(FlutterError(code: "torch_failed", message: error.localizedDescription, details: nil))
      }
    case "start":
      start()
      result(nil)
    case "startRecording":
      guard !recording && pendingFocusResult == nil else {
        result(FlutterError(code: "capture_busy", message: "ثبت در حال اجرا است.", details: nil)); return
      }
      let args = call.arguments as? [String: Any]
      let kind = args?["scanKind"] as? String ?? (args?["objectSizeMeters"] == nil ? "environment" : "object")
      guard kind == "environment" || kind == "object" else {
        result(FlutterError(code: "head_not_supported", message: "اسکن کلاه نشانگردار هنوز برای iOS پیاده‌سازی و آزمایش نشده است.", details: nil))
        return
      }
      scanKind = kind
      captureName = "Scan"
      objectSizeMeters = (args?["objectSizeMeters"] as? NSNumber).map { min(1, max(0.1, $0.floatValue)) }
      objectCenter = nil
      meshAnchors.removeAll()
      keyframes.removeAll()
      lastKeyframePosition = nil
      frameCount = 0
      depthFrameCount = 0
      captureStartedAt = nil
      beginRecording(result: result)
    case "pause":
      _ = try? setTorch(false)
      session?.pause()
      guidanceDistance = nil
      if pendingFocusResult != nil { releaseRecordingFocus() }
      if recording && lockedLensPosition != nil { focusState = "changed" }
      result(nil)
    case "resume":
      if let cfg = makeConfig() { session?.run(cfg) }
      result(nil)
    case "finish":
      if objectSizeMeters != nil && objectCenter == nil {
        result(FlutterError(code: "target_missing", message: "عمق مرکز جسم هنوز ثبت نشده است.", details: nil))
        return
      }
      result(finish())
    case "prepareFinish":
      _ = try? setTorch(false)
      recording = false
      session?.pause()
      releaseRecordingFocus()
      result("ios_pending")
    case "setCaptureName":
      let name = ((call.arguments as? [String: Any])?["name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
      guard !name.isEmpty, name.utf16.count <= 80 else {
        result(FlutterError(code: "capture_name_failed", message: "Enter a scan name (1–80 characters)", details: nil))
        return
      }
      captureName = name
      result(nil)
    case "cancelReconstruction":
      // Current iOS finish has no asynchronous native photo worker. Dart owns
      // cancellation of its post-processing isolate on both platforms.
      result(false)
    case "cancel":
      _ = try? setTorch(false)
      recording = false
      releaseRecordingFocus()
      session?.pause(); session = nil; meshAnchors.removeAll(); lastFrame = nil
      keyframes.removeAll(); lastKeyframePosition = nil
      result(nil)
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  private func querySupport() -> [String: Any] {
    let hasLidar = ARWorldTrackingConfiguration.supportsSceneReconstruction(.mesh)
    if hasLidar {
      return ["supported": true, "quality": "lidar", "supportsHeadCapScanning": false]
    }
    // No LiDAR: ARKit can still world-track but won't give a real depth mesh.
    return [
      "supported": false,
      "quality": "unknown",
      "reason": "This iPhone has no LiDAR scanner. Structura needs a Pro model (iPhone 12 Pro or later) for depth capture.",
    ]
  }

  private func torchDevice() -> AVCaptureDevice? {
    if #available(iOS 16.0, *) {
      return ARWorldTrackingConfiguration.configurableCaptureDeviceForPrimaryCamera
    }
    return nil
  }

  private func setTorch(_ enabled: Bool) throws -> Bool {
    guard session != nil, let device = torchDevice(), device.hasTorch,
          device.isTorchModeSupported(enabled ? .on : .off) else {
      throw NSError(domain: "StructuraTorch", code: 1,
        userInfo: [NSLocalizedDescriptionKey: "Camera flash is not available"])
    }
    try device.lockForConfiguration()
    defer { device.unlockForConfiguration() }
    if enabled { try device.setTorchModeOn(level: 0.5) }
    else { device.torchMode = .off }
    return enabled
  }

  private func makeConfig() -> ARWorldTrackingConfiguration? {
    let cfg = ARWorldTrackingConfiguration()
    cfg.isAutoFocusEnabled = lockedLensPosition == nil
    // Prefer meshWithClassification — ARKit tags each face wall/floor/ceiling/
    // table/window/door/seat for FREE. That's the "well-defined, labelled" scan
    // (surfaced as named submeshes on export). Fall back to plain mesh if a device
    // supports reconstruction but not classification.
    if ARWorldTrackingConfiguration.supportsSceneReconstruction(.meshWithClassification) {
      cfg.sceneReconstruction = .meshWithClassification
    } else if ARWorldTrackingConfiguration.supportsSceneReconstruction(.mesh) {
      cfg.sceneReconstruction = .mesh
    } else {
      return nil
    }
    cfg.environmentTexturing = .automatic
    if type(of: cfg).supportsFrameSemantics(.sceneDepth) {
      cfg.frameSemantics.insert(.sceneDepth) // per-pixel depth for the point cloud
    }
    return cfg
  }

  private func start() {
    guard let cfg = makeConfig() else { return }
    // Prefer the platform-view ARSCNView's session so the live camera is visible
    // under the Flutter HUD. Fall back to a headless ARSession if the view
    // hasn't attached yet (rare race — CaptureScreen waits on onCreated).
    let session: ARSession
    if let view = ArSessionBridge.sceneView {
      session = view.session
      session.delegateQueue = .main
      view.session.delegate = self
      view.session.run(cfg, options: [.resetSceneReconstruction, .removeExistingAnchors])
    } else {
      session = ARSession()
      session.delegateQueue = .main
      session.delegate = self
      session.run(cfg, options: [.resetSceneReconstruction, .removeExistingAnchors])
    }
    self.session = session
    self.frameCount = 0
    self.recording = false
    self.readyEmitted = false
    self.captureStartedAt = nil
    self.lastProgressAt = 0
    self.depthFrameCount = 0
    self.objectSizeMeters = nil
    self.objectCenter = nil
    self.meshAnchors.removeAll()
    self.keyframes.removeAll()
    self.lastKeyframePosition = nil
    self.focusState = "auto"
    self.lockedLensPosition = nil
    self.guidanceDistance = nil
    self.guidanceReference = nil
    self.guidancePoint = nil
    self.guidanceUpdatedAt = -1
    self.guidanceSteadySince = -1
    self.guidanceState = "waiting"
    self.lastGuidanceEventAt = 0
  }

  /// Preserve the actual preview lens position, rather than ARKit's default
  /// fixed-focus plane. ARKit exposes its configurable primary device on iOS 16+.
  private func beginRecording(result: @escaping FlutterResult) {
    guard let session = session else {
      result(FlutterError(code: "camera_not_ready", message: "دوربین هنوز آماده نیست.", details: nil)); return
    }
    guard let device = torchDevice(), device.isFocusModeSupported(.locked),
          device.isLockingFocusWithCustomLensPositionSupported else {
      focusState = "unavailable"
      if let cfg = makeConfig() { session.run(cfg, options: [.resetSceneReconstruction, .removeExistingAnchors]) }
      recording = true; lockGuidanceReference(); result(nil); return
    }
    guard !device.isAdjustingFocus else {
      result(FlutterError(code: "focus_lock_failed", message: "گوشی را لحظه‌ای ثابت نگه دارید تا سوژه واضح شود؛ سپس ضبط را بزنید.", details: nil)); return
    }
    let lens = device.lensPosition
    lockedLensPosition = lens; focusState = "locking"
    pendingFocusResult = result; focusOperation += 1
    let operation = focusOperation
    if let cfg = makeConfig() { session.run(cfg, options: [.resetSceneReconstruction, .removeExistingAnchors]) }
    do {
      try device.lockForConfiguration()
      device.setFocusModeLocked(lensPosition: lens) { [weak self] _ in
        DispatchQueue.main.async {
          guard let self = self, self.focusOperation == operation,
                let done = self.pendingFocusResult else { return }
          guard device.focusMode == .locked, !device.isAdjustingFocus,
                abs(device.lensPosition - lens) < 0.01 else {
            self.failFocusLock(); return
          }
          self.pendingFocusResult = nil; self.focusState = "locked"
          self.recording = true; self.lockGuidanceReference(); done(nil)
        }
      }
      device.unlockForConfiguration()
    } catch { failFocusLock(); return }
    DispatchQueue.main.asyncAfter(deadline: .now() + 4) { [weak self] in
      guard let self = self, self.focusOperation == operation, self.pendingFocusResult != nil else { return }
      self.failFocusLock()
    }
  }

  private func failFocusLock() {
    let done = pendingFocusResult; pendingFocusResult = nil
    releaseRecordingFocus()
    if let cfg = makeConfig() { session?.run(cfg) }
    done?(FlutterError(code: "focus_lock_failed", message: "قفل فوکوس تأیید نشد؛ سوژه را واضح در مرکز نگه دارید و دوباره ضبط را بزنید.", details: nil))
  }

  private func releaseRecordingFocus() {
    focusOperation += 1
    let done = pendingFocusResult; pendingFocusResult = nil
    lockedLensPosition = nil; focusState = "auto"
    if let device = torchDevice(), device.isFocusModeSupported(.continuousAutoFocus) {
      do {
        try device.lockForConfiguration(); device.focusMode = .continuousAutoFocus; device.unlockForConfiguration()
      } catch { /* Camera may already have been released. */ }
    }
    done?(FlutterError(code: "focus_lock_cancelled", message: "ثبت لغو شد.", details: nil))
  }

  private func lockGuidanceReference() {
    guard let distance = guidanceDistance, let frame = lastFrame,
          frame.timestamp - guidanceUpdatedAt <= 0.7 else { return }
    guidanceReference = distance
    guidancePoint = measuredObjectCenter(frame: frame, guidance: true)
    guidanceState = "good"
  }

  private var focusAllowsCapture: Bool { focusState == "locked" || focusState == "unavailable" }

  private func updateGuidance(frame: ARFrame, tracking: Bool) {
    if recording && focusState == "locked", let lens = lockedLensPosition {
      if let device = torchDevice() {
        if device.focusMode != .locked || device.isAdjustingFocus || abs(device.lensPosition - lens) >= 0.01 { focusState = "changed" }
      } else { focusState = "changed" }
    }
    var targetVisible = true
    if tracking, let point = measuredObjectCenter(frame: frame, guidance: true) {
      if let target = guidancePoint, objectSizeMeters != nil {
        // The stored target is a surface point. Opposite cube corners can be
        // sqrt(3) * side apart; side alone rejects legitimate orbit views.
        targetVisible = simd_distance(point, target) <= sqrt(Float(3)) * (objectSizeMeters ?? 0.3) + 0.03
      }
      if targetVisible {
        let c = frame.camera.transform.columns.3
        let distance = simd_distance(point, SIMD3<Float>(c.x, c.y, c.z))
        if guidanceDistance == nil || frame.timestamp - guidanceUpdatedAt > 0.7 {
          guidanceDistance = distance; guidanceSteadySince = frame.timestamp
        } else {
          if abs(distance - guidancePrevious) > max(0.015, distance * 0.04) { guidanceSteadySince = frame.timestamp }
          guidanceDistance = guidanceDistance! * 0.65 + distance * 0.35
        }
        guidancePrevious = distance; guidanceUpdatedAt = frame.timestamp
        if recording && guidanceReference == nil && frame.timestamp - guidanceSteadySince >= 0.5 { lockGuidanceReference() }
      } else { guidanceDistance = nil; guidanceSteadySince = -1 }
    } else { guidanceDistance = nil; guidanceSteadySince = -1 }
    if frame.timestamp - lastGuidanceEventAt < 0.2 { return }
    lastGuidanceEventAt = frame.timestamp
    let distance = guidanceDistance.flatMap { frame.timestamp - guidanceUpdatedAt <= 0.7 ? $0 : nil }
    let tolerance = guidanceReference.map { max(0.025, $0 * 0.12) }
    let lower = guidanceReference.map { max(0.08, $0 - tolerance!) }
    let upper = guidanceReference.map { min(5, $0 + tolerance!) }
    if !tracking { guidanceState = "trackingLost" }
    else if !targetVisible { guidanceState = "surfaceUncertain" }
    else if let distance = distance {
      if let lower = lower, let upper = upper {
        if guidanceState == "tooClose" && distance < lower + 0.008 { guidanceState = "tooClose" }
        else if guidanceState == "tooFar" && distance > upper - 0.008 { guidanceState = "tooFar" }
        else if distance < lower { guidanceState = "tooClose" }
        else if distance > upper { guidanceState = "tooFar" }
        else { guidanceState = "good" }
      } else { guidanceState = "measuring" }
    } else { guidanceState = "waiting" }
    var event: [String: Any] = ["type": "guidance", "distanceState": guidanceState,
      "focusState": focusState, "distanceStable": distance != nil && frame.timestamp - guidanceSteadySince >= 0.5]
    if let distance = distance { event["distanceMeters"] = distance; event["distanceSource"] = "confidentSceneDepth" }
    if let reference = guidanceReference { event["distanceReferenceMeters"] = reference }
    if let lower = lower { event["distanceMinMeters"] = lower }
    if let upper = upper { event["distanceMaxMeters"] = upper }
    eventSink?(event)
  }

  // MARK: - ARSessionDelegate

  func session(_ session: ARSession, didUpdate frame: ARFrame) {
    self.lastFrame = frame
    let trackingNormal: Bool
    switch frame.camera.trackingState {
    case .normal: trackingNormal = true
    default: trackingNormal = false
    }
    if !readyEmitted && trackingNormal && frame.sceneDepth != nil {
      readyEmitted = true
      DispatchQueue.main.async { [weak self] in self?.eventSink?(["type": "ready"]) }
    }
    updateGuidance(frame: frame, tracking: trackingNormal)
    guard recording && focusAllowsCapture else { return }
    if trackingNormal && objectSizeMeters != nil && objectCenter == nil {
      objectCenter = measuredObjectCenter(frame: frame)
    }
    if captureStartedAt == nil { captureStartedAt = frame.timestamp }
    frameCount += 1
    if frame.sceneDepth != nil { depthFrameCount += 1 }

    // Keyframe ring: whenever the camera has travelled far enough since the last
    // keyframe, snapshot a ColorSampler for this pose. Sampled by DISTANCE (not
    // time) so a slow, thorough scan and a quick one both get even coverage. This
    // is what lets finish() color the whole space, not just the final view.
    let camPos = SIMD3<Float>(frame.camera.transform.columns.3.x,
                              frame.camera.transform.columns.3.y,
                              frame.camera.transform.columns.3.z)
    if trackingNormal && shouldCaptureKeyframe(at: camPos) {
      captureKeyframe(frame: frame, at: camPos)
    }

    // Same optional telemetry fields as Android; geometry stays STM1/STC1.
    if frame.timestamp - lastProgressAt < 0.3 { return }
    lastProgressAt = frame.timestamp
    let verts = selectedVertexCount()
    let coverage = min(1.0, Double(meshAnchors.count) / 40.0)
    let elapsed = max(1.0, frame.timestamp - (captureStartedAt ?? frame.timestamp))
    let status = !trackingNormal ? "trackingLost" :
      (objectSizeMeters != nil && objectCenter == nil ? "targetWaiting" :
        (frame.sceneDepth == nil ? "waitingForDepth" : "scanning"))
    let event: [String: Any] = [
      "type": "progress",
      "coverage": coverage,
      "frameCount": frameCount,
      "vertexCount": verts,
      "keyframes": keyframes.count,
      "depthFps": Double(depthFrameCount) / elapsed,
      "status": status,
    ]
    DispatchQueue.main.async { [weak self] in self?.eventSink?(event) }
  }

  /// True when the camera has moved at least `keyframeSpacingMeters` from the last
  /// keyframe (or there is none yet).
  private func shouldCaptureKeyframe(at pos: SIMD3<Float>) -> Bool {
    guard let last = lastKeyframePosition else { return true }
    return simd_distance(pos, last) >= (objectSizeMeters == nil ? keyframeSpacingMeters : 0.03)
  }

  /// Snapshot a posed color sampler for this frame, evicting the oldest when full
  /// so memory stays bounded (a ColorSampler copies the small pose + intrinsics;
  /// it does NOT retain the ARFrame's pixel buffers — it reads them now).
  private func captureKeyframe(frame: ARFrame, at pos: SIMD3<Float>) {
    let sampler = ColorSampler(frame: frame, retainPixels: true)
    keyframes.append(sampler)
    lastKeyframePosition = pos
    if keyframes.count > maxKeyframes { keyframes.removeFirst() }
  }

  func session(_ session: ARSession, didAdd anchors: [ARAnchor]) {
    guard recording && focusAllowsCapture else { return }
    for a in anchors { if let m = a as? ARMeshAnchor { meshAnchors[m.identifier] = m } }
  }

  func session(_ session: ARSession, didUpdate anchors: [ARAnchor]) {
    guard recording && focusAllowsCapture else { return }
    for a in anchors { if let m = a as? ARMeshAnchor { meshAnchors[m.identifier] = m } }
  }

  func session(_ session: ARSession, didRemove anchors: [ARAnchor]) {
    for a in anchors { meshAnchors.removeValue(forKey: a.identifier) }
  }

  // MARK: - Finalize → STM1 blob

  private func insideObject(_ p: SIMD3<Float>) -> Bool {
    guard let size = objectSizeMeters else { return true }
    guard let center = objectCenter else { return false }
    let delta = p - center
    return abs(delta.x) <= size / 2 && abs(delta.y) <= size / 2 && abs(delta.z) <= size / 2
  }

  private func selectedVertexCount() -> Int {
    if objectSizeMeters == nil {
      return meshAnchors.values.reduce(0) { $0 + $1.geometry.vertices.count }
    }
    guard objectCenter != nil else { return 0 }
    var count = 0
    for anchor in meshAnchors.values {
      let vertices = anchor.geometry.vertices
      let ptr = vertices.buffer.contents().advanced(by: vertices.offset)
      for i in 0..<vertices.count {
        let v = ptr.advanced(by: i * vertices.stride).assumingMemoryBound(to: (Float, Float, Float).self).pointee
        let world = anchor.transform * SIMD4<Float>(v.0, v.1, v.2, 1)
        if insideObject(SIMD3<Float>(world.x, world.y, world.z)) { count += 1 }
      }
    }
    return count
  }

  /// Only measured sceneDepth seeds the volume, never a plane behind the object.
  private func measuredObjectCenter(frame: ARFrame, guidance: Bool = false) -> SIMD3<Float>? {
    guard let depth = frame.sceneDepth, let confidence = depth.confidenceMap,
          let view = ArSessionBridge.sceneView else { return nil }
    let orientation = view.window?.windowScene?.interfaceOrientation ?? .portrait
    let imagePoint = CGPoint(x: 0.5, y: 0.5).applying(
      frame.displayTransform(for: orientation, viewportSize: view.bounds.size).inverted())
    guard imagePoint.x.isFinite, imagePoint.y.isFinite,
          (0...1).contains(imagePoint.x), (0...1).contains(imagePoint.y) else { return nil }
    let map = depth.depthMap
    let w = CVPixelBufferGetWidth(map), h = CVPixelBufferGetHeight(map)
    guard w > 0, h > 0, CVPixelBufferGetWidth(confidence) == w,
          CVPixelBufferGetHeight(confidence) == h else { return nil }
    let x = min(w - 1, max(0, Int(imagePoint.x * CGFloat(w))))
    let y = min(h - 1, max(0, Int(imagePoint.y * CGFloat(h))))
    CVPixelBufferLockBaseAddress(map, .readOnly)
    CVPixelBufferLockBaseAddress(confidence, .readOnly)
    defer {
      CVPixelBufferUnlockBaseAddress(map, .readOnly)
      CVPixelBufferUnlockBaseAddress(confidence, .readOnly)
    }
    guard let db = CVPixelBufferGetBaseAddress(map), let cb = CVPixelBufferGetBaseAddress(confidence) else { return nil }
    let dr = CVPixelBufferGetBytesPerRow(map), cr = CVPixelBufferGetBytesPerRow(confidence)
    var values: [Float] = []
    var central: [Float] = []
    for row in max(0, y - 3)...min(h - 1, y + 3) {
      let d = db.advanced(by: row * dr).assumingMemoryBound(to: Float.self)
      let c = cb.advanced(by: row * cr).assumingMemoryBound(to: UInt8.self)
      for col in max(0, x - 3)...min(w - 1, x + 3) {
        if c[col] >= (guidance ? 2 : 1) && d[col].isFinite &&
            d[col] >= (guidance ? 0.08 : 0.2) && d[col] <= (guidance ? 5 : 2) {
          values.append(d[col])
          if abs(row - y) <= 1 && abs(col - x) <= 1 { central.append(d[col]) }
        }
      }
    }
    let total = (min(h - 1, y + 3) - max(0, y - 3) + 1) * (min(w - 1, x + 3) - max(0, x - 3) + 1)
    guard values.count >= (guidance ? max(9, total / 3) : 5) else { return nil }
    values.sort()
    let z = values[values.count / 2]
    guard values[values.count * 3 / 4] - values[values.count / 4] <= (guidance ? max(0.015, z * 0.04) : 0.05) else { return nil }
    if guidance && central.filter({ abs($0 - z) <= max(0.015, z * 0.04) }).count < 3 { return nil }
    let camera = frame.camera
    let k = camera.intrinsics
    let sx = Float(w) / Float(camera.imageResolution.width)
    let sy = Float(h) / Float(camera.imageResolution.height)
    let px = (Float(x) - k[2][0] * sx) * z / (k[0][0] * sx)
    let py = (k[2][1] * sy - Float(y)) * z / (k[1][1] * sy)
    let world = camera.transform * SIMD4<Float>(px, py, -z, 1)
    return SIMD3<Float>(world.x, world.y, world.z)
  }

  private func finish() -> [String: Any] {
    _ = try? setTorch(false)
    recording = false
    // Color mesh verts from the WHOLE keyframe ring (each vertex gets the best
    // view that saw it), not just the last frame — so the entire space is colored,
    // not only the final field of view. Falls back to lastFrame if no keyframes.
    var samplers = keyframes
    if samplers.isEmpty, let f = lastFrame { samplers = [ColorSampler(frame: f, retainPixels: true)] }
    let meshBlob = fuseMeshToBlob(samplers: samplers)
    let cloudBlob = lastFrame.flatMap { fuseCloudToBlob(frame: $0) }
    session?.pause()
    releaseRecordingFocus()
    let id = UUID().uuidString
    session = nil
    var result: [String: Any] = [
      "id": id,
      "name": captureName,
      "quality": "lidar",
      "scanKind": scanKind,
      "gravityAligned": true, // ARKit world Y is gravity-aligned
      "objectSizeMeters": objectSizeMeters ?? 0,
      "mesh": FlutterStandardTypedData(bytes: meshBlob),
    ]
    if let cloudBlob { result["pointCloud"] = FlutterStandardTypedData(bytes: cloudBlob) }
    meshAnchors.removeAll()
    lastFrame = nil
    keyframes.removeAll()
    lastKeyframePosition = nil
    return result
  }

  /// Concatenate every ARMeshAnchor's geometry (transformed to world space) into
  /// the STM1 layout the Dart MeshCodec decodes. Normals always included. Each
  /// vertex is colored by the BEST keyframe that saw it (in front, in-frame,
  /// facing the camera, nearest) — so the whole space gets color, not just the
  /// last view. A vertex no keyframe saw stays neutral grey (honest, not invented).
  private func fuseMeshToBlob(samplers: [ColorSampler]) -> Data {
    var positions: [Float] = []
    var normals: [Float] = []
    var colors: [UInt8] = []
    var indices: [UInt32] = []
    let wantColor = !samplers.isEmpty

    for anchor in meshAnchors.values {
      let geo = anchor.geometry
      let transform = anchor.transform
      let vBuf = geo.vertices
      let nBuf = geo.normals
      let vCount = vBuf.count

      let vPtr = vBuf.buffer.contents().advanced(by: vBuf.offset)
      let nPtr = nBuf.buffer.contents().advanced(by: nBuf.offset)
      var remap = [Int](repeating: -1, count: vCount)

      for i in 0..<vCount {
        let v = vPtr.advanced(by: i * vBuf.stride)
          .assumingMemoryBound(to: (Float, Float, Float).self).pointee
        let world = transform * SIMD4<Float>(v.0, v.1, v.2, 1)
        if !insideObject(SIMD3<Float>(world.x, world.y, world.z)) { continue }
        remap[i] = positions.count / 3
        positions.append(world.x); positions.append(world.y); positions.append(world.z)

        let n = nPtr.advanced(by: i * nBuf.stride)
          .assumingMemoryBound(to: (Float, Float, Float).self).pointee
        let wn = transform * SIMD4<Float>(n.0, n.1, n.2, 0)
        normals.append(wn.x); normals.append(wn.y); normals.append(wn.z)

        if wantColor {
          let wp = SIMD3<Float>(world.x, world.y, world.z)
          let wnorm = simd_normalize(SIMD3<Float>(wn.x, wn.y, wn.z))
          let rgb = bestColor(atWorld: wp, normal: wnorm, samplers: samplers) ?? (180, 176, 170)
          colors.append(rgb.0); colors.append(rgb.1); colors.append(rgb.2); colors.append(255)
        }
      }

      // faces: geometry.faces is a triangle index buffer (UInt32 typically)
      let faces = geo.faces
      let idxPtr = faces.buffer.contents()
      let idxCount = faces.count * faces.indexCountPerPrimitive
      func faceIndex(_ i: Int) -> UInt32 {
        let p = idxPtr.advanced(by: i * faces.bytesPerIndex)
        return faces.bytesPerIndex == 2 ? UInt32(p.assumingMemoryBound(to: UInt16.self).pointee)
          : p.assumingMemoryBound(to: UInt32.self).pointee
      }
      for i in Swift.stride(from: 0, to: idxCount, by: 3) {
        let a = faceIndex(i), b = faceIndex(i + 1), c = faceIndex(i + 2)
        if remap[Int(a)] >= 0 && remap[Int(b)] >= 0 && remap[Int(c)] >= 0 {
          indices.append(UInt32(remap[Int(a)])); indices.append(UInt32(remap[Int(b)])); indices.append(UInt32(remap[Int(c)]))
        }
      }
    }

    return encodeStm1(positions: positions, normals: normals,
                      colors: wantColor ? colors : nil, indices: indices)
  }

  /// Pick the color for a world vertex from the best keyframe that saw it. Scores
  /// each candidate by proximity × facing (a camera looking at the vertex's front,
  /// from close, wins). Mirrors the Dart VertexColorizer so native + fallback agree.
  private func bestColor(atWorld p: SIMD3<Float>, normal n: SIMD3<Float>,
                         samplers: [ColorSampler]) -> (UInt8, UInt8, UInt8)? {
    var bestScore: Float = 0
    var best: (UInt8, UInt8, UInt8)?
    for s in samplers {
      guard let rgb = s.color(atWorld: p) else { continue }
      let toCam = s.cameraPositionWorld - p
      let dist = simd_length(toCam)
      if dist < 1e-4 { continue }
      let facing = simd_dot(n, toCam / dist)
      if facing <= 0.05 { continue } // camera sees the back
      let score = facing / dist
      if score > bestScore { bestScore = score; best = rgb }
    }
    return best
  }

  /// STM1 blob: magic, vCount, iCount, flags, positions, normals, [colors], indices.
  private func encodeStm1(positions: [Float], normals: [Float],
                          colors: [UInt8]?, indices: [UInt32]) -> Data {
    let vCount = UInt32(positions.count / 3)
    let iCount = UInt32(indices.count)
    var flags: UInt32 = 0x1 // bit0 = has normals
    if colors != nil { flags |= 0x2 } // bit1 = has colors
    var data = Data()
    func put32(_ v: UInt32) { var x = v.littleEndian; data.append(Data(bytes: &x, count: 4)) }
    func putF(_ v: Float) { var x = v.bitPattern.littleEndian; data.append(Data(bytes: &x, count: 4)) }
    put32(0x53544D31) // 'STM1'
    put32(vCount)
    put32(iCount)
    put32(flags)
    for f in positions { putF(f) }
    for f in normals { putF(f) }
    if let colors { data.append(contentsOf: colors) }
    for i in indices { put32(i) }
    return data
  }

  // MARK: - Point cloud (STC1) from sceneDepth

  /// Fuse the frame's LiDAR depth map into a world-space colored point cloud with
  /// per-point confidence — the STC1 blob Dart's MeshCodec.decodeCloud reads. This
  /// is the raw fusion product the heatmap view + point-cloud export need; without
  /// it those features had no data. Subsampled so the cloud stays phone-sized.
  private func fuseCloudToBlob(frame: ARFrame, stride: Int = 4) -> Data? {
    guard let depth = frame.sceneDepth ?? frame.smoothedSceneDepth else { return nil }
    let depthMap = depth.depthMap
    let confMap = depth.confidenceMap
    let sampler = ColorSampler(frame: frame)

    CVPixelBufferLockBaseAddress(depthMap, .readOnly)
    defer { CVPixelBufferUnlockBaseAddress(depthMap, .readOnly) }
    let w = CVPixelBufferGetWidth(depthMap)
    let h = CVPixelBufferGetHeight(depthMap)
    guard let dBase = CVPixelBufferGetBaseAddress(depthMap) else { return nil }
    let dRowBytes = CVPixelBufferGetBytesPerRow(depthMap)

    var confBase: UnsafeMutableRawPointer?
    var confRow = 0
    if let confMap {
      CVPixelBufferLockBaseAddress(confMap, .readOnly)
      confBase = CVPixelBufferGetBaseAddress(confMap)
      confRow = CVPixelBufferGetBytesPerRow(confMap)
    }
    defer { if let confMap { CVPixelBufferUnlockBaseAddress(confMap, .readOnly) } }

    // Unproject: depth pixel → camera-space ray → world. Uses the frame's camera
    // intrinsics (scaled to the depth-map resolution) and the inverse view.
    let cam = frame.camera
    let intr = cam.intrinsics
    let refW = Float(cam.imageResolution.width)
    let sx = Float(w) / refW
    let sy = Float(h) / Float(cam.imageResolution.height)
    let fx = intr[0][0] * sx, fy = intr[1][1] * sy
    let cx = intr[2][0] * sx, cy = intr[2][1] * sy
    let viewToWorld = cam.transform

    var positions: [Float] = []
    var colors: [UInt8] = []
    var confs: [Float] = []

    for y in Swift.stride(from: 0, to: h, by: stride) {
      let dRow = dBase.advanced(by: y * dRowBytes).assumingMemoryBound(to: Float32.self)
      let cRow = confBase?.advanced(by: y * confRow).assumingMemoryBound(to: UInt8.self)
      for x in Swift.stride(from: 0, to: w, by: stride) {
        let z = dRow[x]
        if !z.isFinite || z <= 0 || z > 8 { continue } // valid depth window (m)
        // ARKit confidence: 0 low, 1 medium, 2 high. Keep medium+.
        let confRaw = cRow?[x] ?? 2
        if confRaw < 1 { continue }
        // pixel → camera-space point (camera looks down -Z)
        let px = (Float(x) - cx) / fx
        let py = (cy - Float(y)) / fy
        let camPt = SIMD4<Float>(px * z, py * z, -z, 1)
        let world = viewToWorld * camPt
        if !insideObject(SIMD3<Float>(world.x, world.y, world.z)) { continue }
        positions.append(world.x); positions.append(world.y); positions.append(world.z)

        let rgb = sampler.color(atWorld: SIMD3<Float>(world.x, world.y, world.z))
          ?? (128, 128, 128)
        colors.append(rgb.0); colors.append(rgb.1); colors.append(rgb.2); colors.append(255)
        confs.append(Float(confRaw) / 2.0) // → 0..1
      }
    }
    if positions.isEmpty { return nil }
    return encodeStc1(positions: positions, colors: colors, confidence: confs)
  }

  /// STC1 blob: magic, pCount, flags, positions, [colors], [confidence].
  private func encodeStc1(positions: [Float], colors: [UInt8], confidence: [Float]) -> Data {
    let pCount = UInt32(positions.count / 3)
    let flags: UInt32 = 0x1 | 0x2 // bit0 colors, bit1 confidence
    var data = Data()
    func put32(_ v: UInt32) { var x = v.littleEndian; data.append(Data(bytes: &x, count: 4)) }
    func putF(_ v: Float) { var x = v.bitPattern.littleEndian; data.append(Data(bytes: &x, count: 4)) }
    put32(0x53544331) // 'STC1'
    put32(pCount)
    put32(flags)
    for f in positions { putF(f) }
    data.append(contentsOf: colors)
    for c in confidence { putF(c) }
    return data
  }
}

/// Samples a captured camera frame (YCbCr) at a projected world point, returning
/// an sRGB (r,g,b) triple. Used to color mesh verts + cloud points.
///
/// A ColorSampler can be a KEYFRAME kept for the whole scan: pass `retainPixels:
/// true` and it DEEP-COPIES the Y + CbCr planes at init (into `Data`) plus the
/// pose/intrinsics it needs, so it never touches the ARFrame again. This is
/// essential — ARKit recycles a frame's pixel buffers, so holding an ARFrame
/// across delegate callbacks would read freed memory / crash. The copy is small
/// (~a few MB per keyframe, bounded by maxKeyframes).
@available(iOS 13.4, *)
final class ColorSampler {
  private let width: Int
  private let height: Int

  // Pose + intrinsics captured at init (small, always copied).
  let cameraPositionWorld: SIMD3<Float>
  private let projectPoint: (SIMD3<Float>) -> CGPoint?

  // Deep-copied image planes (only when retainPixels). If nil we read live from
  // the retained frame (transient, single-frame use like the point cloud).
  private let yPlane: Data?
  private let cbcrPlane: Data?
  private let yRowBytes: Int
  private let cbcrRowBytes: Int
  private let liveFrame: ARFrame?

  init(frame: ARFrame, retainPixels: Bool = false) {
    let img = frame.capturedImage
    self.width = CVPixelBufferGetWidth(img)
    self.height = CVPixelBufferGetHeight(img)
    let cam = frame.camera
    let res = cam.imageResolution
    self.cameraPositionWorld = SIMD3<Float>(cam.transform.columns.3.x,
                                            cam.transform.columns.3.y,
                                            cam.transform.columns.3.z)
    // Project into the native CPU image, matching the copied Y/CbCr planes.
    // A portrait display projection would rotate/crop those landscape pixels.
    let worldToCamera = simd_inverse(cam.transform)
    let intrinsics = cam.intrinsics
    self.projectPoint = { p in
      let cameraPoint = worldToCamera * SIMD4<Float>(p.x, p.y, p.z, 1)
      let z = -cameraPoint.z
      guard z > 0 else { return nil }
      let u = (intrinsics[0][0] * cameraPoint.x / z + intrinsics[2][0]) / Float(res.width)
      let v = (intrinsics[2][1] - intrinsics[1][1] * cameraPoint.y / z) / Float(res.height)
      if u < 0 || u > 1 || v < 0 || v > 1 { return nil }
      return CGPoint(x: CGFloat(u), y: CGFloat(v))
    }

    if retainPixels {
      CVPixelBufferLockBaseAddress(img, .readOnly)
      defer { CVPixelBufferUnlockBaseAddress(img, .readOnly) }
      self.yRowBytes = CVPixelBufferGetBytesPerRowOfPlane(img, 0)
      self.cbcrRowBytes = CVPixelBufferGetBytesPerRowOfPlane(img, 1)
      let yH = CVPixelBufferGetHeightOfPlane(img, 0)
      let cH = CVPixelBufferGetHeightOfPlane(img, 1)
      if let yb = CVPixelBufferGetBaseAddressOfPlane(img, 0),
         let cb = CVPixelBufferGetBaseAddressOfPlane(img, 1) {
        self.yPlane = Data(bytes: yb, count: yRowBytes * yH)
        self.cbcrPlane = Data(bytes: cb, count: cbcrRowBytes * cH)
      } else {
        self.yPlane = nil; self.cbcrPlane = nil
      }
      self.liveFrame = nil
    } else {
      self.yPlane = nil; self.cbcrPlane = nil
      self.yRowBytes = 0; self.cbcrRowBytes = 0
      self.liveFrame = frame
    }
  }

  /// Project a world point into the image and read its color. Returns nil when the
  /// point falls behind the camera or outside the frame.
  func color(atWorld p: SIMD3<Float>) -> (UInt8, UInt8, UInt8)? {
    guard let uv = projectPoint(p) else { return nil }
    return sampleYCbCr(u: Float(uv.x), v: Float(uv.y))
  }

  private func sampleYCbCr(u: Float, v: Float) -> (UInt8, UInt8, UInt8)? {
    let px = Int(u * Float(width - 1))
    let py = Int(v * Float(height - 1))
    let yVal: Float
    let cb: Float
    let cr: Float

    if let yData = yPlane, let cData = cbcrPlane {
      // read from the deep copies
      yVal = yData.withUnsafeBytes { raw -> Float in
        Float(raw.load(fromByteOffset: py * yRowBytes + px, as: UInt8.self)) }
      let (a, b) = cData.withUnsafeBytes { raw -> (Float, Float) in
        let off = (py / 2) * cbcrRowBytes + (px / 2) * 2
        return (Float(raw.load(fromByteOffset: off, as: UInt8.self)),
                Float(raw.load(fromByteOffset: off + 1, as: UInt8.self)))
      }
      cb = a - 128; cr = b - 128
    } else if let frame = liveFrame {
      let img = frame.capturedImage
      CVPixelBufferLockBaseAddress(img, .readOnly)
      defer { CVPixelBufferUnlockBaseAddress(img, .readOnly) }
      guard let yBase = CVPixelBufferGetBaseAddressOfPlane(img, 0),
            let cBase = CVPixelBufferGetBaseAddressOfPlane(img, 1) else { return nil }
      let yRow = CVPixelBufferGetBytesPerRowOfPlane(img, 0)
      let cRow = CVPixelBufferGetBytesPerRowOfPlane(img, 1)
      yVal = Float(yBase.advanced(by: py * yRow + px).assumingMemoryBound(to: UInt8.self).pointee)
      let cbcr = cBase.advanced(by: (py / 2) * cRow + (px / 2) * 2).assumingMemoryBound(to: UInt8.self)
      cb = Float(cbcr[0]) - 128; cr = Float(cbcr[1]) - 128
    } else {
      return nil
    }

    // BT.601 full-range YCbCr → RGB.
    let r = yVal + 1.402 * cr
    let g = yVal - 0.344136 * cb - 0.714136 * cr
    let b = yVal + 1.772 * cb
    func clamp(_ x: Float) -> UInt8 { UInt8(max(0, min(255, x))) }
    return (clamp(r), clamp(g), clamp(b))
  }
}

@available(iOS 14.0, *)
extension StructuraCapturePlugin: FlutterStreamHandler {
  func onListen(withArguments arguments: Any?, eventSink events: @escaping FlutterEventSink) -> FlutterError? {
    self.eventSink = events
    return nil
  }
  func onCancel(withArguments arguments: Any?) -> FlutterError? {
    self.eventSink = nil
    return nil
  }
}
