import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'services/announcement_service.dart';

const _zip = MethodChannel('mluvici_zip/zip');
const _saf = MethodChannel('mluvici_zip/saf');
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

  final List<Map<String, dynamic>> _selectedItems = [];
  String? _outputUri;
  String _outputName = 'archiv.zip';
  String? _currentOperationId;
  late final TextEditingController _nameController;

  @override
  void initState() {
    super.initState();
    _announcement = AnnouncementService.instance;
    _nameController = TextEditingController(text: _outputName);
    WidgetsBinding.instance.addObserver(this);
    final s = widget.eventStream ?? _events.receiveBroadcastStream();
    s.listen((e) {
      try {
        final m = Map<String, dynamic>.from(e as Map);
        final String opId = m['operationId'] is String ? m['operationId'] : '';
        if (opId != '' && _currentOperationId != null && opId != _currentOperationId) return;
        _announcement.handleZipEvent(m);
        if (m['status'] == 'conflict') {
          if (_cancelledOperations.contains(opId)) return;
          final String conflictId = m['conflictId'] is String ? m['conflictId'] : '';
          final String path = m['path'] is String ? m['path'] : '';
          final String existingPath = m['existingPath'] is String ? m['existingPath'] : '';
          final ev = ConflictEvent(opId, conflictId, path, existingPath, m['isDir'] == true);
          setState(() { if (!_queue.any((x) => x.conflictId == ev.conflictId)) _queue.add(ev); _busy = true; });
          _openConflictDialog(ev);
        } else {
          setState(() { _status = m['status']?.toString() ?? _status; if (m['status'] == 'completed' || m['status'] == 'cancelled' || m['status'] == 'error') { _busy = false; _currentOperationId = null; } });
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
      setState(() { _status = 'Operace zrušena'; _busy = false; _currentOperationId = null; _queue.removeWhere((x) => x.operationId == ev.operationId); });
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

  Future<void> _pickFiles() async {
    try {
      final result = await _saf.invokeMethod<List<dynamic>>('pickFiles');
      final items = (result ?? <dynamic>[]).cast<Map<dynamic, dynamic>>();
      setState(() {
        for (final item in items) {
          final uri = item['uri'] as String?;
          if (uri == null || _selectedItems.any((x) => x['uri'] == uri)) continue;
          _selectedItems.add({
            'uri': uri,
            'name': item['name'] as String? ?? 'neznámý soubor',
            'size': item['size'] as int? ?? 0,
            'isDir': item['isDir'] as bool? ?? false,
          });
        }
        _status = '${_selectedItems.length} položek vybráno';
      });
      _announcement.speak('Vybrány ${_selectedItems.length} položky.');
    } catch (e) {
      setState(() => _status = 'Chyba výběru souborů');
      _announcement.speak('Chyba při výběru souborů.', priority: AnnouncePriority.high);
    }
  }

  Future<void> _pickFolder() async {
    try {
      final result = await _saf.invokeMethod<Map<dynamic, dynamic>>('pickFolder');
      if (result == null) return;
      final entries = (result['entries'] as List<dynamic>?) ?? <dynamic>[];
      setState(() {
        for (final entry in entries) {
          final map = entry as Map<dynamic, dynamic>;
          final uri = map['uri'] as String?;
          if (uri == null || _selectedItems.any((x) => x['uri'] == uri)) continue;
          _selectedItems.add({
            'uri': uri,
            'name': map['name'] as String? ?? 'neznámá položka',
            'size': map['size'] as int? ?? 0,
            'isDir': map['isDir'] as bool? ?? false,
          });
        }
        _status = '${_selectedItems.length} položek vybráno';
      });
      _announcement.speak('Vybrány ${_selectedItems.length} položky.');
    } catch (e) {
      setState(() => _status = 'Chyba výběru složky');
      _announcement.speak('Chyba při výběru složky.', priority: AnnouncePriority.high);
    }
  }

  Future<void> _pickSaveLocation() async {
    try {
      final result = await _saf.invokeMethod<Map<dynamic, dynamic>>('pickSaveFile', {'suggestedName': _outputName});
      if (result == null) return;
      final uri = result['uri'] as String?;
      final name = result['name'] as String?;
      if (uri == null) return;
      setState(() {
        _outputUri = uri;
        _outputName = name ?? _outputName;
        _nameController.text = _outputName;
        _status = 'Cílový soubor: $_outputName';
      });
      _announcement.speak('Cílový soubor nastaven na $_outputName.');
    } catch (e) {
      setState(() => _status = 'Chyba výběru umístění');
      _announcement.speak('Chyba při výběru cílového umístění.', priority: AnnouncePriority.high);
    }
  }

  void _removeItem(int index) {
    setState(() {
      _selectedItems.removeAt(index);
      _status = '${_selectedItems.length} položek vybráno';
    });
    _announcement.speak('Položka odstraněna ze seznamu.');
  }

  Future<void> _createZip() async {
    if (_selectedItems.isEmpty || _outputUri == null) return;
    final entries = _selectedItems.map((e) => {
      'uri': e['uri'],
      'name': e['name'],
      'size': e['size'],
      'isDir': e['isDir'],
    }).toList();
    try {
      final opId = await _zip.invokeMethod<String>('createZip', {
        'entries': entries,
        'outputUri': _outputUri,
      });
      setState(() {
        _currentOperationId = opId;
        _busy = true;
        _status = 'Archivace spuštěna';
      });
      _announcement.speak('Zahajuji vytvoření archivu.', priority: AnnouncePriority.high);
    } catch (e) {
      setState(() => _status = 'Chyba spuštění archivace');
      _announcement.speak('Chyba při spuštění archivace.', priority: AnnouncePriority.high);
    }
  }

  Future<void> _cancelOperation() async {
    if (_currentOperationId == null) return;
    _cancelledOperations.add(_currentOperationId!);
    try { await _zip.invokeMethod('cancel', {'operationId': _currentOperationId}); } catch (_) {}
    setState(() { _status = 'Operace zrušena'; _busy = false; _currentOperationId = null; });
  }

  String _formatSize(int bytes) {
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1048576) return '${(bytes / 1024).toStringAsFixed(1)} KB';
    return '${(bytes / 1048576).toStringAsFixed(1)} MB';
  }

  bool get _canCreate => _selectedItems.isNotEmpty && _outputUri != null && !_busy;

  @override
  void dispose() {
    _nameController.dispose();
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
      body: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          const Text('Vybrané položky:', style: TextStyle(fontWeight: FontWeight.bold)),
          const SizedBox(height: 8),
          Expanded(
            child: _selectedItems.isEmpty
                ? const Center(child: Text('Žádné položky vybrány.'))
                : ListView.builder(
                    itemCount: _selectedItems.length,
                    itemBuilder: (ctx, i) {
                      final item = _selectedItems[i];
                      return ListTile(
                        leading: const Icon(Icons.insert_drive_file),
                        title: Text(item['name'], semanticsLabel: 'Soubor ${item['name']}'),
                        subtitle: Text('${_formatSize(item['size'])} ${item['isDir'] ? '(složka)' : ''}'),
                        trailing: IconButton(
                          icon: const Icon(Icons.delete),
                          tooltip: 'Odebrat ${item['name']}',
                          onPressed: () => _removeItem(i),
                        ),
                      );
                    },
                  ),
          ),
          const SizedBox(height: 16),
          Row(children: [
            Expanded(child: ElevatedButton.icon(
              icon: const Icon(Icons.attach_file),
              label: const Text('Vybrat soubory'),
              onPressed: _busy ? null : _pickFiles,
            )),
            const SizedBox(width: 8),
            Expanded(child: ElevatedButton.icon(
              icon: const Icon(Icons.create_new_folder),
              label: const Text('Vybrat složku'),
              onPressed: _busy ? null : _pickFolder,
            )),
          ]),
          const SizedBox(height: 16),
          const Text('Název archivu:', style: TextStyle(fontWeight: FontWeight.bold)),
          const SizedBox(height: 8),
          TextField(
            controller: _nameController,
            decoration: const InputDecoration(
              border: OutlineInputBorder(),
              hintText: 'archiv.zip',
            ),
            onChanged: (v) {
              _outputName = v;
              if (_outputUri != null && v.isNotEmpty) {
                setState(() { _outputUri = null; _status = 'Vyberte prosím cílové umístění znovu'; });
                _announcement.speak('Po změně názvu je nutné vybrat cílové umístění znovu.');
              }
            },
          ),
          const SizedBox(height: 8),
          Row(children: [
            Expanded(child: ElevatedButton.icon(
              icon: const Icon(Icons.save),
              label: const Text('Vybrat umístění'),
              onPressed: _busy ? null : _pickSaveLocation,
            )),
          ]),
          if (_outputUri != null) ...[
            const SizedBox(height: 8),
            Text('Cíl: $_outputName', semanticsLabel: 'Cílový soubor $_outputName'),
          ],
          const SizedBox(height: 16),
          ElevatedButton.icon(
            icon: const Icon(Icons.create),
            label: const Text('Vytvořit ZIP archiv'),
            onPressed: _canCreate ? _createZip : null,
          ),
          Padding(
            padding: const EdgeInsets.only(top: 8),
            child: Text(_status, semanticsLabel: _status),
          ),
        ]),
      ),
      floatingActionButton: _busy ? FloatingActionButton(onPressed: _cancelOperation, tooltip: 'Zrušit operaci', child: const Icon(Icons.stop)) : null,
    );
  }
}

void main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await AnnouncementService.instance.initialize();
  runApp(const ProviderScope(child: MyApp()));
}

class MyApp extends StatelessWidget { const MyApp({super.key}); @override Widget build(BuildContext c) => MaterialApp(home: const HomeScreen(), title: 'Mluvící ZIP archivátor'); }
