import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mluvici_zip_archivator/main.dart';
import 'package:mluvici_zip_archivator/services/announcement_service.dart';

void main() {
  late List<MethodCall> zipCalls;
  late List<MethodCall> ttsCalls;

  Future<void> install(WidgetTester tester) async {
    zipCalls = [];
    ttsCalls = [];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('mluvici_zip/zip'),
      (call) async { zipCalls.add(call); return null; },
    );
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('mluvici_zip/tts'),
      (call) async {
        ttsCalls.add(call);
        switch (call.method) {
          case 'initialize':
            return <String, dynamic>{
              'accessibilitySpoken': false,
              'tts': <String, dynamic>{'ready': true, 'czechAvailable': true},
              'mode': 'auto',
            };
          case 'speak':
          case 'stop':
          case 'setLanguage':
          case 'setMode':
          case 'getStatus':
            return null;
          default:
            return null;
        }
      },
    );
    await AnnouncementService.instance.resetForTesting();
  }

  Future<StreamController<dynamic>> showConflict(WidgetTester tester) async {
    final stream = StreamController<dynamic>.broadcast();
    addTearDown(stream.close);
    await tester.pumpWidget(MaterialApp(home: HomeScreen(eventStream: stream.stream)));
    stream.add({'status': 'conflict', 'operationId': 'op1', 'conflictId': 'c1', 'path': 'složka/dokument.txt', 'existingPath': 'dokument.txt', 'isDir': false});
    await tester.pump();
    return stream;
  }
  testWidgets('Přepsat calls resolveConflict overwrite', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Přepsat'));
    await tester.pump();
    expect(zipCalls.last.method, 'resolveConflict');
    expect(zipCalls.last.arguments['choice'], 'overwrite');
    expect(zipCalls.last.arguments['operationId'], 'op1');
    expect(zipCalls.last.arguments['conflictId'], 'c1');
  });

  testWidgets('Přeskočit calls resolveConflict skip', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Přeskočit'));
    await tester.pump();
    expect(zipCalls.last.arguments['choice'], 'skip');
  });

  testWidgets('Přejmenovat prefills and sends rename', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Přejmenovat'));
    await tester.pumpAndSettle();
    final field = tester.widget<TextFormField>(find.byType(TextFormField));
    expect(field.initialValue, 'složka/dokument (1).txt');
    await tester.enterText(find.byType(TextFormField), 'novy_dokument.txt');
    await tester.tap(find.text('Pokračovat'));
    await tester.pump();
    expect(zipCalls.last.arguments['choice'], 'rename');
    expect(zipCalls.last.arguments['newEntryName'], 'novy_dokument.txt');
  });

  testWidgets('Zrušit calls cancel', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Zrušit'));
    await tester.pump();
    expect(zipCalls.last.method, 'cancel');
  });

  testWidgets('ZIP started oznamuje skrz TTS', (tester) async {
    await install(tester);
    final stream = StreamController<dynamic>.broadcast();
    addTearDown(stream.close);
    await tester.pumpWidget(MaterialApp(home: HomeScreen(eventStream: stream.stream)));
    stream.add({'status': 'started', 'operationId': 'op1'});
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(
      ttsCalls.where((c) => c.method == 'speak').map((c) => c.arguments['text']).toList(),
      contains('Zahájena archivační operace.'),
    );
  });

  testWidgets('ZIP progress oznamuje maximalne po 10 procentech', (tester) async {
    await install(tester);
    final stream = StreamController<dynamic>.broadcast();
    addTearDown(stream.close);
    await tester.pumpWidget(MaterialApp(home: HomeScreen(eventStream: stream.stream)));
    stream.add({'status': 'started', 'operationId': 'op1'});
    stream.add({'status': 'progress', 'operationId': 'op1', 'progressPercent': 5});
    stream.add({'status': 'progress', 'operationId': 'op1', 'progressPercent': 12});
    stream.add({'status': 'progress', 'operationId': 'op1', 'progressPercent': 25});
    stream.add({'status': 'progress', 'operationId': 'op1', 'progressPercent': 29});
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));
    final speaks = ttsCalls.where((c) => c.method == 'speak').map((c) => c.arguments['text']).toList();
    expect(speaks, contains('Průběh 12 procent.'));
    expect(speaks, contains('Průběh 25 procent.'));
    expect(speaks.where((t) => t.startsWith('Průběh')).length, 2);
  });

  testWidgets('ZIP conflict, completed, error a cancelled oznamuje', (tester) async {
    await install(tester);
    final stream = StreamController<dynamic>.broadcast();
    addTearDown(stream.close);
    await tester.pumpWidget(MaterialApp(home: HomeScreen(eventStream: stream.stream)));
    stream.add({'status': 'conflict', 'operationId': 'op1', 'conflictId': 'c1', 'path': 'soubor.txt', 'existingPath': 'soubor.txt', 'isDir': false});
    stream.add({'status': 'completed', 'operationId': 'op1'});
    stream.add({'status': 'error', 'operationId': 'op2', 'errorMessage': 'selhalo'});
    stream.add({'status': 'cancelled', 'operationId': 'op3'});
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));
    final speaks = ttsCalls.where((c) => c.method == 'speak').map((c) => c.arguments['text']).toList();
    expect(speaks, contains('Konflikt názvu: soubor.txt.'));
    expect(speaks, contains('Operace dokončena.'));
    expect(speaks, contains('Chyba operace: selhalo.'));
    expect(speaks, contains('Operace zrušena.'));
  });
}





