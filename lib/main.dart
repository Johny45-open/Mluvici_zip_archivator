import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'services/announcement_service.dart';

const _zip = MethodChannel('mluvici_zip/zip');
const _events = EventChannel('mluvici_zip/events');
class ConflictEvent {
  final String operationId;
  final String conflictId;
  final String path;
  final String existingPath;
  final bool isDir;
  const ConflictEvent(this.operationId, this.conflictId, this.path, this.existingPath, this.isDir);
}

sealed class DialogResult {
  const DialogResult();
}

class OverwriteResult extends DialogResult {
  const OverwriteResult();
}

class SkipResult extends DialogResult {
  const SkipResult();
}

class RenameResult extends DialogResult {
  final String newName;
  const RenameResult(this.newName);
}

class CancelOperationResult extends DialogResult {
  const CancelOperationResult();
}

class DismissedResult extends DialogResult {
  const DismissedResult();
}

class ConflictDialog extends StatefulWidget {
  final ConflictEvent event;
  const ConflictDialog({super.key, required this.event});
  @override State<ConflictDialog> createState() => _ConflictDialogState();
}

class _ConflictDialogState extends State<ConflictDialog> {
  late final TextEditingController _controller;
  bool _renaming = false;

  @override
  void initState() {
    super.initState();
    _controller = TextEditingController(text: _suggestedName(widget.event.path));
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  String _suggestedName(String path) {
    final i = path.lastIndexOf('/');
    final dir = i >= 0 ? path.substring(0, i + 1) : '';
    final file = i >= 0 ? path.substring(i + 1) : path;
    final dot = file.lastIndexOf('.');
    final base = dot > 0 ? file.substring(0, dot) : file;
    final ext = dot > 0 ? file.substring(dot) : '';
    int n = 1;
    var candidate = '$dir$base ($n)$ext';
    while (candidate.toLowerCase().contains(path.toLowerCase())) { n++; candidate = '$dir$base ($n)$ext'; }
    return candidate;
  }

  void _confirmRename() {
    final name = _controller.text.trim();
    if (name.isEmpty || name.contains('..') || name.startsWith('/')) {
      setState(() => _renaming = true);
      return;
    }
    Navigator.pop(context, RenameResult(name));
  }

  @override
  Widget build(BuildContext context) {
    final ev = widget.event;
    return AlertDialog(
      title: const Text('Soubor již existuje'),
      content: _renaming
          ? Column(mainAxisSize: MainAxisSize.min, children: [
              TextFormField(controller: _controller),
              const SizedBox(height: 8),
              const Text('Zadejte platný název souboru.'),
            ])
          : Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text('Původní položka: ${ev.existingPath}'),
              Text('Nová cesta: ${ev.path}'),
            ]),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context, const OverwriteResult()), child: const Text('Přepsat')),
        TextButton(onPressed: () {
          if (_renaming) {
            _confirmRename();
          } else {
            setState(() => _renaming = true);
          }
        }, child: _renaming ? const Text('Pokračovat') : const Text('Přejmenovat')),
        TextButton(onPressed: () => Navigator.pop(context, const SkipResult()), child: const Text('Přeskočit')),
        TextButton(onPressed: () => Navigator.pop(context, const CancelOperationResult()), child: const Text('Zrušit')),
      ],
    );
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key, this.eventStream});
  final Stream<dynamic>? eventStream;
  @override State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  String _status = 'Připraveno';
  final List<ConflictEvent> _queue = [];
  bool _busy = false;
  final Set<String> _cancelledOperations = <String>{};
  late final AnnouncementService _announcement;

  @override
  void initState() {
    super.initState();
    _announcement = AnnouncementService.instance;
    WidgetsBinding.instance.addObserver(this);
    final s = widget.eventStream ?? _events.receiveBroadcastStream();
    s.listen((e) {
      try {
        final m = Map<String, dynamic>.from(e as Map);
        _announcement.handleZipEvent(m);
        if (m['status'] == 'conflict') {
          final opId = m['operationId'].toString();
          if (_cancelledOperations.contains(opId)) return;
          final ev = ConflictEvent(opId, m['conflictId'].toString(), m['path'].toString(), m['existingPath'].toString(), m['isDir'] == true);
          setState(() { if (!_queue.any((x) => x.conflictId == ev.conflictId)) _queue.add(ev); _busy = true; });
          _openConflictDialog(ev);
        } else {
          setState(() { _status = m['status']?.toString() ?? _status; if (m['status'] == 'completed' || m['status'] == 'cancelled' || m['status'] == 'error') _busy = false; });
        }
      } catch (_) {}
    });
  }

  Future<void> _openConflictDialog(ConflictEvent ev) async {
    final result = await showDialog<Object>(context: context, builder: (ctx) => ConflictDialog(event: ev));
    if (!mounted) return;
    if (result is OverwriteResult) {
      await _callResolve(ev, 'overwrite', null);
    } else if (result is SkipResult) {
      await _callResolve(ev, 'skip', null);
    } else if (result is RenameResult) {
      await _callResolve(ev, 'rename', result.newName);
    } else if (result is CancelOperationResult) {
      _cancelledOperations.add(ev.operationId);
      try { await _zip.invokeMethod('cancel', {'operationId': ev.operationId}); } catch (_) {}
      setState(() { _status = 'Operace zrušena'; _busy = false; _queue.removeWhere((x) => x.operationId == ev.operationId); });
      return;
    }
    setState(() { _queue.removeWhere((x) => x.conflictId == ev.conflictId); if (_queue.isEmpty) _busy = false; });
  }

  Future<void> _callResolve(ConflictEvent ev, String choice, String? newName) async {
    try {
      await _zip.invokeMethod('resolveConflict', {
        'operationId': ev.operationId, 'conflictId': ev.conflictId, 'choice': choice, 'newEntryName': newName,
      });
    } catch (e) {
      setState(() => _status = 'Chyba rozhodnutí');
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused) {
      _announcement.stop();
    } else if (state == AppLifecycleState.resumed) {
      _announcement.refreshStatus();
    }
  }

  @override
  Widget build(BuildContext c) {
    return Scaffold(
      appBar: AppBar(title: const Text('Mluvící ZIP archivátor')),
      body: Stack(children: [
        Padding(padding: const EdgeInsets.all(16), child: Semantics(liveRegion: true, child: Text(_status))),
        if (_busy) Center(child: _busy ? const Text('Zpracování...') : null),
      ]),
      floatingActionButton: _busy ? FloatingActionButton(onPressed: () => _cancelOperation(), child: const Icon(Icons.stop), tooltip: 'Zrušit operaci') : null,
    );
  }

  Future<void> _cancelOperation() async {
    if (_queue.isEmpty) return;
    final opId = _queue.first.operationId;
    _cancelledOperations.add(opId);
    try { await _zip.invokeMethod('cancel', {'operationId': opId}); } catch (_) {}
    setState(() { _status = 'Operace zrušena'; _busy = false; _queue.removeWhere((x) => x.operationId == opId); });
  }
}

void main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await AnnouncementService.instance.initialize();
  runApp(const ProviderScope(child: MyApp()));
}

class MyApp extends StatelessWidget { const MyApp({super.key}); @override Widget build(BuildContext c) => MaterialApp(title:'Mluvící ZIP archivátor', home: const HomeScreen()); }







