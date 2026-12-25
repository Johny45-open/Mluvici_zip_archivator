import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:mluvici_zip_archivator/services/announcement_service.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late List<MethodCall> calls;

  Future<void> installTtsMock({
    Map<dynamic, dynamic>? initializeResult,
    bool failInitialize = false,
    bool speakResult = true,
    Duration speakDelay = Duration.zero,
  }) async {
    calls = [];
    const channel = MethodChannel('mluvici_zip/tts');
    final defaultInitialize = <String, dynamic>{
      'accessibilitySpoken': false,
      'tts': <String, dynamic>{'ready': true, 'czechAvailable': true},
      'mode': 'auto',
    };
    channel.setMockMethodCallHandler((call) async {
      calls.add(call);
      switch (call.method) {
        case 'initialize':
          if (failInitialize) return null;
          return initializeResult ?? defaultInitialize;
        case 'speak':
          if (speakDelay > Duration.zero) {
            await Future<void>.delayed(speakDelay);
          }
          return speakResult;
        default:
          return null;
      }
    });
  }

  List<String> speakTexts() =>
      calls.where((c) => c.method == 'speak').map((c) => c.arguments['text'] as String).toList();

  setUp(() async {
    await AnnouncementService.instance.resetForTesting();
    calls = [];
  });

  test('inicializacni kontrakt vraci accessibilitySpoken, tts, mode', () async {
    await installTtsMock(
      initializeResult: <String, dynamic>{
        'accessibilitySpoken': true,
        'tts': <String, dynamic>{'ready': true, 'czechAvailable': true},
        'mode': 'appTts',
      },
    );
    final ok = await AnnouncementService.instance.initialize();
    expect(ok, true);
    expect(AnnouncementService.instance.isReady, true);
    expect(AnnouncementService.instance.screenReaderAvailable, true);
    expect(AnnouncementService.instance.mode, 'appTts');
  });

  test('inicializace bez cestiny vrati isReady false', () async {
    await installTtsMock(
      initializeResult: <String, dynamic>{
        'accessibilitySpoken': false,
        'tts': <String, dynamic>{'ready': true, 'czechAvailable': false},
        'mode': 'auto',
      },
    );
    final ok = await AnnouncementService.instance.initialize();
    expect(ok, false);
    expect(AnnouncementService.instance.isReady, false);
  });


  test('initialize selhani bez padu', () async {
    await installTtsMock(failInitialize: true);
    final ok = await AnnouncementService.instance.initialize();
    expect(ok, false);
    expect(AnnouncementService.instance.isReady, false);
  });

  test('speak vori true pri prijeti', () async {
    await installTtsMock();
    await AnnouncementService.instance.initialize();
    final ok = await AnnouncementService.instance.speak('Ahoj');
    expect(ok, true);
    expect(calls.last.method, 'speak');
    expect(calls.last.arguments['text'], 'Ahoj');
  });

  test('speak vori false kdyz nativni TTS odmitne', () async {
    await installTtsMock(speakResult: false);
    await AnnouncementService.instance.initialize();
    final ok = await AnnouncementService.instance.speak('Ahoj');
    expect(ok, false);
  });

  test('stop zavola nativni stop', () async {
    await installTtsMock();
    await AnnouncementService.instance.initialize();
    await AnnouncementService.instance.stop();
    expect(calls.any((c) => c.method == 'stop'), true);
  });

  test('setMode posle nastaveni nativne', () async {
    await installTtsMock();
    await AnnouncementService.instance.initialize();
    await AnnouncementService.instance.setMode('appTts');
    expect(
      calls.any((c) => c.method == 'setMode' && c.arguments['mode'] == 'appTts'),
      true,
    );
    expect(AnnouncementService.instance.mode, 'appTts');
  });

  test('fronta seradi podle priority', () async {
    await installTtsMock(speakDelay: const Duration(milliseconds: 50));
    await AnnouncementService.instance.initialize();
    AnnouncementService.instance.speak('low1', priority: AnnouncePriority.progress);
    AnnouncementService.instance.speak('high', priority: AnnouncePriority.high);
    AnnouncementService.instance.speak('low2', priority: AnnouncePriority.progress);
    await Future<void>.delayed(const Duration(milliseconds: 300));
    expect(speakTexts(), ['low1', 'high', 'low2']);
  });

  test('aktivni ctecka obrazovky pouziva jen semantiku, neveroli nativni speak', () async {
    const channel = MethodChannel('mluvici_zip/tts');
    channel.setMockMethodCallHandler((call) async {
      calls.add(call);
      if (call.method == 'initialize') {
        return <String, dynamic>{
          'accessibilitySpoken': true,
          'tts': <String, dynamic>{'ready': true, 'czechAvailable': true},
          'mode': 'auto',
        };
      }
      return null;
    });
    await AnnouncementService.instance.resetForTesting();
    final service = AnnouncementService.instance;

    service.handleZipEvent(<String, dynamic>{'status': 'started', 'operationId': 'op1'});
    service.handleZipEvent(<String, dynamic>{'status': 'completed', 'operationId': 'op1'});

    await Future<void>.delayed(const Duration(milliseconds: 100));

    expect(calls.any((c) => c.method == 'speak'), false);
    expect(service.screenReaderAvailable, true);
  });

  test('handleZipEvent oznamuje stavy ZIP operace', () async {
    await installTtsMock();
    await AnnouncementService.instance.initialize();
    final service = AnnouncementService.instance;

    service.handleZipEvent(<String, dynamic>{'status': 'started', 'operationId': 'op1'});
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 5,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 12,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 25,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 29,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 39,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'conflict',
      'operationId': 'op1',
      'conflictId': 'c1',
      'path': 'soubor.txt',
      'existingPath': 'soubor.txt',
      'isDir': false,
    });
    service.handleZipEvent(<String, dynamic>{'status': 'completed', 'operationId': 'op1'});
    service.handleZipEvent(<String, dynamic>{
      'status': 'error',
      'operationId': 'op1',
      'errorMessage': 'nekde chyba',
    });

    await Future<void>.delayed(const Duration(milliseconds: 200));

    final speaks = speakTexts();
    expect(speaks, contains('Zahájena archivační operace.'));
    expect(speaks, contains('Průběh 12 procent.'));
    expect(speaks, contains('Průběh 25 procent.'));
    expect(speaks, contains('Průběh 39 procent.'));
    expect(
      speaks.where((t) => t.startsWith('Průběh')).length,
      3,
    );
    expect(speaks, contains('Konflikt názvu: soubor.txt.'));
    expect(speaks, contains('Operace dokončena.'));
    expect(speaks, contains('Chyba operace: nekde chyba.'));
  });

  test('nova operace resetuje interval progresu', () async {
    await installTtsMock();
    await AnnouncementService.instance.initialize();
    final service = AnnouncementService.instance;

    service.handleZipEvent(<String, dynamic>{
      'status': 'started',
      'operationId': 'op1',
      'progressPercent': 0,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op1',
      'progressPercent': 15,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'started',
      'operationId': 'op2',
      'progressPercent': 0,
    });
    service.handleZipEvent(<String, dynamic>{
      'status': 'progress',
      'operationId': 'op2',
      'progressPercent': 10,
    });

    await Future<void>.delayed(const Duration(milliseconds: 100));
    expect(speakTexts(), contains('Průběh 15 procent.'));
    expect(speakTexts(), contains('Průběh 10 procent.'));
  });
}
