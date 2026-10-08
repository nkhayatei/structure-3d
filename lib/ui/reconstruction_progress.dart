import 'package:flutter/material.dart';

/// Counts are emitted by the native worker; elapsed time never advances progress.
double? reconstructionFraction(String phase, String prefix) {
  final parts = phase.split(':');
  if (parts.length != 3 || parts[0] != prefix) return null;
  final done = int.tryParse(parts[1]);
  final total = int.tryParse(parts[2]);
  if (done == null || total == null || total <= 0 || done < 0 || done > total) {
    return null;
  }
  return done / total;
}

class ReconstructionProgress extends StatelessWidget {
  const ReconstructionProgress({super.key, required this.value});
  final double? value;

  @override
  Widget build(BuildContext context) {
    final fraction =
        value?.isFinite == true && value! >= 0 && value! <= 1 ? value : null;
    return Column(
      children: [
        LinearProgressIndicator(value: fraction),
        if (fraction != null) ...[
          const SizedBox(height: 6),
          Text(
            '${(fraction * 100).floor()}%',
            textDirection: TextDirection.ltr,
            style: const TextStyle(fontWeight: FontWeight.w700),
          ),
        ],
      ],
    );
  }
}
