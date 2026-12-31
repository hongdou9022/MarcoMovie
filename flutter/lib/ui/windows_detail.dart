part of 'detail_screen.dart';

extension _WindowsDetail on _DetailScreenState {
  static const Color _cinemaCanvas = Color(0xFF0E0D0C);
  static const Color _cinemaBorder = Color(0x1CFFF7EB);
  static const Color _cinemaMuted = Color(0xB8E6DFD5);

  String _cleanWindowsSynopsis(String raw) {
    var text = raw.replaceAll(RegExp('<[^>]+>'), '').trim();
    if (text.isEmpty) return '';
    // Many CMS sources emit "short preview...[展开全部] full synopsis..."
    final expandMatch = RegExp(r'\[展开全部\]|【展开全部】').firstMatch(text);
    if (expandMatch != null) {
      final before = text.substring(0, expandMatch.start).trim();
      final after = text.substring(expandMatch.end).trim();
      if (after.length >= before.length && after.isNotEmpty) {
        text = after;
      } else {
        text = '$before $after'.trim();
      }
    }
    text = text
        .replaceAll(RegExp(r'【(?:玩偶哥哥|木偶|雷鲸|欧歌|闪电|多多|蜡笔)[^】]{0,12}】'), '')
        .replaceAll(RegExp(r'\s{2,}'), ' ')
        .trim();
    return text;
  }

