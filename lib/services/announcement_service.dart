import 'dart:async';
import 'dart:ui' show PlatformDispatcher;

import 'package:flutter/services.dart';
import 'package:flutter/semantics.dart';

const _tts = MethodChannel('mluvici_zip/tts');

enum AnnouncePriority { progress, normal, high }

class _Announcement {
  final String text;
  final AnnouncePriority priority;
  _Announcement(this.text, this.priority);
}

class AnnouncementService {
  static final AnnouncementService instance = AnnouncementService._internal();
  factory AnnouncementService() => instance;
  AnnouncementService._internal();

  bool _initialized = false;
  bool _ready = false;
  bool _czechAvailable = false;
  bool _screenReaderAvailable = false;
  String _mode = 'auto';

  final List<_Announcement> _queue = [];
  bool _announcing = false;
  int _lastProgressPercent = -1;
  String? _currentOperationId;

  bool get isReady => _ready && _czechAvailable;
  bool get screenReaderAvailable => _screenReaderAvailable;
  String get mode => _mode;

  Future<bool> initialize() async {
    _initialized = true;
    try {
      final result = await _tts.invokeMethod<Map<dynamic, dynamic>>('initialize');
      final map = Map<String, dynamic>.from(result ?? <dynamic, dynamic>{});
      _screenReaderAvailable = map['accessibilitySpoken'] == true;
      final tts = Map<String, dynamic>.from(map['tts'] ?? <dynamic, dynamic>{});
      _ready = tts['ready'] == true;
      _czechAvailable = tts['czechAvailable'] == true;
      _mode = (map['mode'] as String?) ?? 'auto';
      return isReady;
    } catch (_) {
      _ready = false;
      return false;
    }
  }

  Future<bool> refreshStatus() async {
    if (!_initialized) return initialize();
    try {
      final result = await _tts.invokeMethod<Map<dynamic, dynamic>>('getStatus');
      final map = Map<String, dynamic>.from(result ?? <dynamic, dynamic>{});
      _screenReaderAvailable = map['accessibilitySpoken'] == true;
      final tts = Map<String, dynamic>.from(map['tts'] ?? <dynamic, dynamic>{});
      _ready = tts['ready'] == true;
      _czechAvailable = tts['czechAvailable'] == true;
      _mode = (map['mode'] as String?) ?? _mode;
      return isReady;
    } catch (_) {
      return false;
    }
  }

  Future<bool> setMode(String mode) async {
    _mode = mode;
    try {
      await _tts.invokeMethod('setMode', {'mode': mode});
      return true;
    } catch (_) {
      return false;
    }
  }

  Future<bool> setLanguage(String tag) async {
    try {
      await _tts.invokeMethod('setLanguage', {'language': tag});
      return true;
    } catch (_) {
      return false;
    }
  }

  Future<bool> speak(String text,
      {AnnouncePriority priority = AnnouncePriority.normal, bool interrupt = false}) async {
    if (!_initialized) {
      await initialize();
    }
    if (_screenReaderAvailable) {
      _semanticsAnnounce(text);
      return true;
    }
    if (interrupt) {
      _queue.clear();
      _announcing = false;
      _lastProgressPercent = -1;
      try {
        await _tts.invokeMethod('stop');
      } catch (_) {}
    }
    if (!_ready || !_czechAvailable) return false;
    _queue.add(_Announcement(text, priority));
    return _drain();
  }

  Future<bool> announce(String text,
      {AnnouncePriority priority = AnnouncePriority.normal}) {
    return speak(text, priority: priority);
  }

  Future<bool> _drain() async {
    if (_announcing) return true;
    if (_queue.isEmpty) return true;
    _queue.sort((a, b) => b.priority.index.compareTo(a.priority.index));
    final a = _queue.removeAt(0);
    _announcing = true;
    bool ok;
    if (_screenReaderAvailable) {
      _semanticsAnnounce(a.text);
      ok = true;
    } else {
      ok = await _speakNative(a.text);
    }
    _announcing = false;
    if (_queue.isNotEmpty) return _drain();
    return ok;
  }

  Future<bool> _speakNative(String text) async {
    try {
      final result = await _tts.invokeMethod<bool>('speak', {'text': text});
      return result == true;
    } catch (_) {
      return false;
    }
  }

  void _semanticsAnnounce(String text) {
    try {
      final view = PlatformDispatcher.instance.views.firstOrNull;
      if (view == null) return;
      SemanticsService.sendAnnouncement(view, text, TextDirection.ltr);
    } catch (_) {}
  }

  Future<bool> stop() async {
    _queue.clear();
    _announcing = false;
    _lastProgressPercent = -1;
    try {
      await _tts.invokeMethod('stop');
    } catch (_) {}
    return true;
  }

  Future<void> shutdown() async {
    await stop();
  }

  void noteOperation(String? operationId) {
    if (_currentOperationId != operationId) {
      _currentOperationId = operationId;
      _lastProgressPercent = -1;
    }
  }

  bool shouldAnnounceProgress(int percent) {
    if (_currentOperationId == null) return false;
    if (percent - _lastProgressPercent >= 10) {
      _lastProgressPercent = percent;
      return true;
    }
    return false;
  }

  Future<void> resetForTesting() async {
    _initialized = false;
    _ready = false;
    _czechAvailable = false;
    _screenReaderAvailable = false;
    _mode = 'auto';
    _queue.clear();
    _announcing = false;
    _lastProgressPercent = -1;
    _currentOperationId = null;
    try {
      await stop();
    } catch (_) {}
  }

  void handleZipEvent(Map<dynamic, dynamic> event) {
    final status = event['status']?.toString() ?? '';
    final opId = event['operationId']?.toString();
    switch (status) {
      case 'started':
        noteOperation(opId);
        speak('Zahájena archivační operace.', priority: AnnouncePriority.normal);
      case 'progress':
        final p = (event['progressPercent'] as num?)?.toInt() ?? 0;
        if (p >= 100) break;
        if (shouldAnnounceProgress(p)) {
          speak('Průběh $p procent.', priority: AnnouncePriority.progress);
        }
      case 'conflict':
        noteOperation(opId);
        speak('Konflikt názvu: ${event['path'] ?? ''}.', priority: AnnouncePriority.normal);
      case 'completed':
        noteOperation(opId);
        speak('Operace dokončena.', priority: AnnouncePriority.high);
      case 'cancelled':
        noteOperation(opId);
        speak('Operace zrušena.', priority: AnnouncePriority.high);
      case 'error':
        noteOperation(opId);
        speak(
          'Chyba operace: ${event['errorMessage'] ?? 'neznámá chyba'}.',
          priority: AnnouncePriority.high,
        );
    }
  }
}
