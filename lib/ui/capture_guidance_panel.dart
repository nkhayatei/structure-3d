import 'package:flutter/material.dart';
import '../capture/capture_channel.dart';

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
    final color = guidance.focusState == 'changed'
        ? Colors.redAccent
        : switch (guidance.state) {
            'good' => Colors.greenAccent,
            'tooClose' || 'tooFar' => Colors.orangeAccent,
            'trackingLost' || 'targetLost' => Colors.redAccent,
            _ => Colors.white70,
          };
    final instruction = guidance.focusState == 'changed'
        ? 'ثبت متوقف شد؛ اسکن را تمام کنید و برای ادامه اسکن تازه‌ای بگیرید'
        : switch (guidance.state) {
            'good' => 'فاصله را حفظ کنید',
            'tooClose' => 'بیش از حد نزدیک؛ کمی دور شوید',
            'tooFar' => 'بیش از حد دور؛ کمی نزدیک شوید',
            'trackingLost' => 'ردیابی قطع شد؛ گوشی را آرام حرکت دهید',
            'targetLost' => 'نشانگر را دوباره روی همان سوژه قرار دهید',
            'unavailable' => 'اندازه‌گیری عمق در این دوربین در دسترس نیست',
            'measuring' => guidance.stable
                ? 'سوژه واضح و کامل در کادر باشد؛ سپس ضبط را بزنید'
                : 'گوشی را لحظه‌ای ثابت نگه دارید',
            _ => 'نشانگر روی سوژه؛ گوشی را آرام به طرفین حرکت دهید',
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
          border: Border.all(color: color.withValues(alpha: .6)),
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
                    style: const TextStyle(
                      color: Colors.white,
                      fontSize: 25,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              ],
            ),
            const Text(
              'فاصله تا سطح سوژه',
              textAlign: TextAlign.center,
              style: TextStyle(color: Colors.white70, fontSize: 12),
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
                child: CustomPaint(
                  painter: _DistanceScale(guidance, measured, color),
                ),
              ),
              Text(
                'بازهٔ حفظ فاصله: ${(guidance.minMeters! * 100).round()} تا '
                '${(guidance.maxMeters! * 100).round()} سانتی‌متر',
                style: const TextStyle(color: Colors.white70, fontSize: 11),
              ),
            ],
            const SizedBox(height: 5),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(
                  guidance.focusState == 'locked'
                      ? Icons.lock
                      : Icons.camera_alt_outlined,
                  size: 13,
                  color: Colors.white70,
                ),
                const SizedBox(width: 5),
                Flexible(
                  child: Text(
                    '$focus · ${guidance.source == 'arcoreComputedDepthSurface' ? 'برآورد عمق ARCore' : 'فاصله تقریبی تا سطح'}',
                    textAlign: TextAlign.center,
                    style: const TextStyle(color: Colors.white70, fontSize: 10),
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

class _DistanceScale extends CustomPainter {
  _DistanceScale(this.guide, this.measured, this.color);
  final CaptureGuidance guide;
  final bool measured;
  final Color color;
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
    final x = position(guide.distanceMeters!);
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
