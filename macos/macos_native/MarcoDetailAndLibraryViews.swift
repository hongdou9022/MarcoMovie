// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import AppKit
import Foundation
import SwiftUI

private func marcoDetailGlassFill(isDark: Bool, hovered: Bool = false) -> Color {
  if isDark {
    return Color.white.opacity(hovered ? 0.125 : 0.075)
  }
  return Color.black.opacity(hovered ? 0.075 : 0.045)
}

private func marcoDetailGlassBorder(isDark: Bool, hovered: Bool = false) -> Color {
  if isDark {
    return Color.white.opacity(hovered ? 0.34 : 0.14)
  }
  return Color.black.opacity(hovered ? 0.18 : 0.09)
}

// MARK: - Video Detail View

@MainActor
struct MarcoDetailView: View {
  @ObservedObject var store: MarcoAppStore
  let target: MarcoAppStore.DetailNavigationTarget

  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Namespace private var detailLineNamespace
  @State private var selectedLineIndex: Int = 0
  @State private var isDescending: Bool = false
  @State private var episodeFilter: String = ""
  @State private var episodeJumpText: String = ""
  @State private var selectedEpisodeGroupIndex: Int = 0
  @State private var highlightedEpisodeOriginalIndex: Int? = nil
  @State private var useCompactEpisodeGrid: Bool = false
  @State private var isSynopsisExpanded: Bool = false
  @State private var showBatchDownloadSheet: Bool = false
  @State private var showScrapeSheet: Bool = false
  @State private var singleEpisodeScrapeTarget: MarcoSingleEpisodeScrapeTarget? = nil
  @State private var sortByScrapedEpisode: Bool = true
  @State private var multiPlatformRating: MarcoMultiPlatformRating? = nil
  @State private var primaryHovered = false
  @State private var heroScrollY: CGFloat = 0
  @State private var heroPointerNorm: CGPoint = .zero
  @State private var titleEntranceProgress: CGFloat = 1.0

  private let episodeGroupSize: Int = 20

  private var payload: MarcoDetailPayload? {
    store.detailPayload
  }

  private var matchedSeedVideo: MarcoVideo? {
    guard let seed = store.detailSeedVideo else { return nil }
    if seed.id == target.videoId {
      if target.siteKey.isEmpty || seed.siteKey.isEmpty || seed.siteKey == target.siteKey {
        return seed
      }
    }
    return nil
  }

  private var effectiveVideo: MarcoVideo {
    let fallback = matchedSeedVideo
    if let loaded = payload?.video {
      let resolvedTitle = loaded.title.isEmpty
        ? ((fallback?.title.isEmpty == false ? fallback?.title : nil) ?? target.title)
        : loaded.title
      let resolvedPoster = loaded.poster.isEmpty
        ? ((fallback?.poster.isEmpty == false ? fallback?.poster : nil) ?? target.poster)
        : loaded.poster
      let resolvedBackdrop = loaded.backdrop.isEmpty
        ? (fallback?.backdrop ?? "")
        : loaded.backdrop
      let resolvedCleanBackdrop = loaded.cleanBackdrop.isEmpty
        ? (fallback?.cleanBackdrop ?? "")
        : loaded.cleanBackdrop
      let resolvedClearLogoPath = loaded.clearLogoPath.isEmpty
        ? (fallback?.clearLogoPath ?? "")
        : loaded.clearLogoPath
      let resolvedClearLogoUrl = loaded.clearLogoUrl.isEmpty
        ? (fallback?.clearLogoUrl ?? "")
        : loaded.clearLogoUrl
      let resolvedClearLogoAspect = loaded.clearLogoAspect > 0
        ? loaded.clearLogoAspect
        : (fallback?.clearLogoAspect ?? 0)
      if loaded.title.isEmpty
        || loaded.poster.isEmpty
        || (loaded.backdrop.isEmpty && !resolvedBackdrop.isEmpty)
        || (loaded.cleanBackdrop.isEmpty && !resolvedCleanBackdrop.isEmpty)
        || (loaded.clearLogoPath.isEmpty && !resolvedClearLogoPath.isEmpty)
        || (loaded.clearLogoUrl.isEmpty && !resolvedClearLogoUrl.isEmpty)
        || (loaded.description.isEmpty && !(fallback?.description.isEmpty ?? true)) {
        return MarcoVideo(
          id: loaded.id.isEmpty ? target.videoId : loaded.id,
          siteKey: loaded.siteKey.isEmpty ? effectiveSiteKey : loaded.siteKey,
          siteName: loaded.siteName.isEmpty ? (fallback?.siteName ?? "") : loaded.siteName,
          title: resolvedTitle,
          poster: resolvedPoster,
          backdrop: resolvedBackdrop,
          posterHeaders: loaded.posterHeaders.isEmpty ? (fallback?.posterHeaders ?? [:]) : loaded.posterHeaders,
          remarks: loaded.remarks.isEmpty ? ((fallback?.remarks.isEmpty == false ? fallback?.remarks : nil) ?? target.remarks) : loaded.remarks,
          year: loaded.year.isEmpty ? (fallback?.year ?? "") : loaded.year,
          area: loaded.area.isEmpty ? (fallback?.area ?? "") : loaded.area,
          actor: loaded.actor.isEmpty ? (fallback?.actor ?? "") : loaded.actor,
          description: loaded.description.isEmpty ? (fallback?.description ?? "") : loaded.description,
          tag: loaded.tag.isEmpty ? (fallback?.tag ?? "") : loaded.tag,
          doubanScore: loaded.doubanScore ?? fallback?.doubanScore,
          rtScore: loaded.rtScore ?? fallback?.rtScore,
          lines: loaded.lines,
          sourceWarnings: loaded.sourceWarnings,
          badges: loaded.badges.isEmpty ? (fallback?.badges ?? []) : loaded.badges,
          cleanBackdrop: resolvedCleanBackdrop,
          clearLogoPath: resolvedClearLogoPath,
          clearLogoUrl: resolvedClearLogoUrl,
          clearLogoAspect: resolvedClearLogoAspect
        )
      }
      return loaded
    }
    if let seed = fallback {
      return seed
    }
    if let active = store.activeDetailVideo, active.id == target.videoId {
      return active
    }
    return MarcoVideo(
      id: target.videoId,
      siteKey: target.siteKey,
      title: target.title,
      poster: target.poster,
      remarks: target.remarks
    )
  }

  private var effectiveSiteKey: String {
    if let key = payload?.siteKey, !key.isEmpty { return key }
    if let seedKey = matchedSeedVideo?.siteKey, !seedKey.isEmpty { return seedKey }
    if !target.siteKey.isEmpty { return target.siteKey }
    return store.activeSite?.key ?? ""
  }

  private var effectiveSiteName: String {
    if let name = payload?.siteName, !name.isEmpty { return name }
    if !effectiveVideo.siteName.isEmpty { return effectiveVideo.siteName }
    return store.sites.first(where: { $0.key == effectiveSiteKey })?.name ?? effectiveSiteKey
  }

  private var effectiveHistory: MarcoHistoryItem? {
    if let hist = payload?.history {
      return hist
    }
    return store.history.first {
      $0.videoId == target.videoId && (effectiveSiteKey.isEmpty || $0.site == effectiveSiteKey)
    }
  }

  private var isFavorited: Bool {
    if let p = payload {
      return p.isFavorite
    }
    return store.favorites.contains { $0.videoId == target.videoId && $0.site == effectiveSiteKey }
  }

  private var activeLine: MarcoLine? {
    let lines = effectiveVideo.lines
    guard !lines.isEmpty else { return nil }
    let idx = max(0, min(selectedLineIndex, lines.count - 1))
    return lines[idx]
  }

  private var orderedIndexedEpisodes: [(originalIndex: Int, episode: MarcoEpisode)] {
    guard let line = activeLine else { return [] }
    let raw = line.episodes.enumerated().map { (originalIndex: $0.offset, episode: $0.element) }
    let hideSpecials = payload?.scrapeOverride?.hideSpecials ?? false
    let visible = hideSpecials ? raw.filter { !$0.episode.isSpecial } : raw
    let hasScrapedNumbers = visible.filter { $0.episode.effectiveEpisodeNumber != nil }.count >= 2
    guard sortByScrapedEpisode && hasScrapedNumbers else {
      return visible
    }
    let distinctSeasons = Set(
      visible.compactMap { $0.episode.effectiveSeasonNumber }.filter { $0 > 0 }
    )
    let hasMultiSeasons = distinctSeasons.count >= 2
    return visible.sorted { a, b in
      let aSpec = a.episode.isSpecial
      let bSpec = b.episode.isSpecial
      if aSpec != bSpec { return !aSpec }
      let aNum = a.episode.effectiveEpisodeNumber
      let bNum = b.episode.effectiveEpisodeNumber
      switch (aNum, bNum) {
      case let (na?, nb?):
        if hasMultiSeasons {
          let aSeason = a.episode.effectiveSeasonNumber ?? 0
          let bSeason = b.episode.effectiveSeasonNumber ?? 0
          if aSeason != bSeason { return aSeason < bSeason }
        }
        if na != nb { return na < nb }
        return a.originalIndex < b.originalIndex
      case (_?, nil):
        return true
      case (nil, _?):
        return false
      case (nil, nil):
        return a.originalIndex < b.originalIndex
      }
    }
  }

  private func resolvedEpisodeMeta(for episode: MarcoEpisode) -> MarcoEpisodeMeta? {
    let calTitle = episode.calibratedEpisodeTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    let calSummary = episode.calibratedEpisodeSummary.trimmingCharacters(in: .whitespacesAndNewlines)
    let calCover = episode.calibratedEpisodeCoverUrl.trimmingCharacters(in: .whitespacesAndNewlines)
    let baseMeta: MarcoEpisodeMeta? = episode.effectiveEpisodeNumber.flatMap { store.detailEpisodeMeta[$0] }
    if !calTitle.isEmpty || !calSummary.isEmpty || !calCover.isEmpty {
      return MarcoEpisodeMeta(
        episodeNumber: episode.effectiveEpisodeNumber ?? baseMeta?.episodeNumber ?? 0,
        title: !calTitle.isEmpty ? calTitle : (baseMeta?.title ?? ""),
        summary: !calSummary.isEmpty ? calSummary : (baseMeta?.summary ?? ""),
        coverUrl: !calCover.isEmpty ? calCover : (baseMeta?.coverUrl ?? "")
      )
    }
    return baseMeta
  }

  private var directedIndexedEpisodes: [(originalIndex: Int, episode: MarcoEpisode)] {
    let ordered = orderedIndexedEpisodes
    return isDescending ? Array(ordered.reversed()) : ordered
  }

  private var episodeRangeGroups: [(id: Int, label: String, range: Range<Int>)] {
    let directed = directedIndexedEpisodes
    guard directed.count > episodeGroupSize else { return [] }
    let total = directed.count
    var groups: [(id: Int, label: String, range: Range<Int>)] = []
    var start = 0
    var idx = 0
    while start < total {
      let end = min(start + episodeGroupSize, total)
      let firstEp = directed[start].episode.effectiveEpisodeNumber ?? (start + 1)
      let lastEp = directed[end - 1].episode.effectiveEpisodeNumber ?? end
      let label = "\(firstEp)-\(lastEp)"
      groups.append((id: idx, label: label, range: start..<end))
      start = end
      idx += 1
    }
    return groups
  }

  private var displayedEpisodes: [(originalIndex: Int, episode: MarcoEpisode)] {
    let directed = directedIndexedEpisodes
    guard !directed.isEmpty else { return [] }
    let query = episodeFilter.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if !query.isEmpty {
      return directed.filter { pair in
        let epNum = pair.episode.effectiveEpisodeNumber
        let meta = resolvedEpisodeMeta(for: pair.episode)
        return pair.episode.name.lowercased().contains(query)
          || pair.episode.originalFileName.lowercased().contains(query)
          || pair.episode.formattedSeasonEpisode.lowercased().contains(query)
          || (epNum.map { String($0).contains(query) } ?? false)
          || (meta?.title.lowercased().contains(query) ?? false)
          || (meta?.summary.lowercased().contains(query) ?? false)
      }
    }

    let groups = episodeRangeGroups
    if !groups.isEmpty && selectedEpisodeGroupIndex >= 0 && selectedEpisodeGroupIndex < groups.count {
      let range = groups[selectedEpisodeGroupIndex].range
      return Array(directed[range])
    }
    return directed
  }

  var body: some View {
    GeometryReader { viewportGeo in
      let heroHeight: CGFloat = min(max(viewportGeo.size.height * 0.68, 610), 700)

      ScrollViewReader { scrollProxy in
        ScrollView(.vertical, showsIndicators: false) {
          VStack(alignment: .leading, spacing: 34) {
            fullBleedDetailHeroStage(heroHeight: heroHeight)

            if !store.detailCast.isEmpty {
              castStripSection
                .transition(.opacity)
            }

            episodesSection(scrollProxy: scrollProxy)
              .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
          }
          .padding(.bottom, 56)
          .animation(.easeOut(duration: 0.26), value: store.detailCast.count)
          .animation(.easeOut(duration: 0.26), value: effectiveVideo.lines.count)
        }
        .coordinateSpace(name: "marcoDetailScroll")
      }
    }
    .ignoresSafeArea(.container, edges: .top)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .onAppear {
      isDescending = store.settings.episodesDescending
      syncLineSelectionWithHistory()
      focusDetailAmbientPoster()
      warmDetailHeroArtworkIfNeeded()
      triggerTitleEntrance()
    }
    .onChange(of: target.id) { _, _ in
      selectedEpisodeGroupIndex = 0
      highlightedEpisodeOriginalIndex = nil
      isSynopsisExpanded = false
      heroScrollY = 0
      heroPointerNorm = .zero
      focusDetailAmbientPoster()
      warmDetailHeroArtworkIfNeeded()
      triggerTitleEntrance()
    }
    .onChange(of: store.detailPayload?.video.id) { _, _ in
      selectedEpisodeGroupIndex = 0
      highlightedEpisodeOriginalIndex = nil
      if store.detailPayload == nil {
        selectedLineIndex = 0
      } else {
        syncLineSelectionWithHistory()
        focusDetailAmbientPoster()
      }
    }
    .onChange(of: effectiveVideo.backdrop) { _, _ in
      focusDetailAmbientPoster()
    }
    .onChange(of: effectiveVideo.cleanBackdrop) { _, _ in
      focusDetailAmbientPoster()
    }
    .onChange(of: selectedLineIndex) { _, _ in
      selectedEpisodeGroupIndex = 0
      highlightedEpisodeOriginalIndex = nil
    }
    .task(id: "\(effectiveSiteKey)|\(effectiveVideo.id)|\(effectiveVideo.title)") {
      multiPlatformRating = nil
      let title = effectiveVideo.title.trimmingCharacters(in: .whitespacesAndNewlines)
      guard !title.isEmpty else { return }
      let isLikelyTv = effectiveVideo.lines.contains { $0.episodes.count > 1 }
        || effectiveVideo.remarks.contains("集")
        || effectiveVideo.remarks.contains("季")
      let rating = await store.lookupMultiPlatformRatings(
        title: title,
        year: effectiveVideo.year,
        siteKey: effectiveSiteKey,
        videoId: effectiveVideo.id,
        isTv: isLikelyTv,
        knownDouban: effectiveVideo.doubanScore ?? 0
      )
      guard !Task.isCancelled else { return }
      if let rating, rating.hasAnyScore {
        multiPlatformRating = rating
      }
    }
    .sheet(isPresented: $showBatchDownloadSheet) {
      MarcoBatchDownloadSheet(
        store: store,
        siteKey: effectiveSiteKey,
        video: effectiveVideo,
        initialLineIndex: selectedLineIndex
      )
    }
    .sheet(isPresented: $showScrapeSheet) {
      MarcoSeriesScrapeSheet(
        store: store,
        siteKey: effectiveSiteKey,
        video: effectiveVideo,
        existingOverride: payload?.scrapeOverride
      )
    }
    .sheet(item: $singleEpisodeScrapeTarget) { epTarget in
      MarcoSingleEpisodeScrapeSheet(
        store: store,
        siteKey: effectiveSiteKey,
        video: effectiveVideo,
        line: epTarget.line,
        originalIndex: epTarget.originalIndex,
        episode: epTarget.episode,
        existingOverride: payload?.scrapeOverride
      )
    }
  }

  private func triggerTitleEntrance() {
    guard !reduceMotion else {
      titleEntranceProgress = 1.0
      return
    }
    titleEntranceProgress = 0.0
    withAnimation(.spring(response: 0.42, dampingFraction: 0.82)) {
      titleEntranceProgress = 1.0
    }
  }

  private func warmDetailHeroArtworkIfNeeded() {
    let vid = effectiveVideo
    guard !vid.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
    if vid.cleanBackdrop.isEmpty || (vid.clearLogoPath.isEmpty && vid.clearLogoUrl.isEmpty) {
      store.prefetchHeroArtwork(videos: [vid], activeIndex: 0)
    }
  }

  private func focusDetailAmbientPoster() {
    MarcoAmbientBackdropStore.shared.focusPoster(
      siteKey: effectiveSiteKey,
      videoId: effectiveVideo.id,
      title: effectiveVideo.title,
      rawUrl: effectiveVideo.preferredHeroCleanBackdropUrl
    )
  }

  // MARK: - Edge-to-Edge 610pt+ Full-Bleed Cinematic Detail Hero Stage (3-Plane 120Hz Parallax + ClearLogo)

  private func fullBleedDetailHeroStage(heroHeight: CGFloat) -> some View {
    let displayVideo = effectiveVideo
    let history = effectiveHistory
    let isResolvingLines = store.isLoadingDetail && displayVideo.lines.isEmpty

    let activeScrollY: CGFloat = reduceMotion ? 0 : heroScrollY
    let positiveScrollY: CGFloat = max(0, activeScrollY)
    let pullDownStretch: CGFloat = activeScrollY < 0
      ? min(1.22, 1.08 + (-activeScrollY / 260.0) * 0.14)
      : 1.08
    let backdropScale: CGFloat = reduceMotion ? 1.0 : max(1.08, pullDownStretch)
    let activePointer: CGPoint = reduceMotion ? .zero : heroPointerNorm
    let pointerMag: CGFloat = reduceMotion ? 0 : min(1.0, hypot(activePointer.x, activePointer.y))
    let focusProgress: CGFloat = reduceMotion ? 1.0 : min(1.0, max(0.0, titleEntranceProgress))
    let centerScale: CGFloat = reduceMotion ? 1.0 : (0.90 + 0.10 * focusProgress)
    let centerFloatY: CGFloat = reduceMotion ? 0 : ((1.0 - focusProgress) * 14.0)

    let plane0OffsetX: CGFloat = reduceMotion ? 0 : (-activePointer.x * 6)
    let plane0OffsetY: CGFloat = reduceMotion ? 0 : ((positiveScrollY * 0.34) - activePointer.y * 6)
    let plane1OffsetY: CGFloat = reduceMotion ? 0 : (-(positiveScrollY * 0.14))
    let plane2OffsetX: CGFloat = reduceMotion ? 0 : (activePointer.x * 12)
    let plane2OffsetY: CGFloat = reduceMotion ? 0 : (-(positiveScrollY * 0.28) + centerFloatY + activePointer.y * 12)

    return ZStack(alignment: .bottomLeading) {
      // Plane 0: Clean Textless 16:9 Backdrop with 1.08 -> 1.22 pull-down stretch, +0.34y slow sink, -6pt inverse pointer shift
      MarcoDetailHeroBackdropLayer(
        posterUrl: displayVideo.preferredHeroCleanBackdropUrl,
        posterHeaders: displayVideo.cleanBackdrop.isEmpty && displayVideo.backdrop.isEmpty ? displayVideo.posterHeaders : [:],
        fallbackPortraitUrl: displayVideo.poster,
        title: displayVideo.title,
        year: displayVideo.year,
        videoId: displayVideo.id,
        siteKey: effectiveSiteKey,
        backdropScale: backdropScale,
        backdropOffsetX: plane0OffsetX,
        backdropOffsetY: plane0OffsetY
      )

      // Plane 1 (Mid-Ground -0.14y) + Plane 2 (Transparent PNG ClearLogo -0.28y, +12pt forward pointer, optical shadow)
      detailHeroMetadataColumn(
        video: displayVideo,
        history: history,
        isResolvingLines: isResolvingLines,
        plane1OffsetY: plane1OffsetY,
        plane2OffsetX: plane2OffsetX,
        plane2OffsetY: plane2OffsetY,
        centerScale: centerScale,
        pointerMagnitude: pointerMag
      )
      .frame(maxWidth: 780, alignment: .leading)
      .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
      .padding(.top, 136)
      .padding(.bottom, 46)
    }
    .frame(maxWidth: .infinity, minHeight: heroHeight, alignment: .bottomLeading)
    .background {
      GeometryReader { geo in
        let minY = geo.frame(in: .named("marcoDetailScroll")).minY
        let clampedScrollY = min(max(-minY, -220), heroHeight + 80)
        let quantized = (clampedScrollY * 2).rounded() / 2
        Color.clear
          .onAppear {
            if !reduceMotion && heroScrollY != quantized {
              heroScrollY = quantized
            }
          }
          .onChange(of: quantized) { _, next in
            if !reduceMotion && heroScrollY != next {
              heroScrollY = next
            }
          }
      }
      .allowsHitTesting(false)
    }
    .animation(reduceMotion ? nil : .interactiveSpring(response: 0.22, dampingFraction: 0.84), value: heroPointerNorm)
    .overlay {
      MarcoHeroPointerTracker(
        isEnabled: !reduceMotion,
        onPointerMove: { pt in
          heroPointerNorm = pt
        }
      )
    }
  }

