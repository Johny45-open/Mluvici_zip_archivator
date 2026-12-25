import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mluvici_zip_archivator/main.dart';

void main() {
  late List<MethodCall> calls;

  Future<void> install(WidgetTester tester) async {
    calls = [];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('mluvici_zip/zip'),
      (call) async { calls.add(call); return null; },
    );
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
    expect(calls.last.method, 'resolveConflict');
    expect(calls.last.arguments['choice'], 'overwrite');
    expect(calls.last.arguments['operationId'], 'op1');
    expect(calls.last.arguments['conflictId'], 'c1');
  });

  testWidgets('Přeskočit calls resolveConflict skip', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Přeskočit'));
    await tester.pump();
    expect(calls.last.arguments['choice'], 'skip');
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
    expect(calls.last.arguments['choice'], 'rename');
    expect(calls.last.arguments['newEntryName'], 'novy_dokument.txt');
  });

  testWidgets('Zrušit calls cancel', (tester) async {
    await install(tester);
    await showConflict(tester);
    await tester.tap(find.text('Zrušit'));
    await tester.pump();
    expect(calls.last.method, 'cancel');
  });
}





