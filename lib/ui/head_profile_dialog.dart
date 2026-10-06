import 'package:flutter/material.dart';
import '../model/head_scan_profile.dart';

Future<HeadScanProfile?> showHeadProfileDialog(BuildContext context) =>
    showDialog<HeadScanProfile>(
        context: context,
        barrierDismissible: false,
        builder: (_) => const _HeadProfileDialog());

class _HeadProfileDialog extends StatefulWidget {
  const _HeadProfileDialog();
  @override
  State<_HeadProfileDialog> createState() => _HeadProfileDialogState();
}

class _HeadProfileDialogState extends State<_HeadProfileDialog> {
  final name = TextEditingController(), circumference = TextEditingController();
  DateTime? birth;
  String? error;
  @override
  void dispose() {
    name.dispose();
    circumference.dispose();
    super.dispose();
  }

  Future<void> pickBirth() async {
    final today = DateTime.now();
    final chosen = await showDatePicker(
        context: context,
        firstDate: DateTime(1900),
        lastDate: today,
        initialDate: birth ?? today,
        helpText: 'تاریخ تولد (میلادی)');
    if (chosen != null && mounted) setState(() => birth = chosen);
  }

  void submit() {
    try {
      if (birth == null) throw ArgumentError('تاریخ تولد را انتخاب کنید.');
      final raw = circumference.text.trim();
      final measurement = raw.isEmpty ? null : double.tryParse(raw);
      if (raw.isNotEmpty && measurement == null)
        throw ArgumentError('دور سر را با عدد لاتین، به سانتی‌متر وارد کنید.');
      final profile = HeadScanProfile(
          name: name.text,
          dateOfBirth: birth!,
          measuredCircumferenceCm: measurement);
      Navigator.pop(context, profile);
    } on ArgumentError catch (e) {
      setState(() => error = e.message.toString());
    }
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
          title: const Text('مشخصات اسکن سر'),
          content: SingleChildScrollView(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
            TextField(
                controller: name,
                maxLength: 80,
                decoration: const InputDecoration(
                    labelText: 'نام نوزاد / کودک / فرد', counterText: '')),
            const SizedBox(height: 12),
            OutlinedButton.icon(
                onPressed: pickBirth,
                icon: const Icon(Icons.calendar_today),
                label: Text(birth == null
                    ? 'انتخاب تاریخ تولد (میلادی)'
                    : '${birth!.year}/${birth!.month}/${birth!.day}')),
            TextField(
                controller: circumference,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: const InputDecoration(
                    labelText: 'دور سر اندازه‌گیری‌شده، cm (اختیاری)')),
            const SizedBox(height: 12),
            const Text(
                'مشخصات همراه اسکن فقط روی همین گوشی ذخیره می‌شوند. سن برای راهنمای محدوده است؛ شکل سر از نقاط واقعی بازسازی می‌شود.'),
            if (error != null)
              Text(error!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error)),
          ])),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('انصراف')),
            FilledButton(onPressed: submit, child: const Text('ادامهٔ اسکن سر'))
          ]);
}