  private func detailHeroMetadataColumn(
    video: MarcoVideo,
    history: MarcoHistoryItem?,
    isResolvingLines: Bool,
    plane1OffsetY: CGFloat,
    plane2OffsetX: CGFloat,
    plane2OffsetY: CGFloat,
    centerScale: CGFloat,
    pointerMagnitude: CGFloat
  ) -> some View {
    VStack(alignment: .leading, spacing: 14) {
      HStack(spacing: 8) {
        if !effectiveSiteName.isEmpty {
          HStack(spacing: 6) {
            Circle()
              .fill(Color.green)
              .frame(width: 6, height: 6)
            Text(effectiveSiteName)
              .font(.system(size: 11.5, weight: .semibold))
          }
          .foregroundStyle(.white.opacity(0.94))
          .padding(.horizontal, 11)
          .padding(.vertical, 4.5)
          .background(.ultraThinMaterial, in: Capsule())
          .overlay(Capsule().strokeBorder(Color.white.opacity(0.24), lineWidth: 0.8))
        }

        if isResolvingLines {
          HStack(spacing: 6) {
            ProgressView()
              .controlSize(.mini)
              .scaleEffect(0.76)
            Text("正在解析播放线路…")
              .font(.system(size: 11, weight: .medium))
          }
          .foregroundStyle(.white.opacity(0.84))
          .padding(.horizontal, 10)
          .padding(.vertical, 4)
          .background(Color.white.opacity(0.12), in: Capsule())
          .overlay(Capsule().strokeBorder(Color.white.opacity(0.18), lineWidth: 0.7))
          .transition(.opacity)
        }
      }
      .offset(y: plane1OffsetY)

      // Plane 2: Transparent PNG ClearLogo Foreground Layer (0ms shared MarcoClearLogoCache hit from Home + pure native racing)
      MarcoClearLogoTitleView(
        title: video.title,
        year: video.year,
        tag: video.tag,
        remarks: video.remarks,
        descriptionText: video.description,
        clearLogoPath: video.clearLogoPath,
        clearLogoUrl: video.clearLogoUrl,
        clearLogoAspect: video.clearLogoAspect,
        tmdbConfig: store.tmdbConfig,
        isPrivate: store.privacyStatus.unlocked || (store.sites.first(where: { $0.key == effectiveSiteKey })?.isPrivate ?? false),
        pointerMagnitude: pointerMagnitude,
        allowTextSelection: true
      )
      .scaleEffect(centerScale, anchor: .leading)
      .offset(x: plane2OffsetX, y: plane2OffsetY)

      VStack(alignment: .leading, spacing: 14) {
        metadataPillsRow(video: video)
          .animation(.easeOut(duration: 0.24), value: payload != nil)

        if !video.sourceWarnings.isEmpty {
          VStack(alignment: .leading, spacing: 4) {
            ForEach(Array(video.sourceWarnings.enumerated()), id: \.offset) { _, warn in
              Label(warn, systemImage: "exclamationmark.triangle.fill")
                .font(.caption)
                .foregroundStyle(Color.yellow)
            }
          }
          .padding(.horizontal, 12)
          .padding(.vertical, 7)
          .background(Color.yellow.opacity(0.16), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }

        if !video.actor.isEmpty {
          Text("主演：\(video.actor)")
            .font(.system(size: 13, weight: .medium))
            .foregroundStyle(Color.white.opacity(0.84))
            .lineLimit(2)
            .transition(.opacity)
        }

        detailSynopsisBlock(video: video)

        detailHeroActionBar(
          video: video,
          history: history,
          isResolvingLines: isResolvingLines
        )
      }
      .offset(y: plane1OffsetY)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
  }

  @ViewBuilder
  private func detailSynopsisBlock(video: MarcoVideo) -> some View {
    if !video.description.isEmpty {
      VStack(alignment: .leading, spacing: 6) {
        Text(video.description)
          .font(.system(size: 14))
          .lineSpacing(4)
          .foregroundStyle(Color.white.opacity(0.84))
          .lineLimit(isSynopsisExpanded ? nil : 3)
          .fixedSize(horizontal: false, vertical: true)
          .frame(maxWidth: 740, alignment: .leading)

        if video.description.count > 90 {
          Button(isSynopsisExpanded ? "收起简介" : "展开全部简介") {
            withAnimation(.easeInOut(duration: 0.20)) {
              isSynopsisExpanded.toggle()
            }
          }
          .buttonStyle(.plain)
          .font(.system(size: 12, weight: .semibold))
          .foregroundStyle(Color.cyan)
        }
      }
      .transition(.opacity)
    } else if store.isLoadingDetail && payload == nil {
      VStack(alignment: .leading, spacing: 8) {
        MarcoShimmerBar(width: 520, height: 13, cornerRadius: 6, forceDarkTone: true)
        MarcoShimmerBar(width: 380, height: 13, cornerRadius: 6, forceDarkTone: true)
      }
      .padding(.vertical, 4)
      .transition(.opacity)
    }
  }

  private func detailHeroActionBar(
    video: MarcoVideo,
    history: MarcoHistoryItem?,
    isResolvingLines: Bool
  ) -> some View {
    let canPlayNow = !video.lines.isEmpty && !(activeLine?.episodes.isEmpty ?? true)

    return HStack(spacing: 10) {
      Button {
        triggerPrimaryPlay()
      } label: {
        HStack(spacing: 8) {
          if isResolvingLines {
            ProgressView()
              .controlSize(.mini)
              .scaleEffect(0.78)
          } else {
            Image(systemName: "play.fill")
              .font(.system(size: 13, weight: .bold))
          }
          Text(primaryPlayButtonTitle(history: history))
            .font(.system(size: 14, weight: .bold))
        }
        .foregroundStyle(.black)
        .padding(.horizontal, 24)
        .frame(height: 44)
        .background(
          canPlayNow ? Color.white : Color.white.opacity(isResolvingLines ? 0.72 : 0.45),
          in: Capsule()
        )
        .shadow(
          color: .white.opacity(primaryHovered && canPlayNow ? 0.30 : 0.12),
          radius: primaryHovered && canPlayNow ? 16 : 8,
          y: 4
        )
        .scaleEffect(primaryHovered && canPlayNow ? 1.03 : 1.0)
      }
      .buttonStyle(.plain)
      .disabled(!canPlayNow)
      .onHover { primaryHovered = $0 }
      .animation(.spring(response: 0.24, dampingFraction: 0.78), value: primaryHovered)

      MarcoDetailGlassActionPill(
        symbol: isFavorited ? "star.fill" : "star",
        symbolTint: isFavorited ? .yellow : .white,
        title: isFavorited ? "已收藏" : "收藏",
        disabled: effectiveSiteKey.isEmpty || effectiveVideo.id.isEmpty
      ) {
        Task { await store.toggleFavorite(siteKey: effectiveSiteKey, video: effectiveVideo) }
      }

      MarcoDetailGlassActionPill(
        symbol: "arrow.down.circle",
        symbolTint: .white,
        title: "批量下载",
        disabled: effectiveVideo.lines.isEmpty
      ) {
        showBatchDownloadSheet = true
      }

      MarcoDetailGlassActionPill(
        symbol: "wand.and.stars",
        symbolTint: .cyan,
        title: "剧集校准",
        disabled: payload == nil
      ) {
        showScrapeSheet = true
      }

      MarcoDetailGlassActionPill(
        symbol: "magnifyingglass",
        symbolTint: .white,
        title: "跨源搜索",
        disabled: effectiveVideo.title.isEmpty
      ) {
        triggerCrossSourceSearch()
      }

      if let hist = history, hist.durationMs > 0 {
        VStack(alignment: .leading, spacing: 4) {
          GeometryReader { pGeo in
            ZStack(alignment: .leading) {
              Capsule().fill(Color.white.opacity(0.20))
              Capsule()
                .fill(Color.cyan)
                .frame(width: max(6, pGeo.size.width * CGFloat(hist.progressFraction)))
            }
          }
          .frame(width: 148, height: 4)

          Text(
            "已看 \(MarcoFormatters.duration(Double(hist.positionMs) / 1000.0)) / \(MarcoFormatters.duration(Double(hist.durationMs) / 1000.0))"
          )
          .font(.system(size: 10.5, design: .monospaced))
          .foregroundStyle(Color.white.opacity(0.78))

          if let p = payload, !p.crossSourceResumeFromSite.isEmpty {
            let badge = p.crossSourceMatchLabel.isEmpty ? "跨源" : "跨源·\(p.crossSourceMatchLabel)"
            Text("已衔接\(badge)进度")
              .font(.system(size: 10, weight: .semibold))
              .foregroundStyle(Color.cyan.opacity(0.92))
          }
        }
        .padding(.leading, 6)
      }
    }
    .padding(.top, 4)
  }

  private func triggerCrossSourceSearch() {
    let title = effectiveVideo.title.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !title.isEmpty else { return }
    store.presentedDetailTarget = nil
    store.selectedSection = .search
    Task { await store.startGlobalSearch(title) }
  }

  private func metadataPillsRow(video: MarcoVideo) -> some View {
    let mp = multiPlatformRating
    let effectiveDouban = (video.doubanScore ?? 0) > 0 ? (video.doubanScore ?? 0) : (mp?.douban ?? 0)
    let effectiveRt = (video.rtScore ?? 0) > 0 ? (video.rtScore ?? 0) : (mp?.rottenTomatoes ?? 0)
    return ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 8) {
        if effectiveDouban > 0 {
          heroBadge("★ 豆瓣 \(String(format: "%.1f", effectiveDouban))", fill: Color(red: 0.88, green: 0.56, blue: 0.08).opacity(0.88))
        }
        if let tmdb = mp?.tmdb, tmdb > 0 {
          heroBadge("TMDB \(String(format: "%.1f", tmdb))", fill: Color(red: 0.05, green: 0.56, blue: 0.72).opacity(0.86))
        }
        if let bgm = mp?.bangumi, bgm > 0 {
          heroBadge("BGM \(String(format: "%.1f", bgm))", fill: Color(red: 0.88, green: 0.34, blue: 0.52).opacity(0.86))
        }
        if let imdb = mp?.imdb, imdb > 0 {
          heroBadge("IMDb \(String(format: "%.1f", imdb))", fill: Color(red: 0.76, green: 0.58, blue: 0.06).opacity(0.90))
        }
        if effectiveRt > 0 {
          heroBadge("烂番茄 \(effectiveRt)%", fill: Color.red.opacity(0.82))
        }
        if let rtAud = mp?.rtAudience, rtAud > 0 {
          heroBadge("爆米花 \(rtAud)%", fill: Color.orange.opacity(0.80))
        }
        if let mc = mp?.metacritic, mc > 0 {
          heroBadge("MC \(mc)", fill: Color.green.opacity(0.76))
        }
        if let trakt = mp?.trakt, trakt > 0 {
          heroBadge("Trakt \(String(format: "%.1f", trakt))", fill: Color.purple.opacity(0.78))
        }
        if !video.year.isEmpty {
          heroBadge(video.year)
        }
        if !video.area.isEmpty {
          heroBadge(video.area)
        }
        if !video.tag.isEmpty {
          heroBadge(video.tag)
        }
        if !video.remarks.isEmpty {
          heroBadge(video.remarks, fill: Color.cyan.opacity(0.32))
        }
        ForEach(Array(video.badges.enumerated()), id: \.offset) { _, badge in
          if !badge.isEmpty {
            heroBadge(badge, fill: Color.indigo.opacity(0.68))
          }
        }
      }
    }
    .scrollClipDisabled()
  }

  private func heroBadge(_ text: String, fill: Color = Color.white.opacity(0.16)) -> some View {
    Text(text)
      .font(.system(size: 11.5, weight: .semibold))
      .foregroundStyle(Color.white)
      .padding(.horizontal, 10)
      .padding(.vertical, 4)
      .background(fill, in: Capsule())
      .overlay(Capsule().strokeBorder(Color.white.opacity(0.20), lineWidth: 0.65))
  }

  private func conciseEpisodeLabel(for ep: MarcoEpisode, fallbackIndex: Int) -> String {
    if ep.isSpecial {
      let tag = ep.specialTag.trimmingCharacters(in: .whitespacesAndNewlines)
      if !tag.isEmpty { return tag }
      let lbl = ep.displayLabel.trimmingCharacters(in: .whitespacesAndNewlines)
      return lbl.isEmpty ? "特别篇" : lbl
    }
    if let epNum = ep.effectiveEpisodeNumber, epNum > 0 {
      let base: String
      if let s = ep.effectiveSeasonNumber, s > 1 {
        base = String(format: "S%02dE%02d", s, epNum)
      } else {
        base = "第 \(epNum) 集"
      }
      let epTitle = (store.detailEpisodeMeta[epNum]?.title ?? "")
        .trimmingCharacters(in: .whitespacesAndNewlines)
      if !epTitle.isEmpty && epTitle != base && !MarcoHistoryItem.isGenericEpisodeName(epTitle) {
        return "\(base) · \(epTitle)"
      }
      return base
    }
    let lbl = ep.displayLabel.trimmingCharacters(in: .whitespacesAndNewlines)
    if !lbl.isEmpty && !MarcoHistoryItem.isGenericEpisodeName(lbl) && !lbl.contains("/") {
      return lbl
    }
    let raw = ep.name.trimmingCharacters(in: .whitespacesAndNewlines)
    if !raw.isEmpty && !MarcoHistoryItem.isGenericEpisodeName(raw) && !raw.contains("/") && raw.count <= 24 {
      return raw
    }
    return "第 \(max(1, fallbackIndex + 1)) 集"
  }

  private func resolveResumedLineIndex(for hist: MarcoHistoryItem, in lines: [MarcoLine]) -> Int? {
    if !hist.line.isEmpty, let exact = lines.firstIndex(where: { $0.name == hist.line }) {
      return exact
    }
    // Cross-device netdisk drive equivalence (e.g. Android `夸父智1` <-> macOS `夸克网盘`),
    // preferring a compatible line that also contains a matching episode.
    let compatIndices = lines.indices.filter { hist.matchesLine(lines[$0]) }
    if let withEp = compatIndices.first(where: { hist.bestMatchingEpisodeIndex(in: lines[$0]) != nil }) {
      return withEp
    }
    return compatIndices.first
  }

  private func resolveResumedEpisode(for hist: MarcoHistoryItem) -> (line: MarcoLine, episode: MarcoEpisode, originalIndex: Int, fallbackIndex: Int)? {
    let lines = effectiveVideo.lines
    guard !lines.isEmpty else { return nil }
    let lineIdx = resolveResumedLineIndex(for: hist, in: lines) ?? max(0, min(selectedLineIndex, lines.count - 1))
    let line = lines[lineIdx]
    guard !line.episodes.isEmpty else { return nil }
    if let matchedIdx = hist.bestMatchingEpisodeIndex(in: line) {
      return (line, line.episodes[matchedIdx], matchedIdx, matchedIdx)
    }
    if sortByScrapedEpisode && line.name == activeLine?.name {
      let ordered = orderedIndexedEpisodes
      if !ordered.isEmpty {
        let clamped = max(0, min(hist.index, ordered.count - 1))
        return (line, ordered[clamped].episode, ordered[clamped].originalIndex, clamped)
      }
    }
    let clamped = max(0, min(hist.index, line.episodes.count - 1))
    return (line, line.episodes[clamped], clamped, clamped)
  }

  private func primaryPlayButtonTitle(history: MarcoHistoryItem?) -> String {
    if let hist = history {
      if let matched = resolveResumedEpisode(for: hist) {
        return "续播 · \(conciseEpisodeLabel(for: matched.episode, fallbackIndex: matched.fallbackIndex))"
      }
      return "续播 · \(hist.friendlyEpisodeLabel)"
    }
    if sortByScrapedEpisode, let firstOrdered = orderedIndexedEpisodes.first {
      return "立即播放 · \(conciseEpisodeLabel(for: firstOrdered.episode, fallbackIndex: 0))"
    }
    if let firstEp = activeLine?.episodes.first {
      return "立即播放 · \(conciseEpisodeLabel(for: firstEp, fallbackIndex: 0))"
    }
    return "立即播放"
  }

  // MARK: - Unclipped Cast Strip

