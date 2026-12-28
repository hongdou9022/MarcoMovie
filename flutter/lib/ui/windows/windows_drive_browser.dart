import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../core/cms_client.dart';
import '../../core/media_library_connectors.dart';
import '../../core/models.dart';
import '../../core/personal_netdisk_library.dart';
import '../../core/storage_service.dart';

/// Only providers with an actual personal files API have directory entries.
/// Website and local credentials are resolved by the active desktop session.
class WindowsDriveDirectory {
  WindowsDriveDirectory(this.storage, {PersonalCloudDriveClient? client})
      : revision = storage.windowsDrivesChanged.value,
        mountsRevision = storage.windowsMountsChanged.value {
    _client = client ??
        PersonalCloudDriveClient(
          credentialReader: (key) async =>
              current ? storage.getNetdiskCred(key) : '',
          credentialWriter: (key, value) async {
            if (current &&
                storage.windowsCatalog?.drives.containsKey(key) != true) {
              await storage.setNetdiskCredential(key, value);
            }
          },
          quarkAccounts: storage.quarkAccounts,
          isCancelled: () => !current,
        );
    roots = [
      for (final p in PersonalCloudProvider.values)
        if (storage.isNetdiskLoggedIn(p.key))
          PersonalCloudLibrary.bindWindowsRoot(p,
              storage.windowsCatalog?.owner ?? 'local', _client, () => current),
      ...storage.windowsAlistMounts,
    ];
  }
  static bool available(StorageService storage) =>
      PersonalCloudProvider.values
          .any((p) => storage.isNetdiskLoggedIn(p.key)) ||
      storage.windowsAlistMounts.isNotEmpty;

  final StorageService storage;
  final int revision, mountsRevision;
  late final PersonalCloudDriveClient _client;
  late final List<CmsSite> roots;
  bool _closed = false;
  bool get current =>
      !_closed &&
      revision == storage.windowsDrivesChanged.value &&
      mountsRevision == storage.windowsMountsChanged.value;
  void close() {
    _closed = true;
    _client.close();
  }
}

class WindowsDriveBrowser extends StatefulWidget {
  const WindowsDriveBrowser(
      {super.key,
      required this.storage,
      required this.client,
      required this.open});
  final StorageService storage;
  final CmsClient client;
  final void Function(CmsSite, CmsVideo) open;

  @override
  State<WindowsDriveBrowser> createState() => _WindowsDriveBrowserState();
}

