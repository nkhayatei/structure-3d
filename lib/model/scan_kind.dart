enum ScanKind { head, environment, object }

extension ScanKindLabel on ScanKind {
  String get label => switch (this) {
        ScanKind.head => 'سر با کلاه نشانگردار',
        ScanKind.environment => 'محیط',
        ScanKind.object => 'شیء ثابت',
      };
}

ScanKind scanKindFromName(String? name, {bool hasObjectBounds = false}) =>
    ScanKind.values.where((value) => value.name == name).firstOrNull ??
    (hasObjectBounds ? ScanKind.object : ScanKind.environment);
