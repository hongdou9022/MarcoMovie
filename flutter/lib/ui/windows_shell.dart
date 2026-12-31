part of 'adaptive_shell.dart';

extension _WindowsShell on _AdaptiveShellState {
  List<CmsSite> _windowsAuditableSites() {
    final raw = _visibleSupportedSites;
    final hasReal = raw.any((s) => !CspBridge.isPickerHiddenUtilitySite(s));
    if (!hasReal) return List<CmsSite>.of(raw);
    return raw
        .where(
          (s) =>
              !CspBridge.isPickerHiddenUtilitySite(s) ||
              s.key == _activeSite?.key,
        )
        .toList();
  }

  Future<void> _showWindowsSourceHealthDialog() async {
    await showWinFluentDialog<void>(
      context: context,
      title: _privateSessionUnlocked ? '隐私片源体检与测速' : '片源体检与一键测速',
      subtitle: '并发检测各片源连通性与延迟，安全隐藏失联源并支持随时恢复',
      maxWidth: 720,
      maxHeight: 620,
      builder: (_) => SingleChildScrollView(
        child: WindowsSourceHealthPanel(
          sitesProvider: _windowsAuditableSites,
          storage: widget.storage,
          isPrivate: _privateSessionUnlocked,
          onSitesMutated: () {
            if (mounted) _reloadSavedConfig();
          },
        ),
      ),
    );
  }

  bool _windowsComposing(TextEditingController controller) {
    final value = controller.value;
    return value.isComposingRangeValid && !value.composing.isCollapsed;
  }

  Future<void> _tryWindowsReplacement(WindowsPlaybackFallback task, CmsSite site,
      CmsVideo video, WatchHistoryEntry? history, String? media) async {
    final profile = widget.storage.windowsCatalog;
    final snapshot = profile?.body;
    final route = ModalRoute.of(context);
    final messenger = ScaffoldMessenger.maybeOf(context);
    final notice = messenger?.showSnackBar(SnackBar(
      content: const Text('正在查找同片可用线路…'),
      duration: const Duration(seconds: 16),
      action: SnackBarAction(label: '取消', onPressed: () {
        if (_windowsFallback == task) _stopWindowsFallback();
      }),
    ));
    final found = await task.find(site, video, _visibleSupportedSites,
        history: history, media: media);
    if (!mounted) return;
    if (messenger?.mounted == true) notice?.close();
    if (_windowsFallback != task) return;
    _windowsFallback = null;
    if (route?.isCurrent == false || _privateSessionUnlocked ||
        widget.storage.windowsLibrary != task.library || profile?.body != snapshot) {
      return;
    }
    if (found == null) {
      _showAppleNotice('未找到可安全切换的线路', '原线路需要 Android 组件，其他可用线路未能确认同片同集。已保留原记录，请手动搜索或选集。');
      return;
    }
    _openVideoDetail(found.site, found.video, replacement: found.bookmark,
        reviewOnly: found.bookmark == null);
  }

  Future<void> _refreshWindowsAccount({bool recordsOnly = false}) async {
    final previous = widget.storage.windowsCatalog;
    if (previous == null) return;
    final old = previous.body;
    final service = CloudTvWindows(widget.storage);
    try {
      if (recordsOnly) {
        await service.syncRecords(previous, schedule: true);
      } else {
        await service.sync();
      }
      if (mounted && widget.storage.windowsCatalog == previous && _windowsPage != 'live') {
        unawaited(WindowsStationUpdates.of(widget.storage)?.automatic());
      }
    } catch (_) {
      // Keep the verified offline view and unresolved edits.
    }
    if (!mounted) return;
    if (widget.storage.windowsCatalog != previous) return;
    if (old != previous.body) {
      _reloadSavedConfig(bypassHomeSnapshot: true);
    } else {
      _updateWindowsState(() {});
    }
  }

  void _windowsAccount() => _updateWindowsState(() {
        _windowsSettings = 'CloudTV 账号';
        _windowsPage = 'settings';
      });