  private var castStripSection: some View {
    VStack(alignment: .leading, spacing: 14) {
      Text("演职阵容")
        .font(.system(size: 22, weight: .bold))
        .tracking(-0.3)
        .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)

      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 18) {
          ForEach(Array(store.detailCast.enumerated()), id: \.offset) { _, member in
            VStack(spacing: 7) {
              MarcoPosterImageView(
                urlString: member.avatarUrl,
                cornerRadius: 32,
                contentMode: .fill,
                placeholderSymbol: "person.fill",
                decodeTier: .card
              )
              .frame(width: 64, height: 64)
              .clipShape(Circle())
              .overlay(
                Circle()
                  .strokeBorder(Color.white.opacity(0.22), lineWidth: 1.0)
              )

              Text(member.name)
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundStyle(.primary)
                .lineLimit(1)

              if !member.role.isEmpty {
                Text(member.role)
                  .font(.system(size: 11))
                  .foregroundStyle(.secondary.opacity(0.84))
                  .lineLimit(1)
              }
            }
            .frame(width: 82)
          }
        }
        .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
        .padding(.vertical, 6)
      }
      .scrollClipDisabled()
    }
  }

  // MARK: - Rich Apple TV+ / Infuse-Style Play Lines & Episodes Panel

  private func episodesSection(scrollProxy: ScrollViewProxy) -> some View {
    let lines = effectiveVideo.lines
    let isSkeletonActive = store.isLoadingDetail && lines.isEmpty

    return VStack(alignment: .leading, spacing: 18) {
      episodesHeaderBar(
        scrollProxy: scrollProxy,
        hasLines: !lines.isEmpty,
        isSkeletonActive: isSkeletonActive
      )

      if isSkeletonActive {
        MarcoDetailEpisodesShimmerSkeleton(useCompactGrid: useCompactEpisodeGrid)
          .transition(.opacity)
      } else if let err = store.detailError, lines.isEmpty {
        MarcoDetailErrorRecoveryCard(
          errorMessage: err,
          canCrossSearch: !effectiveVideo.title.isEmpty,
          onRetry: {
            Task { await store.loadDetail(for: target) }
          },
          onCrossSourceSearch: {
            triggerCrossSourceSearch()
          }
        )
        .transition(.opacity)
      } else if lines.isEmpty {
        HStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "play.slash",
            title: "暂无可用播放线路",
            message: "该影片在当前片源中未解析出可播放剧集，可点击下方按钮尝试跨源搜索其他可用片源。",
            actionTitle: effectiveVideo.title.isEmpty ? nil : "跨源搜索其他片源"
          ) {
            triggerCrossSourceSearch()
          }
          Spacer()
        }
        .padding(.vertical, 16)
        .transition(.opacity)
      } else {
        episodesLoadedContent(lines: lines)
          .transition(.opacity)
      }
    }
    .animation(.easeOut(duration: 0.26), value: isSkeletonActive)
    .animation(.easeOut(duration: 0.26), value: lines.count)
  }

  private func episodesHeaderBar(
    scrollProxy: ScrollViewProxy,
    hasLines: Bool,
    isSkeletonActive: Bool
  ) -> some View {
    let isDark = colorScheme == .dark
    return HStack(alignment: .center, spacing: 10) {
      Text("播放线路与选集")
        .font(.system(size: 22, weight: .bold))
        .tracking(-0.3)

      if let line = activeLine {
        Text("共 \(line.episodes.count) 集")
          .font(.system(size: 11.5, weight: .semibold, design: .rounded))
          .foregroundStyle(.secondary)
          .padding(.horizontal, 10)
          .padding(.vertical, 4)
          .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
          .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.7))
      } else if isSkeletonActive {
        HStack(spacing: 6) {
          ProgressView()
            .controlSize(.mini)
          Text("同步播放线路中…")
            .font(.system(size: 11.5, weight: .medium))
            .foregroundStyle(.secondary)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.7))
      }

      if store.isLoadingEpisodeMeta && hasLines {
        HStack(spacing: 5) {
          ProgressView()
            .controlSize(.mini)
          Text("同步分集剧情…")
            .font(.system(size: 11))
            .foregroundStyle(.secondary)
        }
      }

      Spacer()

      if hasLines {
        // Numeric Episode Quick Jump (# N)
        if let line = activeLine, line.episodes.count > 1 {
          HStack(spacing: 5) {
            Text("#")
              .font(.system(size: 12, weight: .bold, design: .monospaced))
              .foregroundStyle(Color.cyan)
            TextField("定位集数", text: $episodeJumpText)
              .textFieldStyle(.plain)
              .font(.system(size: 12, design: .monospaced))
              .frame(width: 62)
              .onSubmit {
                performNumericEpisodeJump(scrollProxy: scrollProxy)
              }
            Button {
              performNumericEpisodeJump(scrollProxy: scrollProxy)
            } label: {
              Image(systemName: "arrow.turn.down.right")
                .font(.system(size: 10.5, weight: .bold))
                .foregroundStyle(episodeJumpText.isEmpty ? Color.secondary : Color.cyan)
            }
            .buttonStyle(.plain)
            .help("快速定位至指定集数")
          }
          .padding(.horizontal, 11)
          .frame(height: 32)
          .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
          .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
        }

        // Keyword Filter
        HStack(spacing: 6) {
          Image(systemName: "magnifyingglass")
            .font(.system(size: 11.5))
            .foregroundStyle(.secondary)
          TextField("搜索集数或剧情…", text: $episodeFilter)
            .textFieldStyle(.plain)
            .font(.system(size: 12.5))
          if !episodeFilter.isEmpty {
            Button {
              episodeFilter = ""
            } label: {
              Image(systemName: "xmark.circle.fill")
                .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
          }
        }
        .padding(.horizontal, 12)
        .frame(width: 176, height: 32)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))

        // Rich Card View / Compact Number Grid Toggle
        HStack(spacing: 2) {
          Button {
            withAnimation(.easeInOut(duration: 0.18)) { useCompactEpisodeGrid = false }
          } label: {
            Image(systemName: "rectangle.grid.1x2")
              .font(.system(size: 11.5, weight: .semibold))
              .foregroundStyle(!useCompactEpisodeGrid ? Color.black : Color.secondary)
              .frame(width: 30, height: 26)
              .background(!useCompactEpisodeGrid ? Color.white : Color.clear, in: Capsule())
          }
          .buttonStyle(.plain)
          .help("分集图文卡片视图")

          Button {
            withAnimation(.easeInOut(duration: 0.18)) { useCompactEpisodeGrid = true }
          } label: {
            Image(systemName: "square.grid.3x3")
              .font(.system(size: 11.5, weight: .semibold))
              .foregroundStyle(useCompactEpisodeGrid ? Color.black : Color.secondary)
              .frame(width: 30, height: 26)
              .background(useCompactEpisodeGrid ? Color.white : Color.clear, in: Capsule())
          }
          .buttonStyle(.plain)
          .help("数字标号网格视图")
        }
        .padding(3)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))

        Button {
          withAnimation(.easeInOut(duration: 0.18)) {
            sortByScrapedEpisode.toggle()
          }
        } label: {
          HStack(spacing: 5) {
            Image(systemName: sortByScrapedEpisode ? "number" : "list.bullet")
              .font(.system(size: 11, weight: .semibold))
            Text(sortByScrapedEpisode ? "按集号" : "按原序")
              .font(.system(size: 12, weight: .medium))
          }
          .padding(.horizontal, 11)
          .frame(height: 32)
          .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
          .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
        }
        .buttonStyle(.plain)
        .help("切换按文件名识别集号排序 / 按资源原始文件顺序")

        Button {
          isDescending.toggle()
          if selectedEpisodeGroupIndex >= 0 {
            selectedEpisodeGroupIndex = 0
          }
        } label: {
          HStack(spacing: 5) {
            Image(systemName: "arrow.up.arrow.down")
              .font(.system(size: 11, weight: .semibold))
            Text(isDescending ? "倒序" : "正序")
              .font(.system(size: 12, weight: .medium))
          }
          .padding(.horizontal, 12)
          .frame(height: 32)
          .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
          .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
        }
        .buttonStyle(.plain)
      }
    }
  }

  private func episodesLoadedContent(lines: [MarcoLine]) -> some View {
    let isDark = colorScheme == .dark
    return VStack(alignment: .leading, spacing: 16) {
      // Play Lines Selector Rail
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 8) {
          ForEach(Array(lines.enumerated()), id: \.offset) { idx, line in
            let isSelected = idx == selectedLineIndex
            let hasCloud = line.episodes.contains { !$0.cloudProvider.isEmpty }
            let selectedFg: Color = isDark ? Color.black : Color.white
            let selectedBg: Color = isDark ? Color.white : Color.accentColor
            Button {
              withAnimation(.spring(response: 0.28, dampingFraction: 0.82)) {
                selectedLineIndex = idx
              }
            } label: {
              HStack(spacing: 6) {
                if hasCloud {
                  Image(systemName: "icloud.fill")
                    .font(.system(size: 10.5))
                    .foregroundStyle(isSelected ? (isDark ? Color.blue : Color.white) : Color.cyan)
                }
                Text(line.name.isEmpty ? "线路 \(idx + 1)" : line.name)
                  .font(.system(size: 13, weight: isSelected ? .bold : .medium))
                Text("\(line.episodes.count)")
                  .font(.system(size: 10.5, weight: .bold, design: .rounded))
                  .opacity(isSelected ? 0.88 : 0.56)
              }
              .foregroundStyle(isSelected ? selectedFg : Color.primary.opacity(0.84))
              .padding(.horizontal, 15)
              .padding(.vertical, 8)
              .background {
                if isSelected {
                  Capsule()
                    .fill(selectedBg)
                    .shadow(color: .black.opacity(isDark ? 0.24 : 0.14), radius: 6, y: 2)
                    .matchedGeometryEffect(id: "marcoDetailActiveLine", in: detailLineNamespace)
                } else {
                  Capsule()
                    .fill(marcoDetailGlassFill(isDark: isDark))
                    .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
                }
              }
            }
            .buttonStyle(.plain)
          }
        }
        .padding(.vertical, 4)
      }
      .scrollClipDisabled()

      // Automatic Range Grouping Tabs (e.g. 第 1-20 集 / 第 21-40 集 / 全部)
      let groups = episodeRangeGroups
      if !groups.isEmpty && episodeFilter.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
        ScrollView(.horizontal, showsIndicators: false) {
          HStack(spacing: 8) {
            ForEach(groups, id: \.id) { grp in
              let isSelected = selectedEpisodeGroupIndex == grp.id
              Button {
                withAnimation(.easeInOut(duration: 0.18)) {
                  selectedEpisodeGroupIndex = grp.id
                }
              } label: {
                Text("第 \(grp.label) 集")
                  .font(.system(size: 12, weight: isSelected ? .bold : .medium, design: .rounded))
                  .foregroundStyle(isSelected ? Color.white : Color.secondary)
                  .padding(.horizontal, 13)
                  .padding(.vertical, 6)
                  .background {
                    if isSelected {
                      Capsule().fill(Color.accentColor)
                    } else {
                      Capsule().fill(marcoDetailGlassFill(isDark: isDark))
                    }
                  }
                  .overlay(
                    Capsule().strokeBorder(
                      isSelected ? Color.white.opacity(0.28) : marcoDetailGlassBorder(isDark: isDark),
                      lineWidth: 0.8
                    )
                  )
              }
              .buttonStyle(.plain)
            }

            let showAllSelected = selectedEpisodeGroupIndex == -1
            Button {
              withAnimation(.easeInOut(duration: 0.18)) {
                selectedEpisodeGroupIndex = -1
              }
            } label: {
              Text("全部 (\(activeLine?.episodes.count ?? 0))")
                .font(.system(size: 12, weight: showAllSelected ? .bold : .medium, design: .rounded))
                .foregroundStyle(showAllSelected ? Color.white : Color.secondary)
                .padding(.horizontal, 13)
                .padding(.vertical, 6)
                .background {
                  if showAllSelected {
                    Capsule().fill(Color.accentColor)
                  } else {
                    Capsule().fill(marcoDetailGlassFill(isDark: isDark))
                  }
                }
                .overlay(
                  Capsule().strokeBorder(
                    showAllSelected ? Color.white.opacity(0.28) : marcoDetailGlassBorder(isDark: isDark),
                    lineWidth: 0.8
                  )
                )
            }
            .buttonStyle(.plain)
          }
          .padding(.vertical, 2)
        }
        .scrollClipDisabled()
      }

      if let line = activeLine {
        if line.hasMissingNumbers && !line.missingEpisodeNumbers.isEmpty {
          let previewNums = line.missingEpisodeNumbers.prefix(10).map(String.init).joined(separator: "、")
          let suffix = line.missingEpisodeNumbers.count > 10 ? " 等 \(line.missingEpisodeNumbers.count) 集" : " 集"
          HStack(spacing: 8) {
            Image(systemName: "sparkles.rectangle.stack")
              .font(.system(size: 12, weight: .semibold))
              .foregroundStyle(Color.orange)
            Text("已按文件名精准识别集号 · 当前线路缺失第 \(previewNums)\(suffix)（右键或点击单集卡片右上角魔棒可手动刮削校准）")
              .font(.system(size: 12, weight: .medium))
              .foregroundStyle(.secondary)
              .lineLimit(2)
            Spacer(minLength: 4)
          }
          .padding(.horizontal, 13)
          .padding(.vertical, 8)
          .background(Color.orange.opacity(isDark ? 0.12 : 0.08), in: RoundedRectangle(cornerRadius: 11, style: .continuous))
          .overlay(
            RoundedRectangle(cornerRadius: 11, style: .continuous)
              .strokeBorder(Color.orange.opacity(0.28), lineWidth: 0.8)
          )
        }

        if displayedEpisodes.isEmpty {
          Text("未找到匹配「\(episodeFilter)」的剧集")
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .padding(.vertical, 20)
        } else if useCompactEpisodeGrid {
          LazyVGrid(
            columns: [GridItem(.adaptive(minimum: 128, maximum: 186), spacing: 12)],
            spacing: 12
          ) {
            ForEach(displayedEpisodes, id: \.originalIndex) { pair in
              let epNum = pair.episode.effectiveEpisodeNumber
              let meta = resolvedEpisodeMeta(for: pair.episode)
              let isResumed = isResumedEpisode(line: line, originalIndex: pair.originalIndex, episode: pair.episode)
              let isHighlighted = highlightedEpisodeOriginalIndex == pair.originalIndex
              let epFallbackBackdrop = effectiveVideo.preferredHeroCleanBackdropUrl.isEmpty
                ? effectiveVideo.poster
                : effectiveVideo.preferredHeroCleanBackdropUrl
              MarcoEpisodeCompactTile(
                episodeNumber: epNum,
                fallbackIndex: pair.originalIndex + 1,
                episode: pair.episode,
                meta: meta,
                fallbackPoster: epFallbackBackdrop,
                videoTitle: effectiveVideo.title,
                lineName: line.name,
                isResumed: isResumed,
                isHighlighted: isHighlighted,
                onPlay: {
                  let resumeMs = isResumed ? effectiveResumeMs(for: effectiveHistory) : 0
                  launchPlayback(line: line, episodeIndex: pair.originalIndex, resumeMs: resumeMs)
                },
                onDownload: {
                  Task {
                    await store.enqueueDownloads(
                      siteKey: effectiveSiteKey,
                      video: effectiveVideo,
                      lineName: line.name,
                      episodes: [(index: pair.originalIndex, episode: pair.episode)]
                    )
                  }
                },
                onManualScrape: {
                  singleEpisodeScrapeTarget = MarcoSingleEpisodeScrapeTarget(
                    line: line,
                    originalIndex: pair.originalIndex,
                    episode: pair.episode
                  )
                }
              )
              .id("ep_\(pair.originalIndex)")
            }
          }
          .padding(.top, 4)
        } else {
          LazyVGrid(
            columns: [GridItem(.adaptive(minimum: 320, maximum: 460), spacing: 16)],
            spacing: 16
          ) {
            ForEach(displayedEpisodes, id: \.originalIndex) { pair in
              let epNum = pair.episode.effectiveEpisodeNumber
              let meta = resolvedEpisodeMeta(for: pair.episode)
              let isResumed = isResumedEpisode(line: line, originalIndex: pair.originalIndex, episode: pair.episode)
              let isHighlighted = highlightedEpisodeOriginalIndex == pair.originalIndex
              let epFallbackBackdrop = effectiveVideo.preferredHeroCleanBackdropUrl.isEmpty
                ? effectiveVideo.poster
                : effectiveVideo.preferredHeroCleanBackdropUrl
              let epFallbackHeaders: [String: String] =
                (effectiveVideo.cleanBackdrop.isEmpty && effectiveVideo.backdrop.isEmpty)
                  ? effectiveVideo.posterHeaders
                  : [:]
              MarcoEpisodeRichCard(
                episodeNumber: epNum,
                fallbackIndex: pair.originalIndex + 1,
                episode: pair.episode,
                meta: meta,
                fallbackPoster: epFallbackBackdrop,
                fallbackHeaders: epFallbackHeaders,
                videoTitle: effectiveVideo.title,
                lineName: line.name,
                isResumed: isResumed,
                isHighlighted: isHighlighted,
                onPlay: {
                  let resumeMs = isResumed ? effectiveResumeMs(for: effectiveHistory) : 0
                  launchPlayback(line: line, episodeIndex: pair.originalIndex, resumeMs: resumeMs)
                },
                onDownload: {
                  Task {
                    await store.enqueueDownloads(
                      siteKey: effectiveSiteKey,
                      video: effectiveVideo,
                      lineName: line.name,
                      episodes: [(index: pair.originalIndex, episode: pair.episode)]
                    )
                  }
                },
                onManualScrape: {
                  singleEpisodeScrapeTarget = MarcoSingleEpisodeScrapeTarget(
                    line: line,
                    originalIndex: pair.originalIndex,
                    episode: pair.episode
                  )
                }
              )
              .id("ep_\(pair.originalIndex)")
            }
          }
          .padding(.top, 6)
        }
      }
    }
  }

  private func performNumericEpisodeJump(scrollProxy: ScrollViewProxy) {
    let directed = directedIndexedEpisodes
    guard !directed.isEmpty else { return }
    let digits = episodeJumpText.filter(\.isNumber)
    guard let targetNumber = Int(digits), targetNumber >= 1 else { return }
    let matchedPos = directed.firstIndex(where: { $0.episode.effectiveEpisodeNumber == targetNumber })
      ?? min(max(0, targetNumber - 1), directed.count - 1)
    let targetOrigIdx = directed[matchedPos].originalIndex
    episodeFilter = ""
    let groups = episodeRangeGroups
    if !groups.isEmpty {
      let groupIdx = matchedPos / episodeGroupSize
      if groupIdx < groups.count {
        selectedEpisodeGroupIndex = groupIdx
      }
    }
    highlightedEpisodeOriginalIndex = targetOrigIdx
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.08) {
      withAnimation(.spring(response: 0.34, dampingFraction: 0.84)) {
        scrollProxy.scrollTo("ep_\(targetOrigIdx)", anchor: .center)
      }
    }
  }

  private func isResumedEpisode(line: MarcoLine, originalIndex: Int, episode: MarcoEpisode) -> Bool {
    guard let hist = effectiveHistory else { return false }
    if !hist.matchesLine(line) {
      return false
    }
    if let matchedIdx = hist.bestMatchingEpisodeIndex(in: line) {
      return matchedIdx == originalIndex
    }
    if sortByScrapedEpisode && line.name == activeLine?.name {
      let ordered = orderedIndexedEpisodes
      if hist.index >= 0 && hist.index < ordered.count {
        return ordered[hist.index].originalIndex == originalIndex
      }
    }
    return hist.index == originalIndex
  }

  private func syncLineSelectionWithHistory() {
    guard let detail = payload else { return }
    let lines = detail.video.lines
    guard !lines.isEmpty else {
      selectedLineIndex = 0
      return
    }
    if let hist = detail.history,
       let matchedIdx = resolveResumedLineIndex(for: hist, in: lines) {
      selectedLineIndex = matchedIdx
      let epIdx = hist.bestMatchingEpisodeIndex(in: lines[matchedIdx]) ?? hist.index
      if lines[matchedIdx].episodes.count > episodeGroupSize {
        selectedEpisodeGroupIndex = max(0, epIdx / episodeGroupSize)
      }
      return
    }
    selectedLineIndex = min(max(0, detail.recommendedLineIndex), max(0, lines.count - 1))
  }

  private func effectiveResumeMs(for history: MarcoHistoryItem?) -> Int {
    guard let hist = history, hist.positionMs > 0 else { return 0 }
    if hist.progressFraction < 0.95 && (hist.durationMs <= 0 || hist.durationMs - hist.positionMs > 15_000) {
      return hist.positionMs
    }
    return 0
  }

  private func triggerPrimaryPlay() {
    let lines = effectiveVideo.lines
    guard !lines.isEmpty else { return }
    if let hist = effectiveHistory,
       let matched = resolveResumedEpisode(for: hist) {
      launchPlayback(
        line: matched.line,
        episodeIndex: matched.originalIndex,
        resumeMs: effectiveResumeMs(for: hist)
      )
      return
    }
    guard let line = activeLine, !line.episodes.isEmpty else { return }
    let startIdx: Int
    if sortByScrapedEpisode, let firstOrdered = orderedIndexedEpisodes.first {
      startIdx = firstOrdered.originalIndex
    } else {
      startIdx = 0
    }
    launchPlayback(line: line, episodeIndex: startIdx, resumeMs: 0)
  }

  private func launchPlayback(line: MarcoLine, episodeIndex: Int, resumeMs: Int) {
    let playbackEpisodes: [MarcoEpisode]
    let playbackStartIndex: Int
    if sortByScrapedEpisode && line.name == activeLine?.name {
      let ordered = orderedIndexedEpisodes
      if let mappedIdx = ordered.firstIndex(where: { $0.originalIndex == episodeIndex }) {
        playbackEpisodes = ordered.map(\.episode)
        playbackStartIndex = mappedIdx
      } else {
        playbackEpisodes = line.episodes
        playbackStartIndex = episodeIndex
      }
    } else {
      playbackEpisodes = line.episodes
      playbackStartIndex = episodeIndex
    }
    let req = MarcoPlaybackRequest(
      siteKey: effectiveSiteKey,
      siteName: effectiveSiteName,
      videoId: effectiveVideo.id,
      title: effectiveVideo.title,
      poster: effectiveVideo.poster,
      lineName: line.name,
      episodes: playbackEpisodes,
      initialEpisodeIndex: playbackStartIndex,
      isLive: false,
      initialResumeMs: resumeMs,
      scrapeOverride: payload?.scrapeOverride,
      episodeMetaByNumber: store.detailEpisodeMeta
    )
    store.startPlayback(request: req)
  }
}

// MARK: - Isolated Edge-to-Edge Detail Hero Backdrop Layer (0ms Instant Base + HD Crossfade + Seamless Ambient Blend)

private enum MarcoDetailHeroUpperFramingAlignmentID: AlignmentID {
  static func defaultValue(in context: ViewDimensions) -> CGFloat {
    context.height * 0.18
  }
}

private extension VerticalAlignment {
  static let marcoDetailHeroUpperFraming = VerticalAlignment(MarcoDetailHeroUpperFramingAlignmentID.self)
}

private extension Alignment {
  static let marcoDetailHeroUpperFraming = Alignment(
    horizontal: .center,
    vertical: .marcoDetailHeroUpperFraming
  )
}

@MainActor
private struct MarcoDetailHeroBackdropLayer: View {
  let posterUrl: String
  let posterHeaders: [String: String]
  var fallbackPortraitUrl: String = ""
  let title: String
  let year: String
  let videoId: String
  let siteKey: String
  var backdropScale: CGFloat = 1.08
  var backdropOffsetX: CGFloat = 0
  var backdropOffsetY: CGFloat = 0

  @ObservedObject private var ambientStore = MarcoAmbientBackdropStore.shared
  @State private var hdBackdropReady: Bool
  @State private var hdIsPortraitOnly: Bool = false

  init(
    posterUrl: String,
    posterHeaders: [String: String],
    fallbackPortraitUrl: String = "",
    title: String,
    year: String,
    videoId: String,
    siteKey: String,
    backdropScale: CGFloat = 1.08,
    backdropOffsetX: CGFloat = 0,
    backdropOffsetY: CGFloat = 0
  ) {
    self.posterUrl = posterUrl
    self.posterHeaders = posterHeaders
    self.fallbackPortraitUrl = fallbackPortraitUrl
    self.title = title
    self.year = year
    self.videoId = videoId
    self.siteKey = siteKey
    self.backdropScale = backdropScale
    self.backdropOffsetX = backdropOffsetX
    self.backdropOffsetY = backdropOffsetY

    let hasHotHdBackdrop = MarcoPosterImageCache.shared.cachedImageSync(
      rawUrl: posterUrl,
      title: title,
      year: year,
      preferHd: true,
      isLandscape: true,
      tier: .hero,
      allowSmallerFallback: false
    ) != nil
    _hdBackdropReady = State(initialValue: hasHotHdBackdrop)
  }

  private var instantCachedPoster: NSImage? {
    if let hit = MarcoPosterImageCache.shared.cachedImageSync(
      rawUrl: posterUrl,
      title: title,
      year: year,
      preferHd: false,
      isLandscape: false,
      tier: .card,
      allowSmallerFallback: true
    ) {
      return hit
    }
    let fallbackUrl = fallbackPortraitUrl.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !fallbackUrl.isEmpty, fallbackUrl != posterUrl else { return nil }
    return MarcoPosterImageCache.shared.cachedImageSync(
      rawUrl: fallbackUrl,
      title: title,
      year: year,
      preferHd: false,
      isLandscape: false,
      tier: .card,
      allowSmallerFallback: true
    )
  }

  private var softBottomFadeMask: some View {
    LinearGradient(
      stops: [
        .init(color: .black, location: 0.0),
        .init(color: .black, location: 0.60),
        .init(color: .black.opacity(0.84), location: 0.74),
        .init(color: .black.opacity(0.46), location: 0.87),
        .init(color: .black.opacity(0.14), location: 0.95),
        .init(color: .clear, location: 1.0),
      ],
      startPoint: .top,
      endPoint: .bottom
    )
  }

