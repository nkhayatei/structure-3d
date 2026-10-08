import 'dart:async';
import 'dart:isolate';
import 'package:flutter/foundation.dart';

class ProcessingCancelled implements Exception {
  const ProcessingCancelled();
  @override
  String toString() => 'بازسازی لغو شد؛ عکس‌ها و مدل‌های قبلی محفوظ‌اند.';
}

class ProcessingCancellation {
  bool _cancelled = false;
  final _callbacks = <void Function()>[];
  bool get isCancelled => _cancelled;
  void check() {
    if (_cancelled) throw const ProcessingCancelled();
  }

  void cancel() {
    if (_cancelled) return;
    _cancelled = true;
    for (final callback in List.of(_callbacks)) {
      callback();
    }
  }

  void Function() listen(void Function() callback) {
    _callbacks.add(callback);
    if (_cancelled) callback();
    return () => _callbacks.remove(callback);
  }
}

/// Own the cleanup isolate so cancellation releases its CPU and memory too.
Future<R> cancellableCompute<M, R>(
  ComputeCallback<M, R> callback,
  M message,
  ProcessingCancellation cancellation,
) {
  cancellation.check();
  final port = ReceivePort();
  final completed = Completer<R>();
  Isolate? worker;
  final subscription = port.listen((value) {
    if (completed.isCompleted) return;
    if (value is (bool, Object?)) {
      if (value.$1) {
        completed.complete(value.$2 as R);
      } else {
        completed.completeError(StateError('${value.$2}'));
      }
    } else {
      completed.completeError(StateError('Processing worker stopped: $value'));
    }
  });
  final remove = cancellation.listen(() {
    worker?.kill(priority: Isolate.immediate);
    if (!completed.isCompleted) {
      completed.completeError(const ProcessingCancelled());
    }
  });
  unawaited(
    Isolate.spawn(
      _computeEntry,
      (port.sendPort, callback, message),
      onError: port.sendPort,
      onExit: port.sendPort,
    ).then(
      (isolate) {
        worker = isolate;
        if (completed.isCompleted || cancellation.isCancelled) {
          isolate.kill(priority: Isolate.immediate);
        }
      },
      onError: (Object error, StackTrace stack) {
        if (!completed.isCompleted) completed.completeError(error, stack);
      },
    ),
  );
  return completed.future.whenComplete(() {
    remove();
    worker?.kill(priority: Isolate.immediate);
    subscription.cancel();
    port.close();
  });
}

Future<void> _computeEntry((SendPort, Function, Object?) request) async {
  try {
    request.$1.send((true, await request.$2(request.$3)));
  } catch (error, stack) {
    request.$1.send((false, '$error\n$stack'));
  }
}
