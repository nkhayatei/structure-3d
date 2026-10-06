import 'dart:math' as math;

/// Local identity and acquisition guidance. Age never modifies measured points.
class HeadScanProfile {
  HeadScanProfile(
      {required String name,
      required DateTime dateOfBirth,
      DateTime? capturedOn,
      this.measuredCircumferenceCm})
      : name = name.trim(),
        dateOfBirth = _date(dateOfBirth),
        capturedOn = _date(capturedOn ?? DateTime.now()) {
    if (this.name.isEmpty ||
        this.name.length > 80 ||
        RegExp(r'[\x00-\x1f]').hasMatch(this.name)) {
      throw ArgumentError('نام باید بین ۱ تا ۸۰ نویسه باشد.');
    }
    if (this.dateOfBirth.isAfter(this.capturedOn) ||
        this.dateOfBirth.year < 1900) {
      throw ArgumentError('تاریخ تولد معتبر و پیش از روز اسکن باشد.');
    }
    if (measuredCircumferenceCm != null &&
        (!measuredCircumferenceCm!.isFinite ||
            measuredCircumferenceCm! < 20 ||
            measuredCircumferenceCm! > 70)) {
      throw ArgumentError(
          'دور سر اندازه‌گیری‌شده باید بین ۲۰ تا ۷۰ سانتی‌متر باشد.');
    }
  }
  final String name;
  final DateTime dateOfBirth, capturedOn;
  final double? measuredCircumferenceCm;
  static DateTime _date(DateTime d) => DateTime.utc(d.year, d.month, d.day);
  int get ageDays => capturedOn.difference(dateOfBirth).inDays;
  double get ageMonths => ageDays / 30.4375;
  bool get hasInfantReference => !capturedOn.isAfter(
      DateTime.utc(dateOfBirth.year + 2, dateOfBirth.month, dateOfBirth.day));
  // WHO 0-24 monthly tables: pooled girls' P3 lower / boys' P97 upper.
  // A broad sizing guide, not a sex-specific diagnostic percentile interval.
  static const lower = [
    31.7,
    34.3,
    36.0,
    37.2,
    38.2,
    39.0,
    39.7,
    40.4,
    40.9,
    41.3,
    41.7,
    42.0,
    42.3,
    42.6,
    42.9,
    43.1,
    43.3,
    43.5,
    43.6,
    43.8,
    44.0,
    44.1,
    44.3,
    44.4,
    44.6
  ];
  static const upper = [
    36.9,
    39.5,
    41.3,
    42.7,
    43.9,
    44.8,
    45.6,
    46.3,
    46.9,
    47.4,
    47.8,
    48.2,
    48.5,
    48.8,
    49.0,
    49.3,
    49.5,
    49.7,
    49.9,
    50.0,
    50.2,
    50.4,
    50.5,
    50.7,
    50.8
  ];
  double _interpolate(List<double> series) {
    final m = ageMonths.clamp(0, 24).toDouble(),
        i = m.floor(),
        j = math.min(24, i + 1);
    return series[i] + (series[j] - series[i]) * (m - i);
  }

  double? get referenceLowerCm =>
      hasInfantReference ? _interpolate(lower) : null;
  double? get referenceUpperCm =>
      hasInfantReference ? _interpolate(upper) : null;
  double get suggestedVolumeMeters =>
      ((measuredCircumferenceCm ?? referenceUpperCm ?? 60) /
              100 /
              math.pi *
              1.8)
          .clamp(.2, .4);
  String get ageLabel =>
      ageDays < 31 ? '$ageDays روز' : '${ageMonths.toStringAsFixed(1)} ماه';
  String get guidance => referenceUpperCm == null
      ? 'راهنمای اندازهٔ سنی این نسخه فقط تا دو سال است؛ محدوده را با اندازهٔ واقعی تنظیم کنید.'
      : 'بازهٔ راهنمای دور سر برای این سن: ${referenceLowerCm!.toStringAsFixed(1)} تا ${referenceUpperCm!.toStringAsFixed(1)} سانتی‌متر (مشترک دختر/پسر). سن اندازهٔ واقعی سر یا نقاط اسکن را تعیین نمی‌کند.';
  Map<String, dynamic> toJson() => {
        'name': name,
        'dateOfBirth': _iso(dateOfBirth),
        'capturedOn': _iso(capturedOn),
        'ageDaysAtCapture': ageDays,
        'referenceSource':
            'WHO HCFA 0-24 months; pooled girls P3/boys P97; linearly interpolated guidance',
        if (measuredCircumferenceCm != null)
          'measuredCircumferenceCm': measuredCircumferenceCm,
        if (referenceLowerCm != null) 'referenceLowerCm': referenceLowerCm,
        if (referenceUpperCm != null) 'referenceUpperCm': referenceUpperCm,
      };
  static String _iso(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
  factory HeadScanProfile.fromJson(Map<String, dynamic> data) =>
      HeadScanProfile(
          name: data['name'] as String,
          dateOfBirth: DateTime.parse(data['dateOfBirth'] as String),
          capturedOn: DateTime.parse(data['capturedOn'] as String),
          measuredCircumferenceCm:
              (data['measuredCircumferenceCm'] as num?)?.toDouble());
}