  var body: some View {
    ZStack {
      // 1. Live ambient color atmosphere synchronized with MarcoAmbientBackdropStore
      LinearGradient(
        stops: [
          .init(color: ambientStore.ambientGlowColor.opacity(0.46), location: 0.0),
          .init(color: ambientStore.secondaryGlowColor.opacity(0.28), location: 0.52),
          .init(color: ambientStore.highlightGlowColor.opacity(0.12), location: 0.82),
          .init(color: .clear, location: 1.0),
        ],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
      )

      // 2. Frame-0 instant softly-veiled poster wash (zero live blur) + Plane 0 GPU parallax 1920px landscape crossfade
      ZStack {
        if !hdBackdropReady, let instantPoster = instantCachedPoster {
          Color.clear
            .overlay(alignment: .marcoDetailHeroUpperFraming) {
              Image(nsImage: instantPoster)
                .resizable()
                .interpolation(.low)
                .aspectRatio(contentMode: .fill)
                .opacity(0.32)
            }
            .clipped()
            .mask(
              MarcoSafeRadialGradient(
                gradient: Gradient(stops: [
                  .init(color: .black.opacity(0.92), location: 0.0),
                  .init(color: .black.opacity(0.48), location: 0.54),
                  .init(color: .clear, location: 1.0),
                ]),
                center: UnitPoint(x: 0.66, y: 0.34),
                startRadius: 24,
                endRadius: 680
              )
            )
            .transition(.opacity)
        }

        MarcoPosterImageView(
          urlString: posterUrl,
          headers: posterHeaders,
          title: title,
          year: year,
          videoId: videoId,
          siteKey: siteKey,
          preferHd: true,
          isLandscape: true,
          cornerRadius: 0,
          alignment: .marcoDetailHeroUpperFraming,
          smartHeroFraming: true,
          onDominantColor: { col in
            MarcoAmbientBackdropStore.shared.updateColor(col)
          },
          onImageAspectKnown: { isPortrait in
            if hdIsPortraitOnly != isPortrait {
              hdIsPortraitOnly = isPortrait
            }
            if !hdBackdropReady {
              withAnimation(.easeInOut(duration: 0.45)) {
                hdBackdropReady = true
              }
            }
          },
          decodeTier: .hero
        )
        .scaleEffect(backdropScale)
        .offset(x: backdropOffsetX, y: backdropOffsetY)
        .opacity(hdBackdropReady ? 1.0 : 0.0)
        .animation(.easeInOut(duration: 0.45), value: hdBackdropReady)

        // When only a vertical poster exists (no 16:9 fanart), softly feather the artwork
        // into the right-center atmospheric stage with zero hard edges or standing card frame.
        if hdIsPortraitOnly, let portraitImg = instantCachedPoster {
          HStack(spacing: 0) {
            Spacer(minLength: 0)
            Color.clear
              .frame(width: 560)
              .overlay(alignment: .marcoDetailHeroUpperFraming) {
                Image(nsImage: portraitImg)
                  .resizable()
                  .interpolation(.high)
                  .aspectRatio(contentMode: .fill)
              }
              .clipped()
              .mask(
                LinearGradient(
                  stops: [
                    .init(color: .clear, location: 0.0),
                    .init(color: .black.opacity(0.55), location: 0.24),
                    .init(color: .black.opacity(0.92), location: 0.54),
                    .init(color: .black.opacity(0.55), location: 0.82),
                    .init(color: .clear, location: 1.0),
                  ],
                  startPoint: .leading,
                  endPoint: .trailing
                )
              )
              .opacity(0.86)
              .padding(.trailing, 32)
          }
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .clipped()
      .mask(softBottomFadeMask)

      // 3. Directional left-side cinema legibility scrim (also softly faded to clear at bottom)
      LinearGradient(
        stops: [
          .init(color: Color.black.opacity(0.82), location: 0.0),
          .init(color: Color.black.opacity(0.58), location: 0.36),
          .init(color: Color.black.opacity(0.22), location: 0.66),
          .init(color: Color.black.opacity(0.06), location: 1.0),
        ],
        startPoint: .leading,
        endPoint: .trailing
      )
      .mask(softBottomFadeMask)

      // 4. Subtle top-bar legibility scrim + soft bottom atmosphere blend (zero solid cutoff)
      LinearGradient(
        stops: [
          .init(color: Color.black.opacity(0.26), location: 0.0),
          .init(color: Color.black.opacity(0.06), location: 0.18),
          .init(color: Color.black.opacity(0.18), location: 0.48),
          .init(color: Color.black.opacity(0.48), location: 0.78),
          .init(color: Color.clear, location: 1.0),
        ],
        startPoint: .top,
        endPoint: .bottom
      )

      // 5. Subtle ambient tint wash binding Hero into the live 3-orb canvas below
      LinearGradient(
        stops: [
          .init(color: Color.clear, location: 0.56),
          .init(color: ambientStore.ambientGlowColor.opacity(0.16), location: 0.84),
          .init(color: Color.clear, location: 1.0),
        ],
        startPoint: .top,
        endPoint: .bottom
      )
    }
    .allowsHitTesting(false)
  }
}

// MARK: - GPU-Friendly Shimmer Bar & Detail Play Lines / Episodes Shimmer Skeleton

@MainActor
struct MarcoShimmerBar: View {
  var width: CGFloat? = nil
  var height: CGFloat = 14
  var cornerRadius: CGFloat = 7
  var forceDarkTone: Bool = false

  @Environment(\.colorScheme) private var colorScheme
  @State private var sweepProgress: CGFloat = -1.0

  var body: some View {
    let useDark = forceDarkTone || colorScheme == .dark
    let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
    let baseFill = useDark ? Color.white.opacity(0.10) : Color.black.opacity(0.08)
    let sheenPeak = useDark ? Color.white.opacity(0.26) : Color.white.opacity(0.62)

    shape
      .fill(baseFill)
      .overlay {
        GeometryReader { geo in
          let w = max(geo.size.width, 48)
          LinearGradient(
            stops: [
              .init(color: .clear, location: 0.0),
              .init(color: sheenPeak.opacity(0.42), location: 0.30),
              .init(color: sheenPeak, location: 0.50),
              .init(color: sheenPeak.opacity(0.42), location: 0.70),
              .init(color: .clear, location: 1.0),
            ],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
          )
          .frame(width: w * 1.2)
          .offset(x: sweepProgress * w * 1.45)
        }
      }
      .clipShape(shape)
      .overlay(
        shape.strokeBorder(
          Color.white.opacity(useDark ? 0.08 : 0.24),
          lineWidth: 0.6
        )
      )
      .frame(width: width, height: height)
      .onAppear {
        sweepProgress = -1.0
        withAnimation(.easeInOut(duration: 1.35).repeatForever(autoreverses: false)) {
          sweepProgress = 1.45
        }
      }
  }
}

@MainActor
struct MarcoDetailEpisodesShimmerSkeleton: View {
  var useCompactGrid: Bool = false

  @Environment(\.colorScheme) private var colorScheme

  private let linePillWidths: [CGFloat] = [96, 118, 88, 108, 94]
  private let titleWidths: [CGFloat] = [148, 174, 136, 162, 152, 168, 140, 178, 146, 160, 134, 170]

  var body: some View {
    VStack(alignment: .leading, spacing: 18) {
      // Play Line Tab Shimmer Capsules
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 10) {
          ForEach(Array(linePillWidths.enumerated()), id: \.offset) { _, pillWidth in
            MarcoShimmerBar(width: pillWidth, height: 34, cornerRadius: 17)
          }
        }
        .padding(.vertical, 4)
      }
      .scrollClipDisabled()

      if useCompactGrid {
        LazyVGrid(
          columns: [GridItem(.adaptive(minimum: 112, maximum: 168), spacing: 12)],
          spacing: 12
        ) {
          ForEach(0..<12, id: \.self) { _ in
            MarcoShimmerBar(height: 46, cornerRadius: 12)
          }
        }
        .padding(.top, 4)
      } else {
        LazyVGrid(
          columns: [GridItem(.adaptive(minimum: 320, maximum: 460), spacing: 16)],
          spacing: 16
        ) {
          ForEach(0..<12, id: \.self) { idx in
            HStack(spacing: 14) {
              MarcoShimmerBar(width: 140, height: 84, cornerRadius: 10)

              VStack(alignment: .leading, spacing: 9) {
                MarcoShimmerBar(
                  width: titleWidths[idx % titleWidths.count],
                  height: 14,
                  cornerRadius: 6
                )
                MarcoShimmerBar(height: 11, cornerRadius: 5)
                MarcoShimmerBar(width: 118, height: 11, cornerRadius: 5)
              }
              .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(12)
            .background(
              RoundedRectangle(cornerRadius: 15, style: .continuous)
                .fill(marcoDetailGlassFill(isDark: colorScheme == .dark))
            )
            .overlay(
              RoundedRectangle(cornerRadius: 15, style: .continuous)
                .strokeBorder(marcoDetailGlassBorder(isDark: colorScheme == .dark), lineWidth: 0.8)
            )
          }
        }
        .padding(.top, 6)
      }
    }
  }
}

// MARK: - Inline Error Recovery Card (Preserves Immersive Hero Above)

@MainActor
private struct MarcoDetailErrorRecoveryCard: View {
  let errorMessage: String
  let canCrossSearch: Bool
  let onRetry: () -> Void
  let onCrossSourceSearch: () -> Void

  var body: some View {
    HStack {
      Spacer()
      VStack(spacing: 16) {
        ZStack {
          Circle()
            .fill(Color.orange.opacity(0.14))
            .frame(width: 58, height: 58)
            .overlay(Circle().strokeBorder(Color.orange.opacity(0.32), lineWidth: 0.9))
          Image(systemName: "exclamationmark.triangle")
            .font(.system(size: 24, weight: .medium))
            .foregroundStyle(Color.orange)
        }

        VStack(spacing: 6) {
          Text("解析播放线路失败")
            .font(.system(size: 16, weight: .semibold))
            .foregroundStyle(.primary)
          Text(errorMessage)
            .font(.system(size: 13))
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: 440)
        }

        HStack(spacing: 10) {
          Button(action: onRetry) {
            HStack(spacing: 6) {
              Image(systemName: "arrow.clockwise")
                .font(.system(size: 12, weight: .bold))
              Text("重新加载")
                .font(.system(size: 13, weight: .semibold))
            }
            .foregroundStyle(.black)
            .padding(.horizontal, 20)
            .frame(height: 36)
            .background(Color.white, in: Capsule())
          }
          .buttonStyle(.plain)

          if canCrossSearch {
            Button(action: onCrossSourceSearch) {
              HStack(spacing: 6) {
                Image(systemName: "magnifyingglass")
                  .font(.system(size: 12, weight: .semibold))
                Text("跨源搜索其他片源")
                  .font(.system(size: 13, weight: .semibold))
              }
              .foregroundStyle(.primary)
              .padding(.horizontal, 18)
              .frame(height: 36)
              .background(.ultraThinMaterial, in: Capsule())
              .overlay(Capsule().strokeBorder(Color.white.opacity(0.20), lineWidth: 0.85))
            }
            .buttonStyle(.plain)
          }
        }
        .padding(.top, 2)
      }
      .padding(.horizontal, 32)
      .padding(.vertical, 30)
      .frame(maxWidth: 560)
      .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
      .overlay(
        RoundedRectangle(cornerRadius: 20, style: .continuous)
          .strokeBorder(Color.white.opacity(0.14), lineWidth: 0.9)
      )
      .shadow(color: .black.opacity(0.18), radius: 18, y: 8)
      Spacer()
    }
    .padding(.vertical, 16)
  }
}

@MainActor
private struct MarcoDetailGlassActionPill: View {
  let symbol: String
  let symbolTint: Color
  let title: String
  var disabled: Bool = false
  let action: () -> Void

  @State private var isHovered = false

  var body: some View {
    Button(action: action) {
      HStack(spacing: 6) {
        Image(systemName: symbol)
          .font(.system(size: 12, weight: .semibold))
          .foregroundStyle(symbolTint.opacity(isHovered ? 1.0 : 0.88))
        Text(title)
          .font(.system(size: 13, weight: .semibold))
          .foregroundStyle(.white.opacity(isHovered ? 0.96 : 0.88))
      }
      .padding(.horizontal, 15)
      .frame(height: 44)
      .background(Color.white.opacity(isHovered ? 0.14 : 0.08), in: Capsule())
      .background(.ultraThinMaterial, in: Capsule())
      .overlay(
        Capsule()
          .strokeBorder(Color.white.opacity(isHovered ? 0.34 : 0.16), lineWidth: 0.85)
      )
      .opacity(disabled ? 0.45 : 1.0)
      .scaleEffect(isHovered && !disabled ? 1.03 : 1.0)
    }
    .buttonStyle(.plain)
    .disabled(disabled)
    .onHover { isHovered = $0 }
    .animation(.spring(response: 0.22, dampingFraction: 0.78), value: isHovered)
  }
}

// MARK: - Rich Episode Card (16:9 Still + Number Badge + Real Title + Synopsis + Mini-Window Popover)

@MainActor
private struct MarcoEpisodeRichCard: View {
  let episodeNumber: Int?
  let fallbackIndex: Int
  let episode: MarcoEpisode
  let meta: MarcoEpisodeMeta?
  let fallbackPoster: String
  let fallbackHeaders: [String: String]
  let videoTitle: String
  let lineName: String
  let isResumed: Bool
  let isHighlighted: Bool
  let onPlay: () -> Void
  let onDownload: () -> Void
  let onManualScrape: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false
  @State private var showMiniPreview = false

  private var badgeText: String {
    if episode.isSpecial {
      let tag = episode.specialTag.trimmingCharacters(in: .whitespacesAndNewlines)
      return tag.isEmpty ? "SP" : tag
    }
    if episode.needsConfirmation && episodeNumber == nil {
      return "待确认"
    }
    if let n = episodeNumber {
      if let s = episode.effectiveSeasonNumber, s > 1 {
        return "S\(String(format: "%02d", s))E\(String(format: "%02d", n))"
      }
      return String(format: "%02d", n)
    }
    return String(format: "%02d", fallbackIndex)
  }

  private var badgeTint: Color {
    if isResumed { return Color.cyan }
    if episode.isSpecial { return Color.purple.opacity(0.84) }
    if episode.needsConfirmation && episodeNumber == nil { return Color.orange.opacity(0.86) }
    return Color.black.opacity(0.68)
  }

  private var displayTitle: String {
    let baseName = episode.name.trimmingCharacters(in: .whitespacesAndNewlines)
    if episode.isSpecial {
      return baseName.isEmpty ? (episode.displayLabel.isEmpty ? "特别篇" : episode.displayLabel) : baseName
    }
    if episode.needsConfirmation && episodeNumber == nil {
      return baseName.isEmpty ? episode.originalFileName : baseName
    }
    let realTitle = meta?.title.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    if let n = episodeNumber {
      let prefix = (episode.effectiveSeasonNumber ?? 0) > 1
        ? "S\(String(format: "%02d", episode.effectiveSeasonNumber!))E\(String(format: "%02d", n))"
        : "第 \(n) 集"
      if !realTitle.isEmpty {
        if realTitle.contains("第\(n)集") || realTitle.contains("第 \(n) 集") {
          return realTitle
        }
        return "\(prefix) · \(realTitle)"
      }
      return prefix
    }
    return baseName.isEmpty ? "第 \(fallbackIndex) 集" : baseName
  }

  private var displaySummary: String {
    let sum = meta?.summary.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    if !sum.isEmpty { return sum }
    if !episode.calibratedWorkTitle.isEmpty {
      return "已手动绑定：\(episode.calibratedWorkTitle)"
    }
    if !episode.originalFileName.isEmpty {
      return episode.originalFileName
    }
    if !episode.name.isEmpty && episode.name != displayTitle {
      return episode.name
    }
    return "\(lineName.isEmpty ? "高清播放线路" : lineName) · 右键或点击魔棒可单集手动刮削"
  }

  private var hasDedicatedStill: Bool {
    !(meta?.coverUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
  }

  private var stillUrl: String {
    let cover = meta?.coverUrl.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    return cover.isEmpty ? fallbackPoster : cover
  }

  var body: some View {
    HStack(spacing: 14) {
      // 16:9 Episode Still Thumbnail with Numeric Locator Badge
      ZStack(alignment: .topLeading) {
        MarcoPosterImageView(
          urlString: stillUrl,
          headers: hasDedicatedStill ? [:] : fallbackHeaders,
          title: hasDedicatedStill ? "" : videoTitle,
          isLandscape: !hasDedicatedStill,
          cornerRadius: 10,
          decodeTier: hasDedicatedStill ? .card : .landscape
        )
        .frame(width: 140, height: 84)

        LinearGradient(
          colors: [Color.black.opacity(0.42), Color.clear, Color.black.opacity(0.45)],
          startPoint: .top,
          endPoint: .bottom
        )
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .allowsHitTesting(false)

        HStack(spacing: 4) {
          Text(badgeText)
            .font(.system(size: 10.5, weight: .heavy, design: .rounded))
            .foregroundStyle(isResumed ? Color.black : Color.white)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(badgeTint, in: Capsule())

          if episode.hasManualOverride {
            Image(systemName: "wand.and.stars")
              .font(.system(size: 9, weight: .bold))
              .foregroundStyle(.white)
              .padding(4)
              .background(Color.accentColor.opacity(0.9), in: Circle())
              .help("已手动刮削校准")
          }

          if isResumed {
            Text("续播")
              .font(.system(size: 9.5, weight: .bold))
              .foregroundStyle(.black)
              .padding(.horizontal, 6)
              .padding(.vertical, 2.5)
              .background(Color.cyan, in: Capsule())
          }
        }
        .padding(7)

        if isHovered {
          ZStack {
            Circle()
              .fill(Color.black.opacity(0.62))
              .frame(width: 34, height: 34)
              .overlay(Circle().strokeBorder(Color.white.opacity(0.45), lineWidth: 0.9))
            Image(systemName: "play.fill")
              .font(.system(size: 12, weight: .bold))
              .foregroundStyle(.white)
              .offset(x: 1)
          }
          .frame(width: 140, height: 84)
        }
      }
      .frame(width: 140, height: 84)

      // Text Metadata Block + Single-Episode Scrape + Mini-Window Preview Trigger
      VStack(alignment: .leading, spacing: 6) {
        HStack(alignment: .top, spacing: 5) {
          Text(displayTitle)
            .font(.system(size: 13.5, weight: .bold))
            .foregroundStyle(isResumed ? Color.cyan : Color.primary)
            .lineLimit(1)

          Spacer(minLength: 4)

          Button {
            onManualScrape()
          } label: {
            Image(systemName: "wand.and.stars")
              .font(.system(size: 11, weight: .semibold))
              .foregroundStyle(episode.hasManualOverride ? Color.accentColor : Color.secondary)
              .frame(width: 24, height: 24)
              .background(
                (episode.hasManualOverride ? Color.accentColor.opacity(0.16) : Color.primary.opacity(0.08)),
                in: Circle()
              )
          }
          .buttonStyle(.plain)
          .help("单集手动搜索刮削 / 校准集号")

          Button {
            showMiniPreview.toggle()
          } label: {
            Image(systemName: "rectangle.and.text.magnifyingglass")
              .font(.system(size: 11.5, weight: .semibold))
              .foregroundStyle(showMiniPreview ? Color.accentColor : Color.secondary)
              .frame(width: 24, height: 24)
              .background(Color.primary.opacity(0.08), in: Circle())
          }
          .buttonStyle(.plain)
          .help("小窗查看本集剧情与详情")
          .popover(isPresented: $showMiniPreview, arrowEdge: .top) {
            MarcoEpisodeMiniPreviewPopover(
              episodeNumber: episodeNumber ?? fallbackIndex,
              title: displayTitle,
              summary: displaySummary,
              stillUrl: stillUrl,
              stillHeaders: hasDedicatedStill ? [:] : fallbackHeaders,
              hasDedicatedStill: hasDedicatedStill,
              videoTitle: videoTitle,
              lineName: lineName,
              cloudProvider: episode.cloudProvider,
              onPlay: {
                showMiniPreview = false
                onPlay()
              },
              onDownload: {
                showMiniPreview = false
                onDownload()
              }
            )
          }
        }

        Text(displaySummary)
          .font(.system(size: 11.5))
          .foregroundStyle(.secondary)
          .lineSpacing(2)
          .lineLimit(2)
          .frame(maxWidth: .infinity, alignment: .leading)

        HStack(spacing: 8) {
          if !episode.cloudProvider.isEmpty {
            Label(episode.cloudProvider.uppercased(), systemImage: "icloud.fill")
              .font(.system(size: 10, weight: .semibold))
              .foregroundStyle(Color.cyan)
          } else {
            Text(episode.originalFileName.isEmpty ? episode.name : episode.originalFileName)
              .font(.system(size: 10.5, weight: .medium))
              .foregroundStyle(.tertiary)
              .lineLimit(1)
          }
          Spacer()
          if isHovered {
            Text("点击播放")
              .font(.system(size: 10.5, weight: .semibold))
              .foregroundStyle(Color.cyan)
          }
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
    }
    .padding(12)
    .background {
      ZStack {
        if isHovered {
          RoundedRectangle(cornerRadius: 15, style: .continuous)
            .fill(Color.black.opacity(0.16))
            .shadow(color: .black.opacity(0.22), radius: 12, y: 6)
            .allowsHitTesting(false)
        }
        RoundedRectangle(cornerRadius: 15, style: .continuous)
          .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered || isHighlighted))
      }
    }
    .overlay(
      RoundedRectangle(cornerRadius: 15, style: .continuous)
        .strokeBorder(
          isHighlighted
            ? Color.accentColor
            : (isResumed ? Color.cyan.opacity(0.68) : marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered)),
          lineWidth: isHighlighted ? 1.6 : (isHovered || isResumed ? 1.1 : 0.8)
        )
    )
    .scaleEffect(isHovered ? 1.015 : 1.0)
    .offset(y: isHovered ? -2 : 0)
    .contentShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
    .onHover { hovering in
      withAnimation(.spring(response: 0.22, dampingFraction: 0.80)) {
        isHovered = hovering
      }
    }
    .onTapGesture {
      onPlay()
    }
    .contextMenu {
      Button {
        onPlay()
      } label: {
        Label("立即播放", systemImage: "play.fill")
      }
      Button {
        onManualScrape()
      } label: {
        Label("单集手动搜索刮削…", systemImage: "wand.and.stars")
      }
      Button {
        onDownload()
      } label: {
        Label("加入离线下载", systemImage: "arrow.down.circle")
      }
    }
  }
}