class _WindowsDriveBrowserState extends State<WindowsDriveBrowser> {
  late final WindowsDriveDirectory directory;
  final _trail = <(String, String)>[];
  final _rows = <CmsVideo>[];
  CmsSite? _site;
  int _generation = 0, _page = 0, _pages = 1;
  String? _error;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    directory = WindowsDriveDirectory(widget.storage);
    widget.storage.windowsDrivesChanged.addListener(_expire);
    widget.storage.windowsMountsChanged.addListener(_expire);
    widget.storage.windowsFavoritesChanged.addListener(_refreshFavorites);
    if (directory.roots.length == 1) _root(directory.roots.single);
  }

  void _refreshFavorites() {
    if (mounted && directory.current) setState(() {});
  }

  void _expire() {
    _generation++;
    if (mounted) {
      setState(() {
        _site = null;
        _trail.clear();
        _rows.clear();
      });
    }
  }

  @override
  void dispose() {
    widget.storage.windowsDrivesChanged.removeListener(_expire);
    widget.storage.windowsMountsChanged.removeListener(_expire);
    widget.storage.windowsFavoritesChanged.removeListener(_refreshFavorites);
    directory.close();
    super.dispose();
  }

  void _root(CmsSite site) {
    _site = site;
    _trail.add(('', site.name));
    unawaited(_load());
  }

  Future<void> _load({bool append = false}) async {
    final site = _site;
    if (site == null || !directory.current) return;
    final ticket = ++_generation;
    final page = append ? _page + 1 : 1;
    setState(() {
      _busy = true;
      _error = null;
      if (!append) {
        _rows.clear();
        _page = 0;
        _pages = 1;
      }
    });
    bool current() => mounted && ticket == _generation && directory.current;
    try {
      final result =
          await widget.client.fetchCategory(site, _trail.last.$1, page);
      if (!current()) return;
      setState(() {
        _rows.addAll(result.videos);
        _page = page;
        _pages = result.pageCount;
      });
    } catch (_) {
      if (current()) setState(() => _error = '读取目录失败，请检查网络或在账号设置中核对授权。');
    } finally {
      if (current()) setState(() => _busy = false);
    }
  }

  void _back() {
    _generation++;
    if (_trail.length > 1) {
      _trail.removeLast();
      unawaited(_load());
    } else {
      setState(() {
        _trail.clear();
        _rows.clear();
        _site = null;
        _busy = false;
      });
    }
  }

  Widget _entry(CmsSite site, CmsVideo item, Set<String> saved) {
    final folder = item.tag == PersonalCloudLibrary.folderTag ||
        item.id.startsWith('mmfolder://');
    final favorite = saved.contains(item.id);
    return ListTile(
        leading:
            Icon(folder ? Icons.folder_outlined : Icons.play_circle_outline),
        title: Text(item.title, maxLines: 2, overflow: TextOverflow.ellipsis),
        subtitle: item.remarks.isEmpty
            ? null
            : Text(item.remarks, maxLines: 1, overflow: TextOverflow.ellipsis),
        onTap: () {
          if (!directory.current) return;
          if (folder) {
            _trail.add((item.id, item.title));
            unawaited(_load());
          } else {
            widget.open(site, item);
          }
        },
        trailing: folder
            ? const Icon(Icons.chevron_right)
            : IconButton(
                tooltip: favorite ? '取消收藏' : '收藏文件',
                icon: Icon(favorite ? Icons.favorite : Icons.favorite_border),
                onPressed: () async {
                  if (!directory.current) return;
                  try {
                    await widget.storage.toggleFavorite(site, item);
                  } catch (_) {
                    if (mounted && directory.current) {
                      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                          const SnackBar(content: Text('收藏未保存，请检查授权或本机存储')));
                    }
                  }
                }));
  }

  @override
  Widget build(BuildContext context) {
    final site = _site;
    final expired = !directory.current;
    final saved = expired || site == null
        ? const <String>{}
        : widget.storage.windowsFileFavorites(site);
    return Dialog(
        insetPadding: const EdgeInsets.all(20),
        child: SizedBox(
            width: 620,
            height: math.min(560, MediaQuery.sizeOf(context).height * .78),
            child: Column(children: [
              Padding(
                  padding: const EdgeInsets.fromLTRB(16, 10, 8, 8),
                  child: Row(children: [
                    if (_trail.length > 1 ||
                        site != null && directory.roots.length > 1)
                      IconButton(
                          tooltip: '上一级',
                          icon: const Icon(Icons.arrow_back),
                          onPressed: _back),
                    Expanded(
                        child: Text(
                            _trail.isEmpty
                                ? '云盘'
                                : _trail.map((e) => e.$2).join('  /  '),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: Theme.of(context).textTheme.titleMedium)),
                    if (site != null)
                      IconButton(
                          tooltip: '刷新目录',
                          onPressed: _busy ? null : () => _load(),
                          icon: const Icon(Icons.refresh)),
                    IconButton(
                        tooltip: '关闭',
                        icon: const Icon(Icons.close),
                        onPressed: () => Navigator.pop(context)),
                  ])),
              const Divider(height: 1),
              Expanded(
                  child: expired
                      ? const Center(child: Text('目录或授权已更新，请重新打开云盘。'))
                      : site == null
                          ? ListView(children: [
                              for (final source in directory.roots)
                                ListTile(
                                    title: Text(source.name),
                                    leading: const Icon(Icons.cloud_outlined),
                                    trailing: const Icon(Icons.chevron_right),
                                    onTap: () => _root(source))
                            ])
                          : ListView.builder(
                              key: ValueKey(_trail.last.$1),
                              itemCount: _rows.length + 1,
                              itemBuilder: (context, i) {
                                if (i < _rows.length) {
                                  return _entry(site, _rows[i], saved);
                                }
                                return Padding(
                                    padding: const EdgeInsets.all(18),
                                    child: Center(
                                        child: _busy
                                            ? const CircularProgressIndicator()
                                            : _error != null
                                                ? Column(children: [
                                                    Text(_error!),
                                                    TextButton(
                                                        onPressed: () => _load(
                                                            append: _page > 0),
                                                        child: const Text('重试'))
                                                  ])
                                                : _page < _pages
                                                    ? TextButton(
                                                        onPressed: () =>
                                                            _load(append: true),
                                                        child:
                                                            const Text('加载更多'))
                                                    : _rows.isEmpty
                                                        ? const Text(
                                                            '此目录没有可浏览的内容')
                                                        : const SizedBox
                                                            .shrink()));
                              }))
            ])));
  }
}

