import 'package:flutter/material.dart';
import '../capture/capture_channel.dart';

Color captureDistanceColor(CaptureGuidance guidance) {
  if (guidance.focusState == 'changed') return Colors.redAccent;
  return switch (guidance.state) {
    'trackingLost' || 'tooClose' || 'tooFar' => Colors.redAccent,
    'good' when guidance.distanceMeters != null => Colors.greenAccent,
    'measuring' when guidance.distanceMeters != null && guidance.stable =>
      Colors.greenAccent,
    _ => Colors.white70,
  };
}

class CaptureGuidancePanel extends StatelessWidget {
  const CaptureGuidancePanel({
    super.key,
    required this.guidance,
    required this.recording,
  });
  final CaptureGuidance guidance;
  final bool recording;

  @override
  Widget build(BuildContext context) {
    final measured = guidance.distanceMeters != null &&
        guidance.distanceMeters!.isFinite &&
        guidance.distanceMeters! > 0 &&
        ['good', 'tooClose', 'tooFar', 'measuring'].contains(guidance.state);
    final color = captureDistanceColor(guidance);
    final focusColor = switch (guidance.focusState) {
      'locked' || 'fixed' => Colors.greenAccent,
      'changed' => Colors.redAccent,
      'locking' => Colors.amberAccent,
      _ => Colors.white70,
    };
    final instruction = guidance.focusState == 'changed'
        ? (recording
            ? 'فوکوس تغییر کرد؛ ثبت متوقف شد'
            : 'ثبت متوقف شد؛ اسکن را تمام کنید و برای ادامه اسکن تازه‌ای بگیرید')
        : switch (guidance.state) {
            'good' => 'فاصله را حفظ کنید',
            'tooClose' => 'بیش از حد نزدیک؛ کمی دور شوید',
            'tooFar' => 'بیش از حد دور؛ کمی نزدیک شوید',
            'trackingLost' => recording
                ? 'ردیابی قطع شد'
                : 'ردیابی قطع شد؛ گوشی را آرام حرکت دهید',
            'surfaceUncertain' || 'targetLost' => recording
                ? 'فاصله نامشخص؛ ثبت عکس ادامه دارد'
                : 'فاصله‌سنج دادهٔ کافی از سوژه ندارد',
            'unavailable' => 'اندازه‌گیری عمق در این دوربین در دسترس نیست',
            'measuring' => guidance.stable
                ? (recording
                    ? 'سطح سوژه ردیابی شد'
                    : 'سوژه واضح و کامل در کادر باشد؛ سپس ضبط را بزنید')
                : 'گوشی را لحظه‌ای ثابت نگه دارید',
            _ => recording
                ? 'فاصله نامشخص؛ ثبت عکس ادامه دارد'
                : 'عمق کافی نیست؛ گوشی را آرام به طرفین حرکت دهید',
          };
    final focus = switch (guidance.focusState) {
      'locked' => 'فوکوس قفل است',
      'fixed' => 'فوکوس ثابت',
      'locking' => 'در حال تثبیت فوکوس…',
      'unavailable' => 'قفل فوکوس در این دوربین در دسترس نیست',
      'changed' => 'فوکوس تغییر کرده؛ ثبت عکس متوقف است',
      'unknown' => 'در انتظار تأیید وضعیت دوربین',
      _ => recording ? 'فوکوس خودکار' : 'فوکوس پیش از ضبط: خودکار',
    };
    return Semantics(
      label: '$instruction، $focus',
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        decoration: BoxDecoration(
          color: const Color(0xE6151B24),
          borderRadius: BorderRadius.circular(16),
          border: Border.all(color: color, width: 2),
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Icon(
                  guidance.state == 'tooClose'
                      ? Icons.zoom_out_map
                      : guidance.state == 'tooFar'
                          ? Icons.zoom_in_map
                          : Icons.straighten,
                  color: color,
                  size: 25,
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    measured
                        ? '${(guidance.distanceMeters! * 100).round()} cm'
                        : '—',
                    textDirection: TextDirection.ltr,
                    style: TextStyle(
                      color: color,
                      fontSize: 25,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              ],
            ),
            Text(
              'فاصلهٔ تقریبی تا سطح سوژه',
              textAlign: TextAlign.center,
              style: TextStyle(color: color, fontSize: 12),
            ),
            const SizedBox(height: 4),
            Text(
              instruction,
              textAlign: TextAlign.center,
              style: TextStyle(
                color: color,
                fontSize: 13,
                fontWeight: FontWeight.w600,
              ),
            ),
            if (guidance.minMeters != null && guidance.maxMeters != null) ...[
              const SizedBox(height: 7),
              SizedBox(
                height: 16,
                width: double.infinity,
                child: TweenAnimationBuilder<double>(
                  key: const ValueKey('capture-distance-scale'),
                  tween: Tween(
                      end: guidance.distanceMeters ??
                          guidance.referenceMeters ??
                          0),
                  duration: const Duration(milliseconds: 150),
                  builder: (context, distance, child) => CustomPaint(
                    painter:
                        _DistanceScale(guidance, measured, color, distance),
                  ),
                ),
              ),
              Text(
                'بازهٔ حفظ فاصله: ${(guidance.minMeters! * 100).round()} تا '
                '${(guidance.maxMeters! * 100).round()} سانتی‌متر',
                style: TextStyle(color: color, fontSize: 11),
              ),
            ],
            ...[
              const SizedBox(height: 5),
              Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Icon(
                    guidance.focusState == 'locked'
                        ? Icons.lock
                        : Icons.camera_alt_outlined,
                    size: 13,
                    color: focusColor,
                  ),
                  const SizedBox(width: 5),
                  Flexible(
                    child: Text(
                      recording
                          ? focus
                          : '$focus · ${guidance.source == 'arcoreComputedDepthSurface' ? 'برآورد عمق ARCore' : 'فاصله تقریبی تا سطح'}',
                      textAlign: TextAlign.center,
                      style: TextStyle(color: focusColor, fontSize: 11),
                    ),
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _DistanceScale extends CustomPainter {
  _DistanceScale(this.guide, this.measured, this.color, this.distance);
  final CaptureGuidance guide;
  final bool measured;
  final Color color;
  final double distance;
  @override
  void paint(Canvas canvas, Size size) {
    // Keep a fixed scale around the locked reference; do not move the green band.
    final lo = guide.minMeters!;
    final hi = guide.maxMeters!;
    if (hi <= lo) return;
    final span = hi - lo;
    final min = lo - span;
    final max = hi + span;
    double position(double value) =>
        ((value - min) / (max - min)).clamp(0, 1) * size.width;
    final paint = Paint()..color = const Color(0xFF59616C);
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(0, 5, size.width, 6),
        const Radius.circular(3),
      ),
      paint,
    );
    paint.color = Colors.greenAccent.withValues(alpha: .7);
    canvas.drawRect(Rect.fromLTRB(position(lo), 5, position(hi), 11), paint);
    if (!measured) return;
    final x = position(distance);
    paint.color = color;
    canvas.drawPath(
      Path()
        ..moveTo(x - 5, 0)
        ..lineTo(x + 5, 0)
        ..lineTo(x, 5)
        ..close(),
      paint,
    );
    canvas.drawLine(Offset(x, 5), Offset(x, 15), paint..strokeWidth = 2);
  }

  @override
  bool shouldRepaint(_DistanceScale oldDelegate) => true;
}