@MainActor
private struct MarcoEpisodeCompactTile: View {
  let episodeNumber: Int?
  let fallbackIndex: Int
  let episode: MarcoEpisode
  let meta: MarcoEpisodeMeta?
  let fallbackPoster: String
  let videoTitle: String
  let lineName: String
  let isResumed: Bool
  let isHighlighted: Bool
  let onPlay: () -> Void
  let onDownload: () -> Void
  let onManualScrape: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false
  @State private var showMiniPreview = false

  private var badgeText: String {
    if episode.isSpecial {
      let tag = episode.specialTag.trimmingCharacters(in: .whitespacesAndNewlines)
      return tag.isEmpty ? "SP" : tag
    }
    if episode.needsConfirmation && episodeNumber == nil {
      return "待定"
    }
    if let n = episodeNumber {
      return String(format: "%02d", n)
    }
    return String(format: "%02d", fallbackIndex)
  }

  private var displayTitle: String {
    let realTitle = meta?.title.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    if let n = episodeNumber {
      if !realTitle.isEmpty { return "第 \(n) 集 · \(realTitle)" }
      return "第 \(n) 集"
    }
    return episode.name.isEmpty ? "第 \(fallbackIndex) 集" : episode.name
  }

  private var displaySummary: String {
    let sum = meta?.summary.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    return sum.isEmpty ? "\(lineName) · \(displayTitle)" : sum
  }

  var body: some View {
    HStack(spacing: 6) {
      Text(badgeText)
        .font(.system(size: 11.5, weight: .heavy, design: .rounded))
        .foregroundStyle(isResumed ? Color.black : (episode.needsConfirmation && episodeNumber == nil ? Color.orange : Color.cyan))
        .padding(.horizontal, 7)
        .padding(.vertical, 3)
        .background(
          isResumed
            ? Color.cyan
            : (episode.needsConfirmation && episodeNumber == nil ? Color.orange.opacity(0.16) : Color.cyan.opacity(0.14)),
          in: Capsule()
        )

      Text(displayTitle)
        .font(.system(size: 12, weight: isResumed ? .semibold : .medium))
        .foregroundStyle(isResumed ? Color.cyan : Color.primary)
        .lineLimit(1)

      Spacer(minLength: 2)

      Button {
        onManualScrape()
      } label: {
        Image(systemName: "wand.and.stars")
          .font(.system(size: 10.5))
          .foregroundStyle(episode.hasManualOverride ? Color.accentColor : Color.secondary)
      }
      .buttonStyle(.plain)
      .help("单集手动刮削")

      Button {
        showMiniPreview.toggle()
      } label: {
        Image(systemName: "info.circle")
          .font(.system(size: 11.5))
          .foregroundStyle(.secondary)
      }
      .buttonStyle(.plain)
      .help("小窗查看剧情")
      .popover(isPresented: $showMiniPreview, arrowEdge: .top) {
        MarcoEpisodeMiniPreviewPopover(
          episodeNumber: episodeNumber ?? fallbackIndex,
          title: displayTitle,
          summary: displaySummary,
          stillUrl: (meta?.coverUrl.isEmpty == false) ? (meta?.coverUrl ?? fallbackPoster) : fallbackPoster,
          stillHeaders: [:],
          videoTitle: videoTitle,
          lineName: lineName,
          cloudProvider: episode.cloudProvider,
          onPlay: {
            showMiniPreview = false
            onPlay()
          },
          onDownload: {
            showMiniPreview = false
            onDownload()
          }
        )
      }
    }
    .padding(.horizontal, 10)
    .frame(height: 46)
    .background(
      RoundedRectangle(cornerRadius: 12, style: .continuous)
        .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered || isHighlighted))
    )
    .overlay(
      RoundedRectangle(cornerRadius: 12, style: .continuous)
        .strokeBorder(
          isHighlighted
            ? Color.accentColor
            : (isResumed ? Color.cyan.opacity(0.68) : marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered)),
          lineWidth: isHighlighted ? 1.5 : 0.9
        )
    )
    .scaleEffect(isHovered ? 1.025 : 1.0)
    .contentShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    .onHover { hovering in
      withAnimation(.spring(response: 0.20, dampingFraction: 0.80)) {
        isHovered = hovering
      }
    }
    .onTapGesture {
      onPlay()
    }
    .contextMenu {
      Button {
        onPlay()
      } label: {
        Label("立即播放", systemImage: "play.fill")
      }
      Button {
        onManualScrape()
      } label: {
        Label("单集手动搜索刮削…", systemImage: "wand.and.stars")
      }
      Button {
        onDownload()
      } label: {
        Label("加入离线下载", systemImage: "arrow.down.circle")
      }
    }
  }
}

@MainActor
private struct MarcoEpisodeMiniPreviewPopover: View {
  let episodeNumber: Int
  let title: String
  let summary: String
  let stillUrl: String
  let stillHeaders: [String: String]
  var hasDedicatedStill: Bool = false
  let videoTitle: String
  let lineName: String
  let cloudProvider: String
  let onPlay: () -> Void
  let onDownload: () -> Void

  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      ZStack(alignment: .bottomLeading) {
        MarcoPosterImageView(
          urlString: stillUrl,
          headers: stillHeaders,
          title: hasDedicatedStill ? "" : videoTitle,
          isLandscape: !hasDedicatedStill,
          cornerRadius: 12,
          decodeTier: hasDedicatedStill ? .card : .landscape
        )
        .frame(height: 186)

        LinearGradient(
          colors: [.clear, .black.opacity(0.75)],
          startPoint: .center,
          endPoint: .bottom
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .allowsHitTesting(false)

        HStack(spacing: 8) {
          Text("EP \(String(format: "%02d", episodeNumber))")
            .font(.system(size: 11, weight: .heavy, design: .rounded))
            .foregroundStyle(.black)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Color.white, in: Capsule())

          if !lineName.isEmpty {
            Text(lineName)
              .font(.system(size: 11, weight: .semibold))
              .foregroundStyle(.white.opacity(0.92))
              .padding(.horizontal, 8)
              .padding(.vertical, 3)
              .background(Color.black.opacity(0.55), in: Capsule())
          }

          if !cloudProvider.isEmpty {
            Label(cloudProvider.uppercased(), systemImage: "icloud.fill")
              .font(.system(size: 10.5, weight: .semibold))
              .foregroundStyle(.cyan)
              .padding(.horizontal, 8)
              .padding(.vertical, 3)
              .background(Color.black.opacity(0.55), in: Capsule())
          }
        }
        .padding(10)
      }

      VStack(alignment: .leading, spacing: 6) {
        Text(title)
          .font(.system(size: 15, weight: .bold))
          .foregroundStyle(.primary)

        ScrollView(.vertical, showsIndicators: true) {
          Text(summary)
            .font(.system(size: 13))
            .lineSpacing(3.5)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(maxHeight: 110)
      }

      HStack(spacing: 10) {
        Button(action: onPlay) {
          HStack(spacing: 6) {
            Image(systemName: "play.fill")
              .font(.system(size: 11.5, weight: .bold))
            Text("立即播放本集")
              .font(.system(size: 13, weight: .bold))
          }
          .foregroundStyle(.white)
          .frame(maxWidth: .infinity)
          .frame(height: 36)
          .background(Color.accentColor, in: Capsule())
        }
        .buttonStyle(.plain)

        Button(action: onDownload) {
          HStack(spacing: 5) {
            Image(systemName: "arrow.down.circle")
              .font(.system(size: 12, weight: .semibold))
            Text("缓存")
              .font(.system(size: 12.5, weight: .semibold))
          }
          .foregroundStyle(.primary)
          .padding(.horizontal, 14)
          .frame(height: 36)
          .background(Color.primary.opacity(0.09), in: Capsule())
        }
        .buttonStyle(.plain)
      }
    }
    .padding(16)
    .frame(width: 360)
  }
}

// MARK: - Inline Batch Download Sheet

@MainActor
struct MarcoBatchDownloadSheet: View {
  @ObservedObject var store: MarcoAppStore
  let siteKey: String
  let video: MarcoVideo
  let initialLineIndex: Int

  @Environment(\.dismiss) private var dismiss
  @State private var lineIndex: Int = 0
  @State private var selectedIndices: Set<Int> = []
  @State private var isSubmitting = false

  private var currentLine: MarcoLine? {
    guard !video.lines.isEmpty else { return nil }
    let idx = max(0, min(lineIndex, video.lines.count - 1))
    return video.lines[idx]
  }

  var body: some View {
    VStack(spacing: 0) {
      HStack {
        Label("批量离线下载 · \(video.title)", systemImage: "arrow.down.circle")
          .font(.headline)
          .lineLimit(1)
        Spacer()
        Button {
          dismiss()
        } label: {
          Image(systemName: "xmark.circle.fill")
            .foregroundStyle(.secondary)
        }
        .buttonStyle(.plain)
      }
      .padding(18)

      Divider()

      VStack(alignment: .leading, spacing: 12) {
        HStack(spacing: 12) {
          Picker("下载线路", selection: $lineIndex) {
            ForEach(Array(video.lines.enumerated()), id: \.offset) { idx, line in
              Text("\(line.name.isEmpty ? "线路 \(idx + 1)" : line.name) (\(line.episodes.count) 集)")
                .tag(idx)
            }
          }
          .frame(maxWidth: 280)
          .onChange(of: lineIndex) { _, _ in
            selectedIndices.removeAll()
          }

          Spacer()

          Button("全选") {
            if let line = currentLine {
              selectedIndices = Set(0..<line.episodes.count)
            }
          }
          .buttonStyle(.bordered)
          .controlSize(.small)

          Button("清空选择") {
            selectedIndices.removeAll()
          }
          .buttonStyle(.bordered)
          .controlSize(.small)
        }

        if let line = currentLine {
          ScrollView {
            LazyVGrid(
              columns: [GridItem(.adaptive(minimum: 120, maximum: 180), spacing: 8)],
              spacing: 8
            ) {
              ForEach(Array(line.episodes.enumerated()), id: \.offset) { idx, ep in
                let isSelected = selectedIndices.contains(idx)
                Button {
                  if isSelected {
                    selectedIndices.remove(idx)
                  } else {
                    selectedIndices.insert(idx)
                  }
                } label: {
                  HStack(spacing: 6) {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                      .foregroundStyle(isSelected ? Color.accentColor : Color.secondary)
                    Text(ep.name.isEmpty ? "第 \(idx + 1) 集" : ep.name)
                      .font(.system(size: 12))
                      .lineLimit(1)
                    Spacer(minLength: 0)
                  }
                  .padding(.horizontal, 10)
                  .padding(.vertical, 7)
                  .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                      .fill(isSelected ? Color.accentColor.opacity(0.14) : Color.primary.opacity(0.04))
                  )
                  .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                      .stroke(isSelected ? Color.accentColor.opacity(0.6) : Color.primary.opacity(0.08), lineWidth: 0.8)
                  )
                }
                .buttonStyle(.plain)
              }
            }
            .padding(.vertical, 4)
          }
        }
      }
      .padding(18)

      Divider()

      HStack {
        Text("已选 \(selectedIndices.count) 集")
          .font(.subheadline)
          .foregroundStyle(.secondary)
        Spacer()
        Button("取消") {
          dismiss()
        }
        .keyboardShortcut(.cancelAction)

        Button {
          enqueueSelected()
        } label: {
          if isSubmitting {
            ProgressView().controlSize(.small)
          } else {
            Text("开始下载 (\(selectedIndices.count) 集)")
          }
        }
        .buttonStyle(.borderedProminent)
        .disabled(selectedIndices.isEmpty || isSubmitting)
        .keyboardShortcut(.defaultAction)
      }
      .padding(16)
    }
    .frame(width: 580, height: 470)
    .onAppear {
      lineIndex = max(0, min(initialLineIndex, max(0, video.lines.count - 1)))
    }
  }

  private func enqueueSelected() {
    guard let line = currentLine else { return }
    let sortedIndices = selectedIndices.sorted()
    let pairs: [(index: Int, episode: MarcoEpisode)] = sortedIndices.compactMap { idx in
      guard idx >= 0 && idx < line.episodes.count else { return nil }
      return (index: idx, episode: line.episodes[idx])
    }
    guard !pairs.isEmpty else { return }
    isSubmitting = true
    Task {
      await store.enqueueDownloads(siteKey: siteKey, video: video, lineName: line.name, episodes: pairs)
      isSubmitting = false
      dismiss()
    }
  }
}

// MARK: - Inline Series Scrape & Calibration Sheet

@MainActor
struct MarcoSeriesScrapeSheet: View {
  @ObservedObject var store: MarcoAppStore
  let siteKey: String
  let video: MarcoVideo
  let existingOverride: MarcoScrapeOverride?

  @Environment(\.dismiss) private var dismiss
  @State private var searchKeyword = ""
  @State private var searchFilter = "all"
  @State private var candidates: [MarcoScrapeCandidate] = []
  @State private var isSearching = false
  @State private var overrideTitle = ""
  @State private var overrideSource = ""
  @State private var overrideSubjectId = ""
  @State private var seasonText = ""
  @State private var episodeOffset = 0
  @State private var hideSpecials = false
  @State private var danmuAnimeTitle = ""
  @State private var danmuAnimeId = ""
  @State private var isSaving = false

  private struct ScrapeFilterOption: Identifiable {
    let id: String
    let label: String
  }

  private static let scrapeFilterOptions: [ScrapeFilterOption] = [
    ScrapeFilterOption(id: "all", label: "全部"),
    ScrapeFilterOption(id: "tv", label: "剧集"),
    ScrapeFilterOption(id: "movie", label: "电影"),
  ]

  var body: some View {
    VStack(spacing: 0) {
      scrapeSheetHeader
      Divider()
      ScrollView {
        VStack(alignment: .leading, spacing: 16) {
          candidateSearchSection
          Divider()
          manualOverrideSection
        }
        .padding(18)
      }
      Divider()
      scrapeSheetFooter
    }
    .frame(width: 560, height: 540)
    .onAppear {
      searchKeyword = existingOverride?.title.isEmpty == false ? (existingOverride?.title ?? video.title) : video.title
      overrideTitle = existingOverride?.title ?? ""
      overrideSource = existingOverride?.source ?? ""
      overrideSubjectId = existingOverride?.subjectId ?? ""
      if let s = existingOverride?.seasonNumber {
        seasonText = String(s)
      }
      episodeOffset = existingOverride?.episodeOffset ?? 0
      hideSpecials = existingOverride?.hideSpecials ?? false
      danmuAnimeTitle = existingOverride?.danmuAnimeTitle ?? ""
      danmuAnimeId = existingOverride?.danmuAnimeId ?? ""
    }
  }

  private var scrapeSheetHeader: some View {
    HStack {
      Label("剧集刮削与弹幕校准", systemImage: "wand.and.stars")
        .font(.headline)
      Spacer()
      Button {
        dismiss()
      } label: {
        Image(systemName: "xmark.circle.fill")
          .foregroundStyle(.secondary)
      }
      .buttonStyle(.plain)
    }
    .padding(18)
  }

  private var candidateSearchSection: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text("搜索标准剧集条目")
        .font(.subheadline.weight(.semibold))
      HStack(spacing: 8) {
        TextField("输入标准片名检索候选…", text: $searchKeyword)
          .textFieldStyle(.roundedBorder)
          .onSubmit {
            runCandidateSearch()
          }
        Button {
          runCandidateSearch()
        } label: {
          if isSearching {
            ProgressView().controlSize(.small)
          } else {
            Text("搜索候选")
          }
        }
        .buttonStyle(.bordered)
        .disabled(isSearching || searchKeyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
      }
      candidateFilterBar
      if !candidates.isEmpty {
        candidateResultsList
      }
    }
  }

  private var candidateFilterBar: some View {
    HStack(spacing: 6) {
      ForEach(Self.scrapeFilterOptions) { option in
        let active = searchFilter == option.id
        Button {
          guard searchFilter != option.id else { return }
          searchFilter = option.id
          runCandidateSearch()
        } label: {
          Text(option.label)
            .font(.system(size: 11, weight: active ? .bold : .medium))
            .foregroundStyle(active ? Color.white : Color.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(active ? Color.accentColor : Color.primary.opacity(0.07), in: Capsule())
        }
        .buttonStyle(.plain)
      }
      Spacer()
      if !candidates.isEmpty {
        Text("共 \(candidates.count) 条候选")
          .font(.caption2)
          .foregroundStyle(.secondary)
      }
    }
  }

  private var candidateResultsList: some View {
    let visibleCandidates = Array(candidates.prefix(24))
    return ScrollView {
      LazyVStack(spacing: 6) {
        ForEach(visibleCandidates) { candidate in
          candidateRow(candidate)
        }
      }
    }
    .frame(maxHeight: 220)
  }

  private func candidateRow(_ candidate: MarcoScrapeCandidate) -> some View {
    let isSelected = (overrideSource == candidate.source && !overrideSubjectId.isEmpty && overrideSubjectId == candidate.subjectId)
      || (overrideSubjectId.isEmpty && overrideTitle == candidate.title)
    return Button {
      overrideTitle = candidate.title
      overrideSource = candidate.source
      overrideSubjectId = candidate.subjectId
      if danmuAnimeTitle.isEmpty {
        danmuAnimeTitle = candidate.title
      }
    } label: {
      HStack(spacing: 10) {
        MarcoPosterImageView(
          urlString: candidate.poster,
          title: candidate.title,
          year: candidate.year,
          cornerRadius: 5
        )
        .frame(width: 30, height: 42)
        VStack(alignment: .leading, spacing: 2) {
          HStack(spacing: 6) {
            Text(candidate.title)
              .font(.system(size: 13, weight: .semibold))
              .foregroundStyle(.primary)
              .lineLimit(1)
            if !candidate.year.isEmpty {
              Text(candidate.year)
                .font(.caption)
                .foregroundStyle(.secondary)
            }
            if !candidate.mediaType.isEmpty {
              Text(candidate.mediaType)
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(Color.accentColor)
                .padding(.horizontal, 6)
                .padding(.vertical, 1.5)
                .background(Color.accentColor.opacity(0.12), in: Capsule())
            }
          }
          if !candidate.subtitle.isEmpty {
            Text(candidate.subtitle)
              .font(.caption)
              .foregroundStyle(.secondary)
              .lineLimit(1)
          }
        }
        Spacer()
        if isSelected {
          Image(systemName: "checkmark.circle.fill")
            .foregroundStyle(Color.accentColor)
        }
      }
      .padding(8)
      .background(
        RoundedRectangle(cornerRadius: 8, style: .continuous)
          .fill(Color.primary.opacity(isSelected ? 0.09 : 0.03))
      )
    }
    .buttonStyle(.plain)
  }

  private var manualOverrideSection: some View {
    VStack(alignment: .leading, spacing: 12) {
      Text("手动覆盖参数")
        .font(.subheadline.weight(.semibold))

      Grid(alignment: .leading, horizontalSpacing: 14, verticalSpacing: 10) {
        GridRow {
          Text("校准片名")
            .foregroundStyle(.secondary)
          TextField("留空沿用原始标题", text: $overrideTitle)
            .textFieldStyle(.roundedBorder)
        }
        GridRow {
          Text("指定季号")
            .foregroundStyle(.secondary)
          TextField("例如：1（留空自动识别）", text: $seasonText)
            .textFieldStyle(.roundedBorder)
        }
        GridRow {
          Text("集数偏移")
            .foregroundStyle(.secondary)
          Stepper(value: $episodeOffset, in: -50...50) {
            Text(episodeOffset == 0 ? "0（不偏移）" : (episodeOffset > 0 ? "+\(episodeOffset) 集" : "\(episodeOffset) 集"))
              .monospacedDigit()
          }
        }
        GridRow {
          Text("特别篇过滤")
            .foregroundStyle(.secondary)
          Toggle("隐藏 SP / 预告 / 番外剧集", isOn: $hideSpecials)
            .toggleStyle(.checkbox)
        }
        GridRow {
          Text("弹幕剧名")
            .foregroundStyle(.secondary)
          TextField("自定义弹幕匹配标题（可选）", text: $danmuAnimeTitle)
            .textFieldStyle(.roundedBorder)
        }
        GridRow {
          Text("弹幕番剧 ID")
            .foregroundStyle(.secondary)
          TextField("番剧 ID（可选）", text: $danmuAnimeId)
            .textFieldStyle(.roundedBorder)
        }
      }
    }
  }

  private var scrapeSheetFooter: some View {
    HStack {
      Button("重置为默认") {
        resetToDefault()
      }
      .buttonStyle(.bordered)
      .disabled(isSaving)

      Spacer()

      Button("取消") {
        dismiss()
      }
      .keyboardShortcut(.cancelAction)

      Button {
        saveCalibration()
      } label: {
        if isSaving {
          ProgressView().controlSize(.small)
        } else {
          Text("保存校准")
        }
      }
      .buttonStyle(.borderedProminent)
      .disabled(isSaving)
      .keyboardShortcut(.defaultAction)
    }
    .padding(16)
  }

  private func runCandidateSearch() {
    let trimmed = searchKeyword.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return }
    isSearching = true
    Task {
      candidates = await store.searchScrapeCandidates(keyword: trimmed, filter: searchFilter)
      isSearching = false
    }
  }

  private func resetToDefault() {
    overrideTitle = ""
    overrideSource = ""
    overrideSubjectId = ""
    seasonText = ""
    episodeOffset = 0
    hideSpecials = false
    danmuAnimeTitle = ""
    danmuAnimeId = ""
    isSaving = true
    Task {
      await store.clearScrapeOverride(siteKey: siteKey, videoId: video.id)
      isSaving = false
      dismiss()
    }
  }

  private func saveCalibration() {
    isSaving = true
    let parsedSeason = Int(seasonText.trimmingCharacters(in: .whitespacesAndNewlines))
    let trimmedDanmuId = danmuAnimeId.trimmingCharacters(in: .whitespacesAndNewlines)
    let model = MarcoScrapeOverride(
      title: overrideTitle.trimmingCharacters(in: .whitespacesAndNewlines),
      source: overrideSource,
      subjectId: overrideSubjectId,
      seasonNumber: parsedSeason,
      episodeOffset: episodeOffset,
      hideSpecials: hideSpecials,
      danmuAnimeId: trimmedDanmuId,
      danmuAnimeTitle: danmuAnimeTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    )
    Task {
      await store.saveScrapeOverride(siteKey: siteKey, videoId: video.id, override: model)
      isSaving = false
      dismiss()
    }
  }
}

