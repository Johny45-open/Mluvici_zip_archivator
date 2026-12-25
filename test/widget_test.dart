import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mluvici_zip_archivator/main.dart';
import 'package:mluvici_zip_archivator/services/announcement_service.dart';

void main() {
  late List<MethodCall> zipCalls;
  late List<MethodCall> safCalls;
  late List<MethodCall> ttsCalls;

  Future<void> install(WidgetTester tester) async {
    zipCalls = [];
    safCalls = [];
    ttsCalls = [];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('mluvici_zip/zip'),
      (call) async {
        zipCalls.add(call);
        if (call.method == 'createZip') return 'op-test';
        return null;
      },
    );
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('mluvici_zip/saf'),
      (call) async {
        safCalls.add(call);
        switch (call.method) {
          case 'pickFiles':
            return <dynamic>[
              <String, dynamic>{
                'uri': 'content://file/document/1',
                'name': 'dokument.txt',
                'size': 1024,
                'isDir': false,
              },
              <String, dynamic>{
                'uri': 'content://file/document/2',
                'name': 'foto.jpg',
                'size': 2048,
                'isDir': false,
              },
            ];
          case 'pickFolder':
            return <String, dynamic>{
              'treeUri': 'content://tree/document/1',
              'entries': <dynamic>[
                <String, dynamic>{
                  'uri': 'content://file/document/3',
                  'name': 'složka/pod.txt',
                  'size': 512,
                  'isDir': false,
                },
              ],
            };
          case 'pickSaveFile':
            return <String, dynamic>{
              'uri': 'content://file/document/output.zip',
              'name': 'archiv.zip',
            };
          default:
            return null;
        }
      },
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

  testWidgets('Vybrat soubory zobrazí položky v seznamu', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pump();
    expect(safCalls.last.method, 'pickFiles');
    await tester.pumpAndSettle();
    expect(find.text('dokument.txt'), findsOneWidget);
    expect(find.text('foto.jpg'), findsOneWidget);
  });

  testWidgets('Vybrat složku zobrazí položky ze stromu', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat složku'));
    await tester.pump();
    expect(safCalls.last.method, 'pickFolder');
    await tester.pumpAndSettle();
    expect(find.text('pod.txt'), findsOneWidget);
  });

  testWidgets('Odebrání položky ze seznamu', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    expect(find.text('dokument.txt'), findsOneWidget);
    await tester.tap(find.byIcon(Icons.delete).first);
    await tester.pump();
    expect(find.text('dokument.txt'), findsNothing);
  });

  testWidgets('Tlačítko Vytvořit ZIP archiv je disabled bez položek', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    final button = find.text('Vytvořit ZIP archiv');
    expect(button, findsOneWidget);
    expect(tester.widget<ElevatedButton>(button).onPressed, isNull);
  });

  testWidgets('Tlačítko Vytvořit ZIP archiv je disabled bez cíle', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    final button = find.text('Vytvořit ZIP archiv');
    expect(tester.widget<ElevatedButton>(button).onPressed, isNull);
  });

  testWidgets('Tlačítko Vytvořit ZIP archiv je aktivní s položkami i cílem', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vybrat umístění'));
    await tester.pumpAndSettle();
    final button = find.text('Vytvořit ZIP archiv');
    expect(tester.widget<ElevatedButton>(button).onPressed, isNotNull);
  });

  testWidgets('Vytvořit ZIP archiv volá createZip se správnými parametry', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vybrat umístění'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vytvořit ZIP archiv'));
    await tester.pump();
    expect(zipCalls.last.method, 'createZip');
    final entries = zipCalls.last.arguments['entries'] as List;
    expect(entries.length, 2);
    expect(zipCalls.last.arguments['outputUri'], 'content://file/document/output.zip');
  });

  testWidgets('Create zip vrací operationId a cancellable', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vybrat umístění'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vytvořit ZIP archiv'));
    await tester.pump();
    expect(zipCalls.last.method, 'createZip');
    expect(find.byIcon(Icons.stop), findsOneWidget);
  });

  testWidgets('České sémantické popisky pro všechny ovládací prvky', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    expect(find.bySemanticsLabel('Vybrat soubory'), findsOneWidget);
    expect(find.bySemanticsLabel('Vybrat složku'), findsOneWidget);
    expect(find.bySemanticsLabel('Vybrat umístění'), findsOneWidget);
    expect(find.bySemanticsLabel('Vytvořit ZIP archiv'), findsOneWidget);
    expect(find.bySemanticsLabel('Zrušit operaci'), findsNothing);
  });

  testWidgets('Zrušení operace pomocí operationId', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat soubory'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vybrat umístění'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Vytvořit ZIP archiv'));
    await tester.pump();
    await tester.tap(find.byIcon(Icons.stop));
    await tester.pump();
    expect(zipCalls.last.method, 'cancel');
    expect(zipCalls.last.arguments['operationId'], 'op-test');
  });

  testWidgets('Změna názvu archivu resetuje cíl', (tester) async {
    await install(tester);
    await tester.pumpWidget(MaterialApp(home: HomeScreen()));
    await tester.tap(find.text('Vybrat umístění'));
    await tester.pumpAndSettle();
    expect(find.text('Cíl: archiv.zip'), findsOneWidget);
    final field = find.byType(TextField).first;
    await tester.enterText(field, 'novy_nazev.zip');
    await tester.pump();
    expect(find.text('Cíl: archiv.zip'), findsNothing);
  });
}





