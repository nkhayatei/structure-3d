import 'package:flutter_test/flutter_test.dart';
import 'package:structura/processing/cancellation.dart';

int _busy(int value) {
  while (true) {
    value = (value + 1) % 1000000;
  }
}

int _double(int value) => value * 2;

void main() {
  test('cancels active CPU work and a subsequent job succeeds', () async {
    final token = ProcessingCancellation();
    final work = cancellableCompute(_busy, 1, token);
    final checked = expectLater(work, throwsA(isA<ProcessingCancelled>()));
    await Future<void>.delayed(const Duration(milliseconds: 100));
    token.cancel();
    await checked.timeout(const Duration(seconds: 2));
    expect(await cancellableCompute(_double, 21, ProcessingCancellation()), 42);
  });
  test('immediate cancellation also stops an isolate still starting', () async {
    final token = ProcessingCancellation();
    final work = cancellableCompute(_busy, 0, token);
    final checked = expectLater(work, throwsA(isA<ProcessingCancelled>()));
    token.cancel();
    await checked.timeout(const Duration(seconds: 2));
  });
  test('normal compute results survive worker exit messages', () async {
    for (var i = 0; i < 20; i++) {
      expect(
        await cancellableCompute(_double, i, ProcessingCancellation()),
        i * 2,
      );
    }
  });
}