class WindowsMountSettings extends StatefulWidget {
  const WindowsMountSettings({super.key, required this.storage});
  final StorageService storage;
  @override
  State<WindowsMountSettings> createState() => _WindowsMountSettingsState();
}

class _WindowsMountSettingsState extends State<WindowsMountSettings> {
  final fields = List.generate(5, (_) => TextEditingController());
  bool busy = false;
  String? error;
  late final scope = widget.storage.windowsMountScope;

  @override
  void initState() {
    super.initState();
    widget.storage.windowsAccountChanged.addListener(_accountChanged);
  }

  void _accountChanged() {
    for (final field in fields) {
      field.clear();
    }
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    widget.storage.windowsAccountChanged.removeListener(_accountChanged);
    for (final f in fields) {
      f.dispose();
    }
    super.dispose();
  }

  Future<void> _save([CmsSite? remove]) async {
    final storage = widget.storage;
    if (busy || scope != storage.windowsMountScope) return;
    if (remove != null) {
      final confirm = await showDialog<bool>(
          context: context,
          builder: (c) => AlertDialog(
                  title: const Text('移除本机挂载？'),
                  content: Text('移除「${remove.name}」的本机连接，保留服务器文件。'),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(c, false),
                        child: const Text('取消')),
                    FilledButton(
                        onPressed: () => Navigator.pop(c, true),
                        child: const Text('移除'))
                  ]));
      if (!mounted || confirm != true || scope != storage.windowsMountScope) {
        return;
      }
    }
    setState(() {
      busy = true;
      error = null;
    });
    try {
      if (remove != null) {
        final id =
            remove.api.substring(ExternalMediaLibrary.alistPrefix.length);
        await storage.setWindowsFolderLink('alist_$id', null);
      } else {
        final entry = await AlistNasLibrary.login(fields[0].text.trim(),
            rootPath: fields[1].text,
            username: fields[2].text,
            password: fields[3].text,
            label: fields[4].text,
            group: '个人目录',
            isPrivate: false,
            localScope: '$scope|',
            current: () => mounted && scope == storage.windowsMountScope);
        if (!mounted || scope != storage.windowsMountScope) return;
        await storage.setWindowsFolderLink(entry.id, entry.name);
        if (mounted) {
          for (final f in fields) {
            f.clear();
          }
        }
      }
    } catch (_) {
      error = '挂载未保存，请核对地址、账号及目录权限。';
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final storage = widget.storage;
    const labels = ['服务器地址', '起始目录（默认 /）', '账号（公开站可留空）', '密码', '显示名称（可选）'];
    return AlertDialog(
        title: const Text('AList / OpenList'),
        scrollable: true,
        content: SizedBox(
            width: 460,
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              if (scope != storage.windowsMountScope)
                const Text('账号已更改，请重新打开设置。')
              else ...[
                for (final mount in storage.windowsAlistMounts)
                  ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: Text(mount.name),
                      trailing: mount.subscriptionId.isEmpty
                          ? IconButton(
                              tooltip: '移除挂载',
                              icon: const Icon(Icons.link_off),
                              onPressed: busy ? null : () => _save(mount))
                          : const Text('订阅管理')),
                for (int i = 0; i < fields.length; i++)
                  TextField(
                      controller: fields[i],
                      enabled: !busy,
                      obscureText: i == 3,
                      autocorrect: false,
                      enableSuggestions: false,
                      decoration: InputDecoration(labelText: labels[i])),
                if (error != null)
                  Text(error!,
                      style: TextStyle(
                          color: Theme.of(context).colorScheme.error)),
                if (busy) const LinearProgressIndicator(),
              ],
            ])),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(context), child: const Text('关闭')),
          FilledButton(
              onPressed: busy || scope != storage.windowsMountScope
                  ? null
                  : () => _save(),
              child: const Text('验证并挂载'))
        ]);
  }
}
