import 'package:permission_handler/permission_handler.dart';

/// Asks for camera access before a real (non-simulated) capture session.
///
/// Returns `true` only when the OS granted the permission. ARCore / ARKit will
/// not open the camera without this — and we never start native capture until it
/// succeeds.
Future<bool> ensureCameraPermission() async {
  final status = await Permission.camera.status;
  if (status.isGranted) return true;

  final requested = await Permission.camera.request();
  if (requested.isGranted) return true;

  // Permanently denied → send the user to system settings so they can flip it.
  if (requested.isPermanentlyDenied || requested.isRestricted) {
    await openAppSettings();
  }
  return false;
}