// MARK: - Feiniu-Style Single-Episode Manual Search & Scrape Sheet

private struct MarcoSingleEpisodeScrapeTarget: Identifiable {
  let line: MarcoLine
  let originalIndex: Int
  let episode: MarcoEpisode

  var id: String { "\(line.name)|\(originalIndex)|\(episode.id)" }
}

@MainActor
private struct MarcoSingleEpisodeScrapeSheet: View {
  @ObservedObject var store: MarcoAppStore
  let siteKey: String
  let video: MarcoVideo
  let line: MarcoLine
  let originalIndex: Int
  let episode: MarcoEpisode
  let existingOverride: MarcoScrapeOverride?

  @Environment(\.dismiss) private var dismiss
  @State private var searchKeyword = ""
  @State private var searchFilter = "all"
  @State private var candidates: [MarcoScrapeCandidate] = []
  @State private var selectedCandidate: MarcoScrapeCandidate? = nil
  @State private var isSearchingWork = false

  @State private var seasonsPayload: MarcoCandidateEpisodesPayload? = nil
  @State private var selectedSeasonNumber: Int = 1
  @State private var isLoadingEpisodes = false

  @State private var selectedEpisodeEntry: MarcoCandidateEpisodeEntry? = nil
  @State private var manualSeasonText: String = ""
  @State private var manualEpisodeText: String = ""
  @State private var markAsSpecial: Bool = false
  @State private var cascadeFollowing: Bool = false
  @State private var isSaving: Bool = false

  private var displayFileName: String {
    if !episode.originalFileName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      return episode.originalFileName
    }
    return episode.name.isEmpty ? "第 \(originalIndex + 1) 项" : episode.name
  }

  private var followingUncalibratedCount: Int {
    guard originalIndex + 1 < line.episodes.count else { return 0 }
    return line.episodes[(originalIndex + 1)...].filter { !$0.hasManualOverride }.count
  }

  var body: some View {
    VStack(spacing: 0) {
      // Header
      HStack(spacing: 10) {
        Label("单集手动搜索刮削", systemImage: "wand.and.stars")
          .font(.headline)
        Spacer()
        if episode.hasManualOverride {
          Text("已手动校准")
            .font(.system(size: 11, weight: .semibold))
            .foregroundStyle(Color.accentColor)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Color.accentColor.opacity(0.14), in: Capsule())
        }
        Button {
          dismiss()
        } label: {
          Image(systemName: "xmark.circle.fill")
            .foregroundStyle(.secondary)
        }
        .buttonStyle(.plain)
      }
      .padding(16)

      Divider()

      // Target File Summary Strip
      VStack(alignment: .leading, spacing: 4) {
        HStack(spacing: 8) {
          Image(systemName: "film")
            .foregroundStyle(Color.accentColor)
          Text(displayFileName)
            .font(.system(size: 13, weight: .semibold))
            .lineLimit(2)
          Spacer()
          if !episode.formattedSeasonEpisode.isEmpty {
            Text("当前：\(episode.formattedSeasonEpisode)")
              .font(.system(size: 11.5, weight: .medium, design: .rounded))
              .foregroundStyle(.secondary)
          }
        }
        if !episode.directoryPath.isEmpty || !episode.evidenceSource.isEmpty {
          Text([
            episode.directoryPath.isEmpty ? nil : "目录：\(episode.directoryPath)",
            episode.evidenceSource.isEmpty ? nil : "识别依据：\(episode.evidenceSource)",
          ].compactMap { $0 }.joined(separator: "  ·  "))
          .font(.caption)
          .foregroundStyle(.secondary)
          .lineLimit(1)
        }
      }
      .padding(.horizontal, 18)
      .padding(.vertical, 10)
      .background(Color.primary.opacity(0.03))

      Divider()

      HStack(spacing: 0) {
        // Left Column: Step 1 — Search & Select Target Work (Supports Cross-Work Matching)
        VStack(alignment: .leading, spacing: 10) {
          Text("1. 搜索匹配作品")
            .font(.subheadline.weight(.semibold))

          HStack(spacing: 6) {
            TextField("输入剧名搜索 TMDB / 豆瓣…", text: $searchKeyword)
              .textFieldStyle(.roundedBorder)
              .onSubmit { runWorkSearch() }
            Button {
              runWorkSearch()
            } label: {
              if isSearchingWork {
                ProgressView().controlSize(.small)
              } else {
                Text("搜索")
              }
            }
            .buttonStyle(.bordered)
            .disabled(isSearchingWork || searchKeyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
          }

          ScrollView {
            LazyVStack(spacing: 6) {
              ForEach(candidates.prefix(12)) { cand in
                let isSelected = selectedCandidate?.id == cand.id
                Button {
                  selectCandidateWork(cand)
                } label: {
                  HStack(spacing: 9) {
                    MarcoPosterImageView(
                      urlString: cand.poster,
                      title: cand.title,
                      year: cand.year,
                      cornerRadius: 5
                    )
                    .frame(width: 32, height: 46)

                    VStack(alignment: .leading, spacing: 2) {
                      Text(cand.title)
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                      HStack(spacing: 5) {
                        if !cand.year.isEmpty {
                          Text(cand.year)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                        }
                        if !cand.mediaType.isEmpty {
                          Text(cand.mediaType)
                            .font(.system(size: 9.5, weight: .semibold))
                            .foregroundStyle(Color.accentColor)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.accentColor.opacity(0.12), in: Capsule())
                        }
                      }
                      if !cand.subtitle.isEmpty {
                        Text(cand.subtitle)
                          .font(.caption2)
                          .foregroundStyle(.secondary)
                          .lineLimit(1)
                      }
                    }
                    Spacer(minLength: 2)
                    if isSelected {
                      Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(Color.accentColor)
                    }
                  }
                  .padding(7)
                  .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                      .fill(isSelected ? Color.accentColor.opacity(0.14) : Color.primary.opacity(0.03))
                  )
                  .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                      .strokeBorder(isSelected ? Color.accentColor.opacity(0.55) : Color.clear, lineWidth: 1)
                  )
                }
                .buttonStyle(.plain)
              }
            }
          }
        }
        .padding(14)
        .frame(width: 268)

        Divider()

        // Right Column: Step 2 — Pick Season & Exact Episode (Visual Stills + Manual Input)
        VStack(alignment: .leading, spacing: 10) {
          HStack {
            Text("2. 选择对应季与集")
              .font(.subheadline.weight(.semibold))
            Spacer()
            Toggle("标记为特别篇 / 预告", isOn: $markAsSpecial)
              .toggleStyle(.checkbox)
              .font(.caption)
          }

          // Quick Manual Season / Episode Inputs (works even offline or when metadata lacks that episode)
          HStack(spacing: 10) {
            HStack(spacing: 6) {
              Text("季号")
                .font(.caption)
                .foregroundStyle(.secondary)
              TextField("1", text: $manualSeasonText)
                .textFieldStyle(.roundedBorder)
                .frame(width: 56)
                .disabled(markAsSpecial)
            }
            HStack(spacing: 6) {
              Text("集号")
                .font(.caption)
                .foregroundStyle(.secondary)
              TextField("如 5", text: $manualEpisodeText)
                .textFieldStyle(.roundedBorder)
                .frame(width: 72)
                .disabled(markAsSpecial)
            }
            Spacer()
            if followingUncalibratedCount > 0 && !markAsSpecial {
              Toggle("顺延后续 \(followingUncalibratedCount) 个未校准文件", isOn: $cascadeFollowing)
                .toggleStyle(.checkbox)
                .font(.caption)
                .help("按顺序将本文件之后的未校准文件依次设为 N+1、N+2…")
            }
          }

          if !store.tmdbConfig.configured {
            HStack(spacing: 6) {
              Image(systemName: "info.circle")
                .font(.caption)
                .foregroundStyle(.secondary)
              Text("未配置 TMDB API Key，当前使用豆瓣 / Bangumi / B站数据源；在「设置 → TMDB」填入 Key 可获取更完整的每集官方剧照与简介")
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(2)
              Spacer(minLength: 0)
            }
            .padding(.horizontal, 9)
            .padding(.vertical, 6)
            .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
          }

          // Season Pills + Metadata Source Badge
          if let payload = seasonsPayload, !payload.seasons.isEmpty, !markAsSpecial {
            HStack(spacing: 8) {
              ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                  ForEach(payload.seasons) { season in
                    let active = season.seasonNumber == selectedSeasonNumber
                    Button {
                      guard selectedSeasonNumber != season.seasonNumber else { return }
                      selectedSeasonNumber = season.seasonNumber
                      manualSeasonText = season.seasonNumber > 0 ? String(season.seasonNumber) : ""
                      loadSeasonEpisodes(seasonNumber: season.seasonNumber)
                    } label: {
                      Text(season.episodeCount > 0 ? "\(season.name) (\(season.episodeCount))" : season.name)
                        .font(.system(size: 11.5, weight: active ? .bold : .medium))
                        .foregroundStyle(active ? Color.white : Color.primary)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(
                          active ? Color.accentColor : Color.primary.opacity(0.07),
                          in: Capsule()
                        )
                    }
                    .buttonStyle(.plain)
                  }
                }
              }
              if !payload.source.isEmpty {
                Text(metadataSourceLabel(payload.source))
                  .font(.system(size: 10.5, weight: .semibold))
                  .foregroundStyle(.secondary)
                  .padding(.horizontal, 8)
                  .padding(.vertical, 3)
                  .background(Color.primary.opacity(0.07), in: Capsule())
              }
            }
          }

          // Visual Episode Picker List
          if markAsSpecial {
            VStack(spacing: 8) {
              Spacer()
              Image(systemName: "sparkles")
                .font(.system(size: 26))
                .foregroundStyle(.purple)
              Text("该文件将标记为特别篇 / 预告，不参与正片集号顺排")
                .font(.callout)
                .foregroundStyle(.secondary)
              Spacer()
            }
            .frame(maxWidth: .infinity)
          } else if isLoadingEpisodes {
            VStack(spacing: 10) {
              Spacer()
              ProgressView()
              Text("正在拉取分集剧照、单集剧名与简介…")
                .font(.caption)
                .foregroundStyle(.secondary)
              Spacer()
            }
            .frame(maxWidth: .infinity)
          } else if let episodes = seasonsPayload?.episodes, !episodes.isEmpty {
            let workFallbackCover: String = {
              if let p = selectedCandidate?.poster, !p.isEmpty { return p }
              let cleanHero = video.preferredHeroCleanBackdropUrl
              return cleanHero.isEmpty ? video.poster : cleanHero
            }()
            let workDisplayTitle = selectedCandidate?.title ?? video.title
            ScrollViewReader { proxy in
              ScrollView {
                LazyVStack(spacing: 8) {
                  ForEach(episodes) { entry in
                    let isPicked = selectedEpisodeEntry?.episodeNumber == entry.episodeNumber
                      && manualEpisodeText == String(entry.episodeNumber)
                    Button {
                      selectedEpisodeEntry = entry
                      manualEpisodeText = String(entry.episodeNumber)
                      if selectedSeasonNumber > 0 {
                        manualSeasonText = String(selectedSeasonNumber)
                      }
                    } label: {
                      HStack(spacing: 10) {
                        let hasEpStill = !entry.coverUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        MarcoPosterImageView(
                          urlString: hasEpStill ? entry.coverUrl : workFallbackCover,
                          title: hasEpStill ? "" : workDisplayTitle,
                          isLandscape: !hasEpStill,
                          cornerRadius: 6,
                          decodeTier: .card
                        )
                        .frame(width: 96, height: 56)

                        VStack(alignment: .leading, spacing: 3) {
                          HStack(spacing: 6) {
                            Text("第 \(entry.episodeNumber) 集")
                              .font(.system(size: 11.5, weight: .bold, design: .rounded))
                              .foregroundStyle(isPicked ? Color.white : Color.accentColor)
                              .padding(.horizontal, 6)
                              .padding(.vertical, 1.5)
                              .background(
                                isPicked ? Color.accentColor : Color.accentColor.opacity(0.14),
                                in: Capsule()
                              )
                            if !entry.title.isEmpty {
                              Text(entry.title)
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                            } else {
                              Text("暂无单集剧名")
                                .font(.system(size: 11.5))
                                .foregroundStyle(.tertiary)
                                .lineLimit(1)
                            }
                            Spacer(minLength: 4)
                            if !entry.airDate.isEmpty {
                              Text(entry.airDate)
                                .font(.caption2)
                                .foregroundStyle(.tertiary)
                            }
                          }
                          if !entry.summary.isEmpty {
                            Text(entry.summary)
                              .font(.caption)
                              .foregroundStyle(.secondary)
                              .lineLimit(2)
                          } else {
                            Text("该数据源暂未收录此集剧情简介")
                              .font(.caption2)
                              .foregroundStyle(.tertiary)
                              .lineLimit(1)
                          }
                        }

                        if isPicked {
                          Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(Color.accentColor)
                        }
                      }
                      .padding(8)
                      .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                          .fill(isPicked ? Color.accentColor.opacity(0.12) : Color.primary.opacity(0.03))
                      )
                      .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                          .strokeBorder(isPicked ? Color.accentColor.opacity(0.6) : Color.primary.opacity(0.08), lineWidth: 1)
                      )
                    }
                    .buttonStyle(.plain)
                    .id("pick_ep_\(entry.episodeNumber)")
                  }
                }
              }
              .onAppear {
                if let targetEp = Int(manualEpisodeText.trimmingCharacters(in: .whitespacesAndNewlines)), targetEp > 0 {
                  proxy.scrollTo("pick_ep_\(targetEp)", anchor: .center)
                }
              }
            }
          } else {
            VStack(spacing: 8) {
              Spacer()
              Image(systemName: "rectangle.stack.badge.magnifyingglass")
                .font(.system(size: 24))
                .foregroundStyle(.secondary)
              Text("在左侧搜索并选择作品以浏览分集列表，或直接在上方输入季号与集号")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
              Spacer()
            }
            .frame(maxWidth: .infinity)
          }
        }
        .padding(14)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      }

      Divider()

      // Footer Actions
      HStack {
        if episode.hasManualOverride {
          Button("恢复自动识别") {
            clearSingleCalibration()
          }
          .buttonStyle(.bordered)
          .disabled(isSaving)
        }
        Spacer()
        Button("取消") {
          dismiss()
        }
        .keyboardShortcut(.cancelAction)

        Button {
          saveSingleCalibration()
        } label: {
          if isSaving {
            ProgressView().controlSize(.small)
          } else {
            Text("保存单集绑定")
          }
        }
        .buttonStyle(.borderedProminent)
        .disabled(isSaving || (!markAsSpecial && (Int(manualEpisodeText.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0) <= 0))
        .keyboardShortcut(.defaultAction)
      }
      .padding(14)
    }
    .frame(width: 780, height: 590)
    .onAppear {
      let baseTitle = !episode.calibratedWorkTitle.isEmpty
        ? episode.calibratedWorkTitle
        : ((existingOverride?.title.isEmpty == false ? existingOverride?.title : nil) ?? video.title)
      searchKeyword = baseTitle
      markAsSpecial = episode.isSpecial
      if let s = episode.effectiveSeasonNumber ?? existingOverride?.seasonNumber, s > 0 {
        selectedSeasonNumber = s
        manualSeasonText = String(s)
      }
      if let e = episode.effectiveEpisodeNumber, e > 0 {
        manualEpisodeText = String(e)
      }
      runWorkSearch(autoSelectFirst: true)
    }
  }

  private func runWorkSearch(autoSelectFirst: Bool = false) {
    let trimmed = searchKeyword.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return }
    isSearchingWork = true
    Task {
      let results = await store.searchScrapeCandidates(keyword: trimmed)
      candidates = results
      isSearchingWork = false
      if autoSelectFirst, let first = results.first {
        selectCandidateWork(first)
      } else if results.isEmpty {
        loadFallbackCurrentSeriesEpisodes(title: trimmed)
      }
    }
  }

  private func selectCandidateWork(_ cand: MarcoScrapeCandidate) {
    selectedCandidate = cand
    let initialSeason = Int(manualSeasonText.trimmingCharacters(in: .whitespacesAndNewlines))
    loadSeasonEpisodes(seasonNumber: initialSeason, forCandidate: cand)
  }

  private func metadataSourceLabel(_ raw: String) -> String {
    switch raw.lowercased() {
    case "tmdb": return "TMDB"
    case "douban": return "豆瓣"
    case "bangumi": return "Bangumi"
    case "bilibili": return "B站官方"
    default: return raw
    }
  }

  private func loadSeasonEpisodes(seasonNumber: Int?, forCandidate overrideCand: MarcoScrapeCandidate? = nil) {
    let cand = overrideCand ?? selectedCandidate
    let targetTitle = cand?.title ?? searchKeyword.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !targetTitle.isEmpty else { return }
    let maxEpHint = max(
      episode.effectiveEpisodeNumber ?? 0,
      Int(manualEpisodeText.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0,
      line.episodes.compactMap(\.effectiveEpisodeNumber).max() ?? 0,
      line.episodes.count
    )
    isLoadingEpisodes = true
    Task {
      let res = await store.fetchCandidateEpisodes(
        source: cand?.source ?? "",
        subjectId: cand?.subjectId ?? "",
        title: targetTitle,
        year: cand?.year ?? video.year,
        seasonNumber: seasonNumber,
        episodeCount: max(cand?.episodeCount ?? 0, line.episodes.count),
        maxEpisodeNumber: maxEpHint
      )
      seasonsPayload = res
      if let res = res {
        selectedSeasonNumber = res.selectedSeason
        if let curEp = Int(manualEpisodeText.trimmingCharacters(in: .whitespacesAndNewlines)) {
          selectedEpisodeEntry = res.episodes.first(where: { $0.episodeNumber == curEp })
        }
      }
      isLoadingEpisodes = false
    }
  }

  private func loadFallbackCurrentSeriesEpisodes(title: String) {
    loadSeasonEpisodes(seasonNumber: selectedSeasonNumber, forCandidate: nil)
  }

  private func clearSingleCalibration() {
    isSaving = true
    Task {
      let ok = await store.saveEpisodeCalibration(
        siteKey: siteKey,
        videoId: video.id,
        stableKey: episode.stableKey,
        rawName: episode.name,
        calibration: nil,
        clear: true
      )
      isSaving = false
      if ok { dismiss() }
    }
  }

  private func saveSingleCalibration() {
    let parsedSeason = Int(manualSeasonText.trimmingCharacters(in: .whitespacesAndNewlines))
    let parsedEpisode = Int(manualEpisodeText.trimmingCharacters(in: .whitespacesAndNewlines))
    guard markAsSpecial || (parsedEpisode != nil && parsedEpisode! > 0) else { return }

    let matchedEntry: MarcoCandidateEpisodeEntry? = (!markAsSpecial && parsedEpisode != nil)
      ? (selectedEpisodeEntry?.episodeNumber == parsedEpisode
        ? selectedEpisodeEntry
        : seasonsPayload?.episodes.first(where: { $0.episodeNumber == parsedEpisode }))
      : nil

    let workTitle = selectedCandidate?.title ?? seasonsPayload?.seriesTitle ?? ""
    let workSource = selectedCandidate?.source ?? seasonsPayload?.source ?? ""
    let workSubjectId = selectedCandidate?.subjectId ?? seasonsPayload?.subjectId ?? ""

    let input = MarcoEpisodeCalibrationInput(
      seasonNumber: markAsSpecial ? nil : parsedSeason,
      episodeNumber: markAsSpecial ? nil : parsedEpisode,
      isSpecial: markAsSpecial,
      workTitle: workTitle,
      workSource: workSource,
      workSubjectId: workSubjectId,
      episodeTitle: matchedEntry?.title ?? "",
      episodeSummary: matchedEntry?.summary ?? "",
      episodeCoverUrl: matchedEntry?.coverUrl ?? ""
    )

    var cascade: [[String: Any]] = []
    if cascadeFollowing, !markAsSpecial, let startEp = parsedEpisode, originalIndex + 1 < line.episodes.count {
      var nextEp = startEp + 1
      let episodesByNum: [Int: MarcoCandidateEpisodeEntry] = Dictionary(
        uniqueKeysWithValues: (seasonsPayload?.episodes ?? []).map { ($0.episodeNumber, $0) }
      )
      for idx in (originalIndex + 1)..<line.episodes.count {
        let ep = line.episodes[idx]
        if ep.hasManualOverride { continue }
        let entry = episodesByNum[nextEp]
        var dict: [String: Any] = [
          "stableKey": ep.stableKey,
          "rawName": ep.name,
          "isSpecial": false,
          "episodeNumber": nextEp,
          "workTitle": workTitle,
          "workSource": workSource,
          "workSubjectId": workSubjectId,
          "episodeTitle": entry?.title ?? "",
          "episodeSummary": entry?.summary ?? "",
          "episodeCoverUrl": entry?.coverUrl ?? "",
        ]
        if let s = parsedSeason, s > 0 {
          dict["seasonNumber"] = s
        }
        cascade.append(dict)
        nextEp += 1
      }
    }

    isSaving = true
    Task {
      let ok = await store.saveEpisodeCalibration(
        siteKey: siteKey,
        videoId: video.id,
        stableKey: episode.stableKey,
        rawName: episode.name,
        calibration: input,
        clear: false,
        cascadeItems: cascade
      )
      isSaving = false
      if ok { dismiss() }
    }
  }
}

