import Flutter
import UIKit
import ARKit

/// Shared hook so the capture plugin and the ARSCNView platform view use one session.
enum ArSessionBridge {
  static weak var sceneView: ARSCNView?
}

/// Flutter platform view hosting an [ARSCNView] — the live LiDAR / camera feed
/// under the capture HUD. View type: `structura/ar_camera`.
final class ArCameraPlatformView: NSObject, FlutterPlatformView {
  private let sceneView: ARSCNView

  init(frame: CGRect) {
    sceneView = ARSCNView(frame: frame)
    sceneView.automaticallyUpdatesLighting = true
    sceneView.rendersCameraGrain = false
    if #available(iOS 13.0, *) {
      sceneView.rendersMotionBlur = false
    }
    ArSessionBridge.sceneView = sceneView
    super.init()
  }

  func view() -> UIView {
    return sceneView
  }

  deinit {
    if ArSessionBridge.sceneView === sceneView {
      ArSessionBridge.sceneView = nil
    }
  }
}

final class ArCameraViewFactory: NSObject, FlutterPlatformViewFactory {
  private let messenger: FlutterBinaryMessenger

  init(messenger: FlutterBinaryMessenger) {
    self.messenger = messenger
    super.init()
  }

  func create(
    withFrame frame: CGRect,
    viewIdentifier viewId: Int64,
    arguments args: Any?
  ) -> FlutterPlatformView {
    return ArCameraPlatformView(frame: frame)
  }

  func createArgsCodec() -> FlutterMessageCodec & NSObjectProtocol {
    return FlutterStandardMessageCodec.sharedInstance()
  }
}
