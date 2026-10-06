import 'package:flutter/material.dart';

Future<String?> showScanNameDialog(BuildContext context,
        {String initialName = ''}) =>
    showDialog<String>(
      context: context,
      barrierDismissible: false,
      builder: (_) => _ScanNameDialog(initialName: initialName),
    );

class _ScanNameDialog extends StatefulWidget {
  const _ScanNameDialog({required this.initialName});
  final String initialName;
  @override
  State<_ScanNameDialog> createState() => _ScanNameDialogState();
}

class _ScanNameDialogState extends State<_ScanNameDialog> {
  late final _controller = TextEditingController(text: widget.initialName);
  final _form = GlobalKey<FormState>();

  void _submit() {
    if (_form.currentState!.validate()) {
      Navigator.of(context).pop(_controller.text.trim());
    }
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => PopScope(
        canPop: false,
        child: AlertDialog(
          title: const Text('نام اسکن'),
          content: Form(
            key: _form,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Text(
                    'ثبت متوقف شد. پیش از بازسازی، برای این اسکن نامی وارد کنید.'),
                const SizedBox(height: 12),
                TextFormField(
                  controller: _controller,
                  autofocus: true,
                  maxLength: 80,
                  textInputAction: TextInputAction.done,
                  decoration: const InputDecoration(
                      labelText: 'نام اسکن', hintText: 'مثلاً باکس آبی'),
                  validator: (value) => value == null || value.trim().isEmpty
                      ? 'نام اسکن را وارد کنید.'
                      : null,
                  onFieldSubmitted: (_) => _submit(),
                ),
              ],
            ),
          ),
          actions: [
            FilledButton(
                onPressed: _submit, child: const Text('ذخیره نام و بازسازی'))
          ],
        ),
      );
}