  Widget _buildWindowsDetail(BuildContext context) {
    final saved = _findBookmark();
    final bookmark = widget.storage.windowsLibrary?.owns(_activeSite.key) == true ||
            _video.lines.isNotEmpty && saved?.line ==
                _video
                    .lines[_selectedLine.clamp(0, _video.lines.length - 1)].name
        ? saved
        : null;
    final hasCastSection =
        _video.actor.trim().isNotEmpty || _publicLookupTitle.trim().isNotEmpty;

    return Scaffold(
      backgroundColor: _cinemaCanvas,
      body: ColoredBox(
        color: _cinemaCanvas,
        child: LayoutBuilder(
          builder: (context, box) {
            final pad = box.maxWidth >= 1100 ? 40.0 : (box.maxWidth >= 820 ? 28.0 : 20.0);
            final compact = box.maxWidth < 820;
            final topInset = MediaQuery.paddingOf(context).top;
            final double maxHeroH = math.max(280.0, box.maxHeight - 130.0);
            final double heroHeight = compact
                ? (box.maxHeight * 0.56).clamp(270.0, maxHeroH).toDouble()
                : (box.maxHeight * 0.64)
                    .clamp(math.min(390.0, maxHeroH), maxHeroH)
                    .toDouble();

            return Stack(
              children: [
                // Full-bleed scrollable cinema detail page starting at y = 0
                NotificationListener<ScrollNotification>(
                  onNotification: (notification) {
                    if (notification.metrics.axis == Axis.vertical) {
                      WindowsImmersiveFrame.updateScrollOffset(
                        notification.metrics.pixels,
                      );
                    }
                    return false;
                  },
                  child: ListView(
                    padding: const EdgeInsets.only(bottom: 48),
                    children: [
                      _windowsImmersiveHero(
                        context,
                        box: box,
                        pad: pad,
                        topInset: topInset,
                        heroHeight: heroHeight,
                        compact: compact,
                        bookmark: bookmark,
                      ),
                      Padding(
                        padding: EdgeInsets.fromLTRB(pad, 14, pad, 0),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            _windowsCollapsibleControlsPanel(bookmark),
                            if (hasCastSection)
                              CastAvatarSection(
                                title: _effectiveLookupTitle.isNotEmpty
                                    ? _effectiveLookupTitle
                                    : _video.title,
                                actorRaw: _video.actor,
                                year: _effectiveLookupYear,
                                doubanId: _effectiveDoubanId,
                                wantMotionComic: _effectiveWantMotionComic,
                                forceDark: true,
                                allowExternalLookup:
                                    !_activeSite.isEffectivelyPrivate,
                                padding: EdgeInsets.zero,
                                containerMargin: const EdgeInsets.only(top: 28),
                              ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
                // Floating translucent top navigation overlay over the full-bleed poster
                Positioned(
                  top: topInset + 14,
                  left: pad,
                  right: pad,
                  child: Row(
                    children: [
                      _windowsFloatingGlassButton(
                        label: '返回',
                        icon: CupertinoIcons.back,
                        onPressed: () => Navigator.of(context).pop(),
                      ),
                      const Spacer(),
                      ConstrainedBox(
                        constraints: BoxConstraints(
                          maxWidth: box.maxWidth * 0.45,
                        ),
                        child: Tooltip(
                          message: _aggregatedSources.length > 1
                              ? '${_activeSite.name}（已聚合 ${_aggregatedSources.length} 个来源）'
                              : _activeSite.name,
                          child: _windowsFloatingGlassButton(
                            label: _aggregatedSources.length > 1
                                ? '${_activeSite.name} · ${_aggregatedSources.length} 个来源'
                                : _activeSite.name,
                            icon: CupertinoIcons.layers_alt,
                            onPressed: _showSourcePickerSheet,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }

  Widget _windowsFloatingGlassButton({
    required String label,
    required IconData icon,
    required VoidCallback onPressed,
  }) {
    return TextButton.icon(
      onPressed: onPressed,
      style: TextButton.styleFrom(
        foregroundColor: const Color(0xFFFAF6F0),
        backgroundColor: const Color(0xA6141210),
        overlayColor: const Color(0x22FFF7EB),
        side: const BorderSide(color: Color(0x2EFFF7EB)),
        padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 10),
        shape: const StadiumBorder(),
        minimumSize: const Size(0, 38),
      ),
      icon: Icon(icon, size: 15),
      label: Text(
        label,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
        style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w500),
      ),
    );
  }

  Widget _windowsImmersiveHero(
    BuildContext context, {
    required BoxConstraints box,
    required double pad,
    required double topInset,
    required double heroHeight,
    required bool compact,
    required WatchHistoryEntry? bookmark,
  }) {
    final hasLines = !_loading && _video.lines.any((l) => l.episodes.isNotEmpty);
    final unifiedSlotsForCta = _unifiedEpisodeSlots();
    final hasAnyPlayable = hasLines || unifiedSlotsForCta.isNotEmpty;
    final activeLine = hasLines
        ? _video.lines[_selectedLine.clamp(0, _video.lines.length - 1)]
        : null;
    final profile = widget.storage.windowsCatalog;
    final flags = profile?.ratings;
    final scores = profile?.scores;
    final douban = flags?['douban'] == false ? null : _effectiveDoubanScore();
    final rt = flags?['rotten'] == false ? null : _effectiveRtScore();
    final specBadges =
        OhosRuntime.isOhos ? const <MediaBadge>[] : _specBadgesForHero(activeLine);
    final synopsis = _cleanWindowsSynopsis(_effectiveSeriesSynopsis());
    final metaLine = [_effectiveLookupYear, _video.area, _video.remarks]
        .where((s) => s.isNotEmpty)
        .join(' · ');
    final detailArtwork =
        _activeSite.isEffectivelyPrivate ? null : _windowsDetailArtwork;

    final library = widget.storage.windowsLibrary;
    final films = library?.filmsFor(_activeSite.key, _video.id) ?? const [];
    final selected = _activeSite.key == widget.site.key &&
            films.any((f) => f['id'] == widget.windowsMedia)
        ? widget.windowsMedia
        : null;
    final favorite = selected == null
        ? _isFavorite
        : library!.isFavorite('${_activeSite.key}\n${_video.id}', media: selected);
    final actionButtons = Wrap(
      spacing: 10,
      runSpacing: 8,
      children: [
        FilledButton.icon(
          style: FilledButton.styleFrom(
            backgroundColor: const Color(0xFFF5F0E8),
            foregroundColor: const Color(0xFF141210),
            padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 13),
            shape: const StadiumBorder(),
          ),
          onPressed: hasLines
              ? () => _playPrimaryAction(bookmark)
              : (unifiedSlotsForCta.isNotEmpty
                  ? () => _openPlayerForOffer(
                        unifiedSlotsForCta.first.preferredOffer(
                          preferredSiteKey: _activeSite.key,
                        ),
                      )
                  : (_loading ? null : _searchOtherSources)),
          icon: const Icon(CupertinoIcons.play_fill, size: 15),
          label: Text(
            hasAnyPlayable
                ? (bookmark != null && bookmark.resumePosition > 0
                    ? '继续观看'
                    : '立即播放')
                : (_loading ? '加载片源中…' : '搜索其他片源'),
            style: const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w700),
          ),
        ),
        _windowsHeroPillAction(
          label: favorite ? '已收藏' : '收藏',
          icon: favorite ? CupertinoIcons.heart_fill : CupertinoIcons.heart,
          active: favorite,
          onPressed: () async {
            final site = _activeSite, video = _video;
            final generation = widget.storage.windowsAccountChanged.value;
            bool current() => mounted && generation == widget.storage.windowsAccountChanged.value &&
                _activeSite.key == site.key && _video.id == video.id;
            try {
              if (library == null || !library.owns(site.key)) {
                final value = await widget.storage.toggleFavorite(site, video);
                if (current()) _updateWindowsState(() => _isFavorite = value);
                return;
              }
              String? media = selected;
              if (media == null && films.length > 1) {
                media = await showDialog<String>(
                  context: context,
                  builder: (ctx) => SimpleDialog(
                    title: const Text('选择要更改收藏的影片'),
                    children: [
                      for (final film in films)
                        SimpleDialogOption(
                          onPressed: () => Navigator.pop(ctx, film['id']),
                          child: Text([
                            film['title'],
                            if (film['scope']?['from'] != null)
                              "${film['scope']['from']} 至 ${film['scope']['to']}",
                            library.isFavorite('${site.key}\n${video.id}', media: film['id'])
                                ? '取消收藏' : '收藏',
                          ].join(' · ')),
                        ),
                    ],
                  ),
                );
                if (!current() || media == null || !library.active) return;
              }
              await library.toggle(site, video, media: media);
              if (current()) {
                _updateWindowsState(() => _isFavorite =
                    library.isFavorite('${site.key}\n${video.id}'));
              }
            } catch (error) {
              if (current()) _toast(error is FormatException ? error.message : '收藏未保存，请检查本机存储');
            }
          },
        ),
        _windowsHeroPillAction(
          key: const ValueKey('win-detail-cross-source-btn'),
          label: '全源换源',
          icon: CupertinoIcons.arrow_2_squarepath,
          onPressed: _searchOtherSources,
        ),
        if (widget.storage.windowsLibrary case final library? when library.owns(_activeSite.key))
          _windowsHeroPillAction(
            label: '关联影片',
            icon: CupertinoIcons.link,
            onPressed: () => showWindowsSources(context, library,site:_activeSite,video:_video),
          ),
        _windowsHeroPillAction(
          label: '下载',
          icon: CupertinoIcons.arrow_down_to_line,
          onPressed: _showDownloadSheet,
        ),
        _windowsHeroPillAction(
          label: '网盘账号',
          icon: CupertinoIcons.cloud,
          onPressed: () => showNetdiskAccountSheet(
            context,
            widget.storage,
            onChanged: () {
              if (mounted) _updateWindowsState(() {});
            },
          ),
        ),
      ],
    );

    final editorialInfo = Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        WindowsCinemaTitleArt(
          title: _video.title,
          semanticsKeySuffix: 'detail-${_video.id}',
          clearLogoPngBytes: detailArtwork?.clearLogoPngBytes,
          clearLogoDarkInk: detailArtwork?.clearLogoDarkInk ?? false,
          clearLogoIsLocalized: detailArtwork?.clearLogoIsLocalized ?? true,
          maxLogoHeight: compact ? 74.0 : 112.0,
          maxLogoWidth: compact ? 320.0 : 520.0,
          fontSize: compact ? 30.0 : 44.0,
          maxLines: 2,
        ),
        if (metaLine.isNotEmpty) ...[
          const SizedBox(height: 8),
          Text(
            metaLine,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(
              color: Color(0xE0FFFFFF),
              fontSize: 13.5,
              fontWeight: FontWeight.w500,
              height: 1.4,
            ),
          ),
        ],
        if ((douban != null && douban >= 2 && douban <= 10) ||
            (rt != null && rt >= 1 && rt <= 100) ||
            _effectiveWantMotionComic ||
            (_scrapeOverride != null &&
                (_scrapeOverride!.hasWorkBinding ||
                    _scrapeOverride!.hasEpisodeCalibration)) ||
            specBadges.isNotEmpty) ...[
          const SizedBox(height: 10),
          Wrap(
            spacing: 10,
            runSpacing: 6,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              if (_effectiveWantMotionComic)
                Container(
                  key: const ValueKey('detail-motion-comic-badge'),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 9,
                    vertical: 3.5,
                  ),
                  decoration: BoxDecoration(
                    color: const Color(0x3DFF9F0A),
                    borderRadius: BorderRadius.circular(6),
                    border: Border.all(color: const Color(0x80FF9F0A)),
                  ),
                  child: const Text(
                    '动态漫画',
                    style: TextStyle(
                      color: Color(0xFFFFE0A8),
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              if (scores != null && detailArtwork?.identity?.source == 'tmdb')
                FutureBuilder<Map<String, String>>(
                  key: ValueKey((scores, detailArtwork!.identity!.externalId)),
                  future: scores.lookup(detailArtwork.identity!),
                  builder: (context, snapshot) {
                    final data = snapshot.data;
                    if (data == null || widget.storage.windowsCatalog?.scores != scores) {
                      return const SizedBox.shrink();
                    }
                    return Wrap(spacing: 8, runSpacing: 4, children: [
                      for (final label in ['TMDB', 'MDBList', if (rt == null) '烂番茄'])
                        if (data[label] != null)
                          Text('$label ${data[label]}',
                            style: const TextStyle(color: Color(0xFFE0ECFB),
                                fontSize: 12, fontWeight: FontWeight.w600)),
                    ]);
                  },
                ),
              if (douban != null && douban >= 2 && douban <= 10)
                Container(
                  key: const ValueKey('detail-douban-badge'),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 9,
                    vertical: 3.5,
                  ),
                  decoration: BoxDecoration(
                    color: const Color(0x3630D158),
                    borderRadius: BorderRadius.circular(6),
                    border: Border.all(color: const Color(0x6630D158)),
                  ),
                  child: Text(
                    '豆瓣 ★ ${douban.toStringAsFixed(1)}',
                    style: const TextStyle(
                      color: Color(0xFFE9FBF0),
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              if (rt != null && rt >= 1 && rt <= 100)
                Container(
                  key: const ValueKey('detail-rt-badge'),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 9,
                    vertical: 3.5,
                  ),
                  decoration: BoxDecoration(
                    color: const Color(0x36FF453A),
                    borderRadius: BorderRadius.circular(6),
                    border: Border.all(color: const Color(0x66FF453A)),
                  ),
                  child: Text(
                    '烂番茄 $rt%',
                    style: const TextStyle(
                      color: Color(0xFFFFECEA),
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              if (specBadges.isNotEmpty)
                MediaBadgeRow(
                  badges: specBadges,
                  maxBadges: 5,
                  windowsSolid: true,
                ),
            ],
          ),
        ],
        if (synopsis.isNotEmpty && !compact) ...[
          const SizedBox(height: 12),
          Text(
            synopsis,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(
              color: Color(0xCCFFFFFF),
              fontSize: 13,
              height: 1.55,
            ),
          ),
        ],
        const SizedBox(height: 18),
        actionButtons,
        if (bookmark != null) ...[
          const SizedBox(height: 10),
          Text(
            '${WindowsEpisodes.caption(bookmark.episode)} · 已看 ${_formatBookmarkTime(bookmark.position)}',
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(
              color: Color(0xB8FFFFFF),
              fontSize: 12,
            ),
          ),
        ],
      ],
    );

    final double editorialMaxWidth = compact
        ? math.max(260.0, box.maxWidth - pad * 2)
        : math.min(680.0, box.maxWidth * 0.64);

    return SizedBox(
      width: double.infinity,
      height: heroHeight,
      child: Stack(
        fit: StackFit.expand,
        children: [
          // Seamless GPU alpha-dissolve mask (BlendMode.dstIn, zero blur)
          // melting the Detail Hero effortlessly into the canvas below.
          Positioned.fill(
            child: ShaderMask(
              key: const ValueKey('windows-detail-hero-seamless-mask'),
              blendMode: BlendMode.dstIn,
              shaderCallback: (Rect bounds) => const LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: <Color>[
                  Color(0xFFFFFFFF),
                  Color(0xFFFFFFFF),
                  Color(0xE8FFFFFF),
                  Color(0x9EFFFFFF),
                  Color(0x40FFFFFF),
                  Color(0x00FFFFFF),
                ],
                stops: <double>[0.0, 0.54, 0.70, 0.83, 0.93, 1.0],
              ).createShader(bounds),
              child: Stack(
                fit: StackFit.expand,
                children: [
                  Positioned.fill(
                    key: _transitionPosterKey,
                    child: _WindowsDetailHeroBackdrop(
                      key: const ValueKey('windows-detail-poster'),
                      title: _effectiveLookupTitle,
                      year: _effectiveLookupYear,
                      preferTv: _scrapeOverride?.isTv ??
                          HeroArtworkCoordinator.inferPreferTv(
                            title: _video.title,
                            remarks: _video.remarks,
                            tag: _video.tag,
                          ),
                      manualBackdropUrl: _effectiveBackdropUrl,
                      fallbackPosterUrl: _effectivePosterUrl,
                      isPrivate: _activeSite.isEffectivelyPrivate,
                      onLandscapeStatusChanged: (hasLandscape) {
                        if (mounted && _windowsHeroHasLandscape != hasLandscape) {
                          _updateWindowsState(
                            () => _windowsHeroHasLandscape = hasLandscape,
                          );
                        }
                      },
                      onArtworkResolved: (bundle) {
                        if (mounted && !identical(_windowsDetailArtwork, bundle)) {
                          _updateWindowsState(
                              () => _windowsDetailArtwork = bundle);
                        }
                      },
                    ),
                  ),
                  // Feather-light top gradient solely for floating back/source pills
                  const DecoratedBox(
                    decoration: BoxDecoration(
                      gradient: LinearGradient(
                        begin: Alignment.topCenter,
                        end: Alignment.bottomCenter,
                        colors: [
                          Color(0x520E0D0C),
                          Color(0x140E0D0C),
                          Color(0x000E0D0C),
                        ],
                        stops: [0.0, 0.11, 0.22],
                      ),
                    ),
                  ),
                  // Soft localized bottom-left radial cushion behind text/ClearLogo
                  const DecoratedBox(
                    decoration: BoxDecoration(
                      gradient: RadialGradient(
                        center: Alignment(-0.78, 0.86),
                        radius: 0.94,
                        colors: [
                          Color(0xA80E0D0C),
                          Color(0x4E0E0D0C),
                          Color(0x000E0D0C),
                        ],
                        stops: [0.0, 0.50, 1.0],
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
          // Editorial metadata & CTA lowered into the bottom content band
          Padding(
            padding: EdgeInsets.fromLTRB(
              pad,
              topInset + 64,
              pad,
              compact ? 22 : 34,
            ),
            child: Align(
              alignment: Alignment.bottomLeft,
              child: ConstrainedBox(
                constraints: BoxConstraints(
                  maxWidth: editorialMaxWidth,
                ),
                child: SingleChildScrollView(
                  physics: const ClampingScrollPhysics(),
                  child: editorialInfo,
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _windowsDetailErrorCard() {
    final err = _error ?? '读取详情失败';
    final isSoOrPluginLimited = _activeSite.isAndroidNativeRuntimeLimited ||
        err.contains('.so') ||
        err.contains('JAR') ||
        err.contains('蜘蛛网关') ||
        err.contains('扩展包');
    return Column(
      key: const ValueKey('windows-detail-error-card'),
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        _buildDetailError(),
        const SizedBox(height: 10),
        Wrap(
          spacing: 10,
          runSpacing: 8,
          alignment: WrapAlignment.center,
          children: [
            _windowsCinemaActionPill(
              '重试加载',
              icon: CupertinoIcons.refresh,
              onPressed: _loadDetail,
            ),
            _windowsCinemaActionPill(
              '全源换源',
              icon: CupertinoIcons.arrow_2_squarepath,
              onPressed: _searchOtherSources,
            ),
            if (isSoOrPluginLimited)
              _windowsCinemaActionPill(
                '配置 .so 网关 / 扩展',
                key: const ValueKey('windows-detail-open-spider-gateway-btn'),
                icon: CupertinoIcons.antenna_radiowaves_left_right,
                selected: true,
                onPressed: _openWindowsSpiderGatewayDialog,
              ),
          ],
        ),
      ],
    );
  }

  Future<void> _openWindowsSpiderGatewayDialog() async {
    var changed = false;
    await showDialog<void>(
      context: context,
      builder: (dlgCtx) => Dialog(
        backgroundColor: const Color(0xFF171512),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: _cinemaBorder),
        ),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 680, maxHeight: 760),
          child: Column(
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(22, 16, 14, 12),
                child: Row(
                  children: [
                    const Icon(
                      CupertinoIcons.antenna_radiowaves_left_right,
                      size: 18,
                      color: Color(0xFFE2BD82),
                    ),
                    const SizedBox(width: 10),
                    const Expanded(
                      child: Text(
                        '蜘蛛扩展与 .so 网关',
                        style: TextStyle(
                          color: Color(0xFFFAF6F0),
                          fontSize: 16,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                    IconButton(
                      tooltip: '关闭',
                      icon: const Icon(
                        CupertinoIcons.xmark,
                        size: 17,
                        color: _cinemaMuted,
                      ),
                      onPressed: () => Navigator.of(dlgCtx).pop(),
                    ),
                  ],
                ),
              ),
              const Divider(height: 1, color: _cinemaBorder),
              Expanded(
                child: SingleChildScrollView(
                  padding: const EdgeInsets.all(20),
                  child: Theme(
                    data: Theme.of(dlgCtx).copyWith(brightness: Brightness.dark),
                    child: CupertinoTheme(
                      data: CupertinoTheme.of(dlgCtx)
                          .copyWith(brightness: Brightness.dark),
                      child: SpiderExtensionsPanel(
                        storage: widget.storage,
                        client: widget.client,
                        sites: [_activeSite],
                        onChanged: () => changed = true,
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
                ),
              ),
            ],
          ),
        ),
      ),
    );
    if (changed && mounted) {
      unawaited(_loadDetail());
    }
  }

  Widget _windowsHeroPillAction({
    Key? key,
    required String label,
    required IconData icon,
    required VoidCallback onPressed,
    bool active = false,
  }) {
    return TextButton.icon(
      key: key,
      onPressed: onPressed,
      style: TextButton.styleFrom(
        foregroundColor:
            active ? const Color(0xFFE8C892) : const Color(0xFFF5F0E8),
        backgroundColor: active
            ? const Color(0x28E2BD82)
            : const Color(0x1EFFF7EB),
        overlayColor: const Color(0x24FFF7EB),
        side: BorderSide(
          color: active
              ? const Color(0x66E2BD82)
              : const Color(0x22FFF7EB),
        ),
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
        shape: const StadiumBorder(),
        minimumSize: const Size(0, 40),
      ),
      icon: Icon(icon, size: 15),
      label: Text(
        label,
        style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w500),
      ),
    );
  }

  Widget _windowsCinemaActionPill(
    String label, {
    Key? key,
    IconData? icon,
    bool selected = false,
    VoidCallback? onPressed,
  }) {
    return TextButton(
      key: key,
      onPressed: onPressed,
      style: TextButton.styleFrom(
        foregroundColor:
            selected ? const Color(0xFFF3DEC0) : const Color(0xFFEAE3D9),
        backgroundColor: selected
            ? const Color(0x2AE2BD82)
            : const Color(0x12FFF7EB),
        overlayColor: const Color(0x1CFFF7EB),
        side: BorderSide(
          color: selected ? const Color(0x66E2BD82) : _cinemaBorder,
        ),
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        shape: const StadiumBorder(),
        minimumSize: const Size(40, 38),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (icon != null) ...[
            Icon(icon, size: 14.5),
            const SizedBox(width: 6),
          ],
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 13,
                fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _windowsCollapsibleControlsPanel(WatchHistoryEntry? bookmark) {
    final hasLines = !_loading && _video.lines.any((l) => l.episodes.isNotEmpty);
    final unifiedSlots = _unifiedEpisodeSlots();
    final hasMultiOfferPool =
        _hasAggregatedMultiOfferDetails && unifiedSlots.isNotEmpty;
    final useUnifiedEpisodes = hasMultiOfferPool && !_windowsManualLineFilter;
    final hasAnyPlayable = hasLines || hasMultiOfferPool;
    final lineIndex =
        hasLines ? _selectedLine.clamp(0, _video.lines.length - 1) : 0;
    final activeLine = hasLines ? _video.lines[lineIndex] : null;
    final activeIndices =
        activeLine != null ? _activeEpisodeIndicesFor(activeLine) : const <int>[];
    final activeLineSpec = activeLine == null || OhosRuntime.isOhos
        ? ''
        : MediaBadges.formatDotJoined(
            _specBadgesForLineOnly(activeLine),
            maxBadges: 2,
          );
    final lineSummary = activeLine == null
        ? '暂无线路'
        : activeLineSpec.isEmpty
            ? activeLine.name
            : '${activeLine.name} · $activeLineSpec';
    final cleanSynopsis = _cleanWindowsSynopsis(_effectiveSeriesSynopsis());

    return Column(
      key: const ValueKey('windows-detail-controls-bar'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
          Wrap(
            spacing: 10,
            runSpacing: 10,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              if (hasAnyPlayable) ...[
                if (hasLines)
                  _windowsDrawerToggleButton(
                    key: const ValueKey('windows-detail-line-toggle'),
                    icon: CupertinoIcons.layers_alt,
                    label: _video.lines.length > 1
                        ? '线路：$lineSummary（共 ${_video.lines.length} 条）'
                        : '线路：$lineSummary',
                    expanded: _windowsLinesExpanded,
                    onPressed: () => _updateWindowsState(() {
                      _windowsLinesExpanded = !_windowsLinesExpanded;
                    }),
                  ),
                _windowsDrawerToggleButton(
                  key: const ValueKey('windows-detail-episode-toggle'),
                  icon: CupertinoIcons.square_grid_2x2,
                  label: useUnifiedEpisodes
                      ? '选集：全部来源（共 ${unifiedSlots.length} 集）'
                      : '选集：${_currentSeasonLabel(activeLine!)}（共 ${activeIndices.length} 集）',
                  expanded: _windowsEpisodesExpanded,
                  onPressed: () => _updateWindowsState(() {
                    _windowsEpisodesExpanded = !_windowsEpisodesExpanded;
                  }),
                ),
                _windowsCinemaActionPill(
                  _descending ? '倒序' : '正序',
                  icon: CupertinoIcons.sort_down,
                  onPressed: () {
                    _updateWindowsState(() {
                      _descending = !_descending;
                      _selectedPage = 0;
                    });
                    widget.storage.setEpisodesDescending(_descending);
                  },
                ),
                if (hasAnyPlayable) ...[
                  _windowsEpisodeViewSwitcher(autoExpand: true),
                  _windowsCinemaActionPill(
                    '全部剧集',
                    icon: CupertinoIcons.list_bullet,
                    onPressed: () => _showAllEpisodesGridSheet(bookmark),
                  ),
                ],
              ],
              _windowsCinemaActionPill(
                _aggregatedSources.length > 1
                    ? '切换片源 (${_aggregatedSources.length})'
                    : '切换片源',
                key: const ValueKey('windows-detail-switch-source-btn'),
                icon: CupertinoIcons.arrow_2_squarepath,
                onPressed: _showSourcePickerSheet,
              ),
              if (_hydratingAggregatedSources)
                const Padding(
                  padding: EdgeInsets.symmetric(horizontal: 6),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      SizedBox(
                        width: 12,
                        height: 12,
                        child: CircularProgressIndicator(
                          strokeWidth: 1.6,
                          color: Color(0xFF8AB8FF),
                        ),
                      ),
                      SizedBox(width: 6),
                      Text(
                        '正在补齐其他来源…',
                        style: TextStyle(color: _cinemaMuted, fontSize: 12),
                      ),
                    ],
                  ),
                ),
              if (!_activeSite.isEffectivelyPrivate)
                _windowsCinemaActionPill(
                  (_scrapeOverride != null &&
                          (_scrapeOverride!.hasWorkBinding ||
                              _scrapeOverride!.hasEpisodeCalibration))
                      ? '刮削匹配 · 已校准'
                      : '刮削匹配',
                  key: const ValueKey('windows-detail-scrape-btn'),
                  icon: CupertinoIcons.sparkles,
                  selected: _scrapeOverride != null &&
                      (_scrapeOverride!.hasWorkBinding ||
                          _scrapeOverride!.hasEpisodeCalibration),
                  onPressed: () => _openSeriesScrapeSheet(initialTab: 0),
                ),
              if (cleanSynopsis.isNotEmpty)
                _windowsDrawerToggleButton(
                  key: const ValueKey('windows-detail-synopsis-toggle'),
                  icon: CupertinoIcons.doc_text,
                  label: '剧情简介',
                  expanded: _windowsSynopsisExpanded,
                  onPressed: () => _updateWindowsState(() {
                    _windowsSynopsisExpanded = !_windowsSynopsisExpanded;
                  }),
                ),
            ],
          ),
          if (_loading)
            const Padding(
              padding: EdgeInsets.only(top: 14),
              child: LinearProgressIndicator(
                minHeight: 2,
                color: Color(0xFFE2BD82),
                backgroundColor: Color(0x22FFFFFF),
              ),
            ),
          if (_error != null)
            Padding(
              padding: const EdgeInsets.only(top: 14),
              child: WinPanel(dark: true, child: _windowsDetailErrorCard()),
            ),
          if (_video.sourceWarnings.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 14),
              child: WinPanel(dark: true, child: _buildSourceWarningsSection()),
            ),
          if (hasAnyPlayable) ...[
            // Collapsible Lines Drawer
            if (hasLines)
              AnimatedSize(
                duration: const Duration(milliseconds: 200),
                curve: Curves.easeOutCubic,
                alignment: Alignment.topCenter,
                child: _windowsLinesExpanded
                    ? Padding(
                        key: const ValueKey('windows-detail-lines-panel'),
                        padding: const EdgeInsets.only(top: 16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const Divider(height: 1, color: _cinemaBorder),
                            const SizedBox(height: 14),
                            Text(
                              '选择播放线路（${_activeSite.name}）',
                              style: const TextStyle(
                                color: _cinemaMuted,
                                fontSize: 12,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            const SizedBox(height: 10),
                            Wrap(
                              spacing: 8,
                              runSpacing: 8,
                              children: [
                                if (hasMultiOfferPool)
                                  _windowsCinemaActionPill(
                                    '全部线路',
                                    key: const ValueKey(
                                      'windows-detail-all-lines-pill',
                                    ),
                                    selected: !_windowsManualLineFilter,
                                    onPressed: () => _updateWindowsState(() {
                                      _windowsManualLineFilter = false;
                                      _selectedPage = 0;
                                    }),
                                  ),
                                for (var i = 0; i < _video.lines.length; i++)
                                  Builder(
                                    builder: (_) {
                                      final line = _video.lines[i];
                                      final spec = OhosRuntime.isOhos
                                          ? ''
                                          : MediaBadges.formatDotJoined(
                                              _specBadgesForLineOnly(line),
                                              maxBadges: 3,
                                            );
                                      final label = spec.isEmpty
                                          ? line.name
                                          : '${line.name} · $spec';
                                      return ConstrainedBox(
                                        constraints: const BoxConstraints(
                                          maxWidth: 300,
                                        ),
                                        child: Tooltip(
                                          message: label,
                                          child: _windowsCinemaActionPill(
                                            label,
                                            selected: (hasMultiOfferPool
                                                    ? _windowsManualLineFilter
                                                    : true) &&
                                                i == lineIndex,
                                            onPressed: () =>
                                                _updateWindowsState(() {
                                              _selectedLine = i;
                                              _windowsManualLineFilter = true;
                                              _selectedPage = 0;
                                              _selectedInLineSeason = null;
                                            }),
                                          ),
                                        ),
                                      );
                                    },
                                  ),
                              ],
                            ),
                            if (_aggregatedSources.length > 1) ...[
                              const SizedBox(height: 14),
                              const Text(
                                '其他已聚合来源站点',
                                style: TextStyle(
                                  color: _cinemaMuted,
                                  fontSize: 12,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              const SizedBox(height: 8),
                              Wrap(
                                spacing: 8,
                                runSpacing: 8,
                                children: [
                                  for (final ref in _aggregatedSources)
                                    _windowsCinemaActionPill(
                                      ref.sourceLabel,
                                      selected: ref.siteIdentityKey ==
                                          '${_activeSite.subscriptionId}:${_activeSite.key}',
                                      onPressed: () =>
                                          _switchToAggregatedSource(ref),
                                    ),
                                ],
                              ),
                            ],
                          ],
                        ),
                      )
                    : const SizedBox.shrink(),
              ),
            // Collapsible Episodes Drawer
            AnimatedSize(
              duration: const Duration(milliseconds: 220),
              curve: Curves.easeOutCubic,
              alignment: Alignment.topCenter,
              child: _windowsEpisodesExpanded
                  ? Padding(
                      key: const ValueKey('windows-detail-episodes-panel'),
                      padding: const EdgeInsets.only(top: 16),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Divider(height: 1, color: _cinemaBorder),
                          const SizedBox(height: 14),
                          Wrap(
                            spacing: 10,
                            runSpacing: 8,
                            crossAxisAlignment: WrapCrossAlignment.center,
                            children: [
                              if (!useUnifiedEpisodes && activeLine != null)
                                _windowsCinemaActionPill(
                                  '季数 · ${_currentSeasonLabel(activeLine)}',
                                  icon: CupertinoIcons.chevron_down,
                                  onPressed: _showSeasonPickerSheet,
                                ),
                              if (!_activeSite.isEffectivelyPrivate &&
                                  !useUnifiedEpisodes)
                                _windowsCinemaActionPill(
                                  '集数校准',
                                  key: const ValueKey(
                                    'windows-detail-episode-scrape-btn',
                                  ),
                                  icon: CupertinoIcons.slider_horizontal_3,
                                  selected: _scrapeOverride
                                          ?.hasEpisodeCalibration ??
                                      false,
                                  onPressed: () =>
                                      _openSeriesScrapeSheet(initialTab: 1),
                                ),
                              if (!_activeSite.isEffectivelyPrivate &&
                                  !useUnifiedEpisodes &&
                                  activeLine != null &&
                                  AiLabPasscodeStore.instance.isUnlocked &&
                                  AiService.instance.isConfigured &&
                                  AiService.instance.config.titleCleanupEnabled)
                                _windowsCinemaActionPill(
                                  _windowsAiCleaningEpisodes
                                      ? 'AI 净化中…'
                                      : (_windowsAiCleanedEpisodes.isNotEmpty
                                          ? 'AI 选集已净化'
                                          : 'AI 净化选集'),
                                  key: const ValueKey(
                                    'windows-detail-ai-clean-episodes',
                                  ),
                                  icon: CupertinoIcons.wand_stars,
                                  selected: _windowsAiCleanedEpisodes.isNotEmpty,
                                  onPressed: _windowsAiCleaningEpisodes
                                      ? null
                                      : () =>
                                          _runWindowsAiEpisodeCleanup(activeLine),
                                ),
                              if ((useUnifiedEpisodes
                                      ? unifiedSlots.length
                                      : activeIndices.length) >=
                                  10)
                                SizedBox(
                                  width: 210,
                                  height: 36,
                                  child: TextField(
                                    key: const ValueKey(
                                      'windows-episode-locator-field',
                                    ),
                                    controller: _windowsEpisodeQueryCtrl,
                                    style: const TextStyle(
                                      color: Colors.white,
                                      fontSize: 12.5,
                                    ),
                                    decoration: InputDecoration(
                                      hintText: '输入集数定位，如 180',
                                      hintStyle: const TextStyle(
                                        color: Color(0x70FFFFFF),
                                        fontSize: 12,
                                      ),
                                      prefixIcon: const Icon(
                                        CupertinoIcons.search,
                                        color: Color(0x88FFFFFF),
                                        size: 14,
                                      ),
                                      suffixIcon: _windowsEpisodeQuery.isNotEmpty
                                          ? IconButton(
                                              padding: EdgeInsets.zero,
                                              iconSize: 14,
                                              onPressed: () =>
                                                  _updateWindowsState(() {
                                                _windowsEpisodeQueryCtrl.clear();
                                                _windowsEpisodeQuery = '';
                                                _selectedPage = 0;
                                              }),
                                              icon: const Icon(
                                                CupertinoIcons.xmark_circle_fill,
                                                color: Color(0x88FFFFFF),
                                              ),
                                            )
                                          : null,
                                      filled: true,
                                      fillColor:
                                          Colors.white.withValues(alpha: 0.07),
                                      isDense: true,
                                      contentPadding:
                                          const EdgeInsets.symmetric(
                                        horizontal: 10,
                                        vertical: 8,
                                      ),
                                      border: OutlineInputBorder(
                                        borderRadius: BorderRadius.circular(18),
                                        borderSide: const BorderSide(
                                          color: _cinemaBorder,
                                        ),
                                      ),
                                      enabledBorder: OutlineInputBorder(
                                        borderRadius: BorderRadius.circular(18),
                                        borderSide: const BorderSide(
                                          color: _cinemaBorder,
                                        ),
                                      ),
                                    ),
                                    onChanged: (v) => _updateWindowsState(() {
                                      _windowsEpisodeQuery = v;
                                      _selectedPage = 0;
                                    }),
                                  ),
                                ),
                              Text(
                                useUnifiedEpisodes
                                    ? '共 ${unifiedSlots.length} 集 · 点集选择站点线路'
                                    : '共 ${activeIndices.length} 集',
                                style: const TextStyle(
                                  color: _cinemaMuted,
                                  fontSize: 12,
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 12),
                          if (useUnifiedEpisodes)
                            _windowsUnifiedEpisodes(unifiedSlots, bookmark)
                          else
                            _windowsEpisodes(bookmark),
                        ],
                      ),
                    )
                  : const SizedBox.shrink(),
            ),
          ] else if (!_loading) ...[
            const SizedBox(height: 16),
            const Text(
              '这个来源暂未提供可播放剧集',
              style: TextStyle(color: _cinemaMuted),
            ),
            const SizedBox(height: 10),
            _windowsCinemaActionPill(
              '搜索其他来源',
              onPressed: _searchOtherSources,
            ),
          ],
          // Collapsible Full Synopsis Drawer
          AnimatedSize(
            duration: const Duration(milliseconds: 200),
            curve: Curves.easeOutCubic,
            alignment: Alignment.topCenter,
            child: _windowsSynopsisExpanded && cleanSynopsis.isNotEmpty
                ? Padding(
                    padding: const EdgeInsets.only(top: 16),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Divider(height: 1, color: _cinemaBorder),
                        const SizedBox(height: 14),
                        Text(
                          cleanSynopsis,
                          style: const TextStyle(
                            color: _cinemaMuted,
                            height: 1.8,
                            fontSize: 13,
                          ),
                        ),
                      ],
                    ),
                  )
                : const SizedBox.shrink(),
          ),
        ],
      );
  }

  Widget _windowsDrawerToggleButton({
    Key? key,
    required IconData icon,
    required String label,
    required bool expanded,
    required VoidCallback onPressed,
  }) {
    return TextButton(
      key: key,
      onPressed: onPressed,
      style: TextButton.styleFrom(
        foregroundColor:
            expanded ? const Color(0xFFF3DEC0) : const Color(0xFFF5F0E8),
        backgroundColor: expanded
            ? const Color(0x2AE2BD82)
            : const Color(0x12FFF7EB),
        overlayColor: const Color(0x1CFFF7EB),
        side: BorderSide(
          color: expanded ? const Color(0x66E2BD82) : _cinemaBorder,
        ),
        padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 10),
        shape: const StadiumBorder(),
        minimumSize: const Size(40, 38),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 15),
          const SizedBox(width: 7),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 13,
                fontWeight: expanded ? FontWeight.w600 : FontWeight.w500,
              ),
            ),
          ),
          const SizedBox(width: 6),
          Icon(
            expanded ? CupertinoIcons.chevron_up : CupertinoIcons.chevron_down,
            size: 13,
          ),
        ],
      ),
    );
  }

  Widget _windowsEpisodeViewSwitcher({
    String keyPrefix = 'bar',
    bool autoExpand = true,
  }) {
    final mode = widget.storage.windowsEpisodeViewMode;
    const modes = <({String id, String label, IconData icon})>[
      (id: 'grid', label: '网格', icon: CupertinoIcons.square_grid_2x2),
      (id: 'cards', label: '剧照', icon: CupertinoIcons.photo_on_rectangle),
      (id: 'list', label: '列表', icon: CupertinoIcons.list_bullet),
    ];
    return Container(
      key: ValueKey('windows-episode-view-switcher-$keyPrefix'),
      padding: const EdgeInsets.all(3),
      decoration: BoxDecoration(
        color: const Color(0x14FFF7EB),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: _cinemaBorder),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final item in modes)
            Material(
              color: Colors.transparent,
              child: InkWell(
                key: ValueKey('win-ep-view-$keyPrefix-${item.id}'),
                borderRadius: BorderRadius.circular(999),
                onTap: () {
                  unawaited(widget.storage.setWindowsEpisodeViewMode(item.id));
                  _updateWindowsState(() {
                    if (autoExpand && !_windowsEpisodesExpanded) {
                      _windowsEpisodesExpanded = true;
                    }
                  });
                },
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 140),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 6,
                  ),
                  decoration: BoxDecoration(
                    color: mode == item.id
                        ? const Color(0x34E2BD82)
                        : Colors.transparent,
                    borderRadius: BorderRadius.circular(999),
                    border: Border.all(
                      color: mode == item.id
                          ? const Color(0x70E2BD82)
                          : Colors.transparent,
                    ),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        item.icon,
                        size: 13,
                        color: mode == item.id
                            ? const Color(0xFFF3DEC0)
                            : _cinemaMuted,
                      ),
                      const SizedBox(width: 4),
                      Text(
                        item.label,
                        style: TextStyle(
                          color: mode == item.id
                              ? const Color(0xFFFAF6F0)
                              : _cinemaMuted,
                          fontSize: 12,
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

  Widget _windowsEpisodeRichItem({
    required Key cardKey,
    required String primaryLabel,
    required String rawSubtitle,
    required int episodeIndex,
    required int? realEpisodeNumber,
    required bool isBookmarked,
    required bool isSpecial,
    required String badgeText,
    required String tooltipMessage,
    required VoidCallback onTap,
    required String viewMode,
  }) {
    final lookupTitle = _effectiveLookupTitle.isNotEmpty
        ? _effectiveLookupTitle
        : _video.title;
    final epNum = realEpisodeNumber ?? (episodeIndex + 1);
    final programme = Platform.isWindows && WindowsDanmuContext.programme(rawSubtitle);
    if (programme) primaryLabel = rawSubtitle.trim();
    final meta = _activeSite.isEffectivelyPrivate || programme
        ? null
        : PosterLoader.peekEpisodeMeta(
            lookupTitle,
            epNum,
            wantMotionComic: _effectiveWantMotionComic,
          );
    final metaTitle = meta?.cleanSubtitle ?? '';
    final metaSummary = meta?.summary.trim() ?? '';
    final headline = metaTitle.isNotEmpty && !primaryLabel.contains(metaTitle)
        ? '$primaryLabel · $metaTitle'
        : primaryLabel;
    final richTooltip = <String>[
      headline,
      if (metaSummary.isNotEmpty) metaSummary,
      if (tooltipMessage.isNotEmpty && tooltipMessage != headline)
        tooltipMessage,
    ].join('\n');
    final stillWidget = EpisodeStillImage(
      seriesTitle: lookupTitle,
      year: _effectiveLookupYear,
      episodeIndex: episodeIndex,
      realEpisodeNumber: realEpisodeNumber,
      wantMotionComic: _effectiveWantMotionComic,
      fallbackPosterUrl: _effectivePosterUrl,
      isPrivate: _activeSite.isEffectivelyPrivate,
      placeholder: const ColoredBox(
        color: Color(0xFF1A1714),
        child: Center(
          child: Icon(
            CupertinoIcons.film,
            color: Color(0x38FFF7EB),
            size: 22,
          ),
        ),
      ),
    );

    if (viewMode == 'cards') {
      return Tooltip(
        message: richTooltip,
        waitDuration: const Duration(milliseconds: 350),
        child: Material(
          color: Colors.transparent,
          child: InkWell(
            key: cardKey,
            onTap: onTap,
            borderRadius: BorderRadius.circular(14),
            child: Container(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(14),
                color: isBookmarked
                    ? const Color(0x28E2BD82)
                    : const Color(0x10FFF7EB),
                border: Border.all(
                  color: isBookmarked
                      ? const Color(0xAAE2BD82)
                      : _cinemaBorder,
                ),
              ),
              clipBehavior: Clip.antiAlias,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  AspectRatio(
                    aspectRatio: 16 / 9,
                    child: Stack(
                      fit: StackFit.expand,
                      children: [
                        stillWidget,
                        const DecoratedBox(
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.topCenter,
                              end: Alignment.bottomCenter,
                              colors: [
                                Color(0x000E0D0C),
                                Color(0x8C0E0D0C),
                              ],
                              stops: [0.55, 1.0],
                            ),
                          ),
                        ),
                        if (!programme) Positioned(
                          left: 8,
                          bottom: 7,
                          child: Container(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 7,
                              vertical: 2.5,
                            ),
                            decoration: BoxDecoration(
                              color: isBookmarked
                                  ? const Color(0xDDE2BD82)
                                  : const Color(0xB80E0D0C),
                              borderRadius: BorderRadius.circular(6),
                            ),
                            child: Text(
                              primaryLabel,
                              style: TextStyle(
                                color: isBookmarked
                                    ? const Color(0xFF141210)
                                    : const Color(0xFFFAF6F0),
                                fontSize: 11,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ),
                        ),
                        if (badgeText.isNotEmpty)
                          Positioned(
                            right: 8,
                            top: 8,
                            child: Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 6,
                                vertical: 2,
                              ),
                              decoration: BoxDecoration(
                                color: isSpecial
                                    ? const Color(0xCC5C3A10)
                                    : const Color(0xB80E0D0C),
                                borderRadius: BorderRadius.circular(6),
                              ),
                              child: Text(
                                badgeText,
                                style: const TextStyle(
                                  color: Color(0xFFF3DEC0),
                                  fontSize: 10,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ),
                      ],
                    ),
                  ),
                  SizedBox(
                    height: 104.0,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(12, 10, 12, 11),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            metaTitle.isNotEmpty ? metaTitle : primaryLabel,
                            key: ValueKey<String>('win-ep-title-$epNum'),
                            maxLines: programme ? 3 : 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: Color(0xFFFAF6F0),
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                              height: 1.3,
                            ),
                          ),
                          if (metaSummary.isNotEmpty) ...[
                            const SizedBox(height: 5),
                            Expanded(
                              child: Text(
                                metaSummary,
                                key: ValueKey<String>('win-ep-synopsis-$epNum'),
                                maxLines: 3,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: Color(0xCFD6CFC5),
                                  fontSize: 12,
                                  height: 1.48,
                                ),
                              ),
                            ),
                          ] else if (rawSubtitle.isNotEmpty &&
                              rawSubtitle != primaryLabel) ...[
                            const SizedBox(height: 4),
                            Expanded(
                              child: Text(
                                rawSubtitle,
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: _cinemaMuted,
                                  fontSize: 11.5,
                                  height: 1.4,
                                ),
                              ),
                            ),
                          ],
                        ],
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

    // List view mode: wide horizontal row with 16:9 still + full title & synopsis
    return Tooltip(
      message: richTooltip,
      waitDuration: const Duration(milliseconds: 350),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          key: cardKey,
          onTap: onTap,
          borderRadius: BorderRadius.circular(14),
          child: Container(
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(14),
              color: isBookmarked
                  ? const Color(0x28E2BD82)
                  : const Color(0x0EFFF7EB),
              border: Border.all(
                color: isBookmarked ? const Color(0xAAE2BD82) : _cinemaBorder,
              ),
            ),
            child: Row(
              children: [
                ClipRRect(
                  borderRadius: BorderRadius.circular(9),
                  child: SizedBox(
                    width: 144,
                    height: 81,
                    child: stillWidget,
                  ),
                ),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              headline,
                              key: ValueKey<String>('win-ep-list-title-$epNum'),
                              maxLines: programme ? 3 : 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                color: Color(0xFFFAF6F0),
                                fontSize: 14,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                          if (badgeText.isNotEmpty) ...[
                            const SizedBox(width: 8),
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 7,
                                vertical: 2.5,
                              ),
                              decoration: BoxDecoration(
                                color: isSpecial
                                    ? const Color(0x33FF9F0A)
                                    : const Color(0x22E2BD82),
                                borderRadius: BorderRadius.circular(6),
                              ),
                              child: Text(
                                badgeText,
                                style: const TextStyle(
                                  color: Color(0xFFF3DEC0),
                                  fontSize: 10.5,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ],
                      ),
                      const SizedBox(height: 5),
                      Text(
                        metaSummary.isNotEmpty
                            ? metaSummary
                            : (rawSubtitle.isNotEmpty &&
                                    rawSubtitle != primaryLabel
                                ? rawSubtitle
                                : '点击立即播放该集'),
                        key: metaSummary.isNotEmpty
                            ? ValueKey<String>('win-ep-synopsis-$epNum')
                            : null,
                        maxLines: metaSummary.isNotEmpty ? 3 : 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          color: Color(0xCFD6CFC5),
                          fontSize: 12,
                          height: 1.48,
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 10),
                Icon(
                  isBookmarked
                      ? CupertinoIcons.play_circle_fill
                      : CupertinoIcons.play_circle,
                  size: 22,
                  color: isBookmarked
                      ? const Color(0xFFE2BD82)
                      : const Color(0x88FFF7EB),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _windowsEpisodes(WatchHistoryEntry? bookmark) {
    final lineIndex = _selectedLine.clamp(0, _video.lines.length - 1);
    final line = _video.lines[lineIndex];
    final scrape = _scrapeResultForLine(line);
    final active = _activeEpisodeIndicesFor(line);
    final ordered = _descending ? active.reversed.toList() : active;
    final filterKw = _windowsEpisodeQuery.trim().toLowerCase();
    final indices = filterKw.isEmpty
        ? ordered
        : ordered.where((idx) {
            final ep = line.episodes[idx];
            final info = scrape.byOriginalIndex[idx];
            final numStr = info.resolvedEpisodeNumber?.toString() ?? '';
            return ep.name.toLowerCase().contains(filterKw) ||
                info.displayLabel.toLowerCase().contains(filterKw) ||
                numStr == filterKw;
          }).toList();
    final pageCount = (indices.length / CmsParser.episodePageSize).ceil();
    final page = _selectedPage.clamp(0, pageCount == 0 ? 0 : pageCount - 1);
    final visible = indices
        .skip(page * CmsParser.episodePageSize)
        .take(CmsParser.episodePageSize);
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      if (_lineUnavailableReason(line) case final reason?)
        Padding(
          padding: const EdgeInsets.only(bottom: 14),
          child: Text(reason, style: const TextStyle(color: _cinemaMuted)),
        ),
      if (_windowsAiCleanNotice case final aiNote?)
        Padding(
          key: const ValueKey('windows-detail-ai-clean-notice'),
          padding: const EdgeInsets.only(bottom: 10),
          child: Text(
            aiNote,
            style: const TextStyle(color: Color(0xFF8AB8FF), fontSize: 12),
          ),
        ),
      if (indices.isEmpty && filterKw.isNotEmpty)
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 16),
          child: Row(
            children: [
              Text(
                '未找到匹配「$_windowsEpisodeQuery」的剧集',
                style: const TextStyle(color: _cinemaMuted, fontSize: 13),
              ),
              const SizedBox(width: 10),
              _windowsCinemaActionPill(
                '清除筛选',
                onPressed: () => _updateWindowsState(() {
                  _windowsEpisodeQueryCtrl.clear();
                  _windowsEpisodeQuery = '';
                  _selectedPage = 0;
                }),
              ),
            ],
          ),
        ),
      LayoutBuilder(builder: (context, box) {
        final viewMode = widget.storage.windowsEpisodeViewMode;
        if (viewMode == 'list') {
          return Column(
            key: const ValueKey('windows-episodes-view-list'),
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              for (final index in visible)
                Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: Builder(builder: (_) {
                    final ep = line.episodes[index];
                    final info = scrape.byOriginalIndex[index];
                    final aiCleaned = _windowsAiCleanedEpisodes[ep.name];
                    final aiLabel = _formatWindowsAiEpisodeLabel(aiCleaned);
                    final primaryLabel =
                        aiLabel.isNotEmpty ? aiLabel : info.displayLabel;
                    final isBookmarked =
                        bookmark?.line == line.name && bookmark?.index == index;
                    final badge = info.isSpecial
                        ? '特别篇'
                        : (info.qualityTag.isNotEmpty ? info.qualityTag : '');
                    return _windowsEpisodeRichItem(
                      cardKey: ValueKey('ep_card_${lineIndex}_$index'),
                      primaryLabel: primaryLabel,
                      rawSubtitle: ep.name,
                      episodeIndex: index,
                      realEpisodeNumber: info.resolvedEpisodeNumber,
                      isBookmarked: isBookmarked,
                      isSpecial: info.isSpecial,
                      badgeText: badge,
                      tooltipMessage: ep.name,
                      onTap: () => _openPlayer(lineIndex, index),
                      viewMode: 'list',
                    );
                  }),
                ),
            ],
          );
        }
        if (viewMode == 'cards') {
          final columns = (box.maxWidth / 252).floor().clamp(1, 5);
          const gap = 14.0;
          final cardW = (box.maxWidth - (columns - 1) * gap) / columns;
          return Wrap(
            key: const ValueKey('windows-episodes-view-cards'),
            spacing: gap,
            runSpacing: 14,
            children: [
              for (final index in visible)
                SizedBox(
                  width: cardW,
                  child: Builder(builder: (_) {
                    final ep = line.episodes[index];
                    final info = scrape.byOriginalIndex[index];
                    final aiCleaned = _windowsAiCleanedEpisodes[ep.name];
                    final aiLabel = _formatWindowsAiEpisodeLabel(aiCleaned);
                    final primaryLabel =
                        aiLabel.isNotEmpty ? aiLabel : info.displayLabel;
                    final isBookmarked =
                        bookmark?.line == line.name && bookmark?.index == index;
                    final badge = info.isSpecial
                        ? '特'
                        : (info.qualityTag.isNotEmpty ? info.qualityTag : '');
                    return _windowsEpisodeRichItem(
                      cardKey: ValueKey('ep_card_${lineIndex}_$index'),
                      primaryLabel: primaryLabel,
                      rawSubtitle: ep.name,
                      episodeIndex: index,
                      realEpisodeNumber: info.resolvedEpisodeNumber,
                      isBookmarked: isBookmarked,
                      isSpecial: info.isSpecial,
                      badgeText: badge,
                      tooltipMessage: ep.name,
                      onTap: () => _openPlayer(lineIndex, index),
                      viewMode: 'cards',
                    );
                  }),
                ),
            ],
          );
        }
        final longLabels = Platform.isWindows && visible.any((i) =>
            WindowsDanmuContext.programme(line.episodes[i].name));
        final columns = longLabels
            ? (box.maxWidth / 248).floor().clamp(1, 6)
            : (box.maxWidth / 136).floor().clamp(2, 10);
        return Wrap(
            key: const ValueKey('windows-episodes-view-grid'),
            spacing: 10,
            runSpacing: 10,
            children: [
          for (final index in visible)
            Builder(builder: (_) {
              final ep = line.episodes[index];
              final info = scrape.byOriginalIndex[index];
              final aiCleaned = _windowsAiCleanedEpisodes[ep.name];
              final aiLabel = _formatWindowsAiEpisodeLabel(aiCleaned);
              final primaryLabel =
                  aiLabel.isNotEmpty ? aiLabel : info.displayLabel;
              final programme = longLabels && WindowsDanmuContext.programme(ep.name);
              final showDualLine = !programme && ((aiLabel.isNotEmpty &&
                      aiLabel != ep.name.trim()) ||
                  (info.resolvedEpisodeNumber != null &&
                      !info.isSpecial &&
                      ep.name.trim() != info.displayLabel &&
                      !ep.name.contains('第${info.resolvedEpisodeNumber}集') &&
                      !ep.name.contains('第 ${info.resolvedEpisodeNumber} 集')));
              final isBookmarked =
                  bookmark?.line == line.name && bookmark?.index == index;
              return SizedBox(
                width: (box.maxWidth - (columns - 1) * 10) / columns,
                child: Tooltip(
                  message: [
                    if (showDualLine) primaryLabel,
                    ep.name,
                    if (aiCleaned?.fromAi == true) 'AI 已净化',
                    if (info.isSpecial) '特别篇/预告',
                    if (_episodeUnavailableReason(ep) case final reason?)
                      reason,
                  ].join(' · '),
                  child: Material(
                    color: Colors.transparent,
                    child: InkWell(
                      key: ValueKey('ep_card_${lineIndex}_$index'),
                      onTap: () => _openPlayer(lineIndex, index),
                      borderRadius: BorderRadius.circular(12),
                      child: Container(
                        constraints: const BoxConstraints(minHeight: 48),
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 9,
                        ),
                        alignment: Alignment.centerLeft,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(12),
                          color: isBookmarked
                              ? const Color(0x2CE2BD82)
                              : const Color(0x0EFFF7EB),
                          border: Border.all(
                            color: isBookmarked
                                ? const Color(0xAAE2BD82)
                                : _cinemaBorder,
                          ),
                        ),
                        child: showDualLine
                            ? Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Row(
                                    children: [
                                      Expanded(
                                        child: Text(
                                          primaryLabel,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: const TextStyle(
                                            color: Colors.white,
                                            fontSize: 13,
                                            fontWeight: FontWeight.w600,
                                          ),
                                        ),
                                      ),
                                      if (info.qualityTag.isNotEmpty)
                                        Text(
                                          info.qualityTag,
                                          style: const TextStyle(
                                            color: Color(0xFF8AB8FF),
                                            fontSize: 10,
                                            fontWeight: FontWeight.w600,
                                          ),
                                        ),
                                    ],
                                  ),
                                  const SizedBox(height: 2),
                                  Text(
                                    ep.name,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: const TextStyle(
                                      color: Color(0x99FFFFFF),
                                      fontSize: 11,
                                    ),
                                  ),
                                ],
                              )
                            : Row(
                                children: [
                                  Expanded(
                                    child: Text(
                                      ep.name,
                                      maxLines: programme ? 3 : 2,
                                      overflow: TextOverflow.ellipsis,
                                      style: const TextStyle(
                                        color: Colors.white,
                                        fontSize: 13,
                                        fontWeight: FontWeight.w500,
                                      ),
                                    ),
                                  ),
                                  if (info.isSpecial) ...[
                                    const SizedBox(width: 4),
                                    Container(
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 5,
                                        vertical: 1.5,
                                      ),
                                      decoration: BoxDecoration(
                                        color: const Color(0x33FF9F0A),
                                        borderRadius: BorderRadius.circular(4),
                                      ),
                                      child: const Text(
                                        '特',
                                        style: TextStyle(
                                          color: Color(0xFFFFD080),
                                          fontSize: 10,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                  ],
                                ],
                              ),
                      ),
                    ),
                  ),
                ),
              );
            }),
        ]);
      }),
      if (pageCount > 1)
        Padding(
          padding: const EdgeInsets.only(top: 16),
          child: Wrap(spacing: 7, runSpacing: 7, children: [
            for (var i = 0; i < pageCount; i++)
              _windowsCinemaActionPill(
                '${i * CmsParser.episodePageSize + 1}–${math.min((i + 1) * CmsParser.episodePageSize, indices.length)}',
                selected: i == page,
                onPressed: () =>
                    _updateWindowsState(() => _selectedPage = i),
              ),
          ]),
        ),
    ]);
  }

  Widget _windowsUnifiedEpisodes(
    List<AggregatedEpisodeSlot> slots,
    WatchHistoryEntry? bookmark,
  ) {
    final ordered = _descending ? slots.reversed.toList() : slots;
    final filterKw = _windowsEpisodeQuery.trim().toLowerCase();
    final filtered = filterKw.isEmpty
        ? ordered
        : ordered.where((slot) {
            final numStr = slot.episodeNumber?.toString() ?? '';
            return slot.label.toLowerCase().contains(filterKw) ||
                numStr == filterKw ||
                slot.offers.any(
                  (o) =>
                      o.episode.name.toLowerCase().contains(filterKw) ||
                      o.siteAndLineLabel.toLowerCase().contains(filterKw),
                );
          }).toList();
    final pageCount = (filtered.length / CmsParser.episodePageSize).ceil();
    final page = _selectedPage.clamp(0, pageCount == 0 ? 0 : pageCount - 1);
    final visible = filtered
        .skip(page * CmsParser.episodePageSize)
        .take(CmsParser.episodePageSize);

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (filtered.isEmpty && filterKw.isNotEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 16),
            child: Row(
              children: [
                Text(
                  '未找到匹配「$_windowsEpisodeQuery」的剧集',
                  style: const TextStyle(color: _cinemaMuted, fontSize: 13),
                ),
                const SizedBox(width: 10),
                _windowsCinemaActionPill(
                  '清除筛选',
                  onPressed: () => _updateWindowsState(() {
                    _windowsEpisodeQueryCtrl.clear();
                    _windowsEpisodeQuery = '';
                    _selectedPage = 0;
                  }),
                ),
              ],
            ),
          ),
        LayoutBuilder(builder: (context, box) {
          final viewMode = widget.storage.windowsEpisodeViewMode;
          if (viewMode == 'list' || viewMode == 'cards') {
            final isList = viewMode == 'list';
            final columns = isList ? 1 : (box.maxWidth / 252).floor().clamp(1, 5);
            const gap = 14.0;
            final cardW = isList
                ? box.maxWidth
                : (box.maxWidth - (columns - 1) * gap) / columns;
            return Wrap(
              key: ValueKey('windows-episodes-view-$viewMode'),
              spacing: gap,
              runSpacing: isList ? 10 : 14,
              children: [
                for (var i = 0; i < visible.length; i++)
                  Builder(builder: (_) {
                    final slot = visible.elementAt(i);
                    final hasCurrentSite = slot.hasSiteKey(_activeSite.key);
                    final isBookmarked = bookmark != null &&
                        slot.offers.any(
                          (o) =>
                              o.source.site.key == bookmark.site &&
                              (o.lineName == bookmark.line &&
                                      o.episodeIndex == bookmark.index ||
                                  o.episode.name == bookmark.episode),
                        );
                    final sourceBadge = slot.distinctSiteCount > 1
                        ? '${slot.distinctSiteCount} 源'
                        : (!hasCurrentSite
                            ? '仅 ${slot.offers.first.source.site.name}'
                            : (slot.offers.length > 1
                                ? '${slot.offers.length} 线'
                                : slot.offers.first.lineName));
                    return SizedBox(
                      width: cardW,
                      child: _windowsEpisodeRichItem(
                        cardKey: ValueKey('unified_ep_card_${slot.slotKey}'),
                        primaryLabel: slot.label,
                        rawSubtitle:
                            slot.offers.map((o) => o.siteAndLineLabel).join(' / '),
                        episodeIndex: slot.offers.first.episodeIndex,
                        realEpisodeNumber: slot.episodeNumber,
                        isBookmarked: isBookmarked,
                        isSpecial: slot.isSpecial,
                        badgeText:
                            slot.isSpecial ? '特 · $sourceBadge' : sourceBadge,
                        tooltipMessage:
                            '${slot.label} · ${slot.offers.map((o) => o.siteAndLineLabel).join(' / ')}',
                        onTap: () => _onUnifiedEpisodeSlotTap(slot, bookmark),
                        viewMode: viewMode,
                      ),
                    );
                  }),
              ],
            );
          }
          final columns = (box.maxWidth / 152).floor().clamp(2, 9);
          return Wrap(
            key: const ValueKey('windows-episodes-view-grid'),
            spacing: 10,
            runSpacing: 10,
            children: [
              for (final slot in visible)
                Builder(builder: (_) {
                  final hasCurrentSite = slot.hasSiteKey(_activeSite.key);
                  final isBookmarked = bookmark != null &&
                      slot.offers.any(
                        (o) =>
                            o.source.site.key == bookmark.site &&
                            (o.lineName == bookmark.line &&
                                    o.episodeIndex == bookmark.index ||
                                o.episode.name == bookmark.episode),
                      );
                  final sourceBadge = slot.distinctSiteCount > 1
                      ? '${slot.distinctSiteCount} 源'
                      : (!hasCurrentSite
                          ? '仅 ${slot.offers.first.source.site.name}'
                          : (slot.offers.length > 1
                              ? '${slot.offers.length} 线'
                              : (slot.offers.first.lineIndex != _selectedLine
                                  ? '仅 ${slot.offers.first.lineName}'
                                  : slot.offers.first.lineName)));
                  return SizedBox(
                    width: (box.maxWidth - (columns - 1) * 10) / columns,
                    child: Tooltip(
                      message:
                          '${slot.label} · ${slot.offers.map((o) => o.siteAndLineLabel).join(' / ')}',
                      child: Material(
                        color: Colors.transparent,
                        child: InkWell(
                          key: ValueKey('unified_ep_card_${slot.slotKey}'),
                          onTap: () => _onUnifiedEpisodeSlotTap(slot, bookmark),
                          borderRadius: BorderRadius.circular(12),
                          child: Container(
                            constraints: const BoxConstraints(minHeight: 50),
                            padding: const EdgeInsets.symmetric(
                              horizontal: 12,
                              vertical: 9,
                            ),
                            alignment: Alignment.centerLeft,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(12),
                              color: isBookmarked
                                  ? const Color(0x2CE2BD82)
                                  : const Color(0x0EFFF7EB),
                              border: Border.all(
                                color: isBookmarked
                                    ? const Color(0xAAE2BD82)
                                    : (!hasCurrentSite
                                        ? const Color(0x55E2BD82)
                                        : _cinemaBorder),
                              ),
                            ),
                            child: Row(
                              children: [
                                Expanded(
                                  child: Text(
                                    slot.label,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: const TextStyle(
                                      color: Colors.white,
                                      fontSize: 13,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 6),
                                Container(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 6,
                                    vertical: 2,
                                  ),
                                  decoration: BoxDecoration(
                                    color: slot.isSpecial
                                        ? const Color(0x33FF9F0A)
                                        : (slot.distinctSiteCount > 1
                                            ? const Color(0x28E2BD82)
                                            : const Color(0x1CFFF7EB)),
                                    borderRadius: BorderRadius.circular(6),
                                  ),
                                  child: Text(
                                    slot.isSpecial ? '特 · $sourceBadge' : sourceBadge,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: slot.isSpecial
                                          ? const Color(0xFFFFD080)
                                          : const Color(0xFFF3DEC0),
                                      fontSize: 10,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  );
                }),
            ],
          );
        }),
        if (pageCount > 1)
          Padding(
            padding: const EdgeInsets.only(top: 16),
            child: Wrap(spacing: 7, runSpacing: 7, children: [
              for (var i = 0; i < pageCount; i++)
                _windowsCinemaActionPill(
                  '${i * CmsParser.episodePageSize + 1}–${math.min((i + 1) * CmsParser.episodePageSize, filtered.length)}',
                  selected: i == page,
                  onPressed: () =>
                      _updateWindowsState(() => _selectedPage = i),
                ),
            ]),
          ),
      ],
    );
  }

  String _formatWindowsAiEpisodeLabel(CleanedMediaTitle? cleaned) {
    if (cleaned == null) return '';
    final badge = cleaned.episodeBadge ?? '';
    final title = cleaned.title.trim();
    if (badge.isNotEmpty && title.isNotEmpty && title != _video.title.trim()) {
      return '$badge · $title';
    }
    if (badge.isNotEmpty) return badge;
    return title;
  }

  Future<void> _runWindowsAiEpisodeCleanup(CmsLine line) async {
    if (_windowsAiCleaningEpisodes ||
        _activeSite.isEffectivelyPrivate ||
        !AiLabPasscodeStore.instance.isUnlocked) {
      return;
    }
    final rawNames = <String>[
      for (final ep in line.episodes) ep.name,
    ];
    if (rawNames.isEmpty) return;
    _updateWindowsState(() {
      _windowsAiCleaningEpisodes = true;
      _windowsAiCleanNotice = '正在调用 AI 轻量模型整理当前线路选集标题…';
    });
    try {
      final cleaned = await AiTitleCleaner.instance.cleanBatch(
        rawNames,
        isPrivateSession: _activeSite.isEffectivelyPrivate,
      );
      if (!mounted) return;
      var aiCount = 0;
      _updateWindowsState(() {
        for (var i = 0; i < rawNames.length && i < cleaned.length; i++) {
          _windowsAiCleanedEpisodes[rawNames[i]] = cleaned[i];
          if (cleaned[i].fromAi) aiCount++;
        }
        _windowsAiCleanNotice = aiCount > 0
            ? 'AI 已净化 $aiCount 条选集标题（保留原始播放地址，不阻塞播放）'
            : '已完成本地规则选集整理（未触发远程改写）';
      });
    } finally {
      if (mounted) {
        _updateWindowsState(() => _windowsAiCleaningEpisodes = false);
      }
    }
  }
}

/// Zero-blur full-bleed Detail Hero backdrop powered by [HeroArtworkCoordinator]
/// (sharing exact verified `artwork_v2` cache with Home Immersive Hero), a
/// user-scraped manual backdrop URL, and an immediate full-HD poster fallback
/// underneath so every detail page opens lush and full-bleed with zero small
/// framed portrait cards.
class _WindowsDetailHeroBackdrop extends StatefulWidget {
  final String title;
  final String year;
  final bool preferTv;
  final String manualBackdropUrl;
  final String fallbackPosterUrl;
  final bool isPrivate;
  final ValueChanged<bool> onLandscapeStatusChanged;
  final ValueChanged<HeroArtworkBundle?>? onArtworkResolved;

  const _WindowsDetailHeroBackdrop({
    super.key,
    required this.title,
    required this.year,
    required this.preferTv,
    required this.manualBackdropUrl,
    this.fallbackPosterUrl = '',
    required this.isPrivate,
    required this.onLandscapeStatusChanged,
    this.onArtworkResolved,
  });

  @override
  State<_WindowsDetailHeroBackdrop> createState() =>
      _WindowsDetailHeroBackdropState();
}

class _WindowsDetailHeroBackdropState
    extends State<_WindowsDetailHeroBackdrop> {
  HeroArtworkBundle? _bundle;
  bool? _lastNotified;
  HeroArtworkBundle? _lastNotifiedBundle;
  final Set<String> _failedUrls = <String>{};

  static String _normalizeBackdropUrl(String raw) {
    var u = raw.trim();
    if (u.isEmpty) return '';
    if (u.startsWith('//')) u = 'https:$u';
    if (u.contains('img9.doubanio.com')) {
      u = u.replaceFirst('img9.doubanio.com', 'img3.doubanio.com');
    }
    // Upgrade legacy 720p TMDB / Metahub hero URLs to full native 1080p/4K
    // master resolution so desktop full-bleed Heroes never look soft.
    if (u.contains('/t/p/w1280/')) {
      u = u.replaceFirst('/t/p/w1280/', '/t/p/original/');
    } else if (u.contains('/t/p/w780/')) {
      u = u.replaceFirst('/t/p/w780/', '/t/p/original/');
    }
    return u;
  }

  static Map<String, String> _headersForBackdropUrl(
    String url,
    Map<String, String> existing,
  ) {
    if (existing.isNotEmpty) return existing;
    final lower = url.toLowerCase();
    if (lower.contains('doubanio.com')) {
      return const <String, String>{
        'Referer': 'https://m.douban.com/',
        'User-Agent':
            'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15',
      };
    }
    if (lower.contains('hdslb.com') || lower.contains('biliimg.com')) {
      return const <String, String>{
        'Referer': 'https://www.bilibili.com/',
      };
    }
    return const <String, String>{};
  }

  void _markUrlFailed(String url) {
    if (url.isEmpty || _failedUrls.contains(url)) return;
    _failedUrls.add(url);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) setState(() {});
    });
  }

  @override
  void initState() {
    super.initState();
    HeroArtworkCoordinator.instance.revision.addListener(_onRevision);
    _syncArtwork();
  }

  @override
  void didUpdateWidget(covariant _WindowsDetailHeroBackdrop oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.title != widget.title ||
        oldWidget.year != widget.year ||
        oldWidget.preferTv != widget.preferTv ||
        oldWidget.manualBackdropUrl != widget.manualBackdropUrl ||
        oldWidget.isPrivate != widget.isPrivate) {
      _failedUrls.clear();
      _syncArtwork();
    }
  }

  @override
  void dispose() {
    HeroArtworkCoordinator.instance.revision.removeListener(_onRevision);
    super.dispose();
  }

  void _notifyLandscape(bool hasLandscape) {
    if (_lastNotified == hasLandscape) return;
    _lastNotified = hasLandscape;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) widget.onLandscapeStatusChanged(hasLandscape);
    });
  }

  void _notifyArtwork(HeroArtworkBundle? bundle) {
    if (identical(_lastNotifiedBundle, bundle)) return;
    _lastNotifiedBundle = bundle;
    final cb = widget.onArtworkResolved;
    if (cb == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) cb(bundle);
    });
  }

  void _onRevision() {
    if (!mounted || widget.isPrivate) return;
    final hit = HeroArtworkCoordinator.instance.peekCached(
      title: widget.title,
      year: widget.year,
      preferTv: widget.preferTv,
    );
    if (hit != null && !identical(_bundle, hit)) {
      setState(() => _bundle = hit);
      _notifyArtwork(hit);
      _notifyLandscape(
        widget.manualBackdropUrl.trim().isNotEmpty || hit.hasVerifiedBackdrop,
      );
    }
  }

  void _syncArtwork() {
    if (widget.isPrivate) {
      _bundle = null;
      _notifyArtwork(null);
      _notifyLandscape(false);
      return;
    }
    final hasManual = widget.manualBackdropUrl.trim().isNotEmpty;
    final cached = HeroArtworkCoordinator.instance.peekCached(
      title: widget.title,
      year: widget.year,
      preferTv: widget.preferTv,
    );
    _bundle = cached;
    _notifyArtwork(cached);
    _notifyLandscape(hasManual || (cached?.hasVerifiedBackdrop ?? false));
    if (cached != null ||
        widget.title.trim().isEmpty ||
        Platform.environment.containsKey('FLUTTER_TEST')) {
      return;
    }
    final reqTitle = widget.title;
    final reqYear = widget.year;
    final reqPreferTv = widget.preferTv;
    unawaited(
      HeroArtworkCoordinator.instance
          .resolve(
            title: reqTitle,
            year: reqYear,
            preferTv: reqPreferTv,
            isPrivate: widget.isPrivate,
          )
          .then((resolved) {
            if (!mounted ||
                widget.title != reqTitle ||
                widget.year != reqYear ||
                resolved == null) {
              return;
            }
            setState(() => _bundle = resolved);
            _notifyArtwork(resolved);
            _notifyLandscape(
              widget.manualBackdropUrl.trim().isNotEmpty ||
                  resolved.hasVerifiedBackdrop,
            );
          })
          .catchError((Object _) {}),
    );
  }

  @override
  Widget build(BuildContext context) {
    final manual = _normalizeBackdropUrl(widget.manualBackdropUrl);
    final fallbackPoster = widget.fallbackPosterUrl.trim();
    final viewportSize = MediaQuery.sizeOf(context);

    return LayoutBuilder(
      builder: (context, box) {
        final usePortraitArt = WindowsHeroOrientation.shouldUsePortrait(
          containerWidth: box.maxWidth,
          containerHeight: box.maxHeight,
          viewportSize: viewportSize,
        );
        final hasVerifiedLandscape =
            !widget.isPrivate && (_bundle?.hasVerifiedBackdrop ?? false);
        final hasVerifiedPortrait =
            !widget.isPrivate && (_bundle?.hasVerifiedPortraitPoster ?? false);
        final bundleBgUrl =
            hasVerifiedLandscape ? _normalizeBackdropUrl(_bundle!.backdropUrl) : '';
        final bundleVtUrl = hasVerifiedPortrait
            ? _normalizeBackdropUrl(_bundle!.portraitPosterUrl)
            : '';

        Uint8List? primaryMem;
        String primaryUrl = '';
        Map<String, String> primaryHeaders = const <String, String>{};
        Alignment primaryAlign = const Alignment(0.0, -0.22);

        if (usePortraitArt) {
          primaryAlign = const Alignment(0.0, -0.35);
          if (hasVerifiedPortrait &&
              _bundle!.portraitPosterMemoryBytes != null &&
              _bundle!.portraitPosterMemoryBytes!.isNotEmpty) {
            primaryMem = _bundle!.portraitPosterMemoryBytes;
          } else if (bundleVtUrl.isNotEmpty && !_failedUrls.contains(bundleVtUrl)) {
            primaryUrl = bundleVtUrl;
            primaryHeaders = _headersForBackdropUrl(
              bundleVtUrl,
              _bundle!.portraitPosterHeaders,
            );
          } else if (manual.isNotEmpty && !_failedUrls.contains(manual)) {
            primaryUrl = manual;
            primaryHeaders = _headersForBackdropUrl(manual, const {});
          } else if (hasVerifiedLandscape &&
              _bundle!.backdropMemoryBytes != null &&
              _bundle!.backdropMemoryBytes!.isNotEmpty) {
            primaryMem = _bundle!.backdropMemoryBytes;
          } else if (bundleBgUrl.isNotEmpty && !_failedUrls.contains(bundleBgUrl)) {
            primaryUrl = bundleBgUrl;
            primaryHeaders = _headersForBackdropUrl(
              bundleBgUrl,
              _bundle!.backdropHeaders,
            );
          }
        } else {
          // Ordered resilient landscape chain: manual scraped backdrop ->
          // verified coordinator backdrop (automatically skipping any URL that
          // failed to load so a broken/403 backdrop NEVER leaves a blank Hero).
          if (manual.isNotEmpty && !_failedUrls.contains(manual)) {
            primaryUrl = manual;
            primaryHeaders = _headersForBackdropUrl(manual, const {});
          } else if (hasVerifiedLandscape &&
              _bundle!.backdropMemoryBytes != null &&
              _bundle!.backdropMemoryBytes!.isNotEmpty) {
            primaryMem = _bundle!.backdropMemoryBytes;
          } else if (bundleBgUrl.isNotEmpty && !_failedUrls.contains(bundleBgUrl)) {
            primaryUrl = bundleBgUrl;
            primaryHeaders = _headersForBackdropUrl(
              bundleBgUrl,
              _bundle!.backdropHeaders,
            );
          }
        }

        final hasDecodedPrimaryMem =
            primaryMem != null && primaryMem.isNotEmpty;
        // Always keep portrait fallback data available underneath network-loaded
        // backdrops (Layer 2) so wide windows show crisp key art immediately
        // during load and NEVER go blank if a landscape CDN URL fails!
        final fallbackPortraitMem = !usePortraitArt && hasVerifiedPortrait
            ? _bundle!.portraitPosterMemoryBytes
            : null;
        final fallbackPortraitUrl = !usePortraitArt &&
                bundleVtUrl.isNotEmpty &&
                !_failedUrls.contains(bundleVtUrl)
            ? bundleVtUrl
            : '';
        final fallbackPortraitHeaders = !usePortraitArt && hasVerifiedPortrait
            ? _headersForBackdropUrl(bundleVtUrl, _bundle!.portraitPosterHeaders)
            : const <String, String>{};

        return Stack(
          key: ValueKey<String>(
            'win-detail-orientation-${usePortraitArt ? 'portrait' : 'landscape'}',
          ),
          fit: StackFit.expand,
          children: [
            // Layer 1: Warm obsidian ambient base (zero flash)
            _fallbackGradient(),
            // Layer 2: Resilient poster fallback underneath network-loaded Layer 3
            // (hidden only once synchronous in-memory bytes are already painted).
            if (!hasDecodedPrimaryMem)
              if (usePortraitArt)
                if (fallbackPoster.isNotEmpty ||
                    (!widget.isPrivate && widget.title.trim().isNotEmpty))
                  PosterImage(
                    url: fallbackPoster,
                    title: widget.isPrivate ? '' : widget.title,
                    year: widget.isPrivate ? '' : widget.year,
                    fit: BoxFit.cover,
                    alignment: const Alignment(0.0, -0.35),
                    highRes: true,
                    strictHighRes: false,
                    isPrivate: widget.isPrivate,
                    placeholder: const SizedBox.shrink(),
                  )
                else
                  const SizedBox.shrink()
              else
                WindowsLandscapePortraitFallback(
                  key: const ValueKey('windows-detail-landscape-fallback'),
                  memBytes: fallbackPortraitMem,
                  verifiedUrl: fallbackPortraitUrl,
                  verifiedHeaders: fallbackPortraitHeaders,
                  cmsPosterUrl: fallbackPoster,
                  title: widget.isPrivate ? '' : widget.title,
                  year: widget.isPrivate ? '' : widget.year,
                  isPrivate: widget.isPrivate,
                ),
            // Layer 3: Verified orientation-matched HD artwork (opaque cover
            // fades cleanly over Layer 2 once first frame decodes)
            if (hasDecodedPrimaryMem)
              Image.memory(
                primaryMem,
                fit: BoxFit.cover,
                alignment: primaryAlign,
                filterQuality: FilterQuality.high,
                gaplessPlayback: true,
              )
            else if (primaryUrl.isNotEmpty)
              Image.network(
                primaryUrl,
                key: ValueKey<String>('win-detail-net-$primaryUrl'),
                headers: primaryHeaders.isEmpty ? null : primaryHeaders,
                fit: BoxFit.cover,
                alignment: primaryAlign,
                filterQuality: FilterQuality.high,
                gaplessPlayback: true,
                frameBuilder: (context, child, frame, wasSync) {
                  if (wasSync) return child;
                  return AnimatedOpacity(
                    opacity: frame == null ? 0.0 : 1.0,
                    duration: const Duration(milliseconds: 240),
                    curve: Curves.easeOutCubic,
                    child: child,
                  );
                },
                errorBuilder: (_, __, ___) {
                  _markUrlFailed(primaryUrl);
                  _notifyLandscape(false);
                  return const SizedBox.shrink();
                },
              ),
          ],
        );
      },
    );
  }

  Widget _fallbackGradient() {
    const accents = <Color>[
      Color(0xFF5A252C),
      Color(0xFF5A3B1E),
      Color(0xFF1F4238),
      Color(0xFF42284D),
      Color(0xFF5B3120),
    ];
    final accent = accents[widget.title.hashCode.abs() % accents.length];
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: RadialGradient(
          center: const Alignment(0.68, -0.26),
          radius: 1.25,
          colors: <Color>[
            accent,
            const Color(0xFF1A1512),
            const Color(0xFF0E0D0C),
          ],
          stops: const <double>[0.0, 0.50, 1.0],
        ),
      ),
    );
  }
}