  void _windowsNavigate(String page) {
    if (page == 'library' && widget.storage.windowsCatalog != null)
      unawaited(_refreshWindowsAccount(recordsOnly: true));
    WindowsImmersiveFrame.scrollProgress.value = 0.0;
    _updateWindowsState(() => _windowsPage = page);
    if (page == 'live' &&
        _liveGroups.isEmpty &&
        !_liveLoading &&
        _visibleLives.isNotEmpty) {
      _loadLivePlaylist(_selectedLiveSource.clamp(0, _visibleLives.length - 1));
    }
  }
  void _syncWindowsTitleBarSlot() {
    final overHomeHero = _windowsPage == 'home' &&
        widget.storage.showHeroBanner &&
        _windowsRecommendedVideos.isNotEmpty &&
        _homeError == null;
    final next = WindowsTitleBarConfig(
      showBack: false,
      showBrand: true,
      onBrandTap: _handleHomeLogoTap,
      showSearchBox: true,
      searchQuery: _searchController.text,
      onOpenSearch: () => _windowsNavigate('search'),
      privacyUnlocked: _privateSessionUnlocked,
      onLockPrivacy: _exitPrivacySpace,
      transparentOnTop: true,
      lightInkOnTop: overHomeHero,
    );
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      WindowsImmersiveFrame.titleBarConfig.value = next;
    });
  }

  Widget _buildWindowsShell(BuildContext context) {
    final appearance = WindowsAppearanceScope.of(context);
    final t = WinFluentTokens.of(context);
    final width = MediaQuery.sizeOf(context).width;
    final hasImmersiveFrame =
        context.findAncestorWidgetOfExactType<WindowsImmersiveFrame>() != null;
    if (hasImmersiveFrame) {
      _syncWindowsTitleBarSlot();
    }

    final prefExpanded =
        _windowsNavExpandedOverride ?? widget.storage.windowsNavExpanded;
    final railExpanded = prefExpanded && width >= 1040;
    final islandClearance = WindowsFluentNavRail.contentLeftClearance(
      expanded: railExpanded,
    );
    final topBarClearance =
        hasImmersiveFrame ? WindowsImmersiveFrame.titleBarHeight : 0.0;
    final updates = _windowsPage == 'live'
        ? null
        : WindowsStationUpdates.of(widget.storage);
    final stageWidth = math.max(320.0, width - islandClearance);
    final pad = WinFluentTokens.stagePadding(stageWidth);
    final depots = _config?.depots ?? const <CmsDepot>[];
    final overHomeHero = _windowsPage == 'home' &&
        widget.storage.showHeroBanner &&
        _windowsRecommendedVideos.isNotEmpty &&
        _homeError == null;

    Widget buildActiveStage() {
      if (_windowsPage == 'home') {
        return _windowsHome(
          pad,
          islandClearance: islandClearance,
          topBarClearance: topBarClearance,
        );
      }
      final subPage = switch (_windowsPage) {
        'discover' => _windowsDiscover(pad),
        'live' => _windowsLive(pad),
        'search' => _windowsSearch(pad),
        'library' => _windowsLibrary(pad),
        'settings' => _windowsSettingsPage(pad),
        _ => _windowsHome(
            pad,
            islandClearance: islandClearance,
            topBarClearance: topBarClearance,
          ),
      };
      return Padding(
        padding: EdgeInsets.only(
          top: topBarClearance,
          left: islandClearance,
        ),
        child: subPage,
      );
    }

    return CallbackShortcuts(
      bindings: <ShortcutActivator, VoidCallback>{
        const SingleActivator(LogicalKeyboardKey.keyK, control: true): () =>
            _windowsNavigate('search'),
        const SingleActivator(LogicalKeyboardKey.keyF, control: true): () =>
            _windowsNavigate('search'),
        const SingleActivator(LogicalKeyboardKey.f11): () => unawaited(
              WindowsImmersiveFrame.toggleFullScreenWindow(),
            ),
        const SingleActivator(LogicalKeyboardKey.digit1, alt: true): () =>
            _windowsNavigate('home'),
        const SingleActivator(LogicalKeyboardKey.digit2, alt: true): () =>
            _windowsNavigate('discover'),
        const SingleActivator(LogicalKeyboardKey.digit3, alt: true): () =>
            _windowsNavigate('live'),
        const SingleActivator(LogicalKeyboardKey.digit4, alt: true): () =>
            _windowsNavigate('search'),
        const SingleActivator(LogicalKeyboardKey.digit5, alt: true): () =>
            _windowsNavigate('library'),
      },
      child: Focus(
        autofocus: true,
        child: Scaffold(
          backgroundColor: Colors.transparent,
          body: WindowsBackdrop(
            child: Stack(
              fit: StackFit.expand,
              children: [
                // Full-bleed edge-to-edge stage starting directly at (0, 0)
                // behind both the transparent y=0 title bar and the floating
                // vertical glass island (Concept D).
                Positioned.fill(
                  child: Container(
                    key: const ValueKey('windows-fluent-stage'),
                    color: appearance.hasImage
                        ? t.stageCanvas.withValues(alpha: 0.78)
                        : Colors.transparent,
                    child: NotificationListener<ScrollNotification>(
                      onNotification: (notification) {
                        if (notification.metrics.axis == Axis.vertical) {
                          WindowsImmersiveFrame.updateScrollOffset(
                            notification.metrics.pixels,
                          );
                        }
                        return false;
                      },
                      child: Column(
                        children: [
                          if (_privateSessionUnlocked)
                            Padding(
                              padding: EdgeInsets.only(
                                top: topBarClearance,
                                left: islandClearance,
                              ),
                              child: Container(
                                padding: EdgeInsets.symmetric(
                                  horizontal: pad,
                                  vertical: 8,
                                ),
                                decoration: BoxDecoration(
                                  color: t.dark
                                      ? const Color(0x248B5CF6)
                                      : const Color(0x147C3AED),
                                  border: Border(
                                    bottom: BorderSide(
                                      color: const Color(0x408B5CF6),
                                    ),
                                  ),
                                ),
                                child: Row(
                                  children: [
                                    Icon(
                                      CupertinoIcons.lock_shield,
                                      color: t.inkPrimary,
                                      size: 16,
                                    ),
                                    const SizedBox(width: 8),
                                    Text(
                                      '隐私空间已解锁 · 历史与缓存已隔离',
                                      style: TextStyle(
                                        color: t.inkPrimary,
                                        fontSize: 12.5,
                                        fontWeight: FontWeight.w500,
                                      ),
                                    ),
                                    const Spacer(),
                                    WinButton(
                                      '退出隐私空间',
                                      onPressed: _exitPrivacySpace,
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          Expanded(
                            child: KeyedSubtree(
                              key: ValueKey<String>(
                                'win-stage-$_windowsPage',
                              ),
                              child: buildActiveStage(),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),

                // Concept D: Detached Floating Twin Smoked-Glass Vertical Islands
                Positioned(
                  left: WindowsFluentNavRail.islandLeftMargin,
                  top: topBarClearance + 14,
                  bottom: 18,
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: AnimatedBuilder(
                      animation: DownloadService.instance,
                      builder: (context, _) => WindowsFluentNavRail(
                        activePage: _windowsPage,
                        expanded: railExpanded,
                        floatingOverDarkHero: overHomeHero,
                        showStandaloneBrand: !hasImmersiveFrame,
                        onBrandTap: _handleHomeLogoTap,
                        onToggleExpanded: () {
                          final next = !railExpanded;
                          _updateWindowsState(
                            () => _windowsNavExpandedOverride = next,
                          );
                          unawaited(widget.storage.setWindowsNavExpanded(next));
                        },
                        onSelectPage: _windowsNavigate,
                        activeSiteName: _activeSite?.name ?? '',
                        activeSiteHealthy: _homeError == null,
                        hasDepots: !_privateSessionUnlocked && depots.isNotEmpty,
                        activeDownloadCount: DownloadService.instance.activeCount,
                        onOpenSourcePicker: _showSitePickerDialog,
                        onOpenDepotPicker:
                            !_privateSessionUnlocked && depots.isNotEmpty
                                ? _showDepotPickerDialog
                                : null,
                        onOpenSourceHealth: () =>
                            unawaited(_showWindowsSourceHealthDialog()),
                        onOpenAppearance: () {
                          WindowsImmersiveFrame.scrollProgress.value = 0.0;
                          _updateWindowsState(() {
                            _windowsSettings = '背景与外观';
                            _windowsPage = 'settings';
                          });
                        },
                      ),
                    ),
                  ),
                ),
                if (updates != null)
                  Positioned(
                    bottom: 18,
                    right: 18,
                    child: ConstrainedBox(
                      constraints: BoxConstraints(
                          maxWidth: (width - 36).clamp(0.0, 340.0).toDouble()),
                      child: WindowsUpdateReminder(
                        service: updates,
                        onView: _showUpdateCheckSheet,
                      ),
                    ),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _windowsHeading(String title, {List<Widget> actions = const []}) =>
      Padding(
        padding: const EdgeInsets.only(bottom: 18),
        child: LayoutBuilder(
            builder: (context, constraints) => Row(children: [
                  Expanded(
                      child: Text(title,
                          style: TextStyle(
                              color: winInk(context),
                              fontSize: 24,
                              fontWeight: FontWeight.w600))),
                  ConstrainedBox(
                      constraints:
                          BoxConstraints(maxWidth: constraints.maxWidth * .62),
                      child: Wrap(
                        spacing: 6,
                        runSpacing: 6,
                        alignment: WrapAlignment.end,
                        children: actions,
                      ))
                ])),
      );

  Widget _windowsEmpty(String title, String explanation,
          {VoidCallback? action, String button = '添加内容来源'}) =>
      Center(
          child: SingleChildScrollView(
              child: Padding(
        padding: const EdgeInsets.all(32),
        child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 630),
            child: WinPanel(
                padding: const EdgeInsets.all(36),
                child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(title,
                          style: TextStyle(
                              color: winInk(context),
                              fontSize: 29,
                              fontWeight: FontWeight.w600)),
                      const SizedBox(height: 18),
                      Text(explanation,
                          style:
                              TextStyle(color: winMuted(context), height: 1.8)),
                      if (action != null) ...[
                        const SizedBox(height: 25),
                        WinButton(button, selected: true, onPressed: action)
                      ],
                    ]))),
      )));

  Widget _windowsHome(
    double pad, {
    double islandClearance = 0.0,
    double topBarClearance = 0.0,
  }) {
    if (_homeError != null && _windowsRecommendedVideos.isEmpty) {
      return Padding(
        padding: EdgeInsets.only(top: topBarClearance, left: islandClearance),
        child: _windowsHomeError(),
      );
    }
    if (widget.storage.windowsCatalog!=null && _activeSite==null) {
      return _visibleLives.isEmpty?_windowsWelcome():_windowsEmpty('网站已下发直播','当前网站暂无点播线路。',button:'打开直播',action:()=>_windowsNavigate('live'));
    }
    if (_config == null && !_privateSessionUnlocked) {
      return Padding(
        padding: EdgeInsets.only(top: topBarClearance, left: islandClearance),
        child: _windowsWelcome(),
      );
    }
    if (_homeLoading && _windowsRecommendedVideos.isEmpty) {
      return Padding(
        padding: EdgeInsets.only(top: topBarClearance, left: islandClearance),
        child: const Center(child: CircularProgressIndicator()),
      );
    }
    if (_windowsRecommendedVideos.isEmpty) {
      return Padding(
        padding: EdgeInsets.only(top: topBarClearance, left: islandClearance),
        child: _windowsEmpty(
          _homeError == null ? '从一部影片开始' : '暂时无法加载影片',
          _homeError ?? '选择内容来源，或搜索想看的影片。',
          action: _homeError == null
              ? _showSitePickerDialog
              : _refreshCurrentHomeView,
          button: _homeError == null ? '选择片源' : '重新加载',
        ),
      );
    }
    final history =
        _privateSessionUnlocked || !widget.storage.showContinueWatching
            ? <WatchHistoryEntry>[]
            : _cachedWatchHistory.take(8).toList();
    final showHero = widget.storage.showHeroBanner;
    return LayoutBuilder(builder: (context, box) {
      final viewportSize = MediaQuery.sizeOf(context);
      final tightHeight = box.maxHeight < 620;
      final isPortraitViewport =
          box.maxWidth < 700 || (viewportSize.width / math.max(1.0, viewportSize.height)) < 1.02;
      final heroHeight = tightHeight
          ? 256.0 + topBarClearance
          : (isPortraitViewport
              ? (box.maxHeight * 0.64).clamp(380.0, 580.0)
              : (box.maxHeight * 0.66).clamp(470.0, 660.0));

      final spotlightEntries = <WindowsHeroEntry>[
        if (showHero && _activeSite != null)
          for (var i = 0; i < math.min(5, _windowsRecommendedVideos.length); i++)
            WindowsHeroEntry(
              id: '${_activeSite!.key}:${_windowsRecommendedVideos[i].id}:$i',
              site: _activeSite!,
              video: _windowsRecommendedVideos[i],
              badge: i == 0 ? '今日焦点' : '精选推荐',
            ),
      ];
      final gridVideos = _windowsRecommendedVideos;
      final hasEdgeHero = showHero && spotlightEntries.isNotEmpty;

      return ListView(
          padding: EdgeInsets.only(
            top: hasEdgeHero ? 0 : topBarClearance + 14,
            bottom: 36,
          ),
          children: [
            if (hasEdgeHero)
              WindowsSplitCinemaHero(
                entries: spotlightEntries,
                height: heroHeight,
                edgeToEdge: true,
                leftOverlayClearance: islandClearance,
                topOverlayClearance: topBarClearance,
                isPrivate: _privateSessionUnlocked,
                storage: widget.storage,
                onPrefetchEntry: (entry) {
                  if (!Platform.environment.containsKey('FLUTTER_TEST')) {
                    unawaited(
                      widget.client.prefetchDetail(entry.site, entry.video),
                    );
                  }
                },
                onPlay: (entry) => _openVideoDetail(entry.site, entry.video),
                onOpenDetail: (entry) =>
                    _openVideoDetail(entry.site, entry.video),
                onToggleFavorite: (entry) async {
                  final epoch = widget.storage.windowsAccountChanged.value;
                  try {
                    await widget.storage.toggleFavorite(entry.site, entry.video);
                  } catch (_) {
                    if (mounted && context.mounted && epoch == widget.storage.windowsAccountChanged.value) {
                      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                          const SnackBar(content: Text('收藏未保存，请核对来源和本机存储')));
                    }
                  }
                  if (mounted && epoch == widget.storage.windowsAccountChanged.value) {
                    _updateWindowsState(() {});
                  }
                },
              ),
            Padding(
              padding: EdgeInsets.fromLTRB(
                pad + islandClearance,
                0,
                pad,
                0,
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (history.isNotEmpty) ...[
                    SizedBox(height: hasEdgeHero ? (tightHeight ? 4 : 8) : 6),
                    _windowsContinueWatching(history, compact: tightHeight),
                  ],
                  if (hasEdgeHero || history.isNotEmpty)
                    SizedBox(
                      height: history.isEmpty && hasEdgeHero
                          ? (tightHeight ? 6 : 12)
                          : (tightHeight ? 14 : 26),
                    ),
                  Row(children: [
                    Container(
                      width: 3,
                      height: 18,
                      decoration: BoxDecoration(
                        color: winAccent(context),
                        borderRadius: BorderRadius.circular(2),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                        child: Text('为你呈现',
                            style: TextStyle(
                                color: winInk(context),
                                fontSize: 19,
                                letterSpacing: -0.2,
                                fontWeight: FontWeight.w600))),
                    _windowsCatalogViewSwitcher(scope: 'home'),
                    const SizedBox(width: 10),
                    WinButton('浏览全部',
                        icon: CupertinoIcons.chevron_right,
                        onPressed: () => _windowsNavigate('discover')),
                  ]),
                  const SizedBox(height: 16),
                  LayoutBuilder(builder: (context, grid) {
                    return _windowsCatalogVideoCollection(
                      videos: gridVideos,
                      site: _activeSite!,
                      maxWidth: grid.maxWidth,
                    );
                  }),
                ],
              ),
            ),
          ]);
    });
  }

  Widget _windowsContinueWatching(
    List<WatchHistoryEntry> history, {
    bool compact = false,
  }) {
    return Column(
      key: const ValueKey('windows-continue-watching-card'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(children: [
          Container(
            width: 3,
            height: 16,
            decoration: BoxDecoration(
              color: winAccent(context),
              borderRadius: BorderRadius.circular(2),
            ),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              '最近在看',
              style: TextStyle(
                color: winInk(context),
                fontSize: compact ? 16.5 : 18,
                letterSpacing: -0.2,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
          WinButton(
            '全部记录',
            icon: CupertinoIcons.chevron_right,
            onPressed: () => _updateWindowsState(() {
              _windowsPage = 'library';
              _librarySegment = 1;
            }),
          ),
        ]),
        SizedBox(height: compact ? 8 : 12),
        SizedBox(
          height: compact ? 136 : 174,
          child: DesktopHorizontalScroller(
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: history.length,
              separatorBuilder: (_, __) => const SizedBox(width: 14),
              itemBuilder: (context, idx) {
                final entry = history[idx];
                return _WinContinueWatchingCard(
                  entry: entry,
                  caption: widget.storage.windowsLibrary?.episodeCaption(entry.episode),
                  posterUrl: _resolveHistoryPoster(entry),
                  isPrivate: _privateSessionUnlocked,
                  compact: compact,
                  onTap: () => _openSyncedMediaEntry(
                    history: entry,
                    siteKey: entry.site,
                    videoId: entry.id,
                    title: entry.title,
                    poster: _resolveHistoryPoster(entry),
                  ),
                );
              },
            ),
          ),
        ),
      ],
    );
  }

  Widget _windowsHomeError() {
    final activeSite = _activeSite;
    final errText = _homeError ?? '加载失败';
    final isSoOrPluginLimited = (activeSite != null &&
            activeSite.isAndroidNativeRuntimeLimited) ||
        errText.contains('.so') ||
        errText.contains('JAR') ||
        errText.contains('蜘蛛网关') ||
        errText.contains('扩展包');
    return Center(
      child: WinPanel(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 520),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                errText,
                textAlign: TextAlign.center,
                style: TextStyle(color: winInk(context), height: 1.5),
              ),
              const SizedBox(height: 16),
              Wrap(
                spacing: 10,
                runSpacing: 10,
                alignment: WrapAlignment.center,
                children: [
                  WinButton('重试', onPressed: _retryHomeError ?? _loadSiteHome),
                  if (activeSite != null &&
                      CmsClient.needsSourceVerification(
                          activeSite, _homeErrorCause))
                    SourceVerificationButton(
                        client: widget.client,
                        site: activeSite,
                        onVerified: _retryHomeError ?? _loadSiteHome),
                  if (isSoOrPluginLimited)
                    WinButton(
                      '配置 .so 网关 / 扩展',
                      key: const ValueKey('windows-home-open-spider-gateway-btn'),
                      icon: CupertinoIcons.antenna_radiowaves_left_right,
                      selected: true,
                      onPressed: () => _updateWindowsState(() {
                        _windowsPage = 'settings';
                        _windowsSettings = '蜘蛛扩展与网关';
                      }),
                    ),
                  WinButton('切换片源', onPressed: _showSitePickerDialog),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _windowsCatalogViewSwitcher({required String scope}) {
    final mode = widget.storage.windowsCatalogViewMode;
    final t = WinFluentTokens.of(context);
    const items = <({String id, String label, IconData icon})>[
      (id: 'poster', label: '海报', icon: CupertinoIcons.rectangle_grid_2x2),
      (id: 'landscape', label: '宽屏', icon: CupertinoIcons.photo),
      (id: 'list', label: '列表', icon: CupertinoIcons.list_bullet),
    ];
    return Container(
      key: ValueKey('windows-catalog-view-switcher-$scope'),
      padding: const EdgeInsets.all(2.5),
      decoration: BoxDecoration(
        color: t.cardSurface,
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: t.strokeSubtle),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final item in items)
            Material(
              color: Colors.transparent,
              child: InkWell(
                key: ValueKey('win-cat-view-$scope-${item.id}'),
                borderRadius: BorderRadius.circular(999),
                onTap: () {
                  unawaited(widget.storage.setWindowsCatalogViewMode(item.id));
                  _updateWindowsState(() {});
                },
                child: AnimatedContainer(
                  duration: WinFluentTokens.fastMotion,
                  padding:
                      const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
                  decoration: BoxDecoration(
                    color: mode == item.id
                        ? t.accent.withValues(alpha: t.dark ? 0.22 : 0.16)
                        : Colors.transparent,
                    borderRadius: BorderRadius.circular(999),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        item.icon,
                        size: 12.5,
                        color: mode == item.id ? t.accent : t.inkSecondary,
                      ),
                      const SizedBox(width: 4),
                      Text(
                        item.label,
                        style: TextStyle(
                          color: mode == item.id ? t.inkPrimary : t.inkSecondary,
                          fontSize: 11.5,
                          fontWeight: mode == item.id
                              ? FontWeight.w600
                              : FontWeight.w500,
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _windowsCatalogVideoCollection({
    required List<CmsVideo> videos,
    required CmsSite site,
    required double maxWidth,
  }) {
    final mode = widget.storage.windowsCatalogViewMode;
    if (mode == 'list') {
      return Column(
        key: const ValueKey('windows-catalog-view-list'),
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          for (final video in videos)
            Padding(
              padding: const EdgeInsets.only(bottom: 10),
              child: _windowsVideoListRow(video, site),
            ),
        ],
      );
    }
    if (mode == 'landscape') {
      final targetWidth = switch (widget.storage.gridDensity) {
        'comfortable' => 310.0,
        'compact' => 220.0,
        _ => 260.0,
      };
      final columns = (maxWidth / targetWidth).floor().clamp(2, 6);
      const spacing = 18.0;
      final cardW = (maxWidth - (columns - 1) * spacing) / columns;
      return Wrap(
        key: const ValueKey('windows-catalog-view-landscape'),
        spacing: spacing,
        runSpacing: 20,
        children: [
          for (final video in videos)
            SizedBox(
              width: cardW,
              child: _windowsVideoCard(video, site, landscape: true),
            ),
        ],
      );
    }
    final targetWidth = switch (widget.storage.gridDensity) {
      'comfortable' => 206.0,
      'compact' => 140.0,
      _ => 170.0,
    };
    final columns = (maxWidth / targetWidth).floor().clamp(3, 12);
    const spacing = 16.0;
    final cardW = (maxWidth - (columns - 1) * spacing) / columns;
    return Wrap(
      key: const ValueKey('windows-catalog-view-poster'),
      spacing: spacing,
      runSpacing: 22,
      children: [
        for (final video in videos)
          SizedBox(
            width: cardW,
            child: _windowsVideoCard(video, site),
          ),
      ],
    );
  }

  Widget _windowsVideoListRow(CmsVideo video, CmsSite site) {
    final t = WinFluentTokens.of(context);
    final meta = <String>[
      if (video.year.trim().isNotEmpty) video.year.trim(),
      if (video.area.trim().isNotEmpty) video.area.trim(),
      if (video.tag.trim().isNotEmpty) video.tag.trim(),
      if (video.remarks.trim().isNotEmpty) video.remarks.trim(),
    ].join(' · ');
    final desc = video.description
        .replaceAll(RegExp(r'<[^>]+>'), '')
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => _openVideoDetail(site, video),
        borderRadius: BorderRadius.circular(14),
        child: Container(
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: t.cardSurface,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: t.strokeSubtle),
          ),
          child: Row(
            children: [
              ClipRRect(
                borderRadius: BorderRadius.circular(9),
                child: SizedBox(
                  width: 66,
                  height: 94,
                  child: PosterImage(
                    url: video.poster,
                    title: _privateSessionUnlocked ? '' : video.title,
                    year: _privateSessionUnlocked ? '' : video.year,
                    isPrivate: _privateSessionUnlocked,
                    fit: BoxFit.cover,
                    placeholder: ColoredBox(
                      color: t.stageCanvas,
                      child: Center(
                        child: Icon(
                          CupertinoIcons.film,
                          size: 18,
                          color: t.inkSecondary.withValues(alpha: 0.45),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      video.title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: t.inkPrimary,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    if (meta.isNotEmpty) ...[
                      const SizedBox(height: 4),
                      Text(
                        meta,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: t.accent,
                          fontSize: 12,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ],
                    if (desc.isNotEmpty) ...[
                      const SizedBox(height: 5),
                      Text(
                        desc,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: t.inkSecondary,
                          fontSize: 12.5,
                          height: 1.45,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              const SizedBox(width: 12),
              Icon(
                CupertinoIcons.chevron_right,
                size: 16,
                color: t.inkSecondary,
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _windowsVideoCard(CmsVideo video, CmsSite site,
          {bool landscape = false}) =>
      _WinFluentPosterCard(
        video: video,
        site: site,
        landscape: landscape,
        isPrivate: _privateSessionUnlocked,
        subtitleMode: widget.storage.cardSubtitleMode,
        onHoverPrefetch: () {
          if (Platform.environment.containsKey('FLUTTER_TEST')) return;
          unawaited(widget.client.prefetchDetail(site, video));
          if (!_privateSessionUnlocked) {
            unawaited(
              HeroArtworkCoordinator.instance.resolve(
                title: video.title,
                year: video.year,
                preferTv: HeroArtworkCoordinator.inferPreferTv(
                  title: video.title,
                  remarks: video.remarks,
                  tag: video.tag,
                ),
                isPrivate: false,
              ),
            );
          }
        },
        onTap: () => _openVideoDetail(site, video),
      );

  Widget _windowsHistoryCard(
    WatchHistoryEntry entry, {
    String? resolvedPosterOverride,
  }) {
    final resolvedPoster =
        resolvedPosterOverride ?? _resolveHistoryPoster(entry);
    final isDark = winDark(context);
    final fraction = entry.complete
        ? 1.0
        : entry.progressFraction.clamp(0.0, 1.0);
    final showProgress = entry.duration > 0 && fraction > 0.01;
    final episodeTag = entry.episode.trim().isEmpty
        ? '第 ${entry.index + 1} 集'
        : widget.storage.windowsLibrary?.episodeCaption(entry.episode.trim()) ??
            WindowsEpisodes.caption(entry.episode.trim());
    final subtitle = entry.complete
        ? '$episodeTag · 已看完'
        : entry.position > 0 ? '$episodeTag · 看到 ${iosHistoryFormatClock(entry.position)}' : episodeTag;

    Future<void> openContextMenu(TapDownDetails details) async {
      final overlay =
          Overlay.of(context).context.findRenderObject() as RenderBox?;
      if (overlay == null) return;
      final selected = await showMenu<String>(
        context: context,
        position: RelativeRect.fromRect(
          details.globalPosition & const Size(1, 1),
          Offset.zero & overlay.size,
        ),
        items: const <PopupMenuEntry<String>>[
          PopupMenuItem<String>(
            value: 'resume',
            child: Row(
              children: [
                Icon(CupertinoIcons.play_fill, size: 15),
                SizedBox(width: 8),
                Text('继续播放'),
              ],
            ),
          ),
          PopupMenuItem<String>(
            value: 'delete',
            child: Row(
              children: [
                Icon(CupertinoIcons.trash, size: 15),
                SizedBox(width: 8),
                Text('删除记录'),
              ],
            ),
          ),
        ],
      );
      if (!mounted) return;
      if (selected == 'resume') {
        _openSyncedMediaEntry(
          history: entry,
          siteKey: entry.site,
          videoId: entry.id,
          title: entry.title,
          poster: resolvedPoster,
        );
      } else if (selected == 'delete') {
        await _deleteWindowsHistoryEntryWithUndo(entry);
      }
    }

    return GestureDetector(
      onSecondaryTapDown: openContextMenu,
      child: InkWell(
        onTap: () => _openSyncedMediaEntry(
          history: entry,
          siteKey: entry.site,
          videoId: entry.id,
          title: entry.title,
          poster: resolvedPoster,
        ),
        borderRadius: BorderRadius.circular(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            AspectRatio(
              key: ValueKey('win-hist-poster-aspect-${entry.site}-${entry.id}'),
              aspectRatio: 2 / 3,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(16),
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    PosterImage(
                      url: resolvedPoster,
                      title: entry.title,
                      placeholder: ColoredBox(
                        color: isDark
                            ? Colors.white.withValues(alpha: .08)
                            : const Color(0xFFE5E9F0),
                        child: Center(
                          child: Icon(
                            CupertinoIcons.film,
                            size: 28,
                            color: winMuted(context).withValues(alpha: .45),
                          ),
                        ),
                      ),
                    ),
                    // Subtle top-right quick delete action
                    Positioned(
                      top: 8,
                      right: 8,
                      child: Tooltip(
                        message: '删除这条观看记录',
                        child: Material(
                          color: Colors.black.withValues(alpha: 0.46),
                          shape: const CircleBorder(),
                          clipBehavior: Clip.antiAlias,
                          child: InkWell(
                            key: ValueKey(
                              'win-hist-delete-${entry.site}-${entry.id}',
                            ),
                            onTap: () =>
                                _deleteWindowsHistoryEntryWithUndo(entry),
                            child: const Padding(
                              padding: EdgeInsets.all(6),
                              child: Icon(
                                CupertinoIcons.xmark,
                                size: 12,
                                color: Colors.white,
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                    // Bottom cinema gradient scrim with episode tag, play icon & progress bar
                    Positioned(
                      left: 0,
                      right: 0,
                      bottom: 0,
                      child: DecoratedBox(
                        decoration: const BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.topCenter,
                            end: Alignment.bottomCenter,
                            colors: <Color>[
                              Color(0x00000000),
                              Color(0x990A0E15),
                              Color(0xDE0A0E15),
                            ],
                          ),
                        ),
                        child: Padding(
                          padding: const EdgeInsets.fromLTRB(10, 26, 10, 10),
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Row(
                                children: [
                                  Expanded(
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 7,
                                        vertical: 3,
                                      ),
                                      decoration: BoxDecoration(
                                        color: Colors.black
                                            .withValues(alpha: 0.42),
                                        borderRadius: BorderRadius.circular(8),
                                      ),
                                      child: Text(
                                        entry.complete
                                            ? '$episodeTag · 已看完'
                                            : episodeTag,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: const TextStyle(
                                          color: Colors.white,
                                          fontSize: 10.8,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                  ),
                                  const SizedBox(width: 6),
                                  const CircleAvatar(
                                    radius: 13,
                                    backgroundColor: Color(0xE6EDF3FA),
                                    child: Icon(
                                      CupertinoIcons.play_fill,
                                      size: 11,
                                      color: Color(0xFF1D3550),
                                    ),
                                  ),
                                ],
                              ),
                              if (showProgress) ...[
                                const SizedBox(height: 8),
                                ClipRRect(
                                  borderRadius: BorderRadius.circular(3),
                                  child: LinearProgressIndicator(
                                    value: fraction,
                                    minHeight: 3.2,
                                    color: const Color(0xFF6FA8FF),
                                    backgroundColor:
                                        Colors.white.withValues(alpha: 0.24),
                                  ),
                                ),
                              ],
                            ],
                          ),
                        ),
                      ),
                    ),
                    // Crisp cinema poster border
                    IgnorePointer(
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(16),
                          border: Border.all(
                            color: winSurfaceBorder(context),
                          ),
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 9),
            Text(
              entry.title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: winInk(context),
                fontSize: 13.5,
                fontWeight: FontWeight.w600,
              ),
            ),
            const SizedBox(height: 3),
            Text(
              subtitle,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: winMuted(context),
                fontSize: 11.2,
              ),
            ),
          ],
        ),
      ),
    );
  }

  static const double _windowsDiscoverAutoLoadThreshold = 420.0;

  bool get _canWindowsDiscoverAutoLoadMore =>
      _windowsPage == 'discover' &&
      _activeSite != null &&
      !_homeLoading &&
      !_loadingMore &&
      !_autoPagingScheduled &&
      _homeError == null &&
      _loadMoreError == null &&
      _currentPage < _pageCount;

  void _scheduleWindowsDiscoverAutoLoadMore() {
    if (!_canWindowsDiscoverAutoLoadMore) return;
    final expectedSiteKey = _activeSite?.key;
    final expectedHomeEpoch = _homeEpoch;
    final expectedCategoryEpoch = _categoryEpoch;
    final nextPage = _currentPage + 1;
    _autoPagingScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _autoPagingScheduled = false;
      if (!mounted ||
          !_canWindowsDiscoverAutoLoadMore ||
          _activeSite?.key != expectedSiteKey ||
          _homeEpoch != expectedHomeEpoch ||
          _categoryEpoch != expectedCategoryEpoch ||
          _currentPage + 1 != nextPage) {
        return;
      }
      unawaited(_reloadFilteredListing(page: nextPage));
    });
    WidgetsBinding.instance.ensureVisualUpdate();
  }

  bool _handleWindowsDiscoverScrollNotification(
    ScrollNotification notification,
  ) {
    if (notification.depth != 0 ||
        notification.metrics.axis != Axis.vertical) {
      return false;
    }
    final scrollingDown = switch (notification) {
      ScrollUpdateNotification(:final scrollDelta) => (scrollDelta ?? 0) > 0,
      OverscrollNotification(:final overscroll) => overscroll > 0,
      _ => false,
    };
    if (scrollingDown &&
        notification.metrics.extentAfter < _windowsDiscoverAutoLoadThreshold) {
      _scheduleWindowsDiscoverAutoLoadMore();
    }
    return false;
  }

  void _handleWindowsDiscoverPointerSignal(PointerSignalEvent event) {
    if (event is! PointerScrollEvent || event.scrollDelta.dy <= 0) return;
    if (!_windowsDiscoverScrollController.hasClients ||
        _windowsDiscoverScrollController.positions.length != 1) {
      return;
    }
    final pos = _windowsDiscoverScrollController.position;
    if (pos.extentAfter <= _windowsDiscoverAutoLoadThreshold) {
      _scheduleWindowsDiscoverAutoLoadMore();
    }
  }

  Widget _windowsDiscover(double pad) {
    final activeFilterCount = _currentFilter.activeDimensionCount +
        (_filterSubCategoryId.isNotEmpty ? 1 : 0);
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerSignal: _handleWindowsDiscoverPointerSignal,
      child: NotificationListener<ScrollNotification>(
        onNotification: _handleWindowsDiscoverScrollNotification,
        child: CustomScrollView(
          key: const PageStorageKey('windows-discover-list'),
          controller: _windowsDiscoverScrollController,
          physics: const AlwaysScrollableScrollPhysics(),
          slivers: [
            SliverPadding(
              padding: EdgeInsets.fromLTRB(pad, 8, pad, 0),
              sliver: SliverToBoxAdapter(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    _windowsHeading('发现', actions: [
                      Tooltip(
                          message: _activeSite?.name ?? '选择片源',
                          child: WinButton(_activeSite?.name ?? '选择片源',
                              onPressed: _showSitePickerDialog,
                              icon: CupertinoIcons.chevron_down)),
                      if ((_config?.depots ?? []).isNotEmpty)
                        WinButton('切换仓库', onPressed: _showDepotPickerDialog)
                    ]),
                    Wrap(spacing: 8, runSpacing: 8, children: [
                      for (final item in [
                        ('recommend', '全部'),
                        ('movie', '电影'),
                        ('series', '剧集'),
                        ('variety', '综艺'),
                        ('anime', '动漫')
                      ])
                        WinButton(item.$2,
                            selected: _primaryTab == item.$1,
                            onPressed: () => _selectPrimaryTab(item.$1)),
                      WinButton(
                          activeFilterCount > 0
                              ? '筛选 · $activeFilterCount'
                              : '筛选',
                          selected: _filterExpanded || activeFilterCount > 0,
                          icon: CupertinoIcons.slider_horizontal_3,
                          onPressed: () => _updateWindowsState(
                              () => _filterExpanded = !_filterExpanded)),
                      WinButton('刷新',
                          icon: CupertinoIcons.refresh,
                          onPressed: _refreshCurrentHomeView),
                      _windowsCatalogViewSwitcher(scope: 'discover'),
                    ]),
                    AnimatedSize(
                      duration: const Duration(milliseconds: 200),
                      curve: Curves.easeOutCubic,
                      alignment: Alignment.topCenter,
                      child: _filterExpanded
                          ? Padding(
                              padding: const EdgeInsets.only(top: 16),
                              child: _windowsFilterPanel(),
                            )
                          : const SizedBox.shrink(),
                    ),
                    const SizedBox(height: 22),
                    if (_homeLoading)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            ClipRRect(
                              borderRadius: BorderRadius.circular(999),
                              child: LinearProgressIndicator(
                                minHeight: 2.5,
                                color: winAccent(context),
                                backgroundColor:
                                    winMuted(context).withValues(alpha: .12),
                              ),
                            ),
                            const SizedBox(height: 10),
                            Text(
                              activeFilterCount > 0
                                  ? '正在按筛选条件加载影片…'
                                  : '正在加载片库…',
                              style: TextStyle(
                                  color: winMuted(context), fontSize: 12.5),
                            ),
                          ],
                        ),
                      ),
                    if (_homeError != null) _windowsHomeError(),
                  ],
                ),
              ),
            ),
            if (_activeSite != null && _homeVideos.isNotEmpty)
              SliverPadding(
                padding: EdgeInsets.symmetric(horizontal: pad),
                sliver: SliverLayoutBuilder(builder: (_, constraints) {
                  final catMode = widget.storage.windowsCatalogViewMode;
                  if (catMode == 'list') {
                    return SliverIgnorePointer(
                      ignoring: _homeLoading,
                      sliver: SliverAnimatedOpacity(
                        duration: const Duration(milliseconds: 160),
                        opacity: _homeLoading ? 0.38 : 1.0,
                        sliver: SliverList.builder(
                          itemCount: _homeVideos.length,
                          itemBuilder: (_, idx) => Padding(
                            padding: const EdgeInsets.only(bottom: 10),
                            child: _windowsVideoListRow(
                                _homeVideos[idx], _activeSite!),
                          ),
                        ),
                      ),
                    );
                  }
                  final isLandscape = catMode == 'landscape';
                  final extent = isLandscape
                      ? switch (widget.storage.gridDensity) {
                          'compact' => 220.0,
                          'comfortable' => 320.0,
                          _ => 270.0,
                        }
                      : switch (widget.storage.gridDensity) {
                          'compact' => 150.0,
                          'comfortable' => 245.0,
                          _ => 195.0,
                        };
                  final count = isLandscape
                      ? (constraints.crossAxisExtent / extent).floor().clamp(2, 6)
                      : (constraints.crossAxisExtent / extent).floor().clamp(2, 9);
                  final gap = isLandscape ? 18.0 : 23.0;
                  final cardWidth = math.max(
                    0.0,
                    (constraints.crossAxisExtent - (count - 1) * gap) / count,
                  );
                  final rowCount = (_homeVideos.length + count - 1) ~/ count;
                  return SliverIgnorePointer(
                    ignoring: _homeLoading,
                    sliver: SliverAnimatedOpacity(
                      duration: const Duration(milliseconds: 160),
                      opacity: _homeLoading ? 0.38 : 1.0,
                      sliver: SliverList.builder(
                        itemCount: rowCount,
                        itemBuilder: (_, rowIndex) {
                          final start = rowIndex * count;
                          final end =
                              math.min(start + count, _homeVideos.length);
                          return Padding(
                            padding: EdgeInsets.only(
                                bottom: rowIndex < rowCount - 1 ? 24 : 0),
                            child: Row(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                for (var i = start; i < end; i++) ...[
                                  if (i > start) SizedBox(width: gap),
                                  SizedBox(
                                    width: cardWidth,
                                    child: _windowsVideoCard(
                                      _homeVideos[i],
                                      _activeSite!,
                                      landscape: isLandscape,
                                    ),
                                  ),
                                ],
                              ],
                            ),
                          );
                        },
                      ),
                    ),
                  );
                }),
              ),
            SliverPadding(
              padding: EdgeInsets.fromLTRB(pad, 0, pad, 30),
              sliver: SliverToBoxAdapter(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    if (!_homeLoading &&
                        _homeError == null &&
                        _homeVideos.isEmpty &&
                        _config != null)
                      _windowsEmpty(
                          '没有符合筛选条件的影片', '试试调整地区/年份组合，或切换其他分类片源。',
                          button: '清除筛选', action: () {
                        _updateWindowsState(() {
                          _primaryTab = 'recommend';
                          _filterSubCategoryId = '';
                          _filterGenreLabel = '';
                          _filterArea = '';
                          _filterYear = '';
                        });
                        _reloadFilteredListing(page: 1);
                      }),
                    if (_loadingMore)
                      Padding(
                        key: const ValueKey('windows-discover-loading-more'),
                        padding: const EdgeInsets.only(top: 24),
                        child: Center(
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              SizedBox(
                                width: 16,
                                height: 16,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                  color: winAccent(context),
                                ),
                              ),
                              const SizedBox(width: 10),
                              Text(
                                '正在加载更多…',
                                style: TextStyle(
                                  color: winMuted(context),
                                  fontSize: 13,
                                ),
                              ),
                            ],
                          ),
                        ),
                      )
                    else if (_loadMoreError != null &&
                        _currentPage < _pageCount)
                      Padding(
                        key: const ValueKey('windows-discover-load-more-error'),
                        padding: const EdgeInsets.only(top: 20),
                        child: Center(
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(
                                _loadMoreError!,
                                textAlign: TextAlign.center,
                                style: TextStyle(
                                  color: winMuted(context),
                                  fontSize: 12.5,
                                ),
                              ),
                              const SizedBox(height: 10),
                              WinButton(
                                '重试加载更多',
                                icon: CupertinoIcons.refresh,
                                onPressed: () => _reloadFilteredListing(
                                  page: _currentPage + 1,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                    if (_config == null) _windowsWelcome(),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _windowsFilterPanel() {
    final subCats = CmsParser.subCategoriesForPrimaryTab(
      _categories,
      _primaryTab,
    );
    final selectedSubCatName = subCats
        .where((c) => c.id == _filterSubCategoryId)
        .map((c) => c.name.trim())
        .firstOrNull;
    final activeLabels = <String>[
      if (selectedSubCatName != null && selectedSubCatName.isNotEmpty)
        selectedSubCatName,
      if (_filterGenreLabel.isNotEmpty) _filterGenreLabel,
      if (_filterArea.isNotEmpty) _filterArea,
      if (_filterYear.isNotEmpty) _filterYear,
    ];
    final hasAnyFilter = activeLabels.isNotEmpty;
    final accent = winAccent(context);
    final isDark = winDark(context);

    return WinPanel(
      key: const ValueKey('windows-filter-panel'),
      padding: const EdgeInsets.fromLTRB(20, 16, 20, 18),
      radius: 18,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                CupertinoIcons.slider_horizontal_3,
                color: accent,
                size: 15,
              ),
              const SizedBox(width: 8),
              Text(
                '片库筛选',
                style: TextStyle(
                  color: winInk(context),
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
              Expanded(
                child: activeLabels.isEmpty
                    ? const SizedBox.shrink()
                    : Padding(
                        padding: const EdgeInsets.only(left: 12, right: 12),
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: Container(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 10,
                              vertical: 3.5,
                            ),
                            decoration: BoxDecoration(
                              color: accent.withValues(
                                alpha: isDark ? 0.16 : 0.10,
                              ),
                              borderRadius: BorderRadius.circular(999),
                              border: Border.all(
                                color: accent.withValues(
                                  alpha: isDark ? 0.36 : 0.25,
                                ),
                              ),
                            ),
                            child: Text(
                              activeLabels.join(' · '),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                color: accent,
                                fontSize: 11.5,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                        ),
                      ),
              ),
              if (hasAnyFilter) ...[
                TextButton(
                  key: const ValueKey('windows-filter-reset'),
                  onPressed: () {
                    _updateWindowsState(() {
                      _filterSubCategoryId = '';
                      _filterGenreLabel = '';
                      _filterArea = '';
                      _filterYear = '';
                    });
                    _reloadFilteredListing(page: 1);
                  },
                  style: TextButton.styleFrom(
                    foregroundColor: accent,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 6,
                    ),
                    minimumSize: const Size(0, 28),
                    shape: const StadiumBorder(),
                  ),
                  child: const Text(
                    '重置筛选',
                    style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
                  ),
                ),
                const SizedBox(width: 4),
              ],
              TextButton.icon(
                onPressed: () => _updateWindowsState(() {
                  _filterExpanded = false;
                }),
                style: TextButton.styleFrom(
                  foregroundColor: winMuted(context),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 6,
                  ),
                  minimumSize: const Size(0, 28),
                  shape: const StadiumBorder(),
                ),
                icon: const Icon(CupertinoIcons.chevron_up, size: 12.5),
                label: const Text('收起', style: TextStyle(fontSize: 12)),
              ),
            ],
          ),
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 12),
            child: Divider(
              height: 1,
              color: winSurfaceBorder(context),
            ),
          ),
          if (subCats.isNotEmpty) ...[
            _windowsFilterDimensionRow(
              key: const ValueKey('windows-filter-row-category'),
              label: '分类',
              chips: [
                _windowsFilterChip(
                  label: '全部',
                  selected: _filterSubCategoryId.isEmpty,
                  onTap: () {
                    _updateWindowsState(() => _filterSubCategoryId = '');
                    _reloadFilteredListing(page: 1);
                  },
                ),
                for (final cat in subCats)
                  _windowsFilterChip(
                    label: cat.name,
                    selected: _filterSubCategoryId == cat.id,
                    onTap: () {
                      _updateWindowsState(() => _filterSubCategoryId = cat.id);
                      _reloadFilteredListing(page: 1);
                    },
                  ),
              ],
            ),
            const SizedBox(height: 12),
          ],
          _windowsFilterDimensionRow(
            key: const ValueKey('windows-filter-row-genre'),
            label: '类型',
            chips: [
              _windowsFilterChip(
                label: '全部',
                selected: _filterGenreLabel.isEmpty,
                onTap: () {
                  _updateWindowsState(() => _filterGenreLabel = '');
                  _reloadFilteredListing(page: 1);
                },
              ),
              for (final genre in CmsParser.fallbackGenreTags)
                _windowsFilterChip(
                  label: genre,
                  selected: _filterGenreLabel == genre,
                  onTap: () {
                    _updateWindowsState(() => _filterGenreLabel = genre);
                    _reloadFilteredListing(page: 1);
                  },
                ),
            ],
          ),
          const SizedBox(height: 12),
          _windowsFilterDimensionRow(
            key: const ValueKey('windows-filter-row-area'),
            label: '地区',
            chips: [
              for (final area in CmsParser.filterAreas)
                _windowsFilterChip(
                  label: area,
                  selected: (_filterArea.isEmpty && area == '全部') ||
                      _filterArea == area,
                  onTap: () {
                    _updateWindowsState(
                      () => _filterArea = area == '全部' ? '' : area,
                    );
                    _reloadFilteredListing(page: 1);
                  },
                ),
            ],
          ),
          const SizedBox(height: 12),
          _windowsFilterDimensionRow(
            key: const ValueKey('windows-filter-row-year'),
            label: '年份',
            chips: [
              for (final yr in CmsParser.filterYears)
                _windowsFilterChip(
                  label: yr,
                  selected: (_filterYear.isEmpty && yr == '全部') ||
                      _filterYear == yr,
                  onTap: () {
                    _updateWindowsState(
                      () => _filterYear = yr == '全部' ? '' : yr,
                    );
                    _reloadFilteredListing(page: 1);
                  },
                ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _windowsFilterDimensionRow({
    Key? key,
    required String label,
    required List<Widget> chips,
  }) {
    return Row(
      key: key,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SizedBox(
          width: 52,
          height: 30,
          child: Align(
            alignment: Alignment.centerLeft,
            child: Text(
              label,
              style: TextStyle(
                color: winMuted(context),
                fontSize: 12.5,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ),
        Expanded(
          child: Wrap(
            alignment: WrapAlignment.start,
            spacing: 8,
            runSpacing: 8,
            children: chips,
          ),
        ),
      ],
    );
  }

  Widget _windowsFilterChip({
    required String label,
    required bool selected,
    required VoidCallback onTap,
  }) {
    final isDark = winDark(context);
    final accent = winAccent(context);
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        hoverColor: selected
            ? accent.withValues(alpha: 0.92)
            : (isDark
                ? Colors.white.withValues(alpha: 0.09)
                : const Color(0x140F172A)),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 140),
          constraints: const BoxConstraints(minHeight: 30),
          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 5.5),
          decoration: BoxDecoration(
            color: selected
                ? accent
                : (isDark
                    ? Colors.white.withValues(alpha: 0.05)
                    : const Color(0x0A0F172A)),
            borderRadius: BorderRadius.circular(999),
            border: Border.all(
              color: selected ? accent : winSurfaceBorder(context),
              width: 0.9,
            ),
          ),
          child: Text(
            label,
            style: TextStyle(
              color: selected ? Colors.white : winInk(context),
              fontSize: 12.5,
              fontWeight: selected ? FontWeight.w600 : FontWeight.w400,
              height: 1.2,
            ),
          ),
        ),
      ),
    );
  }

  Widget _windowsLibrary(double pad) {
    final cloud=widget.storage.windowsLibrary;
    final segment = _librarySegment==3 && (cloud==null||_privateSessionUnlocked)?1:
        _privateSessionUnlocked && _librarySegment == 2 ? 0 : _librarySegment;
    final history =
        _privateSessionUnlocked ? <WatchHistoryEntry>[] : _cachedWatchHistory;
    final favorites = segment == 0
        ? widget.storage.getFavorites(forPrivate: _privateSessionUnlocked)
        : const <FavoriteEntry>[];
    Map<String, String>? historyPosterById;
    Map<String, String>? historyPosterByTitle;
    if (segment == 1 && history.any((e) => e.poster.trim().isEmpty)) {
      historyPosterById = <String, String>{};
      historyPosterByTitle = <String, String>{};
      for (final f in widget.storage.getFavorites()) {
        final p = f.poster.trim();
        if (p.isEmpty) continue;
        historyPosterById.putIfAbsent(f.id, () => p);
        historyPosterByTitle.putIfAbsent(f.title, () => p);
      }
      for (final v in _homeVideos) {
        final p = v.poster.trim();
        if (p.isEmpty) continue;
        historyPosterById[v.id] = p;
        historyPosterByTitle[v.title] = p;
      }
    }
    final pivotItems = <({String id, String label, IconData? icon, int? badge})>[
      (id: '1', label: '继续观看', icon: CupertinoIcons.clock, badge: null),
      (id: '0', label: '收藏', icon: CupertinoIcons.heart, badge: null),
      if(cloud!=null&&!_privateSessionUnlocked)
        (id:'3',label:'追剧与同步',icon:CupertinoIcons.calendar,badge:cloud.conflicts.isEmpty?null:cloud.conflicts.length),
      if (!_privateSessionUnlocked)
        (
          id: '2',
          label: '下载',
          icon: CupertinoIcons.arrow_down_circle,
          badge: DownloadService.instance.activeCount,
        ),
      (
        id: '4',
        label: '片源体检',
        icon: CupertinoIcons.waveform_path_ecg,
        badge: null,
      ),
    ];
    return Padding(
        padding: EdgeInsets.fromLTRB(pad, 14, pad, 20),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _windowsHeading('我的', actions: [
            if (!_privateSessionUnlocked && WindowsDriveDirectory.available(widget.storage))
              WinButton('云盘', icon: CupertinoIcons.cloud_fill,
                onPressed: () => showDialog<void>(
                  context: context,
                  builder: (_) => WindowsDriveBrowser(storage: widget.storage,
                    client: widget.client, open: (site, video) => _openVideoDetail(site, video)),
                )),
            if (!_privateSessionUnlocked &&
                AiLabPasscodeStore.instance.isUnlocked)
              WinButton('AI 为你挑片',
                  key: const ValueKey('windows-ai-picks-btn'),
                  icon: CupertinoIcons.sparkles,
                  onPressed: _openWindowsAiPicksDialog),
            if (!_privateSessionUnlocked && cloud!=null && segment==1)
              WinButton('记录与同步',icon:CupertinoIcons.cloud,onPressed:()=>_updateWindowsState(()=>_librarySegment=3)),
            if (!_privateSessionUnlocked && cloud==null)
              WinButton('多端同步',
                  icon: CupertinoIcons.cloud, onPressed: _openCloudSyncCenter),
            if (segment == 1 && history.isNotEmpty)
              WinButton('管理记录', onPressed: _showWatchHistorySheet),
            if (segment == 2 && DownloadService.instance.canOpenFolder) ...[
              WinButton(
                '下载位置',
                key: const ValueKey('windows-downloads-change-dir'),
                icon: CupertinoIcons.folder,
                onPressed: () async {
                  final picked = await WindowsStoragePathsHelper.pickDirectory(
                    dialogTitle: '选择离线下载保存位置',
                    initialDirectory:
                        await DownloadService.instance.resolveCurrentRootPath(),
                  );
                  if (picked == null || picked.trim().isEmpty) return;
                  try {
                    await WindowsStoragePathsHelper.applyCustomDownloadDir(
                      widget.storage,
                      picked,
                    );
                    if (mounted) {
                      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                        SnackBar(content: Text('离线下载位置已更新：$picked')),
                      );
                      _updateWindowsState(() {});
                    }
                  } catch (e) {
                    if (mounted) {
                      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                        SnackBar(content: Text(CmsClient.cleanErrorMessage(e))),
                      );
                    }
                  }
                },
              ),
              WinButton('打开文件夹',
                  onPressed: DownloadService.instance.openFolder),
            ],
          ]),
          WinFluentPivotBar(
            items: pivotItems,
            selectedId: '$segment',
            onSelect: (id) =>
                _updateWindowsState(() => _librarySegment = int.parse(id)),
          ),
          const SizedBox(height: 18),
          Expanded(
              child: segment==3 ? WindowsRecords(key:ValueKey(cloud),storage:widget.storage,onSearch:(title){
                _searchController.text=title;
                _windowsNavigate('search');
                _runGlobalSearch(title);
              }) : segment == 2
                  ? _windowsDownloads()
                  : segment == 4
                      ? SingleChildScrollView(
                          child: WindowsSourceHealthPanel(
                            sitesProvider: _windowsAuditableSites,
                            storage: widget.storage,
                            isPrivate: _privateSessionUnlocked,
                            onSitesMutated: () {
                              if (mounted) _reloadSavedConfig();
                            },
                          ),
                        )
                      : LayoutBuilder(builder: (ctx, box) {
                      final isHistory = segment == 1;
                      final itemCount =
                          isHistory ? history.length : favorites.length;
                      if (itemCount == 0) {
                        return _windowsEmpty(
                            isHistory ? '还没有观看记录' : '收藏喜欢的影片',
                            isHistory ? '打开一部影片，开始观看后可从这里继续播放。'
                                : '在影片详情页或播放窗口顶部点击爱心，即可加入收藏。',
                            action: () => _windowsNavigate('discover'),
                            button: '去发现');
                      }
                      final textScale = MediaQuery.textScalerOf(ctx)
                          .scale(1.0)
                          .clamp(1.0, 1.6);
                      final int count;
                      final double crossSpacing;
                      final double mainSpacing;
                      final double mediaHeight;
                      final double mainAxisExtent;
                      if (isHistory) {
                        // 2:3 vertical cinema poster wall for Continue Watching
                        count = (box.maxWidth / 215).floor().clamp(3, 6);
                        crossSpacing = 18.0;
                        mainSpacing = 22.0;
                        final tileWidth =
                            (box.maxWidth - (count - 1) * crossSpacing) / count;
                        mediaHeight = tileWidth * 1.5;
                        mainAxisExtent = mediaHeight + 58.0 * textScale;
                      } else {
                        count = (box.maxWidth / 330).floor().clamp(2, 5);
                        crossSpacing = 24.0;
                        mainSpacing = 25.0;
                        final tileWidth =
                            (box.maxWidth - (count - 1) * crossSpacing) / count;
                        mediaHeight = tileWidth * 9 / 16;
                        mainAxisExtent = mediaHeight + 86.0 * textScale;
                      }
                      return GridView.builder(
                        key: PageStorageKey<String>(
                          isHistory
                              ? 'windows-library-history'
                              : 'windows-library-favorites',
                        ),
                        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                          crossAxisCount: count,
                          crossAxisSpacing: crossSpacing,
                          mainAxisSpacing: mainSpacing,
                          mainAxisExtent: mainAxisExtent,
                        ),
                        itemCount: itemCount,
                        itemBuilder: (itemCtx, index) {
                          if (isHistory) {
                            final item = history[index];
                            final directPoster = item.poster.trim();
                            final resolvedPoster = directPoster.isNotEmpty
                                ? directPoster
                                : (historyPosterById?[item.id] ??
                                    historyPosterByTitle?[item.title] ??
                                    '');
                            return KeyedSubtree(
                              key: widget.storage.windowsLibrary == null
                                  ? ValueKey('win-hist-${item.site}-${item.id}')
                                  : ValueKey((item.key, widget.storage.windowsLibrary!.cardMedia(item))),
                              child: _windowsHistoryCard(
                                item,
                                resolvedPosterOverride: resolvedPoster,
                              ),
                            );
                          }
                          final f = favorites[index];
                          return KeyedSubtree(
                            key: widget.storage.windowsLibrary == null
                                ? ValueKey('win-fav-${f.site}-${f.id}')
                                : ValueKey((f.key, widget.storage.windowsLibrary!.cardMedia(f))),
                            child: _windowsFavoriteCard(f),
                          );
                        },
                      );
                    })),
        ]));
  }

  Widget _windowsFavoriteCard(FavoriteEntry f) => InkWell(
        borderRadius: BorderRadius.circular(20),
        onTap: () => _openSyncedMediaEntry(
            windowsMedia: widget.storage.windowsLibrary?.cardMedia(f),
            siteKey: f.site,
            videoId: f.id,
            title: f.title,
            poster: f.poster),
        child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              AspectRatio(
                  aspectRatio: 16 / 9,
                  child: ClipRRect(
                      borderRadius: BorderRadius.circular(20),
                      child: PosterImage(
                          url: f.poster,
                          title: _privateSessionUnlocked ? '' : f.title,
                          placeholder: const SizedBox.shrink()))),
              const SizedBox(height: 13),
              Text(f.title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      color: winInk(context), fontWeight: FontWeight.w600)),
              Align(
                  alignment: Alignment.centerRight,
                  child: IconButton(
                      tooltip: '取消收藏',
                      visualDensity: VisualDensity.compact,
                      constraints: const BoxConstraints(
                        minWidth: 36,
                        minHeight: 36,
                      ),
                      padding: const EdgeInsets.all(6),
                      icon: Icon(CupertinoIcons.heart_fill,
                          color: winMuted(context), size: 17),
                      onPressed: () async {
                        final site = CmsSite(
                            key: f.site, name: '', type: 0, api: '',
                            isPrivate: _privateSessionUnlocked);
                        final video = CmsVideo(
                            id: f.id, title: f.title, poster: f.poster);
                        final library = widget.storage.windowsLibrary;
                        final epoch = widget.storage.windowsAccountChanged.value;
                        try {
                          if (library != null && library.owns(f.site)) {
                            await library.toggle(site, video,
                                media: library.cardMedia(f), removeOnly: true);
                          } else {
                            await widget.storage.removeWindowsFavorite(site, video);
                          }
                        } catch (_) {
                          if (mounted && epoch == widget.storage.windowsAccountChanged.value) {
                            ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                                const SnackBar(content: Text('取消收藏失败，请刷新后重试')));
                          }
                        }
                        if (mounted && epoch == widget.storage.windowsAccountChanged.value) {
                          _updateWindowsState(() {});
                        }
                      }))
            ]),
      );

  Widget _windowsDownloads() => AnimatedBuilder(
      animation: DownloadService.instance,
      builder: (context, _) {
        final service = DownloadService.instance;
        if (service.isInitializing) {
          return Center(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const CupertinoActivityIndicator(radius: 12),
                const SizedBox(height: 12),
                Text(
                  '正在恢复下载队列…',
                  style: TextStyle(color: winMuted(context)),
                ),
              ],
            ),
          );
        }
        if (!service.isReady) {
          return _windowsEmpty('下载暂时不可用', '无法打开下载目录，请检查磁盘权限后重新启动应用。');
        }
        final tasks = service.tasks;
        if (tasks.isEmpty) {
          return _windowsEmpty('还没有下载任务', '在影片详情中选择下载，完成后就可以离线观看。');
        }
        final active = service.activeCount;
        final hasPaused =
            tasks.any((t) => t.status == DownloadStatus.paused);
        return Column(children: [
          if (active > 0 || hasPaused)
            Row(children: [
              Expanded(
                  child: Text(active > 0 ? '$active 个任务进行中' : '下载已暂停',
                      style: TextStyle(color: winMuted(context)))),
              WinButton(active > 0 ? '全部暂停' : '全部继续',
                  onPressed: active > 0 ? service.pauseAll : service.resumeAll),
            ]),
          Expanded(
              child: ListView.separated(
                  key: const PageStorageKey<String>('windows-library-downloads'),
                  itemCount: tasks.length,
                  separatorBuilder: (_, __) => Divider(
                      color: winMuted(context).withValues(alpha: .13),
                      height: 32),
                  itemBuilder: (context, i) {
                    final t = tasks[i];
                    final done = t.status == DownloadStatus.completed;
                    final resume = t.status == DownloadStatus.paused ||
                        t.status == DownloadStatus.failed;
                    return KeyedSubtree(
                      key: ValueKey('win-dl-${t.id}'),
                      child: Row(children: [
                        ClipRRect(
                            borderRadius: BorderRadius.circular(15),
                            child: SizedBox(
                                width: 140,
                                height: 85,
                                child: PosterImage(
                                    url: t.poster,
                                    title: t.title,
                                    placeholder: const SizedBox.shrink()))),
                        const SizedBox(width: 24),
                        Expanded(
                            child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                              Text(t.title,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                      color: winInk(context),
                                      fontSize: 17,
                                      fontWeight: FontWeight.w600)),
                              const SizedBox(height: 7),
                              Text(
                                  '${t.episodeName} · ${DownloadService.statusLabel(t)}',
                                  style: TextStyle(
                                      color: winMuted(context), fontSize: 12)),
                              const SizedBox(height: 16),
                              LinearProgressIndicator(
                                  value: t.progress.clamp(0, 1), minHeight: 3)
                            ])),
                        const SizedBox(width: 20),
                        WinButton(
                            done
                                ? '播放'
                                : resume
                                    ? '继续'
                                    : '暂停',
                            onPressed: done
                                ? () => _playDownloaded(t)
                                : resume
                                    ? () => service.resume(t.id)
                                    : () => service.pause(t.id)),
                        IconButton(
                            tooltip: '删除下载',
                            onPressed: () => _confirmDeleteDownload(t),
                            icon: Icon(CupertinoIcons.trash,
                                size: 18, color: winMuted(context)))
                      ]),
                    );
                  })),
          if (service.rootPath.isNotEmpty)
            Text('保存位置：${service.rootPath}',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(color: winMuted(context))),
        ]);
      });

  void _windowsPlayChannel(LiveChannel channel, [int line = 0]) {
    if (channel.urls.isEmpty) return;
    _updateWindowsState(() {
      _windowsLiveChannel = channel;
      _windowsLiveLine = line;
      _windowsLiveRevision++;
    });
  }

  String _windowsGuideEndpoint(LiveSource source, CmsEpisode stream) {
    final meta = stream.windowsGuide;
    final id = meta['source'] ?? source.subscriptionId;
    final configured = widget.storage.windowsCatalog?.liveInfo[id]?['epg'];
    return configured is String && configured.trim().isNotEmpty
        ? configured.trim()
        : meta['epg'] ?? '';
  }

  Future<void> _windowsPrograms(LiveSource source, LiveChannel channel) async {
    final profile = widget.storage.windowsCatalog;
    final line = _windowsLiveLine.clamp(0, channel.episodes.length - 1);
    final stream = channel.episodes[line];
    final template = _windowsGuideEndpoint(source, stream);
    final name = stream.windowsGuide['tvg-name'] ?? channel.name;
    final epoch = _liveEpoch, revision = _windowsLiveRevision;
    bool current() =>
        mounted &&
        epoch == _liveEpoch &&
        revision == _windowsLiveRevision &&
        profile == widget.storage.windowsCatalog &&
        (profile == null || profile.ownsLive(source)) &&
        channel == _windowsLiveChannel &&
        line == _windowsLiveLine;
    if (template.isEmpty || profile == null) return;
    var request = 0;
    final selected = await showDialog<WindowsProgram>(
        context: context,
        builder: (ctx) => WindowsPrograms(
            name: channel.name,
            stream: stream,
            load: (day, refresh) async {
              final call = ++request;
              if (!current()) throw const FormatException();
              final endpoint = WindowsLive.endpoint(template, name, day);
              final key = jsonEncode([
                source.subscriptionId,
                endpoint,
                name,
                day.toIso8601String()
              ]);
              if (refresh ||
                  _windowsGuideId != key ||
                  _windowsGuideAt == null ||
                  DateTime.now().difference(_windowsGuideAt!).inMinutes >= 30) {
                final guide = await widget.client
                    .windowsProgramGuide(endpoint, name, day);
                if (!current() || call != request || !ctx.mounted)
                  throw const FormatException();
                _windowsGuide = guide;
                _windowsGuideId = key;
                _windowsGuideAt = DateTime.now();
              }
              final book = _windowsGuide!;
              return book[WindowsLive.channelKey(name)] ??
                  book[WindowsLive.channelKey(channel.name)] ??
                  book[WindowsLive.channelKey(
                      stream.windowsGuide['tvg-id'] ?? '')] ??
                  const [];
            }));
    if (selected == null || !current()) return;
    final replay = WindowsLive.replay(stream, selected, DateTime.now());
    if (replay == null) return;
    final site = CmsSite(
        key: 'windows-replay',
        name: '回看',
        type: 1,
        api: replay.url,
        subscriptionId: source.subscriptionId);
    final video = CmsVideo(
        id: 'replay',
        title: '${channel.name} · ${selected.title}',
        lines: [
          CmsLine(name: '回看', episodes: [replay])
        ]);
    _updateWindowsState(() => _windowsLiveChannel = null);
    try {
      await WidgetsBinding.instance.endOfFrame;
      if (!mounted ||
          epoch != _liveEpoch ||
          profile != widget.storage.windowsCatalog ||
          revision != _windowsLiveRevision) return;
      await _trackSecondaryRoute<void>(() => pushPlayerRoute<void>(
          context: context,
          useFastWindowsMode: true,
          builder: (_) => PlayerScreen(
              site: site,
              video: video,
              initialLineIndex: 0,
              initialEpisodeIndex: 0,
              storage: widget.storage,
              windowsReplay: true,
              debugPlayer:
                  widget.debugPlayerFactoryForTest?.call(embedded: false),
              debugVideoSurface: widget.debugVideoSurfaceForTest)));
    } finally {
      if (mounted &&
          epoch == _liveEpoch &&
          revision == _windowsLiveRevision &&
          profile == widget.storage.windowsCatalog &&
          _windowsLiveChannel == null &&
          _windowsPage == 'live') _windowsPlayChannel(channel, line);
    }
  }
  Widget _windowsLive(double pad) {
    final sources = _visibleLives;
    final profile = widget.storage.windowsCatalog;
    if (sources.isEmpty && profile != null && profile.body == null) {
      return _windowsEmpty('直播目录尚未加载', '请在账号与设备中刷新订阅。',
          button: '账号与设备', action: _windowsAccount);
    }
    if (sources.isEmpty && profile != null)
      return _windowsEmpty('网站暂无直播', '请在账号与设备中刷新订阅。',
          button: '账号与设备', action: _windowsAccount);
    if (sources.isEmpty)
      return _windowsEmpty('添加你的直播频道', '支持独立导入 M3U / TXT 直播源，自动归类、测速并匹配台标。',
          action: () => _showStandaloneLiveImportSheet());
    final displayGroups = _displayLiveGroups;
    final query = _liveSearchQuery.trim().toLowerCase();
    final channels = <LiveChannel>[
      for (var i = 0; i < displayGroups.length; i++)
        if (query.isNotEmpty ||
            _selectedLiveGroup < 0 ||
            i == _selectedLiveGroup)
          for (final channel in displayGroups[i].channels)
            if (query.isEmpty ||
                channel.name.toLowerCase().contains(query) ||
                displayGroups[i].name.toLowerCase().contains(query))
              channel,
    ];
    final selected = _windowsLiveChannel;
    final current = sources[_selectedLiveSource.clamp(0, sources.length - 1)];
    final last = profile == null
        ? ''
        : widget.storage.windowsLastChannel(current.subscriptionId);
    final remembered = last.isEmpty
        ? null
        : channels
            .where((c) => jsonEncode([c.group, c.name]) == last)
            .firstOrNull;
    final player = ClipRRect(
        borderRadius: BorderRadius.circular(24),
        child: ColoredBox(
            color: const Color(0xFF172638),
            child: selected == null && remembered != null
                ? Center(
                    child: FilledButton.icon(
                        icon: const Icon(Icons.play_arrow),
                        label: Text('继续观看 · ${remembered.name}'),
                        onPressed: () => _windowsPlayChannel(remembered)))
                : selected == null
                    ? const Center(
                        child: Text('选择右侧频道，开始观看',
                            style: TextStyle(color: Colors.white70)))
                    : LayoutBuilder(
                        builder: (context, box) => MediaQuery(
                            data: MediaQuery.of(context).copyWith(
                                size: box.biggest, padding: EdgeInsets.zero),
                            child: PlayerScreen(
                                key: ValueKey('live-$_windowsLiveRevision'),
                                site: sources[_selectedLiveSource.clamp(
                                        0, sources.length - 1)]
                                    .playbackSite,
                                video: CmsVideo(
                                    id: selected.name,
                                    title: selected.name,
                                    lines: [
                                      CmsLine(
                                          name: selected.group,
                                          episodes: selected.episodes)
                                    ]),
                                initialLineIndex: 0,
                                initialEpisodeIndex: _windowsLiveLine,
                                storage: widget.storage,
                                isLive: true,
                                liveGroups: displayGroups,
                                initialLiveChannel: selected,
                                onWindowsLiveSelection:profile==null?null:(next,index){
                                  if (!mounted || _windowsLiveChannel==null || profile!=widget.storage.windowsCatalog ||
                                      !profile.ownsLive(current) ||
                                      (_windowsLiveChannel==next && _windowsLiveLine==index))return;
                                  _updateWindowsState((){
                                    _windowsLiveChannel=next;
                                    _windowsLiveLine=index;
                                  });
                                },
                                embedded: true,
                                debugPlayer: widget.debugPlayerFactoryForTest
                                    ?.call(embedded: true),
                                debugVideoSurface:
                                    widget.debugVideoSurfaceForTest,
                                onEmbeddedClose: () => _updateWindowsState(
                                    () => _windowsLiveChannel = null),
                                onEmbeddedExpandWithState: (state) {
                                  final targetChannel =
                                      state.liveChannel ?? selected;
                                  final maxLine = targetChannel.urls.isEmpty
                                      ? 0
                                      : targetChannel.urls.length - 1;
                                  final targetLine =
                                      state.episodeIndex.clamp(0, maxLine);
                                  _updateWindowsState(() {
                                    _windowsLiveChannel = null;
                                    _windowsLiveLine = targetLine;
                                  });
                                  _openLiveChannelStream(
                                      sources, targetChannel, targetLine);
                                })))));
    final list = WinPanel(
        padding: const EdgeInsets.all(12),
        child: Column(children: [
          TextField(
              controller: _liveSearchController,
              style: TextStyle(color: winInk(context)),
              decoration: const InputDecoration(
                  hintText: '搜索全部频道', prefixIcon: Icon(CupertinoIcons.search)),
              onChanged: (v) {
                if (_windowsComposing(_liveSearchController)) return;
                _updateWindowsState(() => _liveSearchQuery = v);
              },
              onEditingComplete: () {
                if (!_windowsComposing(_liveSearchController)) FocusScope.of(context).unfocus();
              },
              onSubmitted: (v) {
                if (!_windowsComposing(_liveSearchController)) {
                  _updateWindowsState(() => _liveSearchQuery = v);
                }
              }),
          const SizedBox(height: 12),
          if (_liveLoading) const LinearProgressIndicator(minHeight: 2),
          if (profile != null && _liveError != null && channels.isNotEmpty)
            Text(_liveError!),
          Expanded(
              child: channels.isEmpty
                  ? Center(
                      child: Column(mainAxisSize: MainAxisSize.min, children: [
                      Text(_liveError ?? (_liveLoading ? '正在加载频道…' : '没有匹配频道'),
                          style: TextStyle(color: winMuted(context))),
                      WinButton(_liveError == null ? '清除搜索' : '重新加载',
                          onPressed: () {
                        if (_liveError != null) {
                          _loadLivePlaylist(_selectedLiveSource);
                        } else {
                          _updateWindowsState(() {
                            _liveSearchController.clear();
                            _liveSearchQuery = '';
                            _selectedLiveGroup = -1;
                          });
                        }
                      }),
                    ]))
                  : ListView.builder(
                      key: const PageStorageKey('windows-live-channels'),
                      itemCount: channels.length,
                      itemBuilder: (_, i) {
                        final ch = channels[i];
                        final speedBadge = LiveHealthVisual.badgeText(ch);
                        return ListTile(
                            selected: ch == selected,
                            shape: RoundedRectangleBorder(
                                borderRadius: BorderRadius.circular(14)),
                            leading: LiveStationBadge(
                              channel: ch,
                              size: 36,
                              radius: 9,
                            ),
                            title: Text(ch.name,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: winInk(context))),
                            subtitle: Text(
                                '${ch.group} · ${ch.urls.length} 条线路${speedBadge != null ? ' · $speedBadge' : ''}',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: winMuted(context))),
                            onTap: () => _windowsPlayChannel(ch),
                            trailing: ch.urls.length <= 1
                                ? null
                                : PopupMenuButton<int>(
                                    tooltip: '选择线路',
                                    onSelected: (line) =>
                                        _windowsPlayChannel(ch, line),
                                    itemBuilder: (_) => [
                                          for (var line = 0;
                                              line < ch.urls.length;
                                              line++)
                                            PopupMenuItem(
                                                value: line,
                                                child: Text(
                                                  line < ch.episodes.length &&
                                                          ch.episodes[line].name
                                                              .isNotEmpty
                                                      ? ch.episodes[line].name
                                                      : '线路 ${line + 1}',
                                                ))
                                        ]));
                      })),
        ]));
    return Padding(
        padding: EdgeInsets.fromLTRB(pad, 8, pad, 20),
        child: Column(children: [
          _windowsHeading('直播', actions: [
            if (profile == null)
              WinButton('独立导入',
                  onPressed: () => _showStandaloneLiveImportSheet()),
            if (profile != null)
              WinButton('刷新频道',
                  onPressed: () => _loadLivePlaylist(_selectedLiveSource,
                      forceRefresh: true)),
            if (profile != null && selected != null && selected.episodes.isNotEmpty &&
                _windowsGuideEndpoint(current, selected.episodes[
                  _windowsLiveLine.clamp(0,selected.episodes.length-1)]).isNotEmpty)
              WinButton('节目单',
                  onPressed: () => _windowsPrograms(current, selected)),
            if (_liveGroups.isNotEmpty)
              WinButton(_liveProbing ? '停止测速' : '测速归类',
                  selected: _liveProbing, onPressed: _probeCurrentLiveGroups),
            if (profile == null)
              WinButton('管理来源', onPressed: _showLiveSourceManagerSheet),
          ]),
          SizedBox(
              height: 48,
              child: ListView(scrollDirection: Axis.horizontal, children: [
                for (int i = 0; i < sources.length; i++)
                  SizedBox(
                      width: 180,
                      child: WinButton(sources[i].name,
                          selected: i == _selectedLiveSource,
                          onPressed: () => _loadLivePlaylist(i))),
              ])),
          SizedBox(
              height: 48,
              child: ListView(scrollDirection: Axis.horizontal, children: [
                WinButton('全部',
                    selected: _selectedLiveGroup < 0,
                    onPressed: () =>
                        _updateWindowsState(() => _selectedLiveGroup = -1)),
                for (int i = 0; i < displayGroups.length; i++)
                  WinButton(
                      '${displayGroups[i].name} (${displayGroups[i].channels.length})',
                      selected: _selectedLiveGroup == i,
                      onPressed: () =>
                          _updateWindowsState(() => _selectedLiveGroup = i)),
              ])),
          const SizedBox(height: 14),
          Expanded(
              child: LayoutBuilder(
                  builder: (_, box) => box.maxWidth >= 900
                      ? Row(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                              Expanded(child: player),
                              const SizedBox(width: 22),
                              SizedBox(width: 300, child: list)
                            ])
                      : SingleChildScrollView(
                          child: Column(children: [
                          SizedBox(
                              height: (box.maxWidth * 9 / 16).clamp(180, 340),
                              child: player),
                          const SizedBox(height: 12),
                          SizedBox(height: 360, child: list)
                        ])))),
        ]));
  }
  Widget _windowsSettingsPage(double pad) {
    const tabs = <({String label, IconData icon, int group})>[
      (label: '背景与外观', icon: CupertinoIcons.paintbrush, group: 0),
      (label: 'TMDB 与海报', icon: CupertinoIcons.photo_on_rectangle, group: 0),
      (label: 'CloudTV 账号', icon: CupertinoIcons.cloud, group: 2),
      (label: '首页与排版', icon: CupertinoIcons.rectangle_grid_2x2, group: 0),
      (label: '播放', icon: CupertinoIcons.play_circle, group: 1),
      (label: '内容来源', icon: CupertinoIcons.layers_alt, group: 1),
      (
        label: '蜘蛛扩展与网关',
        icon: CupertinoIcons.antenna_radiowaves_left_right,
        group: 1
      ),
      (label: '账号', icon: CupertinoIcons.person_crop_circle, group: 2),
      (label: '同步与备份', icon: CupertinoIcons.arrow_2_circlepath, group: 2),
      (label: '更多设置', icon: CupertinoIcons.slider_horizontal_3, group: 2),
      (label: 'AI 实验室', icon: CupertinoIcons.sparkles, group: 2),
    ];
    return Padding(
      padding: EdgeInsets.fromLTRB(pad, 14, pad, 24),
      child: LayoutBuilder(builder: (context, pageBox) {
        final wScale = ((pageBox.maxWidth - 620.0) / 860.0).clamp(0.0, 1.0);
        final hScale = ((pageBox.maxHeight - 440.0) / 480.0).clamp(0.0, 1.0);
        final scale = (wScale * 0.62 + hScale * 0.38).clamp(0.0, 1.0);

        final double navWidth = pageBox.maxWidth < 740
            ? 178.0
            : (196.0 + 76.0 * wScale).clamp(196.0, 272.0);
        final double navFontSize = 13.5 + 3.0 * scale; // 13.5 -> 16.5
        final double navIconSize = 16.0 + 4.5 * scale; // 16.0 -> 20.5
        final double navVertPad = 6.0 + 8.0 * scale; // 6.0 -> 14.0
        final double navHorizPad = 12.0 + 6.0 * scale; // 12.0 -> 18.0
        final double navItemGap = 3.0 + 9.0 * hScale; // 3.0 -> 12.0
        final double navGroupGap = 6.0 + 16.0 * hScale; // 6.0 -> 22.0
        final double splitGap = 20.0 + 24.0 * wScale; // 20.0 -> 44.0
        final double sectionGap = 18.0 + 16.0 * scale; // 18.0 -> 34.0
        final double rowGap = 13.0 + 9.0 * scale; // 13.0 -> 22.0
        final dividerColor = winMuted(context).withValues(alpha: 0.14);

        return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _windowsHeading('设置', actions: [
            WinButton('联系与反馈',
                key: const ValueKey('windows-settings-contact-header-btn'),
                icon: CupertinoIcons.chat_bubble_2,
                onPressed: _openOfficialNoticeDialogFromSettings),
            WinButton('检查更新',
                icon: CupertinoIcons.arrow_down_circle,
                onPressed: _showUpdateCheckSheet),
          ]),
          Expanded(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                SizedBox(
                  key: const ValueKey('windows-settings-nav-pane'),
                  width: navWidth,
                  child: ListView(
                    padding: EdgeInsets.only(bottom: navGroupGap),
                    children: [
                      for (var i = 0; i < tabs.length; i++) ...[
                        if (i > 0 && tabs[i].group != tabs[i - 1].group)
                          Padding(
                            padding: EdgeInsets.symmetric(
                              horizontal: navHorizPad * 0.5,
                              vertical: navGroupGap * 0.5,
                            ),
                            child: Divider(
                              height: 1,
                              thickness: 1,
                              color: dividerColor,
                            ),
                          ),
                        Padding(
                          padding: EdgeInsets.only(bottom: navItemGap),
                          child: WinButton(
                            tabs[i].label,
                            key: ValueKey<String>(
                              'win-settings-nav-${tabs[i].label}',
                            ),
                            icon: tabs[i].icon,
                            alignLeft: true,
                            selected: tabs[i].label == _windowsSettings,
                            fontSize: navFontSize,
                            iconSize: navIconSize,
                            borderRadius: 12,
                            showLeadingIndicator: true,
                            padding: EdgeInsets.symmetric(
                              horizontal: navHorizPad,
                              vertical: navVertPad,
                            ),
                            onPressed: () => _updateWindowsState(
                              () => _windowsSettings = tabs[i].label,
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                SizedBox(width: splitGap),
                Expanded(
                  child: SingleChildScrollView(
                    padding: EdgeInsets.only(bottom: sectionGap),
                    child: WindowsSettingsRegion(
                      child: _windowsSettingsContent(
                        sectionGap: sectionGap,
                        rowGap: rowGap,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ]);
      }),
    );
  }

  Widget _windowsSettingsContent({
    double sectionGap = 24.0,
    double rowGap = 16.0,
  }) {
    if (_windowsSettings == '背景与外观') return const WindowsAppearanceSettings();
    if (_windowsSettings == 'CloudTV 账号') return WindowsCloudTvCard(storage: widget.storage, onChanged: () { if (mounted) _reloadSavedConfig(bypassHomeSnapshot:true); });
    if (_windowsSettings == 'TMDB 与海报') {
      final profile = widget.storage.windowsCatalog;
      if (profile != null) return ListTile(title: const Text('网站影视元数据'),subtitle:Text(profile.mediaStatus));
      return WindowsTmdbSettingsCard(
        storage: widget.storage,
        onChanged: () {
          if (mounted) _updateWindowsState(() {});
        },
      );
    }
    if (_windowsSettings == 'AI 实验室') {
      return WindowsAiLabPanel(
        urlOpener: widget.onOpenExternalUrlForTest,
        onChanged: () {
          if (mounted) _updateWindowsState(() {});
        },
      );
    }
    if (_windowsSettings == '首页与排版')
      return _buildLayoutSettingsSection(
          context, () => _updateWindowsState(() {}));
    if (_windowsSettings == '播放')
      return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        if(widget.storage.windowsCatalog case final profile?) ...[
          WindowsSearchStats(profile:profile),
          SizedBox(height:rowGap),
          ExpansionTile(
            title:const Text('线路评分'),
            subtitle:const Text('本机当前网络 · 自动选线参考，手选和续播优先'),
            children:[
              for(final site in profile.config.sites)
                Builder(builder:(context){
                  final journal=profile.routes;
                  final samples=journal.visible.where((s)=>s['site']==site.key);
                  final last=samples.where((e)=>e['frame']!=null).firstOrNull;
                  final search=samples.where((e)=>e['search']!=null).firstOrNull;
                  return ListTile(
                    title:Text('${site.name} · ${samples.isEmpty?'暂无样本':'${journal.score(site.key)} 分'}'),
                    subtitle:Text([
                      if(search!=null)'搜索 ${search['search']} ms',
                      if(last!=null)'首帧 ${last['frame']} ms · 短边 ${last['height']} px',
                      '卡顿 ${samples.where((s)=>s['stall']==true).length} 次',
                      '失败 ${samples.where((s)=>s['failure']==true).length} 次'
                    ].join(' · ')),
                    trailing:IconButton(tooltip:'重置此来源',icon:const Icon(Icons.restart_alt),onPressed:samples.isEmpty?null:()async{
                      final previous=journal.network;
                      final ok=await showDialog<bool>(context:context,builder:(ctx)=>AlertDialog(
                        title:Text('重置「${site.name}」当前网络的评分？'),
                        actions:[TextButton(onPressed:()=>Navigator.pop(ctx),child:const Text('取消')),
                        FilledButton(onPressed:()=>Navigator.pop(ctx,true),child:const Text('重置'))]));
                      if(ok==true&&mounted&&widget.storage.windowsCatalog==profile&&previous==journal.network){
                        await journal.reset(site.key);
                        if(mounted)_updateWindowsState((){});
                      }
                    }));
                }),
            ],
          ),
          SizedBox(height:rowGap),
        ],
        _WindowsPlaybackEnhancementGroup(
          storage: widget.storage,
          onChanged: () => _updateWindowsState(() {}),
        ),
        SizedBox(height: sectionGap),
        _buildPlaybackSettingsSection(
            context, () => _updateWindowsState(() {})),
      ]);
    if (_windowsSettings == '更多设置')
      return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        WinSettingsGroup(
          header: '窗口与系统托盘',
          footer: '选择点击右上角关闭按钮时的默认行为。最小化到系统托盘后，可在 Windows 任务栏右下角单击图标恢复窗口或右键退出程序。',
          children: [
            WinSettingsRow(
              key: const ValueKey('windows-close-action-tray'),
              title: '关闭按钮默认隐藏到右下角任务栏',
              subtitle: '点击关闭按钮时快速隐藏到系统托盘并暂停播放，避免后台重新启动等待',
              icon: CupertinoIcons.tray_arrow_down,
              trailing: Icon(
                widget.storage.windowsCloseAction == 'tray'
                    ? CupertinoIcons.checkmark_circle_fill
                    : CupertinoIcons.circle,
                size: 20,
                color: widget.storage.windowsCloseAction == 'tray'
                    ? winAccent(context)
                    : winMuted(context),
              ),
              onTap: () async {
                await widget.storage.setWindowsCloseAction('tray');
                if (mounted) _updateWindowsState(() {});
              },
            ),
            WinSettingsRow(
              key: const ValueKey('windows-close-action-exit'),
              title: '点击关闭按钮直接退出应用',
              subtitle: '立即隐藏窗口并在后台快速完成收尾，直接关闭程序不驻留托盘',
              icon: CupertinoIcons.power,
              trailing: Icon(
                widget.storage.windowsCloseAction != 'tray'
                    ? CupertinoIcons.checkmark_circle_fill
                    : CupertinoIcons.circle,
                size: 20,
                color: widget.storage.windowsCloseAction != 'tray'
                    ? winAccent(context)
                    : winMuted(context),
              ),
              onTap: () async {
                await widget.storage.setWindowsCloseAction('exit');
                if (mounted) _updateWindowsState(() {});
              },
            ),
          ],
        ),
        SizedBox(height: sectionGap),
        _buildAppearanceSettingsSection(
            context, () => _updateWindowsState(() {})),
        SizedBox(height: sectionGap),
        _buildCloudAndDataSettingsSection(
            context, () => _updateWindowsState(() {})),
        SizedBox(height: sectionGap),
        _WindowsMediaCacheAndRuntimeSection(
          storage: widget.storage,
          onChanged: () => _updateWindowsState(() {}),
        ),
        SizedBox(height: sectionGap),
        WinSettingsGroup(header: '版本与诊断', children: [
          WinSettingsRow(
              title: '软件更新与版本',
              value: 'v$_currentAppVersion',
              icon: CupertinoIcons.arrow_down_circle,
              onTap: _showUpdateCheckSheet),
          WinSettingsRow(
              title: '导出诊断日志包',
              subtitle: '导出脱敏环境信息与最近的运行日志',
              icon: CupertinoIcons.doc_plaintext,
              onTap: () => _exportDiagnosticsBundle(context)),
          if (!OhosRuntime.isOhos)
            WinSettingsRow(
                title: '重新查看新手引导',
                subtitle: '回顾配置导入、多端同步与桌面快捷键指南',
                icon: CupertinoIcons.sparkles,
                onTap: () => _openOnboardingRoute(isReplay: true)),
        ]),
        SizedBox(height: sectionGap),
        WinSettingsGroup(
          header: '联系反馈与官方交流',
          footer: OfficialChannelInfo.antiTamperWarning,
          children: [
            Builder(
              builder: (rowCtx) => WinSettingsRow(
                key: const ValueKey('windows-settings-author-socials'),
                title: '联系反馈作者（各社媒账号名）',
                subtitle: OfficialChannelInfo.authorSocialSummary,
                value: '复制',
                icon: CupertinoIcons.person_crop_circle_badge_checkmark,
                onTap: () => _copyAuthorSocialName(originContext: rowCtx),
              ),
            ),
            Builder(
              builder: (rowCtx) => WinSettingsRow(
                key: const ValueKey('windows-settings-official-community'),
                title: '官网交流群',
                subtitle: OfficialChannelInfo.officialCommunityUrl,
                value: '打开官网',
                icon: CupertinoIcons.chat_bubble_2_fill,
                onTap: () => _openOfficialCommunityLink(originContext: rowCtx),
              ),
            ),
            Builder(
              builder: (rowCtx) => WinSettingsRow(
                key: const ValueKey('windows-settings-donate-support'),
                title: '捐赠支持作者',
                subtitle: 'Marco Movie 永久免费开源无广告，欢迎自愿请作者喝杯咖啡',
                value: '前往捐赠',
                icon: CupertinoIcons.heart_fill,
                onTap: () => _openOfficialDonateLink(originContext: rowCtx),
              ),
            ),
            WinSettingsRow(
              key: const ValueKey('windows-settings-official-notice'),
              title: '官方渠道安全声明',
              subtitle:
                  '认准 Marco 官网 ${OfficialChannelInfo.officialWebsiteDisplay}',
              value: '查看',
              icon: CupertinoIcons.shield_lefthalf_fill,
              onTap: _openOfficialNoticeDialogFromSettings,
            ),
          ],
        ),
      ]);
    if (_windowsSettings == '内容来源' && widget.storage.windowsCatalog != null) {
      return Column(children:[
        _windowsSettingRow('网站线路','点播和直播由大会员账号的网站统一下发',_windowsAccount),
        for(final s in _visibleSupportedSites) ListTile(
          title:Text(s.name),subtitle:Text(s.supported?'可用':s.unsupportedReason),
          onTap:s.supported?(){_selectSiteDirect(s);_windowsNavigate('discover');}:null,
        )
      ]);
    }
    if (_windowsSettings == '内容来源')
      return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _windowsHeading('内容来源'),
        _windowsSettingRow(
            '订阅管理', '导入、切换、排序与移除订阅', _showSubscriptionManagerSheet,
            bottomGap: rowGap),
        _windowsSettingRow('片源管理', '管理各个来源的启用状态与显示顺序', _showSitePickerDialog,
            bottomGap: rowGap),
        _windowsSettingRow(
          '蜘蛛扩展与 .so 网关',
          '热插拔脚本扩展包、局域网 Android / Docker 原生 .so 网关配对与教程',
          () => _updateWindowsState(() => _windowsSettings = '蜘蛛扩展与网关'),
          bottomGap: rowGap,
        ),
        _windowsSettingRow('仓库管理', '切换多仓配置', _showDepotPickerDialog,
            bottomGap: rowGap),
        _windowsSettingRow('添加来源', '粘贴地址或导入配置文件', _showImportConfigDialog,
            bottomGap: rowGap),
      ]);
    if (_windowsSettings == '蜘蛛扩展与网关') {
      final isDark = winDark(context);
      final gatewaySites = _config?.sites ?? const <CmsSite>[];
      return Column(
        key: const ValueKey('windows-spider-extensions-panel'),
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          _windowsHeading('蜘蛛扩展与 .so 网关'),
          Theme(
            data: Theme.of(context).copyWith(
              brightness: isDark ? Brightness.dark : Brightness.light,
            ),
            child: CupertinoTheme(
              data: CupertinoTheme.of(context).copyWith(
                brightness: isDark ? Brightness.dark : Brightness.light,
              ),
              child: SpiderExtensionsPanel(
                storage: widget.storage,
                client: widget.client,
                sites: gatewaySites,
                onChanged: () {
                  if (mounted) _reloadSavedConfig();
                },
                onNotice: (title, msg) {
                  if (!mounted) return;
                  ScaffoldMessenger.of(context).showSnackBar(
                    SnackBar(
                      behavior: SnackBarBehavior.floating,
                      content: Text('$title：$msg'),
                    ),
                  );
                },
              ),
            ),
          ),
        ],
      );
    }
    if (_windowsSettings == '账号')
      return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _windowsHeading('账号'),
        if (!_privateSessionUnlocked)
          _windowsSettingRow('AList / OpenList', '管理本机目录挂载', () =>
            showDialog<void>(context:context,builder:(_)=>WindowsMountSettings(storage:widget.storage)),
            bottomGap:rowGap),
        for (final drive in NetdiskService.drives)
          if(widget.storage.windowsCatalog?.drives.containsKey(drive.key)==true)
            ListTile(title:Text(drive.providerName),subtitle:const Text('使用网站个人授权，本机授权已保留'))
          else _windowsSettingRow(
              drive.providerName,
              widget.storage.isNetdiskLoggedIn(drive.key) ? '已连接' : '尚未连接',
              () => showNetdiskAccountSheet(context, widget.storage,
                      initialDriveKey: drive.key, onChanged: () {
                    if (mounted) _updateWindowsState(() {});
                  }),
              bottomGap: rowGap),
      ]);
    if(widget.storage.windowsCatalog!=null){
      return _windowsSettingRow('记录与同步','查看账号观影记录、收藏、冲突和追剧排期',(){
        _librarySegment=3;_windowsNavigate('library');
      });
    }
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      _windowsHeading('同步与备份'),
      _windowsSettingRow('多端网络同步', '同步收藏、观看进度与内容来源', _openCloudSyncCenter,
          bottomGap: rowGap),
      _windowsSettingRow('导出与恢复备份', '保存或恢复应用配置', _showBackupRestoreDialog,
          bottomGap: rowGap),
      _windowsSettingRow('隐私空间', '访问独立的私密收藏和内容来源', _openPrivateSpaceWithAuth,
          bottomGap: rowGap),
    ]);
  }

  Widget _windowsSettingRow(
          String title, String description, VoidCallback action,
          {double bottomGap = 16.0}) =>
      Padding(
          padding: EdgeInsets.only(bottom: bottomGap),
          child: WinPanel(
              child: Row(children: [
            Expanded(
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                  Text(title,
                      style: TextStyle(
                          color: winInk(context),
                          fontSize: 16,
                          fontWeight: FontWeight.w600)),
                  const SizedBox(height: 7),
                  Text(description,
                      style: TextStyle(color: winMuted(context), fontSize: 12))
                ])),
            WinButton('打开',
                icon: CupertinoIcons.chevron_right, onPressed: action)
          ])));

  Widget _windowsWelcome() => widget.storage.windowsCatalog == null
      ? _windowsEmpty('从一部影片开始。', '登录大会员账号，获取网站提供的点播和直播。',
          button: '登录大会员', action: _windowsAccount)
      : _windowsEmpty('网站暂无可用线路', '观影记录仍保存在当前账号中。',
          button: '账号与设备', action: _windowsAccount);
  Widget _windowsSearch(double pad) {
    final session = _windowsSourceSearch;
    void showProgress() {
      if (session != null) {
        _showWindowsSearchProgress(context, session, widget.client);
      }
    }
    final entries = <String, CmsSite>{
      for (final site in _visibleSupportedSites)
        '${site.subscriptionId}:${site.key}': site,
      for (final row in _searchResults)
        '${row.$1.subscriptionId}:${row.$1.key}': row.$1,
    };
    final labels = <String, String>{
      for (final (index, entry) in entries.entries.indexed)
        entry.key: session?.labelFor(entry.value) ??
            windowsSearchLineLabel(entry.value, index + 1, _searchKeyword),
    };
    final preferredSiteKey = _activeSite == null
        ? null
        : '${_activeSite!.subscriptionId}:${_activeSite!.key}';
    final allGroups = WorkAggregation.aggregateSearchResults(
      results: _searchResults,
      editionOf: widget.storage.windowsCatalog == null ? null : WindowsEpisodes.videoEdition,
      query: _searchKeyword,
      sourceLabelOf: (site) => labels[WindowsSearchSession.keyOf(site)] ?? '片源',
      preferredSiteKey: preferredSiteKey,
    );
    final groups = _searchSiteFilterKey.isEmpty
        ? allGroups
        : allGroups
            .map((g) => g.anchoredToSiteKey(_searchSiteFilterKey))
            .whereType<AggregatedWorkGroup>()
            .toList();
    final history =
        widget.storage.getSearchHistory(forPrivate: _privateSessionUnlocked);
    final isGridLayout = widget.storage.windowsSearchLayout != 'list';
    final isDark = winDark(context);
    return Stack(
      children: [
        Padding(
          padding: EdgeInsets.fromLTRB(pad, 8, pad, 20),
          child: Column(children: [
          _windowsHeading(_privateSessionUnlocked ? '隐私空间搜索' : '搜索', actions: [
            Container(
              padding: const EdgeInsets.all(3),
              decoration: BoxDecoration(
                color: isDark
                    ? Colors.white.withValues(alpha: .06)
                    : const Color(0x0D0F172A),
                borderRadius: BorderRadius.circular(999),
                border: Border.all(color: winSurfaceBorder(context)),
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  _windowsSearchLayoutToggleButton(
                    key: const ValueKey('win-search-view-grid'),
                    icon: CupertinoIcons.square_grid_2x2,
                    label: '海报',
                    selected: isGridLayout,
                    onTap: () async {
                      if (isGridLayout) return;
                      await widget.storage.setWindowsSearchLayout('grid');
                      if (mounted) _updateWindowsState(() {});
                    },
                  ),
                  const SizedBox(width: 2),
                  _windowsSearchLayoutToggleButton(
                    key: const ValueKey('win-search-view-list'),
                    icon: CupertinoIcons.list_bullet,
                    label: '列表',
                    selected: !isGridLayout,
                    onTap: () async {
                      if (!isGridLayout) return;
                      await widget.storage.setWindowsSearchLayout('list');
                      if (mounted) _updateWindowsState(() {});
                    },
                  ),
                ],
              ),
            ),
            WinButton('清空历史', onPressed: () async {
              await widget.storage
                  .clearSearchHistory(forPrivate: _privateSessionUnlocked);
              if (mounted) _updateWindowsState(() {});
            }),
          ]),
          WinPanel(
              padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
              child: Row(children: [
                Expanded(
                    child: TextField(
                        key: const ValueKey('windows-search-input'),
                        controller: _searchController,
                        autofocus: true,
                        textInputAction: TextInputAction.search,
                        style: TextStyle(color: winInk(context)),
                        decoration: const InputDecoration(
                            hintText: '搜索影片、剧集',
                            prefixIcon: Icon(CupertinoIcons.search),
                            border: InputBorder.none),
                        // Enter may confirm the IME candidate. The default
                        // editing-complete handler clears composition first.
                        onEditingComplete: () {
                          if (!_windowsComposing(_searchController)) FocusScope.of(context).unfocus();
                        },
                        onSubmitted: (kw) {
                          if (!_windowsComposing(_searchController)) _runGlobalSearch(kw);
                        })),
                if (widget.storage.windowsCatalog != null)
                  IconButton(
                    tooltip: _windowsExactSearch ? '精准匹配已开启，点击改为普通搜索' : '仅匹配完整片名',
                    isSelected:_windowsExactSearch,
                    icon:const Icon(Icons.manage_search),
                    selectedIcon:Icon(Icons.manage_search,color:Theme.of(context).colorScheme.primary),
                    onPressed:(){
                      _updateWindowsState(()=>_windowsExactSearch=!_windowsExactSearch);
                      if(_searchPerformed) _runGlobalSearch(_searchController.text);
                    }),
                WinButton('搜索',
                    selected: true,
                    onPressed: () => _runGlobalSearch(_searchController.text)),
                if (!_privateSessionUnlocked &&
                    AiLabPasscodeStore.instance.isUnlocked) ...[
                  const SizedBox(width: 8),
                  WinButton('AI 找片',
                      key: const ValueKey('windows-ai-search-btn'),
                      icon: CupertinoIcons.sparkles,
                      onPressed: _openWindowsAiSearchDialog),
                ],
              ])),
          if (Platform.isWindows)
            WindowsTitleSuggestions(
              key: ValueKey(_privateSessionUnlocked),
              controller: _searchController,
              submitted: _searchPerformed ? _searchKeyword : '',
              recent: _privateSessionUnlocked ? const [] : [
                ...history.take(30),
                for (final video in _homeVideos.take(70)) video.title,
              ],
              onSelect: (title) => _runGlobalSearch(title),
            ),
          const SizedBox(height: 14),
          if (!_searchPerformed && history.isNotEmpty)
            Align(
                alignment: Alignment.centerLeft,
                child: Wrap(spacing: 8, children: [
                  for (final word in history)
                    WinButton(word, onPressed: () {
                      _searchController.text = word;
                      _runGlobalSearch(word);
                    })
                ])),
          SizedBox(
              key: const ValueKey('win-search-source-rail'),
              height: 44,
              child: ListView(
                scrollDirection: Axis.horizontal,
                children: [
                  Padding(
                    padding: const EdgeInsets.only(right: 6),
                    child: WinButton('全部片源',
                        selected: _searchSiteFilterKey.isEmpty,
                        onPressed: () =>
                            _updateWindowsState(() => _searchSiteFilterKey = '')),
                  ),
                  for (final entry in entries.entries)
                    Padding(
                      padding: const EdgeInsets.only(right: 6),
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 168),
                        child: Tooltip(
                          message: labels[entry.key]!,
                          child: WinButton(labels[entry.key]!,
                              selected: entry.key == _searchSiteFilterKey,
                              onPressed: () => _updateWindowsState(
                                  () => _searchSiteFilterKey = entry.key)),
                        ),
                      ),
                    ),
                ],
              )),
          if (_searching) const LinearProgressIndicator(minHeight: 2),
          if (session != null && session.lines.isNotEmpty)
            Row(children: [
              Expanded(child: Text([
                '已找到 ${allGroups.length} 项',
                if (_searching) '正在搜索',
                if (_searchNotices.isNotEmpty) '${_searchNotices.length} 个片源未完成',
              ].join(' · '), maxLines: 1, overflow: TextOverflow.ellipsis,
                  style: TextStyle(color: winMuted(context)))),
              TextButton.icon(
                key: const ValueKey('win-search-progress'),
                onPressed: showProgress,
                icon: const Icon(Icons.list_alt, size: 16),
                label: const Text('线路进度'),
              ),
            ]),
          const SizedBox(height: 16),
          Expanded(
              child: groups.isEmpty
                  ? Center(
                      child: Text(
                          _searching
                              ? '正在搜索已启用的片源…'
                              : !_searchPerformed
                                  ? '输入片名，开始查找想看的内容。'
                                  : _searchNotices.isNotEmpty
                                    ? '有 ${_searchNotices.length} 个片源未完成，暂未找到匹配影片。'
                                    : '没有匹配影片，试试其他关键词或片源。',
                          style: TextStyle(color: winMuted(context))))
                  : LayoutBuilder(
                      builder: (context, box) => isGridLayout
                          ? _windowsSearchPosterGrid(groups, box.maxWidth)
                          : _windowsSearchAdaptiveList(groups, box.maxWidth),
                    )),
        ]),
        ),
        Positioned(
          left: pad,
          right: pad,
          bottom: 20,
          child: WindowsSearchNoticeToast(
            key: const ValueKey('windows-search-notice-toast-host'),
            searchEpoch: _searchEpoch,
            notices: Map<String, String>.unmodifiable(_searchNotices),
            verificationSites:
                Map<String, CmsSite>.unmodifiable(_searchVerificationSites),
            client: widget.client,
            onDetails: session == null ? null : showProgress,
            onVerified: session?.verified ??
                (site) => unawaited(_retryVerifiedSearch(site)),
          ),
        ),
      ],
    );
  }

  Widget _windowsSearchLayoutToggleButton({
    Key? key,
    required IconData icon,
    required String label,
    required bool selected,
    required VoidCallback onTap,
  }) {
    final accent = winAccent(context);
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 140),
          padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6.5),
          decoration: BoxDecoration(
            color: selected ? accent : Colors.transparent,
            borderRadius: BorderRadius.circular(999),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                icon,
                size: 13.5,
                color: selected ? Colors.white : winMuted(context),
              ),
              const SizedBox(width: 5),
              Text(
                label,
                style: TextStyle(
                  color: selected ? Colors.white : winInk(context),
                  fontSize: 12.5,
                  fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _windowsSearchPosterGrid(
    List<AggregatedWorkGroup> groups,
    double maxWidth,
  ) {
    final densityScale = switch (widget.storage.gridDensity) {
      'compact' => 0.84,
      'comfortable' => 1.18,
      _ => 1.0,
    };
    final baseTarget = maxWidth >= 1600
        ? 196.0
        : (maxWidth >= 1100 ? 180.0 : 156.0);
    final targetExtent = (baseTarget * densityScale).clamp(132.0, 260.0);
    final gap = maxWidth >= 1100 ? 20.0 : 14.0;
    final columns = ((maxWidth + gap) / (targetExtent + gap)).floor().clamp(2, 9);
    final cardWidth = (maxWidth - (columns - 1) * gap) / columns;
    final posterHeight = cardWidth * 1.46;
    final footerHeight = maxWidth >= 1000 ? 58.0 : 54.0;

    return KeyedSubtree(
      key: const ValueKey('windows-search-grid-view'),
      child: GridView.builder(
        key: const PageStorageKey('windows-search-results'),
        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: columns,
          crossAxisSpacing: gap,
          mainAxisSpacing: 20,
          mainAxisExtent: posterHeight + footerHeight,
        ),
        itemCount: groups.length,
        itemBuilder: (context, i) {
          final group = groups[i];
          final primary = group.primarySource;
          final site = primary.site;
          final video = primary.video;
          final meta = [group.year, group.remarks]
              .where((s) => s.trim().isNotEmpty)
              .join(' · ');
          final multiSource = group.sourceCount > 1;
          return Material(
            color: Colors.transparent,
            child: InkWell(
              key: ValueKey('windows-search-${group.cardKeySuffix}'),
              onTap: () => _openVideoDetail(
                site,
                video,
                initialSources: group.sources,
              ),
              borderRadius: BorderRadius.circular(18),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SizedBox(
                    height: posterHeight,
                    width: double.infinity,
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(16),
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          PosterImage(
                            url: group.poster,
                            title: site.isEffectivelyPrivate
                                ? ''
                                : group.displayTitle,
                            year: group.year,
                            placeholder: const ColoredBox(
                              color: Color(0xFF1A202C),
                              child: Center(
                                child: Icon(
                                  CupertinoIcons.film,
                                  color: Color(0x44FFFFFF),
                                  size: 30,
                                ),
                              ),
                            ),
                          ),
                          // Top-left aggregated source badge pill
                          Positioned(
                            top: 8,
                            left: 8,
                            right: 8,
                            child: Align(
                              alignment: Alignment.topLeft,
                              child: Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 7.5,
                                  vertical: 3,
                                ),
                                decoration: BoxDecoration(
                                  color: multiSource
                                      ? const Color(0xD91E5EFF)
                                      : const Color(0xB80B0F17),
                                  borderRadius: BorderRadius.circular(7),
                                  border: Border.all(
                                    color: Colors.white.withValues(
                                      alpha: multiSource ? 0.28 : 0.14,
                                    ),
                                    width: 0.6,
                                  ),
                                ),
                                child: Text(
                                  group.sourceBadgeText,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 10.5,
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 9),
                  Text(
                    group.displayTitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: winInk(context),
                      fontSize: maxWidth >= 1000 ? 14 : 13,
                      fontWeight: FontWeight.w600,
                      height: 1.25,
                    ),
                  ),
                  const SizedBox(height: 3),
                  Text(
                    meta.isNotEmpty ? meta : group.sourceBadgeText,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: winMuted(context),
                      fontSize: 11.5,
                      height: 1.2,
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }

  Widget _windowsSearchAdaptiveList(
    List<AggregatedWorkGroup> groups,
    double maxWidth,
  ) {
    final twoColumns = maxWidth >= 1360;
    final compact = maxWidth < 780;
    final thumbWidth = compact ? 124.0 : (twoColumns ? 168.0 : 186.0);
    final thumbHeight = compact ? 74.0 : (twoColumns ? 96.0 : 106.0);
    final titleSize = compact ? 15.0 : (twoColumns ? 16.5 : 18.0);

    Widget buildRow(AggregatedWorkGroup group) {
      final primary = group.primarySource;
      final site = primary.site;
      final video = primary.video;
      final multiSource = group.sourceCount > 1;
      return WinPanel(
        padding: EdgeInsets.zero,
        radius: 18,
        child: InkWell(
          key: ValueKey('windows-search-${group.cardKeySuffix}'),
          onTap: () => _openVideoDetail(
            site,
            video,
            initialSources: group.sources,
          ),
          borderRadius: BorderRadius.circular(18),
          child: Padding(
            padding: EdgeInsets.all(compact ? 10 : 13),
            child: Row(
              children: [
                SizedBox(
                  width: thumbWidth,
                  height: thumbHeight,
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(12),
                    child: LandscapePosterImage(
                      url: group.poster,
                      title: site.isEffectivelyPrivate
                          ? ''
                          : group.displayTitle,
                      year: group.year,
                      allowExternalLookup: !site.isEffectivelyPrivate,
                      placeholder: const ColoredBox(color: Color(0x30273548)),
                    ),
                  ),
                ),
                SizedBox(width: compact ? 14 : 18),
                Expanded(
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              group.displayTitle,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                color: winInk(context),
                                fontSize: titleSize,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                          if (multiSource) ...[
                            const SizedBox(width: 8),
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 8,
                                vertical: 2.5,
                              ),
                              decoration: BoxDecoration(
                                color: winAccent(context).withValues(
                                  alpha: winDark(context) ? 0.24 : 0.12,
                                ),
                                borderRadius: BorderRadius.circular(999),
                                border: Border.all(
                                  color: winAccent(context).withValues(
                                    alpha: 0.45,
                                  ),
                                ),
                              ),
                              child: Text(
                                group.sourceBadgeText,
                                style: TextStyle(
                                  color: winAccent(context),
                                  fontSize: 11,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ],
                      ),
                      const SizedBox(height: 8),
                      Text(
                        [
                          group.year,
                          group.remarks,
                          if (!multiSource) group.sourceBadgeText,
                          if (multiSource)
                            group.sources
                                .map((s) => s.sourceLabel)
                                .take(3)
                                .join(' / '),
                        ].where((v) => v.isNotEmpty).join(' · '),
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: winMuted(context),
                          fontSize: compact ? 12 : 13,
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                Icon(
                  CupertinoIcons.chevron_right,
                  color: winMuted(context),
                  size: 16,
                ),
              ],
            ),
          ),
        ),
      );
    }

    if (twoColumns) {
      return KeyedSubtree(
        key: const ValueKey('windows-search-list-view'),
        child: GridView.builder(
          key: const PageStorageKey('windows-search-results'),
          gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
            crossAxisCount: 2,
            crossAxisSpacing: 16,
            mainAxisSpacing: 14,
            mainAxisExtent: thumbHeight + 28,
          ),
          itemCount: groups.length,
          itemBuilder: (_, i) => buildRow(groups[i]),
        ),
      );
    }
    return KeyedSubtree(
      key: const ValueKey('windows-search-list-view'),
      child: ListView.separated(
        key: const PageStorageKey('windows-search-results'),
        itemCount: groups.length,
        separatorBuilder: (_, __) => const SizedBox(height: 12),
        itemBuilder: (_, i) => buildRow(groups[i]),
      ),
    );
  }
}

class _WindowsPlaybackEnhancementGroup extends StatefulWidget {
  final StorageService storage;
  final VoidCallback onChanged;

  const _WindowsPlaybackEnhancementGroup({
    required this.storage,
    required this.onChanged,
  });

  @override
  State<_WindowsPlaybackEnhancementGroup> createState() =>
      _WindowsPlaybackEnhancementGroupState();
}

class _WindowsPlaybackEnhancementGroupState
    extends State<_WindowsPlaybackEnhancementGroup> {
  final WindowsVideoQualityController _qualityController =
      WindowsVideoQualityController();
  late WindowsPlaybackEngine _windowsEngine;
  WindowsQualityPreset _qualityPreset = WindowsQualityPreset.balancedHq;
  AudioLoudnessPreset _loudnessPreset = AudioLoudnessPreset.off;
  late final PlayerHudPrefs _hudPrefs = PlayerHudPrefs(isDesktop: true);

  @override
  void initState() {
    super.initState();
    _windowsEngine = WindowsPlaybackEngine.fromId(
      widget.storage.windowsPlaybackEngine,
    );
    _hudPrefs.addListener(_onHudPrefsChanged);
    PlayerHudPrefs.sharedRevision.addListener(_onSharedHudPrefsChanged);
    unawaited(_hudPrefs.load());
    unawaited(_loadPresets());
  }

  void _onHudPrefsChanged() {
    if (mounted) setState(() {});
  }

  void _onSharedHudPrefsChanged() {
    unawaited(_hudPrefs.load());
  }

  Future<void> _loadPresets() async {
    final quality = await WindowsVideoQualityController.readSavedQualityPreset();
    final loudness =
        await WindowsVideoQualityController.readSavedLoudnessPreset();
    if (!mounted) return;
    setState(() {
      _qualityPreset = quality;
      _loudnessPreset = loudness;
    });
  }

  @override
  void dispose() {
    PlayerHudPrefs.sharedRevision.removeListener(_onSharedHudPrefsChanged);
    _hudPrefs.removeListener(_onHudPrefsChanged);
    _hudPrefs.dispose();
    _qualityController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final isMdk = _windowsEngine == WindowsPlaybackEngine.mdk;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        WinSettingsGroup(
          header: '播放页透明艺术字',
          footer: '支持常显 / 渐隐 / 隐藏、四角位置与 50%–180% 线性缩放；播放中也可在右下角「更多」实时调整。',
          children: [
            Padding(
              key: const ValueKey('windows-settings-artistic-title'),
              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 16),
              child: PlayerArtisticTitleSettingsPanel(
                hudPrefs: _hudPrefs,
                onChanged: widget.onChanged,
              ),
            ),
          ],
        ),
        const SizedBox(height: 22),
        WinSettingsGroup(
      header: 'Windows 播放引擎、画质与流媒体净化',
      footer: isMdk
          ? '当前已选用 MDK 核显兼容引擎：采用原生 D3D11 / MFT / DXVA 零拷贝硬解，显著降低 Intel / AMD 核显占用并提升 4K/HDR 流畅度；播放页右下角「更多」可随时热切引擎。'
          : '高画质 HDR 映射档与人声均衡增强适用于 MPV 引擎（MDK 引擎不应用此滤镜，核显轻薄本推荐切换为 MDK 核显兼容引擎）；切换后下次起播生效，播放中亦可在右下角实时热切。',
      children: [
        Padding(
          key: const ValueKey('windows-settings-playback-engine'),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(CupertinoIcons.desktopcomputer,
                      size: 20, color: winMuted(context)),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Windows 播放引擎',
                          style: TextStyle(
                            color: winInk(context),
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 3),
                        Text(
                          _windowsEngine.descriptionZh,
                          style: TextStyle(
                            color: winMuted(context),
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final engine in const <WindowsPlaybackEngine>[
                    WindowsPlaybackEngine.mdk,
                    WindowsPlaybackEngine.mpv,
                  ])
                    WinButton(
                      engine.labelZh,
                      key: ValueKey('win-setting-engine-${engine.id}'),
                      selected: _windowsEngine == engine,
                      onPressed: () async {
                        setState(() => _windowsEngine = engine);
                        await widget.storage.setWindowsPlaybackEngine(
                          engine.id,
                        );
                        widget.onChanged();
                      },
                    ),
                ],
              ),
            ],
          ),
        ),
        Padding(
          key: const ValueKey('windows-settings-video-quality'),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(CupertinoIcons.sparkles,
                      size: 20, color: winMuted(context)),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Windows 渲染画质预设',
                          style: TextStyle(
                            color: winInk(context),
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 3),
                        Text(
                          _qualityPreset.descriptionZh,
                          style: TextStyle(
                            color: winMuted(context),
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final preset in WindowsQualityPreset.values)
                    WinButton(
                      preset == WindowsQualityPreset.balancedHq
                          ? '${preset.labelZh}（推荐）'
                          : preset.labelZh,
                      key: ValueKey('win-setting-quality-${preset.id}'),
                      selected: _qualityPreset == preset,
                      onPressed: () async {
                        setState(() => _qualityPreset = preset);
                        await _qualityController.saveQualityPreset(preset);
                        widget.onChanged();
                      },
                    ),
                ],
              ),
            ],
          ),
        ),
        Padding(
          key: const ValueKey('windows-settings-audio-loudness'),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(CupertinoIcons.waveform,
                      size: 20, color: winMuted(context)),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '人声均衡与对白清晰增强',
                          style: TextStyle(
                            color: winInk(context),
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 3),
                        Text(
                          _loudnessPreset.descriptionZh,
                          style: TextStyle(
                            color: winMuted(context),
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final preset in AudioLoudnessPreset.values)
                    WinButton(
                      preset.labelZh,
                      key: ValueKey('win-setting-loudness-${preset.id}'),
                      selected: _loudnessPreset == preset,
                      onPressed: () async {
                        setState(() => _loudnessPreset = preset);
                        await _qualityController.saveLoudnessPreset(preset);
                        widget.onChanged();
                      },
                    ),
                ],
              ),
            ],
          ),
        ),
        WinSettingsRow(
          key: const ValueKey('windows-settings-hls-ad-strip'),
          title: 'HLS 点播切片去广告',
          subtitle: '自动识别点播 M3U8 中插入的异域断层短插播广告并剥离（直播流不触发）',
          icon: CupertinoIcons.shield_lefthalf_fill,
          trailing: CupertinoSwitch(
            value: widget.storage.hlsAdStripEnabled,
            activeTrackColor: AppleColors.systemGreen,
            onChanged: (v) async {
              await widget.storage.setHlsAdStripEnabled(v);
              LocalMediaLease.defaultHlsAdStripEnabled = v;
              widget.onChanged();
            },
          ),
        ),
        Padding(
          key: const ValueKey('windows-settings-hud-autohide'),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(CupertinoIcons.timer, size: 20, color: winMuted(context)),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '播放控制栏自动隐藏延迟',
                          style: TextStyle(
                            color: winInk(context),
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 3),
                        Text(
                          '配合 12px 欧氏位移鼠标防误触死区，避免桌面轻微震动唤醒控制栏',
                          style: TextStyle(
                            color: winMuted(context),
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final ms in PlayerHudPrefs.desktopHudAutoHidePresetsMs)
                    WinButton(
                      PlayerHudPrefs.formatDesktopHudAutoHideLabel(ms),
                      key: ValueKey('win-setting-hud-hide-$ms'),
                      selected: _hudPrefs.data.desktopHudAutoHideMs == ms,
                      onPressed: () async {
                        await _hudPrefs.setDesktopHudAutoHideMs(ms);
                        widget.onChanged();
                      },
                    ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
      ],
    );
  }
}

class WindowsStoragePathsHelper {
  @visibleForTesting
  static Future<String?> Function({
    String? dialogTitle,
    String? initialDirectory,
  })? debugDirectoryPickerOverride;

  static Future<String?> pickDirectory({
    String? dialogTitle,
    String? initialDirectory,
  }) async {
    final override = debugDirectoryPickerOverride;
    if (override != null) {
      return override(
        dialogTitle: dialogTitle,
        initialDirectory: initialDirectory,
      );
    }
    return FilePicker.platform.getDirectoryPath(
      dialogTitle: dialogTitle,
      initialDirectory:
          (initialDirectory != null && initialDirectory.trim().isNotEmpty)
              ? initialDirectory.trim()
              : null,
    );
  }

  static Future<void> _verifyWritable(Directory dir) async {
    await dir.create(recursive: true);
    var base = dir.path.trim();
    while (base.length > 1 && (base.endsWith('/') || base.endsWith('\\'))) {
      if (Platform.isWindows && base.length == 3 && base[1] == ':') break;
      base = base.substring(0, base.length - 1);
    }
    final probeName =
        '.marco_cache_probe_${pid}_${DateTime.now().microsecondsSinceEpoch}';
    final probePath = (base.endsWith('/') || base.endsWith('\\'))
        ? '$base$probeName'
        : '$base${Platform.pathSeparator}$probeName';
    final probe = File(probePath);
    try {
      await probe.writeAsString('ok', flush: true);
    } finally {
      try {
        if (await probe.exists()) await probe.delete();
      } catch (_) {}
    }
  }

  static Future<String> applyCustomDownloadDir(
    StorageService storage,
    String? rawPath,
  ) async {
    final trimmed = (rawPath ?? '').trim();
    final resolved = await DownloadService.instance.setCustomRootDirectory(
      trimmed.isEmpty ? null : trimmed,
    );
    await storage.setCustomDownloadDir(trimmed.isEmpty ? '' : resolved.path);
    return resolved.path;
  }

  static Future<String> applyCustomCacheDir(
    StorageService storage,
    String? rawPath,
  ) async {
    final trimmed = (rawPath ?? '').trim();
    if (trimmed.isEmpty) {
      await storage.setCustomCacheDir('');
      final mediaDir = await DiskBlockCache.instance.setBaseCacheDirectory(null);
      await PosterLoader.setCustomCacheDirectory(null);
      await HeroArtworkCoordinator.instance.configureStorage(
        storage.dataDirectory,
      );
      return mediaDir.parent.path;
    }
    final target = Directory(trimmed);
    try {
      await _verifyWritable(target);
    } catch (_) {
      throw const FormatException('所选缓存目录无法创建或写入，请检查权限或更换目录');
    }
    await storage.setCustomCacheDir(target.path);
    await DiskBlockCache.instance.setBaseCacheDirectory(target);
    await PosterLoader.setCustomCacheDirectory(target);
    await HeroArtworkCoordinator.instance.configureStorage(target);
    return target.path;
  }

  static Future<String> resolveCurrentCacheRootPath(
    StorageService storage,
  ) async {
    if (storage.customCacheDir.isNotEmpty) return storage.customCacheDir;
    try {
      final mediaPath = await DiskBlockCache.instance.currentCacheDirectoryPath();
      return Directory(mediaPath).parent.path;
    } catch (_) {
      return storage.dataDirectory.path;
    }
  }

  static Future<void> openDirectoryInExplorer(String path) async {
    final trimmed = path.trim();
    if (trimmed.isEmpty || kIsWeb) return;
    try {
      await Directory(trimmed).create(recursive: true);
    } catch (_) {}
    try {
      if (Platform.isWindows) {
        await Process.run('explorer', [trimmed]);
      } else if (Platform.isMacOS) {
        await Process.run('open', [trimmed]);
      } else if (Platform.isLinux) {
        await Process.run('xdg-open', [trimmed]);
      }
    } catch (_) {}
  }
}

class _WindowsMediaCacheAndRuntimeSection extends StatefulWidget {
  final StorageService storage;
  final VoidCallback onChanged;

  const _WindowsMediaCacheAndRuntimeSection({
    required this.storage,
    required this.onChanged,
  });

  @override
  State<_WindowsMediaCacheAndRuntimeSection> createState() =>
      _WindowsMediaCacheAndRuntimeSectionState();
}

class _WindowsMediaCacheAndRuntimeSectionState
    extends State<_WindowsMediaCacheAndRuntimeSection> {
  int _cacheBytes = 0;
  int _posterAndArtworkCacheBytes = 0;
  String _downloadDirPath = '';
  String _cacheDirPath = '';
  String _pathFeedback = '';
  bool _pathFeedbackError = false;
  bool _updatingPath = false;
  bool _clearingCache = false;
  late PythonRuntimeStatus _pythonStatus;
  bool _catPawNodeReady = false;
  String _catPawNodePath = '';
  Map<String, dynamic>? _webview2Status;

  static (bool, String) _probeCatPawNodeRuntime() {
    if (!Platform.isWindows) return (false, '');
    try {
      final appDir = File(Platform.resolvedExecutable).parent;
      final candidate = File('${appDir.path}\\data\\node\\node.exe');
      if (candidate.existsSync()) {
        return (true, candidate.path);
      }
    } catch (_) {}
    return (false, '');
  }

  @override
  void initState() {
    super.initState();
    _pythonStatus = PythonSourceHost.desktopRuntimeStatus();
    final (nodeReady, nodePath) = _probeCatPawNodeRuntime();
    _catPawNodeReady = nodeReady;
    _catPawNodePath = nodePath;
    _downloadDirPath = widget.storage.customDownloadDir.isNotEmpty
        ? widget.storage.customDownloadDir
        : DownloadService.instance.rootPath;
    _cacheDirPath = widget.storage.customCacheDir;
    unawaited(_refreshStatus());
  }

  Future<void> _refreshStatus() async {
    final pyStatus = PythonSourceHost.desktopRuntimeStatus();
    final (nodeReady, nodePath) = _probeCatPawNodeRuntime();
    if (mounted) {
      setState(() {
        _pythonStatus = pyStatus;
        _catPawNodeReady = nodeReady;
        _catPawNodePath = nodePath;
      });
    }
    final webviewFuture = DesktopWebViewJsBridge.instance.getStatus().then((wv) {
      if (!mounted) return;
      setState(() => _webview2Status = wv);
    });
    final bytesFuture = DiskBlockCache.instance.currentCacheBytes().then((b) {
      if (!mounted) return;
      setState(() => _cacheBytes = b);
    });
    final artworkPosterFuture = Future.wait<int>([
      PosterLoader.diskCacheBytes(),
      HeroArtworkCoordinator.instance.diskCacheBytes(),
    ]).then((vals) {
      if (!mounted) return;
      setState(() => _posterAndArtworkCacheBytes = vals[0] + vals[1]);
    });
    final downloadDirFuture =
        DownloadService.instance.resolveCurrentRootPath().then((p) {
      if (!mounted || p.isEmpty) return;
      setState(() => _downloadDirPath = p);
    });
    final cacheDirFuture =
        WindowsStoragePathsHelper.resolveCurrentCacheRootPath(widget.storage)
            .then((p) {
      if (!mounted || p.isEmpty) return;
      setState(() => _cacheDirPath = p);
    });
    await Future.wait<void>([
      webviewFuture,
      bytesFuture,
      artworkPosterFuture,
      downloadDirFuture,
      cacheDirFuture,
    ]);
  }

  Future<void> _pickDownloadDirectory() async {
    if (_updatingPath) return;
    final picked = await WindowsStoragePathsHelper.pickDirectory(
      dialogTitle: '选择离线下载保存目录',
      initialDirectory: _downloadDirPath,
    );
    if (picked == null || picked.trim().isEmpty) return;
    setState(() {
      _updatingPath = true;
      _pathFeedback = '';
      _pathFeedbackError = false;
    });
    try {
      final resolved = await WindowsStoragePathsHelper.applyCustomDownloadDir(
        widget.storage,
        picked,
      );
      if (mounted) {
        setState(() {
          _downloadDirPath = resolved;
          _pathFeedback = '离线下载目录已切换至：$resolved';
          _pathFeedbackError = false;
        });
      }
      widget.onChanged();
    } catch (e) {
      if (mounted) {
        setState(() {
          _pathFeedback = CmsClient.cleanErrorMessage(e);
          _pathFeedbackError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _updatingPath = false);
    }
  }

  Future<void> _resetDownloadDirectory() async {
    if (_updatingPath) return;
    setState(() {
      _updatingPath = true;
      _pathFeedback = '';
      _pathFeedbackError = false;
    });
    try {
      final resolved = await WindowsStoragePathsHelper.applyCustomDownloadDir(
        widget.storage,
        null,
      );
      if (mounted) {
        setState(() {
          _downloadDirPath = resolved;
          _pathFeedback = '离线下载目录已恢复默认位置';
          _pathFeedbackError = false;
        });
      }
      widget.onChanged();
    } catch (e) {
      if (mounted) {
        setState(() {
          _pathFeedback = CmsClient.cleanErrorMessage(e);
          _pathFeedbackError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _updatingPath = false);
    }
  }

  Future<void> _pickCacheDirectory() async {
    if (_updatingPath) return;
    final picked = await WindowsStoragePathsHelper.pickDirectory(
      dialogTitle: '选择缓存存储目录',
      initialDirectory: _cacheDirPath,
    );
    if (picked == null || picked.trim().isEmpty) return;
    setState(() {
      _updatingPath = true;
      _pathFeedback = '';
      _pathFeedbackError = false;
    });
    try {
      final resolved = await WindowsStoragePathsHelper.applyCustomCacheDir(
        widget.storage,
        picked,
      );
      await _refreshStatus();
      if (mounted) {
        setState(() {
          _cacheDirPath = resolved;
          _pathFeedback = '缓存目录已切换至：$resolved（新缓存将写入该位置）';
          _pathFeedbackError = false;
        });
      }
      widget.onChanged();
    } catch (e) {
      if (mounted) {
        setState(() {
          _pathFeedback = CmsClient.cleanErrorMessage(e);
          _pathFeedbackError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _updatingPath = false);
    }
  }

  Future<void> _resetCacheDirectory() async {
    if (_updatingPath) return;
    setState(() {
      _updatingPath = true;
      _pathFeedback = '';
      _pathFeedbackError = false;
    });
    try {
      final resolved = await WindowsStoragePathsHelper.applyCustomCacheDir(
        widget.storage,
        null,
      );
      await _refreshStatus();
      if (mounted) {
        setState(() {
          _cacheDirPath = resolved;
          _pathFeedback = '缓存目录已恢复默认位置';
          _pathFeedbackError = false;
        });
      }
      widget.onChanged();
    } catch (e) {
      if (mounted) {
        setState(() {
          _pathFeedback = CmsClient.cleanErrorMessage(e);
          _pathFeedbackError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _updatingPath = false);
    }
  }

  static String _formatBytes(int bytes) {
    if (bytes <= 0) return '0 B';
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1024 * 1024) {
      return '${(bytes / 1024).toStringAsFixed(1)} KB';
    }
    if (bytes < 1024 * 1024 * 1024) {
      return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    }
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
  }

  static String _cacheOptionLabel(int mb) {
    if (mb <= 0) return '关闭';
    if (mb == StorageService.defaultDiskCacheMaxMb) return '$mb MB（默认）';
    if (mb >= 1024) return '${mb ~/ 1024} GB';
    return '$mb MB';
  }

  @override
  Widget build(BuildContext context) {
    final wv = _webview2Status;
    final wvReady = wv?['available'] == true;
    final wvVersion = (wv?['version'] ?? '').toString();
    final wvReason = (wv?['reason'] ?? 'checking').toString();
    final pySummary = _pythonStatus.ready
        ? '已就绪 · CPython ${_pythonStatus.version}'
        : '未就绪 (${_pythonStatus.reason})';
    final wvSummary = wv == null
        ? '正在检测…'
        : (wvReady
            ? '已就绪${wvVersion.isNotEmpty ? " · v$wvVersion" : ""}'
            : '不可用 ($wvReason)');
    final hasCustomDownload = widget.storage.customDownloadDir.isNotEmpty;
    final hasCustomCache = widget.storage.customCacheDir.isNotEmpty;
    final totalCacheBytes = _cacheBytes + _posterAndArtworkCacheBytes;

    Widget buildStoragePathTile({
      required Key key,
      required Key pathKey,
      required Key pickKey,
      required Key resetKey,
      required IconData icon,
      required String title,
      required String pathText,
      required bool isCustom,
      required VoidCallback onPick,
      required VoidCallback onOpen,
      required VoidCallback onReset,
    }) {
      return Padding(
        key: key,
        padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
        child: LayoutBuilder(
          builder: (ctx, constraints) {
            final compact = constraints.maxWidth < 560;
            final info = Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Padding(
                  padding: const EdgeInsets.only(top: 2),
                  child: Icon(icon, size: 20, color: winMuted(ctx)),
                ),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Wrap(
                        spacing: 8,
                        runSpacing: 4,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          Text(
                            title,
                            style: TextStyle(
                              color: winInk(ctx),
                              fontSize: 14,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                          Text(
                            isCustom ? '自定义' : '默认',
                            style: TextStyle(
                              color: isCustom ? winAccent(ctx) : winMuted(ctx),
                              fontSize: 11.5,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 3),
                      Text(
                        pathText,
                        key: pathKey,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: winMuted(ctx),
                          fontSize: 12,
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            );
            final buttons = Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                WinButton(
                  '更改目录',
                  key: pickKey,
                  onPressed: _updatingPath ? null : onPick,
                ),
                if (DownloadService.instance.canOpenFolder)
                  WinButton(
                    '打开目录',
                    onPressed: onOpen,
                  ),
                if (isCustom)
                  WinButton(
                    '恢复默认',
                    key: resetKey,
                    onPressed: _updatingPath ? null : onReset,
                  ),
              ],
            );
            if (compact) {
              return Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  info,
                  const SizedBox(height: 10),
                  Padding(
                    padding: const EdgeInsets.only(left: 34),
                    child: buttons,
                  ),
                ],
              );
            }
            return Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                Expanded(child: info),
                const SizedBox(width: 12),
                buttons,
              ],
            );
          },
        ),
      );
    }

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        WinSettingsGroup(
          header: '缓存与下载位置',
          footer: '自定义路径仅保存在本机，不会覆盖其他设备配置；切换离线下载目录后，已完成的历史下载仍保留原路径可直接播放。',
          children: [
            buildStoragePathTile(
              key: const ValueKey('windows-settings-download-dir'),
              pathKey: const ValueKey('windows-settings-download-dir-path'),
              pickKey: const ValueKey('windows-settings-pick-download-dir'),
              resetKey: const ValueKey('windows-settings-reset-download-dir'),
              icon: CupertinoIcons.arrow_down_circle,
              title: '离线下载保存位置',
              pathText: _downloadDirPath.isNotEmpty
                  ? _downloadDirPath
                  : '系统默认下载目录 (Downloads\\Marco Movie)',
              isCustom: hasCustomDownload,
              onPick: _pickDownloadDirectory,
              onOpen: DownloadService.instance.openFolder,
              onReset: _resetDownloadDirectory,
            ),
            buildStoragePathTile(
              key: const ValueKey('windows-settings-cache-dir'),
              pathKey: const ValueKey('windows-settings-cache-dir-path'),
              pickKey: const ValueKey('windows-settings-pick-cache-dir'),
              resetKey: const ValueKey('windows-settings-reset-cache-dir'),
              icon: CupertinoIcons.folder,
              title: '媒体与海报缓存位置',
              pathText: _cacheDirPath.isNotEmpty
                  ? _cacheDirPath
                  : '系统默认缓存目录 (LocalAppData\\MarcoMovie\\cache)',
              isCustom: hasCustomCache,
              onPick: _pickCacheDirectory,
              onOpen: () => WindowsStoragePathsHelper.openDirectoryInExplorer(
                _cacheDirPath,
              ),
              onReset: _resetCacheDirectory,
            ),
            if (_pathFeedback.isNotEmpty)
              Padding(
                padding: const EdgeInsets.fromLTRB(18, 0, 18, 12),
                child: Text(
                  _pathFeedback,
                  key: const ValueKey('windows-settings-path-feedback'),
                  style: TextStyle(
                    color: _pathFeedbackError
                        ? AppleColors.systemRed
                        : AppleColors.systemGreen,
                    fontSize: 12,
                  ),
                ),
              ),
          ],
        ),
        const SizedBox(height: 22),
        WinSettingsGroup(
          header: '媒体磁盘块缓存',
          footer: '点播直链按 256 KiB 对齐分块落盘缓存，加速拖动回放并降低网盘/直链重复拉流。',
          children: [
            Padding(
              key: const ValueKey('windows-settings-disk-cache'),
              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Icon(CupertinoIcons.archivebox,
                          size: 20, color: winMuted(context)),
                      const SizedBox(width: 14),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              '媒体磁盘块缓存上限',
                              style: TextStyle(
                                color: winInk(context),
                                fontSize: 14,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            const SizedBox(height: 3),
                            Text(
                              '当前已用空间：${_formatBytes(_cacheBytes)}'
                              '${_posterAndArtworkCacheBytes > 0 ? ' · 海报/艺术字 ${_formatBytes(_posterAndArtworkCacheBytes)}（共 ${_formatBytes(totalCacheBytes)}）' : ''}',
                              key: const ValueKey(
                                  'windows-settings-disk-cache-used'),
                              style: TextStyle(
                                color: winMuted(context),
                                fontSize: 12,
                              ),
                            ),
                          ],
                        ),
                      ),
                      WinButton(
                        _clearingCache ? '清理中…' : '一键清理缓存',
                        key: const ValueKey('windows-settings-clear-disk-cache'),
                        onPressed: _clearingCache
                            ? null
                            : () async {
                                setState(() => _clearingCache = true);
                                try {
                                  await DiskBlockCache.instance
                                      .clearDiskCache();
                                  await PosterLoader.clearCache();
                                  await HeroArtworkCoordinator.instance
                                      .clearCache();
                                  await _refreshStatus();
                                } finally {
                                  if (mounted) {
                                    setState(() => _clearingCache = false);
                                  }
                                }
                              },
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      for (final mb
                          in StorageService.allowedDiskCacheMbOptions)
                        WinButton(
                          _cacheOptionLabel(mb),
                          key: ValueKey('win-setting-disk-cache-$mb'),
                          selected: widget.storage.diskCacheMaxMb == mb,
                          onPressed: () async {
                            await widget.storage.setDiskCacheMaxMb(mb);
                            await DiskBlockCache.instance.setMaxMegabytes(mb);
                            await _refreshStatus();
                            widget.onChanged();
                          },
                        ),
                    ],
                  ),
                ],
              ),
            ),
          ],
        ),
        const SizedBox(height: 22),
        WinSettingsGroup(
          header: '运行环境状态',
          footer: 'CatPaw / DRPY Node.js 引擎用于本地运行猫源与 JS/本地规则包；Python 3.11 原生引擎用于社区 .py 片源；Edge WebView2 负责 Stage-3 动态网页嗅探。',
          children: [
            WinSettingsRow(
              key: const ValueKey('windows-runtime-catpaw-status'),
              title: 'CatPaw / DRPY 本机运行引擎 (Node.js)',
              subtitle: _catPawNodePath.isNotEmpty
                  ? _catPawNodePath
                  : '随包隔离 Node.js 运行时（兼容猫源、DRPY JS 与本地规则包）',
              value: _catPawNodeReady ? '已就绪 · 内置 Node' : '未检测到组件',
              icon: CupertinoIcons.cube_box,
              trailing: Icon(
                _catPawNodeReady
                    ? CupertinoIcons.checkmark_circle_fill
                    : CupertinoIcons.exclamationmark_circle,
                size: 18,
                color: _catPawNodeReady
                    ? AppleColors.systemGreen
                    : winMuted(context),
              ),
              onTap: _refreshStatus,
            ),
            WinSettingsRow(
              key: const ValueKey('windows-runtime-python-status'),
              title: 'Python 3.11 原生引擎',
              subtitle: _pythonStatus.executablePath?.isNotEmpty == true
                  ? _pythonStatus.executablePath
                  : '随包免安装隔离运行时 (requests / lxml / pyquery / pycryptodome)',
              value: pySummary,
              icon: CupertinoIcons.chevron_left_slash_chevron_right,
              trailing: Icon(
                _pythonStatus.ready
                    ? CupertinoIcons.checkmark_circle_fill
                    : CupertinoIcons.exclamationmark_circle,
                size: 18,
                color: _pythonStatus.ready
                    ? AppleColors.systemGreen
                    : winMuted(context),
              ),
              onTap: _refreshStatus,
            ),
            WinSettingsRow(
              key: const ValueKey('windows-runtime-webview2-status'),
              title: 'Edge WebView2 动态嗅探引擎',
              subtitle: wvReady && (wv?['userDataDir'] ?? '').toString().isNotEmpty
                  ? (wv!['userDataDir']).toString()
                  : '系统 Evergreen Runtime 离屏嗅探与异步 DOM/JS 兜底',
              value: wvSummary,
              icon: CupertinoIcons.globe,
              trailing: Icon(
                wvReady
                    ? CupertinoIcons.checkmark_circle_fill
                    : CupertinoIcons.exclamationmark_circle,
                size: 18,
                color: wvReady ? AppleColors.systemGreen : winMuted(context),
              ),
              onTap: _refreshStatus,
            ),
          ],
        ),
      ],
    );
  }
}

/// Sleek 16:9 horizontal Continue-Watching filmstrip card with hover play badge
/// and warm champagne-gold watch progress rail.
class _WinContinueWatchingCard extends StatefulWidget {
  final WatchHistoryEntry entry;
  final String? caption;
  final String posterUrl;
  final bool isPrivate;
  final bool compact;
  final VoidCallback onTap;

  const _WinContinueWatchingCard({
    required this.entry,
    this.caption,
    required this.posterUrl,
    required this.isPrivate,
    this.compact = false,
    required this.onTap,
  });

  @override
  State<_WinContinueWatchingCard> createState() =>
      _WinContinueWatchingCardState();
}

class _WinContinueWatchingCardState extends State<_WinContinueWatchingCard> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final e = widget.entry;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: SizedBox(
          width: widget.compact ? 176 : 224,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              AnimatedScale(
                scale: _hovered ? 1.022 : 1.0,
                duration: WinFluentTokens.standardMotion,
                curve: WinFluentTokens.crispCurve,
                child: AnimatedContainer(
                  duration: WinFluentTokens.fastMotion,
                  height: widget.compact ? 86 : 122,
                  decoration: BoxDecoration(
                    color: t.cardSurface,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(
                      color: _hovered
                          ? t.accent.withValues(alpha: 0.55)
                          : t.strokeSubtle,
                      width: 1,
                    ),
                    boxShadow: <BoxShadow>[
                      BoxShadow(
                        color: Colors.black.withValues(
                          alpha: _hovered ? 0.42 : (t.dark ? 0.24 : 0.08),
                        ),
                        blurRadius: _hovered ? 20 : 10,
                        offset: Offset(0, _hovered ? 8 : 4),
                      ),
                    ],
                  ),
                  clipBehavior: Clip.antiAlias,
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      LandscapePosterImage(
                        url: widget.posterUrl,
                        title: widget.isPrivate ? '' : e.title,
                        allowExternalLookup: !widget.isPrivate,
                        placeholder: ColoredBox(
                          color: t.controlFill,
                          child: Center(
                            child: Icon(
                              CupertinoIcons.film,
                              color: t.inkTertiary,
                              size: 24,
                            ),
                          ),
                        ),
                      ),
                      const Positioned.fill(
                        child: DecoratedBox(
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.bottomCenter,
                              end: Alignment.topCenter,
                              colors: <Color>[
                                Color(0xBB0D0C0A),
                                Color(0x180D0C0A),
                                Color(0x000D0C0A),
                              ],
                              stops: <double>[0.0, 0.42, 0.8],
                            ),
                          ),
                        ),
                      ),
                      // Subtle play emblem on hover
                      Center(
                        child: AnimatedOpacity(
                          opacity: _hovered ? 1.0 : 0.0,
                          duration: WinFluentTokens.fastMotion,
                          child: Container(
                            width: 38,
                            height: 38,
                            alignment: Alignment.center,
                            decoration: const BoxDecoration(
                              color: Color(0xE8F5F0E8),
                              shape: BoxShape.circle,
                            ),
                            child: const Padding(
                              padding: EdgeInsets.only(left: 2),
                              child: Icon(
                                CupertinoIcons.play_fill,
                                size: 16,
                                color: Color(0xFF141210),
                              ),
                            ),
                          ),
                        ),
                      ),
                      if (e.episode.trim().isNotEmpty)
                        Positioned(
                          left: 9,
                          bottom: 9,
                          right: 9,
                          child: Text(
                            widget.caption ?? WindowsEpisodes.caption(e.episode.trim()),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: Color(0xE8F5F0E8),
                              fontSize: 11,
                              fontWeight: FontWeight.w500,
                            ),
                          ),
                        ),
                      if (e.progressFraction > 0.01)
                        Positioned(
                          left: 0,
                          right: 0,
                          bottom: 0,
                          child: LinearProgressIndicator(
                            value: e.progressFraction,
                            minHeight: 3,
                            color: t.accent,
                            backgroundColor: const Color(0x38FFFFFF),
                          ),
                        ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 8),
              Text(
                e.title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: _hovered ? t.accent : t.inkPrimary,
                  fontWeight: FontWeight.w600,
                  fontSize: 13.5,
                ),
              ),
              const SizedBox(height: 2),
              Text(
                e.progressFraction > 0.01
                    ? '已观看 ${(e.progressFraction * 100).round()}%'
                    : '继续播放',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: t.inkTertiary,
                  fontSize: 11.5,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Gallery-grade artwork-first poster card with zero outer wireframe chrome,
/// GPU-only hover scale lift, warm champagne rim glow, and translucent play cue.
class _WinFluentPosterCard extends StatefulWidget {
  final CmsVideo video;
  final CmsSite site;
  final bool landscape;
  final bool isPrivate;
  final String subtitleMode;
  final VoidCallback? onHoverPrefetch;
  final VoidCallback onTap;

  const _WinFluentPosterCard({
    required this.video,
    required this.site,
    required this.landscape,
    required this.isPrivate,
    required this.subtitleMode,
    this.onHoverPrefetch,
    required this.onTap,
  });

  @override
  State<_WinFluentPosterCard> createState() => _WinFluentPosterCardState();
}

class _WinFluentPosterCardState extends State<_WinFluentPosterCard> {
  bool _hovered = false;
  bool _prefetched = false;
  Timer? _hoverPrefetchTimer;

  @override
  void dispose() {
    _hoverPrefetchTimer?.cancel();
    super.dispose();
  }

  void _onHoverEnter() {
    setState(() => _hovered = true);
    if (_prefetched || widget.onHoverPrefetch == null) return;
    _hoverPrefetchTimer?.cancel();
    _hoverPrefetchTimer = Timer(const Duration(milliseconds: 180), () {
      if (!mounted || !_hovered || _prefetched) return;
      _prefetched = true;
      widget.onHoverPrefetch?.call();
    });
  }

  void _onHoverExit() {
    _hoverPrefetchTimer?.cancel();
    setState(() => _hovered = false);
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final v = widget.video;
    final sub = switch (widget.subtitleMode) {
      'none' => '',
      'site' => widget.site.name,
      'year_area' => [v.year, v.area, v.tag]
          .where((s) => s.isNotEmpty)
          .join(' · '),
      _ => v.remarks.isEmpty ? widget.site.name : v.remarks,
    };

    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => _onHoverEnter(),
      onExit: (_) => _onHoverExit(),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            AspectRatio(
              aspectRatio: widget.landscape ? 16 / 9 : 2 / 3,
              child: AnimatedScale(
                scale: _hovered ? 1.028 : 1.0,
                duration: WinFluentTokens.standardMotion,
                curve: WinFluentTokens.crispCurve,
                child: AnimatedContainer(
                  duration: WinFluentTokens.fastMotion,
                  curve: WinFluentTokens.crispCurve,
                  decoration: BoxDecoration(
                    color: t.cardSurface,
                    borderRadius:
                        BorderRadius.circular(WinFluentTokens.radiusPoster),
                    border: Border.all(
                      color: _hovered
                          ? t.accent.withValues(alpha: 0.65)
                          : t.strokeSubtle,
                      width: 1.0,
                    ),
                    boxShadow: <BoxShadow>[
                      BoxShadow(
                        color: Colors.black.withValues(
                          alpha: _hovered ? 0.45 : (t.dark ? 0.24 : 0.08),
                        ),
                        blurRadius: _hovered ? 24 : 10,
                        offset: Offset(0, _hovered ? 10 : 4),
                      ),
                    ],
                  ),
                  clipBehavior: Clip.antiAlias,
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      PosterImage(
                        url: v.poster,
                        title: widget.isPrivate ? '' : v.title,
                        year: v.year,
                        isPrivate: widget.isPrivate,
                        placeholder: DecoratedBox(
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.topLeft,
                              end: Alignment.bottomRight,
                              colors: t.dark
                                  ? const <Color>[
                                      Color(0xFF211E1A),
                                      Color(0xFF151311),
                                    ]
                                  : const <Color>[
                                      Color(0xFFEEE8DF),
                                      Color(0xFFE3DBD0),
                                    ],
                            ),
                          ),
                          child: Center(
                            child: Icon(
                              CupertinoIcons.film,
                              color: t.inkTertiary.withValues(alpha: 0.55),
                              size: 28,
                            ),
                          ),
                        ),
                      ),
                      // Subtle bottom vignette for crisp remarks readability
                      const Positioned(
                        left: 0,
                        right: 0,
                        bottom: 0,
                        height: 54,
                        child: DecoratedBox(
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.bottomCenter,
                              end: Alignment.topCenter,
                              colors: <Color>[
                                Color(0xB80E0C0A),
                                Color(0x000E0C0A),
                              ],
                            ),
                          ),
                        ),
                      ),
                      if (v.remarks.trim().isNotEmpty)
                        Positioned(
                          right: 8,
                          bottom: 7,
                          left: 8,
                          child: Text(
                            v.remarks.trim(),
                            maxLines: 1,
                            textAlign: TextAlign.right,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: Color(0xF0FAF6F0),
                              fontSize: 10.5,
                              fontWeight: FontWeight.w600,
                              shadows: <Shadow>[
                                Shadow(color: Color(0xAA000000), blurRadius: 4),
                              ],
                            ),
                          ),
                        ),
                      // Hover warm ivory circular play cue
                      Center(
                        child: AnimatedOpacity(
                          opacity: _hovered ? 1.0 : 0.0,
                          duration: WinFluentTokens.fastMotion,
                          child: Container(
                            width: 40,
                            height: 40,
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              color: const Color(0xEAF5F0E8),
                              shape: BoxShape.circle,
                              boxShadow: <BoxShadow>[
                                BoxShadow(
                                  color: Colors.black.withValues(alpha: 0.38),
                                  blurRadius: 14,
                                  offset: const Offset(0, 4),
                                ),
                              ],
                            ),
                            child: const Padding(
                              padding: EdgeInsets.only(left: 2),
                              child: Icon(
                                CupertinoIcons.play_fill,
                                size: 17,
                                color: Color(0xFF141210),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
            const SizedBox(height: 9),
            Text(
              v.title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: _hovered ? t.accent : t.inkPrimary,
                fontWeight: FontWeight.w600,
                fontSize: 13.5,
                letterSpacing: -0.1,
              ),
            ),
            if (sub.isNotEmpty) ...[
              const SizedBox(height: 3),
              Text(
                sub,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: t.inkTertiary,
                  fontSize: 11.5,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// Compact bottom floating toast for Windows search source failure notices.
///
/// Replaces the old tall inline error list above search results so the poster
/// grid starts immediately underneath the site filter chips. Automatically
/// fades out after [autoDismissDuration] (pausing while hovered) and retains
/// one-click verification when any source requires human verification.
class WindowsSearchNoticeToast extends StatefulWidget {
  final int searchEpoch;
  final Map<String, String> notices;
  final Map<String, CmsSite> verificationSites;
  final CmsClient client;
  final ValueChanged<CmsSite> onVerified;
  final VoidCallback? onDetails;
  final Duration autoDismissDuration;

  const WindowsSearchNoticeToast({
    super.key,
    required this.searchEpoch,
    required this.notices,
    required this.verificationSites,
    required this.client,
    required this.onVerified,
    this.onDetails,
    this.autoDismissDuration = const Duration(milliseconds: 4200),
  });

  @override
  State<WindowsSearchNoticeToast> createState() =>
      _WindowsSearchNoticeToastState();
}

class _WindowsSearchNoticeToastState extends State<WindowsSearchNoticeToast> {
  Timer? _hideTimer;
  bool _visible = false;
  bool _hovered = false;
  String _lastSignature = '';
  int _lastEpoch = -1;
  List<MapEntry<String, String>> _snapshotEntries = const [];

  @override
  void initState() {
    super.initState();
    _syncNotices(initial: true);
  }

  @override
  void didUpdateWidget(covariant WindowsSearchNoticeToast oldWidget) {
    super.didUpdateWidget(oldWidget);
    _syncNotices(initial: false);
  }

  String _computeSignature(Map<String, String> map) {
    if (map.isEmpty) return '';
    return map.entries.map((e) => '${e.key}=${e.value}').join('\n');
  }

  void _syncNotices({required bool initial}) {
    final sig = _computeSignature(widget.notices);
    if (widget.notices.isEmpty) {
      _hideTimer?.cancel();
      _hideTimer = null;
      _snapshotEntries = const [];
      _lastSignature = '';
      _lastEpoch = widget.searchEpoch;
      if (_visible) {
        if (initial) {
          _visible = false;
        } else {
          setState(() => _visible = false);
        }
      }
      return;
    }

    if (sig != _lastSignature || widget.searchEpoch != _lastEpoch) {
      _lastSignature = sig;
      _lastEpoch = widget.searchEpoch;
      _snapshotEntries = widget.notices.entries.toList(growable: false);
      if (initial) {
        _visible = true;
      } else {
        setState(() => _visible = true);
      }
      _restartTimer();
    }
  }

  void _restartTimer() {
    _hideTimer?.cancel();
    if (_hovered) return;
    final hasVerify = widget.verificationSites.isNotEmpty;
    final delay = hasVerify
        ? widget.autoDismissDuration + const Duration(milliseconds: 2200)
        : widget.autoDismissDuration;
    _hideTimer = Timer(delay, () {
      if (mounted && !_hovered) {
        setState(() => _visible = false);
      }
    });
  }

  void _dismissNow() {
    _hideTimer?.cancel();
    _hideTimer = null;
    if (mounted && _visible) {
      setState(() => _visible = false);
    }
  }

  void _showAllNoticesDialog(BuildContext context) {
    final entries = _snapshotEntries;
    if (entries.isEmpty) return;
    unawaited(
      showWinFluentDialog<void>(
        context: context,
        title: '搜索片源提示（${entries.length}）',
        subtitle: '部分片源当前连接失败或请求超时，不影响其他已返回结果的片源',
        maxWidth: 560,
        maxHeight: 440,
        builder: (ctx) => ListView.separated(
          shrinkWrap: true,
          itemCount: entries.length,
          separatorBuilder: (_, __) => Divider(
            height: 12,
            color: winSurfaceBorder(ctx),
          ),
          itemBuilder: (ctx, idx) {
            final entry = entries[idx];
            final site = widget.verificationSites[entry.key];
            return Row(
              children: [
                Icon(
                  CupertinoIcons.exclamationmark_triangle_fill,
                  size: 14,
                  color: WinFluentTokens.of(ctx).warning,
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    entry.value,
                    style: TextStyle(
                      color: winInk(ctx),
                      fontSize: 13,
                      height: 1.4,
                    ),
                  ),
                ),
                if (site != null) ...[
                  const SizedBox(width: 8),
                  SourceVerificationButton(
                    client: widget.client,
                    site: site,
                    onVerified: () async {
                      widget.onVerified(site);
                    },
                  ),
                ],
              ],
            );
          },
        ),
      ),
    );
  }

  @override
  void dispose() {
    _hideTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_snapshotEntries.isEmpty) return const SizedBox.shrink();
    final t = WinFluentTokens.of(context);
    final isDark = winDark(context);
    final count = _snapshotEntries.length;
    final latest = _snapshotEntries.last.value;
    final summary = count == 1
        ? latest
        : '$count 个片源暂时不可用 · $latest';
    final firstVerifySite = widget.verificationSites.values.isNotEmpty
        ? widget.verificationSites.values.first
        : null;

    return IgnorePointer(
      ignoring: !_visible,
      child: Center(
        child: AnimatedSlide(
          offset: _visible ? Offset.zero : const Offset(0, 0.35),
          duration: const Duration(milliseconds: 220),
          curve: Curves.easeOutCubic,
          child: AnimatedOpacity(
            opacity: _visible ? 1.0 : 0.0,
            duration: const Duration(milliseconds: 240),
            curve: Curves.easeOut,
            child: MouseRegion(
              onEnter: (_) {
                _hovered = true;
                _hideTimer?.cancel();
              },
              onExit: (_) {
                _hovered = false;
                if (_visible) _restartTimer();
              },
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 640),
                child: Container(
                  key: const ValueKey('windows-search-notice-toast'),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 14,
                    vertical: 9,
                  ),
                  decoration: BoxDecoration(
                    color: isDark
                        ? const Color(0xF01C1917)
                        : const Color(0xF5FFFDFA),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(
                      color: isDark
                          ? const Color(0x30E2BD82)
                          : const Color(0x269A6B2F),
                    ),
                    boxShadow: [
                      BoxShadow(
                        color: Colors.black.withValues(
                          alpha: isDark ? 0.45 : 0.14,
                        ),
                        blurRadius: 20,
                        offset: const Offset(0, 8),
                      ),
                    ],
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        CupertinoIcons.exclamationmark_circle_fill,
                        size: 16,
                        color: t.warning,
                      ),
                      const SizedBox(width: 9),
                      Flexible(
                        child: Text(
                          summary,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            color: t.inkPrimary,
                            fontSize: 12.5,
                            fontWeight: FontWeight.w500,
                          ),
                        ),
                      ),
                      if (firstVerifySite != null) ...[
                        const SizedBox(width: 8),
                        SourceVerificationButton(
                          client: widget.client,
                          key: ValueKey(widget.searchEpoch),
                          site: firstVerifySite,
                          onVerified: () async {
                            widget.onVerified(firstVerifySite);
                          },
                        ),
                      ],
                      if (count > 1 || widget.onDetails != null) ...[
                        const SizedBox(width: 6),
                        TextButton(
                          key: const ValueKey(
                            'windows-search-notice-toast-details',
                          ),
                          style: TextButton.styleFrom(
                            foregroundColor: t.accent,
                            padding: const EdgeInsets.symmetric(
                              horizontal: 8,
                              vertical: 4,
                            ),
                            minimumSize: Size.zero,
                            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                          ),
                          onPressed: widget.onDetails ?? () => _showAllNoticesDialog(context),
                          child: const Text(
                            '详情',
                            style: TextStyle(
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ],
                      const SizedBox(width: 2),
                      IconButton(
                        key: const ValueKey(
                          'windows-search-notice-toast-close',
                        ),
                        tooltip: '关闭提示',
                        constraints: const BoxConstraints.tightFor(
                          width: 24,
                          height: 24,
                        ),
                        padding: EdgeInsets.zero,
                        icon: Icon(
                          CupertinoIcons.xmark,
                          size: 13,
                          color: t.inkTertiary,
                        ),
                        onPressed: _dismissNow,
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