// MARK: - Spatial Glass Favorites Library View

@MainActor
struct MarcoFavoritesView: View {
  @ObservedObject var store: MarcoAppStore
  @Environment(\.colorScheme) private var colorScheme
  @State private var filterText = ""

  private var filteredFavorites: [MarcoFavorite] {
    let query = filterText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard !query.isEmpty else { return store.favorites }
    return store.favorites.filter {
      $0.title.lowercased().contains(query) || $0.remarks.lowercased().contains(query)
    }
  }

  var body: some View {
    let isDark = colorScheme == .dark
    VStack(spacing: 0) {
      HStack(spacing: 12) {
        Text("收藏片单")
          .font(.system(size: 22, weight: .bold))
        if !store.favorites.isEmpty {
          Text("\(store.favorites.count) 部")
            .font(.system(size: 11.5, weight: .semibold, design: .rounded))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
            .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.75))
        }

        Spacer()

        HStack(spacing: 7) {
          Image(systemName: "magnifyingglass")
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
          TextField("搜索收藏片名…", text: $filterText)
            .textFieldStyle(.plain)
            .font(.system(size: 13))
          if !filterText.isEmpty {
            Button {
              filterText = ""
            } label: {
              Image(systemName: "xmark.circle.fill")
                .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
          }
        }
        .padding(.horizontal, 14)
        .frame(width: 230, height: 34)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
      }
      .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
      .padding(.vertical, 12)

      if store.favorites.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "star",
            title: "暂无收藏影片",
            message: "在任意影片海报右键菜单或详情页点击「收藏」，即可在这里建立个人精选影库。"
          )
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else if filteredFavorites.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "magnifyingglass",
            title: "未找到匹配的收藏",
            message: "没有包含「\(filterText)」的收藏条目。",
            actionTitle: "清除筛选"
          ) {
            filterText = ""
          }
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else {
        ScrollView(.vertical, showsIndicators: false) {
          LazyVGrid(
            columns: MarcoGridLayoutHelper.columns(for: store.settings.gridDensity),
            spacing: 24
          ) {
            ForEach(filteredFavorites) { fav in
              MarcoFavoriteCardView(store: store, favorite: fav)
            }
          }
          .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
          .padding(.top, 20)
          .padding(.bottom, 42)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }
}

@MainActor
private struct MarcoFavoriteCardView: View {
  let store: MarcoAppStore
  let favorite: MarcoFavorite

  @State private var isHovered = false
  @State private var cachedAccent: Color? = nil

  var body: some View {
    VStack(alignment: .leading, spacing: 10) {
      ZStack {
        MarcoPosterImageView(
          urlString: favorite.poster,
          title: favorite.title,
          videoId: favorite.videoId,
          siteKey: favorite.site,
          cornerRadius: MarcoCinemaMetrics.posterCornerRadius,
          decodeTier: .card
        )

        LinearGradient(
          colors: [.clear, Color.black.opacity(isHovered ? 0.44 : 0.20)],
          startPoint: .center,
          endPoint: .bottom
        )
        .clipShape(RoundedRectangle(cornerRadius: MarcoCinemaMetrics.posterCornerRadius, style: .continuous))
        .allowsHitTesting(false)

        VStack {
          HStack {
            Spacer()
            if !favorite.remarks.isEmpty {
              Text(favorite.remarks)
                .font(.system(size: 10, weight: .semibold))
                .foregroundStyle(.white)
                .lineLimit(1)
                .padding(.horizontal, 8)
                .padding(.vertical, 3.5)
                .background(Color.black.opacity(0.62), in: Capsule())
                .overlay(Capsule().strokeBorder(Color.white.opacity(0.16), lineWidth: 0.6))
            }
          }
          Spacer()
          HStack {
            Spacer()
            ZStack {
              Circle()
                .fill(Color.black.opacity(0.60))
                .frame(width: 34, height: 34)
                .overlay(Circle().strokeBorder(Color.white.opacity(0.42), lineWidth: 0.9))
              Image(systemName: "play.fill")
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(.white)
                .offset(x: 1)
            }
            .opacity(isHovered ? 1 : 0)
            .scaleEffect(isHovered ? 1 : 0.78)
          }
        }
        .padding(9)
        .allowsHitTesting(false)
      }
      .aspectRatio(0.70, contentMode: .fit)
      .marcoSpatialHoverCard(
        cornerRadius: MarcoCinemaMetrics.posterCornerRadius,
        maxTilt: 7.0,
        liftScale: 1.055,
        liftY: -7,
        glowColor: cachedAccent
      ) { hovering in
        withAnimation(.spring(response: 0.24, dampingFraction: 0.78)) {
          isHovered = hovering
        }
        if hovering {
          if cachedAccent == nil,
             let cachedNS = MarcoPosterImageCache.shared.cachedDominantColor(
               siteKey: favorite.site,
               videoId: favorite.videoId,
               title: favorite.title,
               rawUrl: favorite.poster
             ) {
            cachedAccent = Color(nsColor: cachedNS)
          }
          MarcoAmbientBackdropStore.shared.focusPoster(
            siteKey: favorite.site,
            videoId: favorite.videoId,
            title: favorite.title,
            rawUrl: favorite.poster
          )
        }
      }

      VStack(alignment: .leading, spacing: 3) {
        Text(favorite.title.isEmpty ? "未命名影片" : favorite.title)
          .font(.system(size: 13, weight: .semibold))
          .foregroundStyle(isHovered ? Color.primary : Color.primary.opacity(0.92))
          .lineLimit(1)
        let dateStr = MarcoDateFormatterHelper.formatTimestamp(favorite.updated)
        if !dateStr.isEmpty {
          Text(dateStr)
            .font(.system(size: 11))
            .foregroundStyle(.secondary)
            .lineLimit(1)
        }
      }
      .padding(.horizontal, 2)
      .offset(y: isHovered ? -2 : 0)
    }
    .zIndex(isHovered ? 30 : 0)
    .contentShape(Rectangle())
    .onTapGesture {
      store.openDetailFromFavorite(favorite)
    }
    .contextMenu {
      Button {
        store.openDetailFromFavorite(favorite)
      } label: {
        Label("查看影片详情", systemImage: "info.circle")
      }
      Button(role: .destructive) {
        let placeholder = MarcoVideo(
          id: favorite.videoId,
          siteKey: favorite.site,
          title: favorite.title,
          poster: favorite.poster,
          remarks: favorite.remarks
        )
        Task { await store.toggleFavorite(siteKey: favorite.site, video: placeholder) }
      } label: {
        Label("取消收藏", systemImage: "star.slash")
      }
    }
  }
}

// MARK: - Spatial Glass Watch History View

@MainActor
struct MarcoHistoryView: View {
  @ObservedObject var store: MarcoAppStore
  @Environment(\.colorScheme) private var colorScheme
  @State private var filterText = ""
  @State private var showClearConfirm = false

  private var filteredHistory: [MarcoHistoryItem] {
    let query = filterText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard !query.isEmpty else { return store.history }
    return store.history.filter {
      $0.title.lowercased().contains(query) || $0.episode.lowercased().contains(query)
    }
  }

  var body: some View {
    let isDark = colorScheme == .dark
    VStack(spacing: 0) {
      HStack(spacing: 12) {
        Text("观看足迹")
          .font(.system(size: 22, weight: .bold))
        if !store.history.isEmpty {
          Text("\(store.history.count) 条")
            .font(.system(size: 11.5, weight: .semibold, design: .rounded))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
            .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.75))
        }

        Spacer()

        HStack(spacing: 7) {
          Image(systemName: "magnifyingglass")
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
          TextField("搜索历史记录…", text: $filterText)
            .textFieldStyle(.plain)
            .font(.system(size: 13))
          if !filterText.isEmpty {
            Button {
              filterText = ""
            } label: {
              Image(systemName: "xmark.circle.fill")
                .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
          }
        }
        .padding(.horizontal, 14)
        .frame(width: 220, height: 34)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))

        if !store.history.isEmpty {
          Button {
            showClearConfirm = true
          } label: {
            HStack(spacing: 5) {
              Image(systemName: "trash")
                .font(.system(size: 11.5, weight: .semibold))
              Text("清空")
                .font(.system(size: 12.5, weight: .medium))
            }
            .foregroundStyle(Color.red.opacity(0.92))
            .padding(.horizontal, 13)
            .frame(height: 34)
            .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
            .overlay(Capsule().strokeBorder(Color.red.opacity(0.28), lineWidth: 0.8))
          }
          .buttonStyle(.plain)
        }
      }
      .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
      .padding(.vertical, 12)

      if store.privacyStatus.unlocked {
        HStack(spacing: 8) {
          Image(systemName: "lock.shield.fill")
            .foregroundStyle(Color.purple)
          Text("隐私空间已解锁：当前展示与记录的播放历史仅在隐私空间内可见，退出后自动隐藏。")
            .font(.caption)
            .foregroundStyle(Color.purple)
          Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Color.purple.opacity(0.14), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
        .padding(.bottom, 8)
      }

      if store.history.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "clock.arrow.circlepath",
            title: "暂无观看历史",
            message: "播放任意影片后，系统会自动记录集数与秒级续播进度。"
          )
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else if filteredHistory.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "magnifyingglass",
            title: "未找到匹配的历史记录",
            message: "没有包含「\(filterText)」的记录。",
            actionTitle: "清除筛选"
          ) {
            filterText = ""
          }
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else {
        ScrollView(.vertical, showsIndicators: false) {
          LazyVStack(spacing: 12) {
            ForEach(filteredHistory) { item in
              MarcoHistoryRowView(
                item: item,
                onResume: { store.openDetailFromHistory(item) },
                onDelete: { Task { await store.removeHistoryItem(item) } }
              )
            }
          }
          .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
          .padding(.top, 8)
          .padding(.bottom, 42)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .alert("确认清空观看历史？", isPresented: $showClearConfirm) {
      Button("取消", role: .cancel) {}
      Button("清空全部", role: .destructive) {
        Task { await store.clearHistory() }
      }
    } message: {
      Text("此操作将清除当前空间内的全部本地播放进度记录，且无法撤销。")
    }
  }
}

@MainActor
private struct MarcoHistoryRowView: View {
  let item: MarcoHistoryItem
  let onResume: () -> Void
  let onDelete: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false
  @State private var cachedAccent: Color? = nil

  var body: some View {
    HStack(spacing: 16) {
      MarcoPosterImageView(
        urlString: item.poster,
        title: item.title,
        videoId: item.videoId,
        siteKey: item.site,
        cornerRadius: 10,
        decodeTier: .card
      )
      .frame(width: 62, height: 88)
      .marcoSpatialHoverCard(
        cornerRadius: 10,
        maxTilt: 6.0,
        liftScale: 1.06,
        liftY: -3,
        glowColor: cachedAccent
      )

      VStack(alignment: .leading, spacing: 6) {
        HStack(spacing: 8) {
          Text(item.title.isEmpty ? "未命名影片" : item.title)
            .font(.system(size: 15, weight: .semibold))
            .lineLimit(1)

          if !item.line.isEmpty {
            Text(item.line)
              .font(.system(size: 11, weight: .medium))
              .foregroundStyle(.secondary)
              .padding(.horizontal, 8)
              .padding(.vertical, 2)
              .background(Color.primary.opacity(0.08), in: Capsule())
          }
        }

        HStack(spacing: 10) {
          Text(item.friendlyEpisodeLabel)
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(Color.cyan)

          let updatedText = MarcoDateFormatterHelper.formatTimestamp(item.updated)
          if !updatedText.isEmpty {
            Text("· \(updatedText)")
              .font(.caption)
              .foregroundStyle(.secondary)
          }
        }

        HStack(spacing: 10) {
          GeometryReader { pGeo in
            ZStack(alignment: .leading) {
              Capsule().fill(Color.primary.opacity(0.12))
              Capsule()
                .fill(LinearGradient(colors: [.cyan, .blue], startPoint: .leading, endPoint: .trailing))
                .frame(width: max(6, pGeo.size.width * CGFloat(item.progressFraction)))
            }
          }
          .frame(width: 240, height: 4)

          Text(
            item.durationMs > 0
              ? "\(MarcoFormatters.duration(Double(item.positionMs) / 1000.0)) / \(MarcoFormatters.duration(Double(item.durationMs) / 1000.0))"
              : MarcoFormatters.duration(Double(item.positionMs) / 1000.0)
          )
          .font(.system(size: 11, design: .monospaced))
          .foregroundStyle(.secondary)
        }
      }

      Spacer(minLength: 8)

      Button(action: onResume) {
        HStack(spacing: 5) {
          Image(systemName: "play.fill")
            .font(.system(size: 11, weight: .bold))
          Text("续播")
            .font(.system(size: 12.5, weight: .semibold))
        }
        .foregroundStyle(.black)
        .padding(.horizontal, 16)
        .frame(height: 34)
        .background(Color.white, in: Capsule())
      }
      .buttonStyle(.plain)

      Button(action: onDelete) {
        Image(systemName: "trash")
          .font(.system(size: 12.5))
          .foregroundStyle(.secondary)
          .frame(width: 34, height: 34)
          .background(Color.primary.opacity(0.08), in: Circle())
          .overlay(Circle().strokeBorder(Color.white.opacity(0.10), lineWidth: 0.8))
      }
      .buttonStyle(.plain)
      .help("删除此条观看记录")
    }
    .padding(14)
    .background {
      ZStack {
        if isHovered {
          RoundedRectangle(cornerRadius: 16, style: .continuous)
            .fill((cachedAccent ?? Color.black).opacity(0.16))
            .shadow(
              color: (cachedAccent ?? Color.black).opacity(0.22),
              radius: 12,
              y: 6
            )
            .allowsHitTesting(false)
        }
        RoundedRectangle(cornerRadius: 16, style: .continuous)
          .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered))
      }
    }
    .overlay(
      RoundedRectangle(cornerRadius: 16, style: .continuous)
        .strokeBorder(
          marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered),
          lineWidth: isHovered ? 1.05 : 0.8
        )
    )
    .offset(y: isHovered ? -2 : 0)
    .contentShape(Rectangle())
    .onHover { hovering in
      withAnimation(.spring(response: 0.24, dampingFraction: 0.78)) {
        isHovered = hovering
      }
      if hovering {
        if cachedAccent == nil,
           let cachedNS = MarcoPosterImageCache.shared.cachedDominantColor(
             siteKey: item.site,
             videoId: item.videoId,
             title: item.title,
             rawUrl: item.poster
           ) {
          cachedAccent = Color(nsColor: cachedNS)
        }
        MarcoAmbientBackdropStore.shared.focusPoster(
          siteKey: item.site,
          videoId: item.videoId,
          title: item.title,
          rawUrl: item.poster
        )
      }
    }
    .onTapGesture {
      onResume()
    }
  }
}

// MARK: - Spatial Glass Offline Downloads View

@MainActor
struct MarcoDownloadsView: View {
  @ObservedObject var store: MarcoAppStore
  @Environment(\.colorScheme) private var colorScheme
  @State private var statusFilter: String = "all"

  private var filteredTasks: [MarcoDownloadTask] {
    switch statusFilter {
    case "active":
      return store.downloads.filter { $0.isActive || $0.status == "paused" || $0.status == "failed" }
    case "completed":
      return store.downloads.filter { $0.status == "completed" }
    default:
      return store.downloads
    }
  }

  var body: some View {
    let isDark = colorScheme == .dark
    VStack(spacing: 0) {
      HStack(spacing: 12) {
        Text("离线缓存")
          .font(.system(size: 22, weight: .bold))

        if !store.downloads.isEmpty {
          Text("共 \(store.downloads.count) 项")
            .font(.system(size: 11.5, weight: .semibold, design: .rounded))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
            .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.75))
        }

        HStack(spacing: 4) {
          ForEach([("all", "全部"), ("active", "进行中"), ("completed", "已完成")], id: \.0) { tag, label in
            let isSelected = statusFilter == tag
            Button {
              statusFilter = tag
            } label: {
              Text(label)
                .font(.system(size: 12, weight: isSelected ? .semibold : .medium))
                .foregroundStyle(isSelected ? Color.black : Color.secondary)
                .padding(.horizontal, 12)
                .frame(height: 26)
                .background(isSelected ? Color.white : Color.clear, in: Capsule())
            }
            .buttonStyle(.plain)
          }
        }
        .padding(4)
        .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
        .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))

        Spacer()

        Button {
          Task { await store.openDownloadsFolder() }
        } label: {
          HStack(spacing: 6) {
            Image(systemName: "folder")
              .font(.system(size: 12, weight: .semibold))
            Text("在访达中打开目录")
              .font(.system(size: 12.5, weight: .medium))
          }
          .padding(.horizontal, 14)
          .frame(height: 34)
          .background(marcoDetailGlassFill(isDark: isDark), in: Capsule())
          .overlay(Capsule().strokeBorder(marcoDetailGlassBorder(isDark: isDark), lineWidth: 0.8))
        }
        .buttonStyle(.plain)
      }
      .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
      .padding(.vertical, 12)

      if store.downloads.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "arrow.down.circle",
            title: "暂无离线下载任务",
            message: "在影片详情页点击「批量下载」，即可将剧集缓存至本地磁盘并随时离线无网播放。"
          )
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else if filteredTasks.isEmpty {
        VStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "tray",
            title: "该分组下暂无任务",
            message: "可切换上方状态标签查看其他下载记录。"
          )
          Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      } else {
        ScrollView(.vertical, showsIndicators: false) {
          LazyVStack(spacing: 12) {
            ForEach(filteredTasks) { task in
              MarcoDownloadTaskRow(store: store, task: task)
            }
          }
          .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
          .padding(.top, 8)
          .padding(.bottom, 42)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }
}

@MainActor
private struct MarcoDownloadTaskRow: View {
  let store: MarcoAppStore
  let task: MarcoDownloadTask

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false
  @State private var cachedAccent: Color? = nil

  private var statusTint: Color {
    switch task.status {
    case "completed": return .green
    case "downloading": return .cyan
    case "paused": return .orange
    case "failed": return .red
    default: return .secondary
    }
  }

  var body: some View {
    HStack(spacing: 15) {
      MarcoPosterImageView(
        urlString: task.poster,
        title: task.title,
        videoId: task.videoId,
        siteKey: task.siteKey,
        cornerRadius: 10,
        decodeTier: .card
      )
      .frame(width: 58, height: 82)
      .marcoSpatialHoverCard(
        cornerRadius: 10,
        maxTilt: 5.5,
        liftScale: 1.05,
        liftY: -2,
        glowColor: cachedAccent
      )

      VStack(alignment: .leading, spacing: 6) {
        HStack(spacing: 8) {
          Text(task.title.isEmpty ? "离线影片" : task.title)
            .font(.system(size: 14.5, weight: .semibold))
            .lineLimit(1)

          if !task.episodeName.isEmpty {
            Text(task.episodeName)
              .font(.subheadline)
              .foregroundStyle(.secondary)
              .lineLimit(1)
          }

          Text(task.statusLabel)
            .font(.system(size: 10.5, weight: .semibold))
            .foregroundStyle(statusTint)
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(statusTint.opacity(0.14), in: Capsule())
        }

        GeometryReader { pGeo in
          ZStack(alignment: .leading) {
            Capsule().fill(Color.primary.opacity(0.12))
            Capsule()
              .fill(statusTint)
              .frame(width: max(4, pGeo.size.width * CGFloat(min(1.0, max(0.0, task.progress)))))
          }
        }
        .frame(height: 4)

        HStack(spacing: 12) {
          if task.totalBytes > 0 {
            Text("\(MarcoFormatters.byteSize(task.receivedBytes)) / \(MarcoFormatters.byteSize(task.totalBytes))")
          } else if task.receivedBytes > 0 {
            Text(MarcoFormatters.byteSize(task.receivedBytes))
          }

          Text(String(format: "%.0f%%", min(100, max(0, task.progress * 100))))

          if task.status == "downloading" && task.speed > 0 {
            Text("\(MarcoFormatters.byteSize(Int(task.speed)))/s")
              .foregroundStyle(Color.cyan)
          }

          if !task.error.isEmpty {
            Text(task.error)
              .foregroundStyle(Color.red)
              .lineLimit(1)
          }
        }
        .font(.system(size: 11, design: .monospaced))
        .foregroundStyle(.secondary)
      }

      Spacer(minLength: 8)

      HStack(spacing: 8) {
        if task.status == "completed" && !task.filePath.isEmpty {
          Button {
            playOfflineTask()
          } label: {
            HStack(spacing: 5) {
              Image(systemName: "play.fill")
                .font(.system(size: 11, weight: .bold))
              Text("离线播放")
                .font(.system(size: 12.5, weight: .semibold))
            }
            .foregroundStyle(.black)
            .padding(.horizontal, 15)
            .frame(height: 32)
            .background(Color.white, in: Capsule())
          }
          .buttonStyle(.plain)

          Button {
            let fileURL = URL(fileURLWithPath: task.filePath)
            NSWorkspace.shared.activateFileViewerSelecting([fileURL])
          } label: {
            Image(systemName: "folder")
              .font(.system(size: 12.5))
              .frame(width: 32, height: 32)
              .background(Color.primary.opacity(0.08), in: Circle())
          }
          .buttonStyle(.plain)
          .help("在访达中显示文件")
        } else if task.isActive {
          Button {
            Task { await store.pauseDownload(id: task.id) }
          } label: {
            Label("暂停", systemImage: "pause.fill")
              .font(.system(size: 12, weight: .medium))
              .padding(.horizontal, 12)
              .frame(height: 32)
              .background(Color.primary.opacity(0.08), in: Capsule())
          }
          .buttonStyle(.plain)
        } else {
          Button {
            Task { await store.resumeDownload(id: task.id) }
          } label: {
            Label("继续", systemImage: "play.fill")
              .font(.system(size: 12, weight: .medium))
              .padding(.horizontal, 12)
              .frame(height: 32)
              .background(Color.primary.opacity(0.08), in: Capsule())
          }
          .buttonStyle(.plain)
        }

        Button {
          Task { await store.removeDownload(id: task.id) }
        } label: {
          Image(systemName: "trash")
            .font(.system(size: 12.5))
            .foregroundStyle(.secondary)
            .frame(width: 32, height: 32)
            .background(Color.primary.opacity(0.08), in: Circle())
        }
        .buttonStyle(.plain)
        .help("删除下载任务")
      }
    }
    .padding(14)
    .background {
      ZStack {
        if isHovered {
          RoundedRectangle(cornerRadius: 16, style: .continuous)
            .fill((cachedAccent ?? Color.black).opacity(0.16))
            .shadow(
              color: (cachedAccent ?? Color.black).opacity(0.20),
              radius: 12,
              y: 5
            )
            .allowsHitTesting(false)
        }
        RoundedRectangle(cornerRadius: 16, style: .continuous)
          .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered))
      }
    }
    .overlay(
      RoundedRectangle(cornerRadius: 16, style: .continuous)
        .strokeBorder(marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered), lineWidth: 0.85)
    )
    .offset(y: isHovered ? -1.5 : 0)
    .onHover { hovering in
      withAnimation(.spring(response: 0.22, dampingFraction: 0.80)) {
        isHovered = hovering
      }
      if hovering {
        if cachedAccent == nil,
           let cachedNS = MarcoPosterImageCache.shared.cachedDominantColor(
             siteKey: task.siteKey,
             videoId: task.videoId,
             title: task.title,
             rawUrl: task.poster
           ) {
          cachedAccent = Color(nsColor: cachedNS)
        }
        MarcoAmbientBackdropStore.shared.focusPoster(
          siteKey: task.siteKey,
          videoId: task.videoId,
          title: task.title,
          rawUrl: task.poster
        )
      }
    }
  }

  private func playOfflineTask() {
    let ep = MarcoEpisode(
      name: task.episodeName.isEmpty ? task.title : task.episodeName,
      url: task.filePath
    )
    let req = MarcoPlaybackRequest(
      siteKey: task.siteKey.isEmpty ? "__offline_download__" : task.siteKey,
      siteName: task.siteName.isEmpty ? "离线下载" : task.siteName,
      videoId: task.videoId.isEmpty ? task.id : task.videoId,
      title: task.title,
      poster: task.poster,
      lineName: task.lineName.isEmpty ? "本地文件" : task.lineName,
      episodes: [ep],
      initialEpisodeIndex: 0
    )
    store.startPlayback(request: req)
  }
}

