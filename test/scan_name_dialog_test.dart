import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/scan_name_dialog.dart';

void main() {
  testWidgets('name is required and a Persian name is trimmed before returning',
      (tester) async {
    String? selected;
    await tester.pumpWidget(MaterialApp(
        home: Builder(
            builder: (context) => Scaffold(
                  body: TextButton(
                      onPressed: () async {
                        selected = await showScanNameDialog(context);
                      },
                      child: const Text('finish')),
                ))));
    await tester.tap(find.text('finish'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('ذخیره نام و بازسازی'));
    await tester.pumpAndSettle();
    expect(selected, isNull);
    expect(find.text('نام اسکن را وارد کنید.'), findsOneWidget);
    await tester.enterText(find.byType(TextFormField), '  باکس آبی  ');
    await tester.tap(find.text('ذخیره نام و بازسازی'));
    await tester.pumpAndSettle();
    expect(selected, 'باکس آبی');
  });
}