// MARK: - Spatial Glass 4K Netdisk Card Hub & Quark Owned Drive Browser

struct MarcoCloudDriveCardMeta: Identifiable {
  let id: String
  let name: String
  let subtitle: String
  let symbol: String
  let accent: Color
  let supportsQr: Bool
  let placeholder: String

  static let all: [MarcoCloudDriveCardMeta] = [
    MarcoCloudDriveCardMeta(
      id: "quark",
      name: "夸克网盘",
      subtitle: "扫码 · 网页 · Cookie · 个人片库",
      symbol: "sparkles.tv",
      accent: Color(red: 0.26, green: 0.56, blue: 0.98),
      supportsQr: true,
      placeholder: "粘贴夸克网盘 Cookie（如 __pus=...; __puus=...）"
    ),
    MarcoCloudDriveCardMeta(
      id: "uc",
      name: "UC 网盘",
      subtitle: "扫码 · 网页 · Cookie",
      symbol: "cloud.fill",
      accent: Color(red: 0.98, green: 0.56, blue: 0.18),
      supportsQr: true,
      placeholder: "粘贴 UC 网盘 Cookie（含 __pus / __puus）"
    ),
    MarcoCloudDriveCardMeta(
      id: "baidu",
      name: "百度网盘",
      subtitle: "扫码 · 网页 · BDUSS Cookie",
      symbol: "externaldrive.badge.icloud",
      accent: Color(red: 0.18, green: 0.48, blue: 0.96),
      supportsQr: true,
      placeholder: "粘贴百度网盘 Cookie（含 BDUSS / STOKEN）"
    ),
    MarcoCloudDriveCardMeta(
      id: "ali",
      name: "阿里云盘",
      subtitle: "扫码 · 网页 · Refresh Token",
      symbol: "bolt.horizontal.icloud.fill",
      accent: Color(red: 0.48, green: 0.36, blue: 0.96),
      supportsQr: true,
      placeholder: "粘贴阿里云盘 Refresh Token 或 Token JSON"
    ),
    MarcoCloudDriveCardMeta(
      id: "pan115",
      name: "115 网盘",
      subtitle: "UID / CID / SEID Cookie",
      symbol: "opticaldiscdrive.fill",
      accent: Color(red: 0.16, green: 0.68, blue: 0.88),
      supportsQr: false,
      placeholder: "粘贴 115 网盘 Cookie（包含 UID=...; CID=...; SEID=...）"
    ),
    MarcoCloudDriveCardMeta(
      id: "thunder",
      name: "迅雷云盘",
      subtitle: "迅雷云盘 Cookie / Token",
      symbol: "bolt.circle.fill",
      accent: Color(red: 0.20, green: 0.62, blue: 0.98),
      supportsQr: false,
      placeholder: "粘贴迅雷云盘 Cookie 或 Authorization Token"
    ),
    MarcoCloudDriveCardMeta(
      id: "tianyi",
      name: "天翼云盘",
      subtitle: "天翼 189 Cookie / 会话",
      symbol: "antenna.radiowaves.left.and.right",
      accent: Color(red: 0.92, green: 0.36, blue: 0.34),
      supportsQr: false,
      placeholder: "粘贴天翼云盘 COOKIE_LOGIN_USER 或完整 Cookie"
    ),
    MarcoCloudDriveCardMeta(
      id: "guangya",
      name: "光鸭网盘",
      subtitle: "光鸭 / 夸父系 Cookie / Token",
      symbol: "sun.max.fill",
      accent: Color(red: 0.98, green: 0.72, blue: 0.22),
      supportsQr: false,
      placeholder: "粘贴光鸭网盘 Cookie 或授权 Token"
    ),
    MarcoCloudDriveCardMeta(
      id: "yidong",
      name: "移动云盘",
      subtitle: "和彩云 / 139 Authorization",
      symbol: "globe.asia.australia.fill",
      accent: Color(red: 0.14, green: 0.74, blue: 0.56),
      supportsQr: false,
      placeholder: "粘贴中国移动云盘 Authorization Token 或 Cookie"
    ),
    MarcoCloudDriveCardMeta(
      id: "pikpak",
      name: "PikPak",
      subtitle: "Refresh Token / Cookie",
      symbol: "shippingbox.circle.fill",
      accent: Color(red: 0.34, green: 0.52, blue: 0.98),
      supportsQr: false,
      placeholder: "粘贴 PikPak Refresh Token 或 Cookie"
    ),
  ]

  static func meta(for id: String) -> MarcoCloudDriveCardMeta {
    all.first(where: { $0.id == id }) ?? all[0]
  }
}

@MainActor
struct MarcoNetdiskLibraryView: View {
  @ObservedObject var store: MarcoAppStore
  @Environment(\.colorScheme) private var colorScheme

  private var quarkLoggedIn: Bool {
    store.netdiskStatus.first(where: { $0.drive == "quark" })?.loggedIn == true
  }

  private var loggedInCount: Int {
    store.netdiskStatus.filter(\.loggedIn).count
  }

  private func statusForDrive(_ drive: String, fallbackName: String) -> MarcoNetdiskDriveStatus {
    store.netdiskStatus.first(where: { $0.drive == drive })
      ?? MarcoNetdiskDriveStatus(drive: drive, name: fallbackName, loggedIn: false, hint: "")
  }

  var body: some View {
    ScrollView(.vertical, showsIndicators: false) {
      VStack(alignment: .leading, spacing: 22) {
        driveStatusDeck
        quarkOwnedBrowserSection
      }
      .padding(.bottom, 48)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .task {
      if quarkLoggedIn && store.quarkFiles.isEmpty && !store.isLoadingQuarkFiles {
        await store.loadQuarkOwnedFolder(folderId: "0")
      }
    }
  }

  private var driveStatusDeck: some View {
    VStack(alignment: .leading, spacing: 16) {
      HStack(alignment: .center, spacing: 12) {
        VStack(alignment: .leading, spacing: 4) {
          HStack(spacing: 8) {
            Text("4K 网盘中心")
              .font(.system(size: 22, weight: .bold))
            Text("\(loggedInCount) / \(MarcoCloudDriveCardMeta.all.count) 已配置")
              .font(.system(size: 11.5, weight: .semibold, design: .rounded))
              .foregroundStyle(loggedInCount > 0 ? Color.green : Color.secondary)
              .padding(.horizontal, 10)
              .padding(.vertical, 3.5)
              .background(
                (loggedInCount > 0 ? Color.green : Color.primary).opacity(0.12),
                in: Capsule()
              )
          }
          Text("点击任意网盘卡片进入独立配置；配置完成后可一键同步 Cookie 到所有片源与多仓子仓的配置中心")
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
        }

        Spacer()

        Button {
          Task { _ = await store.syncNetdiskToAllSources() }
        } label: {
          HStack(spacing: 7) {
            if store.isSyncingNetdisk {
              ProgressView()
                .controlSize(.mini)
                .scaleEffect(0.75)
            } else {
              Image(systemName: "arrow.triangle.2.circlepath.icloud.fill")
                .font(.system(size: 13, weight: .bold))
            }
            Text(store.isSyncingNetdisk ? "同步中…" : "一键同步 Cookie 到全部片源")
              .font(.system(size: 12.5, weight: .bold))
          }
          .foregroundStyle(.white)
          .padding(.horizontal, 16)
          .frame(height: 36)
          .background(
            LinearGradient(
              colors: [Color(red: 0.16, green: 0.54, blue: 0.98), Color(red: 0.36, green: 0.38, blue: 0.96)],
              startPoint: .leading,
              endPoint: .trailing
            ),
            in: Capsule()
          )
          .shadow(color: Color.blue.opacity(0.28), radius: 10, y: 4)
        }
        .buttonStyle(.plain)
        .disabled(store.isSyncingNetdisk)

        Button {
          store.openNetdiskCenter()
        } label: {
          HStack(spacing: 6) {
            Image(systemName: "slider.horizontal.3")
              .font(.system(size: 12, weight: .semibold))
            Text("优先级与管理")
              .font(.system(size: 12.5, weight: .semibold))
          }
          .foregroundStyle(.primary)
          .padding(.horizontal, 15)
          .frame(height: 36)
          .background(Color.primary.opacity(0.08), in: Capsule())
          .overlay(Capsule().strokeBorder(Color.white.opacity(0.14), lineWidth: 0.8))
        }
        .buttonStyle(.plain)
      }

      if !store.lastNetdiskSyncMessage.isEmpty {
        HStack(spacing: 8) {
          Image(systemName: "checkmark.seal.fill")
            .foregroundStyle(Color.green)
          Text(store.lastNetdiskSyncMessage)
            .font(.system(size: 12, weight: .medium))
            .foregroundStyle(.primary)
          Spacer()
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(Color.green.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
          RoundedRectangle(cornerRadius: 12, style: .continuous)
            .strokeBorder(Color.green.opacity(0.32), lineWidth: 0.8)
        )
      }

      LazyVGrid(
        columns: [GridItem(.adaptive(minimum: 208, maximum: 268), spacing: 14)],
        spacing: 14
      ) {
        ForEach(MarcoCloudDriveCardMeta.all) { item in
          let st = statusForDrive(item.id, fallbackName: item.name)
          MarcoCloudDriveTileCard(meta: item, status: st) {
            store.openNetdiskCenter(drive: item.id)
          }
        }
      }
    }
    .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
    .padding(.top, 10)
  }

  @ViewBuilder
  private var quarkOwnedBrowserSection: some View {
    VStack(alignment: .leading, spacing: 12) {
      HStack {
        Text("夸克个人云盘片库")
          .font(.system(size: 18, weight: .bold))
        Spacer()
        if quarkLoggedIn {
          Button {
            let currentId = store.quarkFolderStack.last?.id ?? "0"
            Task { await store.loadQuarkOwnedFolder(folderId: currentId) }
          } label: {
            HStack(spacing: 5) {
              Image(systemName: "arrow.clockwise")
                .font(.system(size: 11, weight: .semibold))
              Text("刷新目录")
                .font(.system(size: 12, weight: .medium))
            }
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(Color.primary.opacity(0.08), in: Capsule())
          }
          .buttonStyle(.plain)
          .disabled(store.isLoadingQuarkFiles)
        }
      }
      .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)

      if !quarkLoggedIn {
        HStack {
          Spacer()
          MarcoEmptyStateCard(
            symbol: "externaldrive.badge.icloud",
            title: "登录夸克网盘以浏览个人片库",
            message: "点击上方「夸克网盘」卡片完成扫码或 Cookie 授权后，即可直连个人目录享受 4K 原画秒播。",
            actionTitle: "配置夸克网盘"
          ) {
            store.openNetdiskCenter(drive: "quark")
          }
          Spacer()
        }
        .padding(.vertical, 16)
      } else {
        ScrollView(.horizontal, showsIndicators: false) {
          HStack(spacing: 4) {
            ForEach(Array(store.quarkFolderStack.enumerated()), id: \.offset) { idx, entry in
              if idx > 0 {
                Image(systemName: "chevron.right")
                  .font(.caption2)
                  .foregroundStyle(.tertiary)
              }
              Button {
                if idx < store.quarkFolderStack.count {
                  store.quarkFolderStack = Array(store.quarkFolderStack.prefix(idx + 1))
                }
                Task { await store.loadQuarkOwnedFolder(folderId: entry.id) }
              } label: {
                Text(entry.name)
                  .font(.system(size: 12.5, weight: idx == store.quarkFolderStack.count - 1 ? .semibold : .regular))
                  .foregroundStyle(idx == store.quarkFolderStack.count - 1 ? Color.primary : Color.secondary)
                  .padding(.horizontal, 10)
                  .padding(.vertical, 5)
                  .background(
                    Capsule()
                      .fill(idx == store.quarkFolderStack.count - 1 ? Color.primary.opacity(0.10) : Color.clear)
                  )
              }
              .buttonStyle(.plain)
            }
          }
        }
        .scrollClipDisabled()
        .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)

        if let err = store.quarkError, !err.isEmpty {
          HStack {
            Spacer()
            MarcoEmptyStateCard(
              symbol: "exclamationmark.triangle",
              title: "读取夸克网盘目录失败",
              message: err,
              actionTitle: "重试"
            ) {
              let currentId = store.quarkFolderStack.last?.id ?? "0"
              Task { await store.loadQuarkOwnedFolder(folderId: currentId) }
            }
            Spacer()
          }
          .padding(.vertical, 16)
        } else if store.isLoadingQuarkFiles && store.quarkFiles.isEmpty {
          HStack {
            Spacer()
            ProgressView("正在加载夸克云盘目录…")
              .padding(.vertical, 32)
            Spacer()
          }
        } else if store.quarkFiles.isEmpty {
          HStack {
            Spacer()
            MarcoEmptyStateCard(
              symbol: "folder",
              title: "当前文件夹为空",
              message: "此目录下暂无文件或视频。"
            )
            Spacer()
          }
          .padding(.vertical, 16)
        } else {
          LazyVStack(spacing: 8) {
            ForEach(store.quarkFiles) { item in
              MarcoQuarkFileRow(item: item) {
                if item.isFolder {
                  Task { await store.loadQuarkOwnedFolder(folderId: item.id, folderName: item.name) }
                } else if item.isVideo {
                  store.playQuarkOwnedFile(item)
                }
              }
            }
          }
          .padding(.horizontal, MarcoCinemaMetrics.horizontalGutter)
        }
      }
    }
  }
}

@MainActor
struct MarcoCloudDriveTileCard: View {
  let meta: MarcoCloudDriveCardMeta
  let status: MarcoNetdiskDriveStatus
  let onTap: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false

  var body: some View {
    Button(action: onTap) {
      VStack(alignment: .leading, spacing: 12) {
        HStack(alignment: .top) {
          ZStack {
            RoundedRectangle(cornerRadius: 11, style: .continuous)
              .fill(meta.accent.opacity(0.18))
              .frame(width: 40, height: 40)
            Image(systemName: meta.symbol)
              .font(.system(size: 17, weight: .semibold))
              .foregroundStyle(meta.accent)
          }

          Spacer()

          HStack(spacing: 5) {
            Circle()
              .fill(status.loggedIn ? Color.green : Color.secondary.opacity(0.45))
              .frame(width: 7, height: 7)
            Text(status.loggedIn ? "已授权" : "未配置")
              .font(.system(size: 10.5, weight: .semibold))
              .foregroundStyle(status.loggedIn ? Color.green : Color.secondary)
          }
          .padding(.horizontal, 8)
          .padding(.vertical, 3.5)
          .background(
            (status.loggedIn ? Color.green : Color.primary).opacity(status.loggedIn ? 0.14 : 0.06),
            in: Capsule()
          )
        }

        VStack(alignment: .leading, spacing: 3) {
          Text(meta.name)
            .font(.system(size: 15, weight: .bold))
            .foregroundStyle(.primary)
          Text(meta.subtitle)
            .font(.system(size: 11.5))
            .foregroundStyle(.secondary)
            .lineLimit(1)
        }

        HStack {
          Text(status.loggedIn ? "点击管理凭据与同步" : "进入配置 Cookie / 登录")
            .font(.system(size: 11, weight: .medium))
            .foregroundStyle(status.loggedIn ? meta.accent : Color.secondary)
          Spacer()
          Image(systemName: "chevron.right")
            .font(.system(size: 10.5, weight: .bold))
            .foregroundStyle(.tertiary)
        }
      }
      .padding(14)
      .background {
        ZStack {
          RoundedRectangle(cornerRadius: 16, style: .continuous)
            .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered))
          if status.loggedIn {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
              .fill(meta.accent.opacity(isHovered ? 0.12 : 0.06))
          }
        }
      }
      .overlay(
        RoundedRectangle(cornerRadius: 16, style: .continuous)
          .strokeBorder(
            status.loggedIn
              ? meta.accent.opacity(isHovered ? 0.68 : 0.36)
              : marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered),
            lineWidth: isHovered ? 1.15 : 0.85
          )
      )
      .marcoSpatialHoverCard(
        cornerRadius: 16,
        maxTilt: 4.5,
        liftScale: 1.028,
        liftY: -4,
        glowColor: status.loggedIn ? meta.accent : nil
      ) { hovering in
        withAnimation(.spring(response: 0.22, dampingFraction: 0.80)) {
          isHovered = hovering
        }
      }
    }
    .buttonStyle(.plain)
  }
}

@MainActor
private struct MarcoQuarkFileRow: View {
  let item: MarcoQuarkFileItem
  let onActivate: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @State private var isHovered = false

  var body: some View {
    HStack(spacing: 14) {
      ZStack {
        RoundedRectangle(cornerRadius: 9, style: .continuous)
          .fill(item.isFolder ? Color.blue.opacity(0.16) : Color.cyan.opacity(0.14))
          .frame(width: 36, height: 36)
        Image(systemName: item.isFolder ? "folder.fill" : (item.isVideo ? "film.fill" : "doc"))
          .font(.system(size: 15, weight: .semibold))
          .foregroundStyle(item.isFolder ? Color.blue : (item.isVideo ? Color.cyan : Color.secondary))
      }

      VStack(alignment: .leading, spacing: 3) {
        Text(item.name)
          .font(.system(size: 13.5, weight: .medium))
          .foregroundStyle(.primary)
          .lineLimit(1)

        HStack(spacing: 10) {
          if !item.isFolder && item.sizeBytes > 0 {
            Text(MarcoFormatters.byteSize(item.sizeBytes))
          }
          let timeStr = MarcoDateFormatterHelper.formatTimestamp(item.updatedAt)
          if !timeStr.isEmpty {
            Text(timeStr)
          }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
      }

      Spacer(minLength: 8)

      if item.isFolder {
        Image(systemName: "chevron.right")
          .font(.caption.weight(.semibold))
          .foregroundStyle(.tertiary)
      } else if item.isVideo {
        Button(action: onActivate) {
          HStack(spacing: 5) {
            Image(systemName: "play.fill")
              .font(.system(size: 10, weight: .bold))
            Text("原画播放")
              .font(.system(size: 12, weight: .semibold))
          }
          .foregroundStyle(.black)
          .padding(.horizontal, 14)
          .frame(height: 28)
          .background(Color.white, in: Capsule())
        }
        .buttonStyle(.plain)
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 11)
    .background(
      RoundedRectangle(cornerRadius: 14, style: .continuous)
        .fill(marcoDetailGlassFill(isDark: colorScheme == .dark, hovered: isHovered))
    )
    .overlay(
      RoundedRectangle(cornerRadius: 14, style: .continuous)
        .strokeBorder(
          marcoDetailGlassBorder(isDark: colorScheme == .dark, hovered: isHovered),
          lineWidth: isHovered ? 1.0 : 0.8
        )
    )
    .offset(y: isHovered ? -1.5 : 0)
    .contentShape(Rectangle())
    .onHover { hovering in
      withAnimation(.spring(response: 0.22, dampingFraction: 0.80)) {
        isHovered = hovering
      }
    }
    .onTapGesture {
      onActivate()
    }
  }
}
