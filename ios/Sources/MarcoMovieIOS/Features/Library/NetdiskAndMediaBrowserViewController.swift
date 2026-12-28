// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Personal Netdisk & External Media Library Browser
// Features: File-Type Categorization & Grouping, Multi-Mode Sorting, Compact Folder/File Mini-Cards,
// Cinema 16:9 Video Cards with Format/Quality Badges, Compact Liquid Glass Nav Bar, Deduplicated Breadcrumbs.

import MarcoIOSCore
import UIKit

// MARK: - File Type Categorization & Sorting Models

public enum NetdiskFileCategory: String, CaseIterable, Sendable {
    case all
    case folder
    case video
    case subtitle
    case audio
    case other

    public var titleZh: String {
        switch self {
        case .all: return "全部"
        case .folder: return "文件夹"
        case .video: return "视频"
        case .subtitle: return "字幕"
        case .audio: return "音频"
        case .other: return "其他"
        }
    }

    public var sectionHeaderZh: String {
        switch self {
        case .all: return "全部文件"
        case .folder: return "文件夹"
        case .video: return "视频文件"
        case .subtitle: return "外挂字幕"
        case .audio: return "音频文件"
        case .other: return "其他文件"
        }
    }

    public var symbolName: String {
        switch self {
        case .all: return "square.grid.2x2"
        case .folder: return "folder.fill"
        case .video: return "film.fill"
        case .subtitle: return "captions.bubble.fill"
        case .audio: return "music.note"
        case .other: return "doc.fill"
        }
    }

    public var accentColor: UIColor {
        switch self {
        case .all: return MarcoColors.accentTint
        case .folder: return UIColor(red: 0.14, green: 0.52, blue: 0.96, alpha: 1.0)
        case .video: return UIColor(red: 0.52, green: 0.36, blue: 0.94, alpha: 1.0)
        case .subtitle: return UIColor(red: 0.10, green: 0.66, blue: 0.58, alpha: 1.0)
        case .audio: return UIColor(red: 0.90, green: 0.38, blue: 0.52, alpha: 1.0)
        case .other: return UIColor(red: 0.46, green: 0.52, blue: 0.60, alpha: 1.0)
        }
    }

    private static let subtitleExtensions: Set<String> = [
        "srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "lrc", "smi",
    ]

    private static let audioExtensions: Set<String> = [
        "mp3", "flac", "aac", "wav", "m4a", "ogg", "ape", "alac", "opus", "wma", "dsf", "dff", "ac3", "dts",
    ]

    public static func classify(isDir: Bool, fileName: String) -> NetdiskFileCategory {
        if isDir { return .folder }
        if ExternalMediaLibraryDispatcher.isVideoFileName(fileName) {
            return .video
        }
        if ExternalMediaLibraryDispatcher.isSubtitleFileName(fileName) {
            return .subtitle
        }
        let ext = ((fileName as NSString).pathExtension).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if subtitleExtensions.contains(ext) {
            return .subtitle
        }
        if audioExtensions.contains(ext) {
            return .audio
        }
        return .other
    }
}

public enum NetdiskSortMode: String, CaseIterable, Sendable {
    case groupedByType
    case nameAsc
    case sizeDesc
    case formatAsc

    public var titleZh: String {
        switch self {
        case .groupedByType: return "按类型分组"
        case .nameAsc: return "按名称 A→Z"
        case .sizeDesc: return "按文件大小"
        case .formatAsc: return "按格式后缀"
        }
    }

    public var shortTitleZh: String {
        switch self {
        case .groupedByType: return "按类型"
        case .nameAsc: return "按名称"
        case .sizeDesc: return "按大小"
        case .formatAsc: return "按格式"
        }
    }
}

public enum NetdiskFileBadgeExtractor {
    public static func extractBadges(fileName: String, isDir: Bool) -> (formatBadge: String?, qualityBadge: String?) {
        guard !isDir else { return (nil, nil) }
        let rawExt = (fileName as NSString).pathExtension.trimmingCharacters(in: .whitespacesAndNewlines)
        let formatBadge = rawExt.isEmpty ? nil : rawExt.uppercased()

        let upper = fileName.uppercased()
        let quality: String?
        if upper.contains("2160P") || upper.contains("4K") || upper.contains("UHD") {
            if upper.contains("DV") || upper.contains("DOLBY") || fileName.contains("杜比") {
                quality = "4K DV"
            } else if upper.contains("HDR") {
                quality = "4K HDR"
            } else {
                quality = "4K"
            }
        } else if upper.contains("1080P") || upper.contains("FHD") {
            quality = "1080P"
        } else if upper.contains("HDR") {
            quality = "HDR"
        } else {
            quality = nil
        }
        return (formatBadge, quality)
    }
}

// MARK: - Section Header Reusable View

private final class NetdiskBrowserSectionHeaderView: UICollectionReusableView {
    static let reuseIdentifier = "NetdiskBrowserSectionHeaderView"

    private let iconView = UIImageView()
    private let titleLabel = UILabel()
    private let countBadge = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        addSubview(iconView)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 14, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        addSubview(titleLabel)

        countBadge.translatesAutoresizingMaskIntoConstraints = false
        countBadge.font = MarcoTypography.monospacedDigits(size: 11.5, weight: .semibold, textStyle: .caption2)
        countBadge.textColor = MarcoColors.secondaryText
        countBadge.backgroundColor = MarcoColors.subtleFill
        countBadge.textAlignment = .center
        countBadge.applyContinuousCorners(8)
        countBadge.clipsToBounds = true
        addSubview(countBadge)

        NSLayoutConstraint.activate([
            iconView.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 2),
            iconView.centerYAnchor.constraint(equalTo: centerYAnchor, constant: 2),
            iconView.widthAnchor.constraint(equalToConstant: 15),
            iconView.heightAnchor.constraint(equalToConstant: 15),

            titleLabel.leadingAnchor.constraint(equalTo: iconView.trailingAnchor, constant: 6),
            titleLabel.centerYAnchor.constraint(equalTo: iconView.centerYAnchor),

            countBadge.leadingAnchor.constraint(equalTo: titleLabel.trailingAnchor, constant: 6),
            countBadge.centerYAnchor.constraint(equalTo: iconView.centerYAnchor),
            countBadge.heightAnchor.constraint(equalToConstant: 18),
            countBadge.widthAnchor.constraint(greaterThanOrEqualToConstant: 24),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(category: NetdiskFileCategory, count: Int, customTitle: String? = nil) {
        titleLabel.text = customTitle ?? category.sectionHeaderZh
        iconView.image = MarcoSymbols.image(
            category.symbolName,
            pointSize: 13,
            weight: .semibold,
            hierarchicalColor: category.accentColor
        )
        countBadge.text = " \(count) "
    }
}

// MARK: - Compact Folder & Non-Video File Grid Mini-Card Cell

private final class NetdiskCompactItemGridCell: UICollectionViewCell, UIPointerInteractionDelegate {
    static let reuseIdentifier = "NetdiskCompactItemGridCell"

    private let card = UIView()
    private let iconBox = UIView()
    private let iconView = UIImageView()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private let formatPill = UILabel()
    private let chevronView = UIImageView()

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
        addInteraction(UIPointerInteraction(delegate: self))
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        card.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(14)
        card.applyHairlineBorder()
        contentView.addSubview(card)

        iconBox.translatesAutoresizingMaskIntoConstraints = false
        iconBox.applyContinuousCorners(10)
        card.addSubview(iconBox)

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconBox.addSubview(iconView)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 2
        titleLabel.lineBreakMode = .byTruncatingMiddle
        card.addSubview(titleLabel)

        subtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        subtitleLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .regular)
        subtitleLabel.textColor = MarcoColors.secondaryText
        subtitleLabel.numberOfLines = 1
        card.addSubview(subtitleLabel)

        formatPill.translatesAutoresizingMaskIntoConstraints = false
        formatPill.font = UIFont.systemFont(ofSize: 10, weight: .bold)
        formatPill.textAlignment = .center
        formatPill.applyContinuousCorners(5)
        formatPill.clipsToBounds = true
        card.addSubview(formatPill)

        chevronView.translatesAutoresizingMaskIntoConstraints = false
        chevronView.image = MarcoSymbols.image("chevron.right", pointSize: 11, weight: .semibold, hierarchicalColor: MarcoColors.tertiaryText)
        chevronView.contentMode = .scaleAspectFit
        card.addSubview(chevronView)

        NSLayoutConstraint.activate([
            card.topAnchor.constraint(equalTo: contentView.topAnchor),
            card.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            card.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            card.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),

            iconBox.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 10),
            iconBox.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            iconBox.widthAnchor.constraint(equalToConstant: 42),
            iconBox.heightAnchor.constraint(equalToConstant: 42),

            iconView.centerXAnchor.constraint(equalTo: iconBox.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: iconBox.centerYAnchor),

            chevronView.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -10),
            chevronView.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            chevronView.widthAnchor.constraint(equalToConstant: 10),
            chevronView.heightAnchor.constraint(equalToConstant: 12),

            titleLabel.topAnchor.constraint(equalTo: card.topAnchor, constant: 10),
            titleLabel.leadingAnchor.constraint(equalTo: iconBox.trailingAnchor, constant: 10),
            titleLabel.trailingAnchor.constraint(lessThanOrEqualTo: chevronView.leadingAnchor, constant: -6),

            subtitleLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 3),
            subtitleLabel.leadingAnchor.constraint(equalTo: titleLabel.leadingAnchor),
            subtitleLabel.bottomAnchor.constraint(lessThanOrEqualTo: card.bottomAnchor, constant: -8),

            formatPill.centerYAnchor.constraint(equalTo: subtitleLabel.centerYAnchor),
            formatPill.leadingAnchor.constraint(equalTo: subtitleLabel.trailingAnchor, constant: 5),
            formatPill.trailingAnchor.constraint(lessThanOrEqualTo: chevronView.leadingAnchor, constant: -4),
            formatPill.heightAnchor.constraint(equalToConstant: 15),
        ])
    }

    func configure(
        title: String,
        subtitle: String,
        category: NetdiskFileCategory,
        formatBadge: String?
    ) {
        titleLabel.text = title
        subtitleLabel.text = subtitle
        let accent = category.accentColor
        iconBox.backgroundColor = accent.withAlphaComponent(0.14)
        iconView.image = MarcoSymbols.image(
            category.symbolName,
            pointSize: 19,
            weight: .semibold,
            hierarchicalColor: accent
        )
        chevronView.isHidden = (category != .folder)
        if let badge = formatBadge, !badge.isEmpty, category != .folder {
            formatPill.text = " \(badge) "
            formatPill.textColor = accent
            formatPill.backgroundColor = accent.withAlphaComponent(0.13)
            formatPill.isHidden = false
        } else {
            formatPill.text = nil
            formatPill.isHidden = true
        }
    }

    func pointerInteraction(_ interaction: UIPointerInteraction, styleFor region: UIPointerRegion) -> UIPointerStyle? {
        UIPointerStyle(effect: .lift(UITargetedPreview(view: card)))
    }
}

// MARK: - List & Cinema Video Grid Browser Cells

private final class MediaBrowserListCell: UICollectionViewCell {
    static let reuseIdentifier = "MediaBrowserListCell"

    private let card = UIView()
    private let thumbContainer = UIView()
    private let thumbImageView = UIImageView()
    private let iconView = UIImageView()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private let formatTagLabel = UILabel()
    private let chevronView = UIImageView()
    private var imageToken: PosterImageLoadToken?

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        card.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(12)
        card.applyHairlineBorder()
        contentView.addSubview(card)

        thumbContainer.translatesAutoresizingMaskIntoConstraints = false
        thumbContainer.backgroundColor = MarcoColors.subtleFill
        thumbContainer.applyContinuousCorners(9)
        thumbContainer.clipsToBounds = true
        card.addSubview(thumbContainer)

        thumbImageView.translatesAutoresizingMaskIntoConstraints = false
        thumbImageView.contentMode = .scaleAspectFill
        thumbImageView.clipsToBounds = true
        thumbContainer.addSubview(thumbImageView)

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        thumbContainer.addSubview(iconView)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = MarcoTypography.cardTitle
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 1
        titleLabel.lineBreakMode = .byTruncatingMiddle
        card.addSubview(titleLabel)

        subtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        subtitleLabel.font = MarcoTypography.caption
        subtitleLabel.textColor = MarcoColors.secondaryText
        subtitleLabel.numberOfLines = 1
        card.addSubview(subtitleLabel)

        formatTagLabel.translatesAutoresizingMaskIntoConstraints = false
        formatTagLabel.font = UIFont.systemFont(ofSize: 10.5, weight: .bold)
        formatTagLabel.textAlignment = .center
        formatTagLabel.applyContinuousCorners(6)
        formatTagLabel.clipsToBounds = true
        card.addSubview(formatTagLabel)

        chevronView.translatesAutoresizingMaskIntoConstraints = false
        chevronView.image = MarcoSymbols.image("chevron.right", pointSize: 12, weight: .semibold, hierarchicalColor: MarcoColors.tertiaryText)
        chevronView.contentMode = .scaleAspectFit
        card.addSubview(chevronView)

        NSLayoutConstraint.activate([
            card.topAnchor.constraint(equalTo: contentView.topAnchor),
            card.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            card.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            card.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),

            thumbContainer.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 12),
            thumbContainer.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            thumbContainer.widthAnchor.constraint(equalToConstant: 44),
            thumbContainer.heightAnchor.constraint(equalToConstant: 44),

            thumbImageView.topAnchor.constraint(equalTo: thumbContainer.topAnchor),
            thumbImageView.leadingAnchor.constraint(equalTo: thumbContainer.leadingAnchor),
            thumbImageView.trailingAnchor.constraint(equalTo: thumbContainer.trailingAnchor),
            thumbImageView.bottomAnchor.constraint(equalTo: thumbContainer.bottomAnchor),

            iconView.centerXAnchor.constraint(equalTo: thumbContainer.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: thumbContainer.centerYAnchor),

            chevronView.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -12),
            chevronView.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            chevronView.widthAnchor.constraint(equalToConstant: 12),
            chevronView.heightAnchor.constraint(equalToConstant: 12),

            formatTagLabel.trailingAnchor.constraint(equalTo: chevronView.leadingAnchor, constant: -8),
            formatTagLabel.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            formatTagLabel.heightAnchor.constraint(equalToConstant: 19),

            titleLabel.topAnchor.constraint(equalTo: card.topAnchor, constant: 11),
            titleLabel.leadingAnchor.constraint(equalTo: thumbContainer.trailingAnchor, constant: 12),
            titleLabel.trailingAnchor.constraint(lessThanOrEqualTo: formatTagLabel.leadingAnchor, constant: -8),

            subtitleLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 3),
            subtitleLabel.leadingAnchor.constraint(equalTo: titleLabel.leadingAnchor),
            subtitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: formatTagLabel.leadingAnchor, constant: -8),
        ])
    }

    override func prepareForReuse() {
        super.prepareForReuse()
        imageToken?.cancel()
        imageToken = nil
        thumbImageView.image = nil
        iconView.isHidden = false
    }

    func configure(
        title: String,
        subtitle: String,
        symbol: String,
        category: NetdiskFileCategory,
        formatBadge: String? = nil,
        thumbUrl: String?,
        isPrivate: Bool = false
    ) {
        titleLabel.text = title
        subtitleLabel.text = subtitle
        let isFolder = (category == .folder)
        chevronView.isHidden = !isFolder
        let accent = category.accentColor
        thumbContainer.backgroundColor = accent.withAlphaComponent(0.13)
        iconView.image = MarcoSymbols.image(
            symbol,
            pointSize: 18,
            weight: .semibold,
            hierarchicalColor: accent
        )

        if let badge = formatBadge, !badge.isEmpty, !isFolder {
            formatTagLabel.text = "  \(badge)  "
            formatTagLabel.textColor = accent
            formatTagLabel.backgroundColor = accent.withAlphaComponent(0.13)
            formatTagLabel.isHidden = false
        } else {
            formatTagLabel.text = nil
            formatTagLabel.isHidden = true
        }

        imageToken?.cancel()
        imageToken = nil
        thumbImageView.image = nil
        iconView.isHidden = false

        if let url = thumbUrl?.trimmingCharacters(in: .whitespacesAndNewlines), !url.isEmpty {
            imageToken = PosterImageLoader.shared.loadImage(urlString: url, isPrivate: isPrivate) { [weak self] img in
                guard let self = self, let img = img else { return }
                self.thumbImageView.image = img
                self.iconView.isHidden = true
            }
        }
    }
}

private final class MediaBrowserGridCell: UICollectionViewCell, UIPointerInteractionDelegate {
    static let reuseIdentifier = "MediaBrowserGridCell"

    private let card = UIView()
    private let mediaArea = UIView()
    private let thumbImageView = UIImageView()
    private let iconView = UIImageView()
    private let playBadgeContainer = UIView()
    private let playBadgeIcon = UIImageView()
    private let formatPill = UILabel()
    private let qualityPill = UILabel()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private var imageToken: PosterImageLoadToken?

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
        addInteraction(UIPointerInteraction(delegate: self))
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        card.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(14)
        card.applyHairlineBorder()
        card.clipsToBounds = true
        contentView.addSubview(card)

        mediaArea.translatesAutoresizingMaskIntoConstraints = false
        mediaArea.backgroundColor = MarcoColors.subtleFill
        mediaArea.clipsToBounds = true
        card.addSubview(mediaArea)

        thumbImageView.translatesAutoresizingMaskIntoConstraints = false
        thumbImageView.contentMode = .scaleAspectFill
        thumbImageView.clipsToBounds = true
        mediaArea.addSubview(thumbImageView)

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        mediaArea.addSubview(iconView)

        playBadgeContainer.translatesAutoresizingMaskIntoConstraints = false
        playBadgeContainer.backgroundColor = UIColor.black.withAlphaComponent(0.46)
        playBadgeContainer.applyContinuousCorners(15)
        playBadgeContainer.isHidden = true
        mediaArea.addSubview(playBadgeContainer)

        playBadgeIcon.translatesAutoresizingMaskIntoConstraints = false
        playBadgeIcon.image = MarcoSymbols.image("play.fill", pointSize: 11, weight: .bold, hierarchicalColor: .white)
        playBadgeIcon.contentMode = .scaleAspectFit
        playBadgeContainer.addSubview(playBadgeIcon)

        formatPill.translatesAutoresizingMaskIntoConstraints = false
        formatPill.font = UIFont.systemFont(ofSize: 10, weight: .bold)
        formatPill.textColor = .white
        formatPill.backgroundColor = UIColor.black.withAlphaComponent(0.58)
        formatPill.applyContinuousCorners(6)
        formatPill.clipsToBounds = true
        mediaArea.addSubview(formatPill)

        qualityPill.translatesAutoresizingMaskIntoConstraints = false
        qualityPill.font = UIFont.systemFont(ofSize: 10, weight: .bold)
        qualityPill.textColor = .white
        qualityPill.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.88)
        qualityPill.applyContinuousCorners(6)
        qualityPill.clipsToBounds = true
        mediaArea.addSubview(qualityPill)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 2
        titleLabel.lineBreakMode = .byTruncatingMiddle
        card.addSubview(titleLabel)

        subtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        subtitleLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .regular)
        subtitleLabel.textColor = MarcoColors.secondaryText
        subtitleLabel.numberOfLines = 1
        card.addSubview(subtitleLabel)

        NSLayoutConstraint.activate([
            card.topAnchor.constraint(equalTo: contentView.topAnchor),
            card.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            card.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            card.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),

            mediaArea.topAnchor.constraint(equalTo: card.topAnchor),
            mediaArea.leadingAnchor.constraint(equalTo: card.leadingAnchor),
            mediaArea.trailingAnchor.constraint(equalTo: card.trailingAnchor),
            mediaArea.heightAnchor.constraint(equalTo: mediaArea.widthAnchor, multiplier: 0.58),

            thumbImageView.topAnchor.constraint(equalTo: mediaArea.topAnchor),
            thumbImageView.leadingAnchor.constraint(equalTo: mediaArea.leadingAnchor),
            thumbImageView.trailingAnchor.constraint(equalTo: mediaArea.trailingAnchor),
            thumbImageView.bottomAnchor.constraint(equalTo: mediaArea.bottomAnchor),

            iconView.centerXAnchor.constraint(equalTo: mediaArea.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: mediaArea.centerYAnchor),

            playBadgeContainer.trailingAnchor.constraint(equalTo: mediaArea.trailingAnchor, constant: -8),
            playBadgeContainer.bottomAnchor.constraint(equalTo: mediaArea.bottomAnchor, constant: -8),
            playBadgeContainer.widthAnchor.constraint(equalToConstant: 30),
            playBadgeContainer.heightAnchor.constraint(equalToConstant: 30),

            playBadgeIcon.centerXAnchor.constraint(equalTo: playBadgeContainer.centerXAnchor, constant: 1),
            playBadgeIcon.centerYAnchor.constraint(equalTo: playBadgeContainer.centerYAnchor),

            formatPill.topAnchor.constraint(equalTo: mediaArea.topAnchor, constant: 7),
            formatPill.leadingAnchor.constraint(equalTo: mediaArea.leadingAnchor, constant: 7),
            formatPill.heightAnchor.constraint(equalToConstant: 18),

            qualityPill.topAnchor.constraint(equalTo: mediaArea.topAnchor, constant: 7),
            qualityPill.trailingAnchor.constraint(equalTo: mediaArea.trailingAnchor, constant: -7),
            qualityPill.heightAnchor.constraint(equalToConstant: 18),

            titleLabel.topAnchor.constraint(equalTo: mediaArea.bottomAnchor, constant: 8),
            titleLabel.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 10),
            titleLabel.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -10),

            subtitleLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 3),
            subtitleLabel.leadingAnchor.constraint(equalTo: titleLabel.leadingAnchor),
            subtitleLabel.trailingAnchor.constraint(equalTo: titleLabel.trailingAnchor),
            subtitleLabel.bottomAnchor.constraint(lessThanOrEqualTo: card.bottomAnchor, constant: -8),
        ])
    }

    override func prepareForReuse() {
        super.prepareForReuse()
        imageToken?.cancel()
        imageToken = nil
        thumbImageView.image = nil
        iconView.isHidden = false
        playBadgeContainer.isHidden = true
    }

    func configure(
        title: String,
        subtitle: String,
        symbol: String,
        category: NetdiskFileCategory,
        formatBadge: String? = nil,
        qualityBadge: String? = nil,
        thumbUrl: String?,
        isPrivate: Bool = false
    ) {
        titleLabel.text = title
        subtitleLabel.text = subtitle
        let accent = category.accentColor
        mediaArea.backgroundColor = accent.withAlphaComponent(0.11)
        iconView.image = MarcoSymbols.image(
            symbol,
            pointSize: 26,
            weight: .medium,
            hierarchicalColor: accent
        )

        if let fmt = formatBadge, !fmt.isEmpty {
            formatPill.text = "  \(fmt)  "
            formatPill.isHidden = false
        } else {
            formatPill.text = nil
            formatPill.isHidden = true
        }

        if let qual = qualityBadge, !qual.isEmpty {
            qualityPill.text = "  \(qual)  "
            qualityPill.isHidden = false
        } else {
            qualityPill.text = nil
            qualityPill.isHidden = true
        }

        imageToken?.cancel()
        imageToken = nil
        thumbImageView.image = nil
        iconView.isHidden = false
        playBadgeContainer.isHidden = (category != .video)

        if let url = thumbUrl?.trimmingCharacters(in: .whitespacesAndNewlines), !url.isEmpty {
            imageToken = PosterImageLoader.shared.loadImage(urlString: url, isPrivate: isPrivate) { [weak self] img in
                guard let self = self, let img = img else { return }
                self.thumbImageView.image = img
                self.iconView.isHidden = true
            }
        }
    }

    func pointerInteraction(_ interaction: UIPointerInteraction, styleFor region: UIPointerRegion) -> UIPointerStyle? {
        UIPointerStyle(effect: .lift(UITargetedPreview(view: card)))
    }
}

// MARK: - Upgraded Netdisk & Media Library Browser View Controller

public final class NetdiskAndMediaBrowserViewController: UIViewController,
    UICollectionViewDataSource,
    UICollectionViewDelegate,
    UISearchBarDelegate {

    public enum Mode {
        case personalNetdisk(provider: NetdiskProvider, folderId: String, driveId: String? = nil, title: String)
        case mediaLibrary(site: CmsSite, categoryId: String?, title: String)
    }

    private enum DisplayEntry {
        case cloudFile(PersonalCloudFile)
        case mediaCategory(CmsCategory)
        case mediaVideo(CmsVideo)

        var fileCategory: NetdiskFileCategory {
            switch self {
            case .cloudFile(let f):
                return NetdiskFileCategory.classify(isDir: f.isDir, fileName: f.name)
            case .mediaCategory:
                return .folder
            case .mediaVideo(let v):
                if v.isBrowsableFolderItem { return .folder }
                return NetdiskFileCategory.classify(isDir: false, fileName: v.title) == .other
                    ? .video
                    : NetdiskFileCategory.classify(isDir: false, fileName: v.title)
            }
        }

        var displayName: String {
            switch self {
            case .cloudFile(let f): return f.name
            case .mediaCategory(let c): return c.name
            case .mediaVideo(let v): return v.title
            }
        }

        var byteSize: Int64 {
            switch self {
            case .cloudFile(let f): return f.size
            case .mediaCategory, .mediaVideo: return 0
            }
        }

        var fileExtensionLower: String {
            ((displayName as NSString).pathExtension).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        }
    }

    private struct BrowserSection {
        let category: NetdiskFileCategory
        let title: String?
        let items: [DisplayEntry]
    }

    private static let gridLayoutDefaultsKey = "marco_ios_media_browser_grid_mode"
    private static let posterServerGridDefaultsKey = "marco_ios_media_server_grid_mode"
    private static let netdiskSortDefaultsKey = "marco_ios_netdisk_sort_mode"

    private let mode: Mode
    private let browserTitle: String
    private let fallbackVideo: CmsVideo?

    private var cloudFiles: [PersonalCloudFile] = []
    private var libraryCategories: [CmsCategory] = []
    private var serverViewChips: [CmsCategory] = []
    private var selectedServerCategoryId: String?
    private var libraryVideos: [CmsVideo] = []
    private var serverSearchVideos: [CmsVideo] = []
    private var isServerSearchActive: Bool = false
    private var filterQuery: String = ""
    private var isGridLayout: Bool = true
    private var selectedFileCategory: NetdiskFileCategory = .all
    private var sortMode: NetdiskSortMode = .groupedByType

    private var currentPage: Int = 1
    private var hasMore: Bool = false
    private var isLoadingMore: Bool = false
    private var nextMarker: String = ""
    private var activeDriveId: String = ""
    private var activePaginationCategoryId: String?
    private var loadTask: Task<Void, Never>?
    private var serverSearchTask: Task<Void, Never>?

    private let breadcrumbScroll = UIScrollView()
    private let breadcrumbStack = UIStackView()
    private var breadcrumbTopConstraint: NSLayoutConstraint?
    private var breadcrumbHeightConstraint: NSLayoutConstraint?

    private let searchBar = UISearchBar()

    private let controlBarContainer = UIView()
    private let categoryChipScroll = UIScrollView()
    private let categoryChipStack = UIStackView()
    private let sortButton = UIButton(type: .system)
    private var controlBarHeightConstraint: NSLayoutConstraint?
    private var chipTrailingToSortConstraint: NSLayoutConstraint?
    private var chipTrailingToSuperConstraint: NSLayoutConstraint?

    private var collectionView: UICollectionView!
    private let refreshControl = UIRefreshControl()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let loadMoreBar = UIButton(type: .system)
    private var loadMoreHeightConstraint: NSLayoutConstraint?

    private var mediaLibrarySite: CmsSite? {
        if case .mediaLibrary(let site, _, _) = mode {
            return site
        }
        return nil
    }

    private var isPersonalNetdiskMode: Bool {
        if case .personalNetdisk = mode { return true }
        return false
    }

    private var isDirectoryFileBrowser: Bool {
        isPersonalNetdiskMode || (!isPosterMediaServer && mediaLibrarySite != nil)
    }

    private var isPosterMediaServer: Bool {
        guard let site = mediaLibrarySite else { return false }
        return site.api.hasPrefix(ExternalMediaLibraryDispatcher.embyPrefix)
            || site.api.hasPrefix(ExternalMediaLibraryDispatcher.jellyfinPrefix)
            || site.api.hasPrefix(ExternalMediaLibraryDispatcher.plexPrefix)
    }

    private var isPlexMediaServer: Bool {
        guard let site = mediaLibrarySite else { return false }
        return site.api.hasPrefix(ExternalMediaLibraryDispatcher.plexPrefix)
    }

    public init(mode: Mode, fallbackVideo: CmsVideo? = nil) {
        self.mode = mode
        self.fallbackVideo = fallbackVideo
        switch mode {
        case .personalNetdisk(_, _, let driveId, let title):
            self.activeDriveId = driveId ?? ""
            self.browserTitle = title
        case .mediaLibrary(_, let categoryId, let title):
            let cleanCat = categoryId?.trimmingCharacters(in: .whitespacesAndNewlines)
            self.activePaginationCategoryId = (cleanCat?.isEmpty == false) ? cleanCat : nil
            self.selectedServerCategoryId = self.activePaginationCategoryId
            self.browserTitle = title
        }
        super.init(nibName: nil, bundle: nil)
        self.navigationItem.title = browserTitle
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        loadTask?.cancel()
        serverSearchTask?.cancel()
    }

    // MARK: - Lifecycle

    public override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        navigationItem.largeTitleDisplayMode = .never

        if isPosterMediaServer {
            if UserDefaults.standard.object(forKey: Self.posterServerGridDefaultsKey) == nil {
                isGridLayout = true
            } else {
                isGridLayout = UserDefaults.standard.bool(forKey: Self.posterServerGridDefaultsKey)
            }
        } else {
            if UserDefaults.standard.object(forKey: Self.gridLayoutDefaultsKey) == nil {
                isGridLayout = true
            } else {
                isGridLayout = UserDefaults.standard.bool(forKey: Self.gridLayoutDefaultsKey)
            }
        }

        if let rawSort = UserDefaults.standard.string(forKey: Self.netdiskSortDefaultsKey),
           let savedSort = NetdiskSortMode(rawValue: rawSort)
        {
            sortMode = savedSort
        }

        rebuildNavBarItems()
        setupBreadcrumbBar()
        setupSearchBar()
        setupCategoryAndSortBar()
        setupCollectionView()
        setupLoadMoreFooterBar()
        setupCenterLoadingSpinner()
        loadContents()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        navigationController?.setNavigationBarHidden(false, animated: animated)
        rebuildBreadcrumbs()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        guard isViewLoaded else { return }
        if previousTraitCollection?.horizontalSizeClass != traitCollection.horizontalSizeClass {
            collectionView?.collectionViewLayout.invalidateLayout()
        }
    }

    // MARK: - Nav Bar & Chrome (Compact Liquid Glass — Zero Empty Spinner Slot)

    private var isAListMediaLibrary: Bool {
        mediaLibrarySite?.api.hasPrefix(ExternalMediaLibraryDispatcher.alistPrefix) == true
    }

    private var supportsServerSearch: Bool {
        isPosterMediaServer || isAListMediaLibrary
    }

    private func rebuildNavBarItems() {
        let layoutIcon = isGridLayout ? "list.bullet" : "square.grid.2x2"
        let toggleItem = UIBarButtonItem(
            image: MarcoSymbols.image(layoutIcon, pointSize: 16, weight: .medium),
            style: .plain,
            target: self,
            action: #selector(toggleLayoutTapped)
        )
        toggleItem.accessibilityLabel = isGridLayout ? "切换为列表视图" : "切换为卡片网格"
        toggleItem.accessibilityIdentifier = "marco.media_browser.toggle_layout_button"

        var rightItems: [UIBarButtonItem] = [toggleItem]
        if case .personalNetdisk = mode {
            let mountItem = UIBarButtonItem(
                image: MarcoSymbols.image("folder.badge.plus", pointSize: 16, weight: .medium),
                style: .plain,
                target: self,
                action: #selector(mountCurrentNetdiskFolderTapped)
            )
            mountItem.accessibilityLabel = "挂载当前文件夹到资源库"
            mountItem.accessibilityIdentifier = "marco.media_browser.mount_folder_button"
            rightItems.append(mountItem)
        }
        // IMPORTANT: Never append an idle/hidden customView spinnerItem here — iOS 26 unified Liquid Glass
        // bar capsules reserve a 44pt blank slot on the left even when UIActivityIndicatorView is hidden!
        navigationItem.rightBarButtonItems = rightItems
    }

    private func setupCenterLoadingSpinner() {
        spinner.translatesAutoresizingMaskIntoConstraints = false
        spinner.hidesWhenStopped = true
        view.addSubview(spinner)
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
    }

    @objc private func mountCurrentNetdiskFolderTapped() {
        guard case .personalNetdisk(let provider, let folderId, _, let title) = mode else { return }
        MarcoHaptics.success()
        let mounted = AppStateStore.shared.mountNetdiskFolderToLibrary(
            provider: provider,
            folderId: folderId,
            driveId: activeDriveId,
            label: title
        )
        let alert = UIAlertController(
            title: "已挂载到资源库",
            message: "「\(mounted.label)」已加入我的资源库，可在首页与我的页一键直达。",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "好的", style: .default))
        present(alert, animated: true)
    }

    @objc private func toggleLayoutTapped() {
        MarcoHaptics.selection()
        isGridLayout.toggle()
        let key = isPosterMediaServer ? Self.posterServerGridDefaultsKey : Self.gridLayoutDefaultsKey
        UserDefaults.standard.set(isGridLayout, forKey: key)
        rebuildNavBarItems()
        collectionView.collectionViewLayout.invalidateLayout()
        collectionView.reloadData()
    }

    private func setupBreadcrumbBar() {
        breadcrumbScroll.translatesAutoresizingMaskIntoConstraints = false
        breadcrumbScroll.showsHorizontalScrollIndicator = false
        breadcrumbScroll.accessibilityIdentifier = "marco.media_browser.breadcrumb_bar"
        view.addSubview(breadcrumbScroll)

        breadcrumbStack.translatesAutoresizingMaskIntoConstraints = false
        breadcrumbStack.axis = .horizontal
        breadcrumbStack.alignment = .center
        breadcrumbStack.spacing = 4
        breadcrumbScroll.addSubview(breadcrumbStack)

        let guide = view.safeAreaLayoutGuide
        let topC = breadcrumbScroll.topAnchor.constraint(equalTo: guide.topAnchor, constant: 0)
        let heightC = breadcrumbScroll.heightAnchor.constraint(equalToConstant: 0)
        breadcrumbTopConstraint = topC
        breadcrumbHeightConstraint = heightC

        NSLayoutConstraint.activate([
            topC,
            breadcrumbScroll.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            breadcrumbScroll.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
            heightC,

            breadcrumbStack.topAnchor.constraint(equalTo: breadcrumbScroll.topAnchor),
            breadcrumbStack.bottomAnchor.constraint(equalTo: breadcrumbScroll.bottomAnchor),
            breadcrumbStack.leadingAnchor.constraint(equalTo: breadcrumbScroll.leadingAnchor, constant: 14),
            breadcrumbStack.trailingAnchor.constraint(equalTo: breadcrumbScroll.trailingAnchor, constant: -14),
            breadcrumbStack.heightAnchor.constraint(equalTo: breadcrumbScroll.heightAnchor),
        ])
    }

    private func rebuildBreadcrumbs() {
        for v in breadcrumbStack.arrangedSubviews {
            breadcrumbStack.removeArrangedSubview(v)
            v.removeFromSuperview()
        }

        let chain: [NetdiskAndMediaBrowserViewController] = {
            if let stack = navigationController?.viewControllers {
                let browsers = stack.compactMap { $0 as? NetdiskAndMediaBrowserViewController }
                if !browsers.isEmpty { return browsers }
            }
            return [self]
        }()

        // Hide the breadcrumb strip completely at root level so we never repeat the blue drive/library title
        // directly underneath the back button when it already matches `navigationItem.title`.
        guard chain.count > 1 else {
            breadcrumbScroll.isHidden = true
            breadcrumbTopConstraint?.constant = 0
            breadcrumbHeightConstraint?.constant = 0
            return
        }

        breadcrumbScroll.isHidden = false
        breadcrumbTopConstraint?.constant = 4
        breadcrumbHeightConstraint?.constant = 32

        for (idx, targetVC) in chain.enumerated() {
            if idx > 0 {
                let sep = UIImageView(image: MarcoSymbols.image(
                    "chevron.right",
                    pointSize: 10,
                    weight: .semibold,
                    hierarchicalColor: MarcoColors.tertiaryText
                ))
                sep.contentMode = .scaleAspectFit
                breadcrumbStack.addArrangedSubview(sep)
            }
            let isCurrent = targetVC === self
            let pill = UIButton(type: .system)
            // At idx == 0 for Netdisk, show "根目录" instead of repeating the drive brand name ("阿里云盘" etc.).
            let displayTitle: String
            if idx == 0 && isPersonalNetdiskMode {
                displayTitle = "根目录"
            } else {
                displayTitle = targetVC.browserTitle
            }
            pill.setTitle(displayTitle, for: .normal)
            pill.titleLabel?.font = UIFont.systemFont(ofSize: 12, weight: isCurrent ? .semibold : .medium)
            pill.setTitleColor(isCurrent ? MarcoColors.primaryText : MarcoColors.secondaryText, for: .normal)
            pill.backgroundColor = isCurrent ? MarcoColors.cardSurface : MarcoColors.subtleFill
            pill.applyContinuousCorners(11)
            if isCurrent {
                pill.applyHairlineBorder()
            }
            pill.contentEdgeInsets = UIEdgeInsets(top: 4, left: 10, bottom: 4, right: 10)
            pill.isEnabled = !isCurrent
            if !isCurrent {
                pill.addAction(UIAction { [weak self, weak targetVC] _ in
                    guard let self = self, let target = targetVC else { return }
                    MarcoHaptics.selection()
                    self.navigationController?.popToViewController(target, animated: true)
                }, for: .touchUpInside)
            }
            breadcrumbStack.addArrangedSubview(pill)
        }

        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            let maxX = max(0, self.breadcrumbScroll.contentSize.width - self.breadcrumbScroll.bounds.width)
            if maxX > 0 {
                self.breadcrumbScroll.setContentOffset(CGPoint(x: maxX, y: 0), animated: false)
            }
        }
    }

    private func setupSearchBar() {
        searchBar.translatesAutoresizingMaskIntoConstraints = false
        searchBar.searchBarStyle = .minimal
        searchBar.placeholder = isPosterMediaServer ? "搜索媒体库影片、剧集或动漫" : "筛选当前目录文件夹、视频或字幕"
        searchBar.delegate = self
        view.addSubview(searchBar)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            searchBar.topAnchor.constraint(equalTo: breadcrumbScroll.bottomAnchor, constant: 2),
            searchBar.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 8),
            searchBar.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -8),
        ])
    }

    private func setupCategoryAndSortBar() {
        controlBarContainer.translatesAutoresizingMaskIntoConstraints = false
        controlBarContainer.isHidden = true
        view.addSubview(controlBarContainer)

        categoryChipScroll.translatesAutoresizingMaskIntoConstraints = false
        categoryChipScroll.showsHorizontalScrollIndicator = false
        controlBarContainer.addSubview(categoryChipScroll)

        categoryChipStack.translatesAutoresizingMaskIntoConstraints = false
        categoryChipStack.axis = .horizontal
        categoryChipStack.alignment = .center
        categoryChipStack.spacing = 7
        categoryChipScroll.addSubview(categoryChipStack)

        sortButton.translatesAutoresizingMaskIntoConstraints = false
        sortButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        sortButton.setTitleColor(MarcoColors.primaryText, for: .normal)
        sortButton.tintColor = MarcoColors.accentTint
        sortButton.backgroundColor = MarcoColors.cardSurface
        sortButton.applyContinuousCorners(14)
        sortButton.applyHairlineBorder()
        sortButton.contentEdgeInsets = UIEdgeInsets(top: 5, left: 10, bottom: 5, right: 10)
        sortButton.showsMenuAsPrimaryAction = true
        sortButton.accessibilityIdentifier = "marco.media_browser.sort_button"
        controlBarContainer.addSubview(sortButton)

        let guide = view.safeAreaLayoutGuide
        let heightC = controlBarContainer.heightAnchor.constraint(equalToConstant: 0)
        controlBarHeightConstraint = heightC

        let trailToSort = categoryChipScroll.trailingAnchor.constraint(equalTo: sortButton.leadingAnchor, constant: -8)
        let trailToSuper = categoryChipScroll.trailingAnchor.constraint(equalTo: controlBarContainer.trailingAnchor)
        chipTrailingToSortConstraint = trailToSort
        chipTrailingToSuperConstraint = trailToSuper

        NSLayoutConstraint.activate([
            controlBarContainer.topAnchor.constraint(equalTo: searchBar.bottomAnchor, constant: 2),
            controlBarContainer.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            controlBarContainer.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
            heightC,

            sortButton.trailingAnchor.constraint(equalTo: controlBarContainer.trailingAnchor, constant: -14),
            sortButton.centerYAnchor.constraint(equalTo: controlBarContainer.centerYAnchor),
            sortButton.heightAnchor.constraint(equalToConstant: 30),

            categoryChipScroll.topAnchor.constraint(equalTo: controlBarContainer.topAnchor),
            categoryChipScroll.bottomAnchor.constraint(equalTo: controlBarContainer.bottomAnchor),
            categoryChipScroll.leadingAnchor.constraint(equalTo: controlBarContainer.leadingAnchor),
            trailToSuper,

            categoryChipStack.topAnchor.constraint(equalTo: categoryChipScroll.topAnchor),
            categoryChipStack.bottomAnchor.constraint(equalTo: categoryChipScroll.bottomAnchor),
            categoryChipStack.leadingAnchor.constraint(equalTo: categoryChipScroll.leadingAnchor, constant: 14),
            categoryChipStack.trailingAnchor.constraint(equalTo: categoryChipScroll.trailingAnchor, constant: -8),
            categoryChipStack.heightAnchor.constraint(equalTo: categoryChipScroll.heightAnchor),
        ])

        refreshSortButtonMenu()
    }

    private func refreshSortButtonMenu() {
        sortButton.setImage(
            MarcoSymbols.image("arrow.up.arrow.down", pointSize: 11.5, weight: .semibold, hierarchicalColor: MarcoColors.accentTint),
            for: .normal
        )
        sortButton.setTitle(" \(sortMode.shortTitleZh)", for: .normal)
        let actions = NetdiskSortMode.allCases.map { candidate in
            UIAction(
                title: candidate.titleZh,
                state: (candidate == sortMode) ? .on : .off
            ) { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.applySortMode(candidate)
            }
        }
        sortButton.menu = UIMenu(title: "文件排列与排序方式", children: actions)
    }

    private func applySortMode(_ nextMode: NetdiskSortMode) {
        sortMode = nextMode
        UserDefaults.standard.set(nextMode.rawValue, forKey: Self.netdiskSortDefaultsKey)
        refreshSortButtonMenu()
        collectionView.collectionViewLayout.invalidateLayout()
        collectionView.reloadData()
    }

    private func rebuildControlBar() {
        if isPosterMediaServer {
            sortButton.isHidden = true
            chipTrailingToSortConstraint?.isActive = false
            chipTrailingToSuperConstraint?.isActive = true
            rebuildServerCategoryChips()
        } else if isDirectoryFileBrowser {
            rebuildNetdiskFileTypeChips()
        } else {
            controlBarContainer.isHidden = true
            controlBarHeightConstraint?.constant = 0
        }
    }

    private func rebuildNetdiskFileTypeChips() {
        for view in categoryChipStack.arrangedSubviews {
            categoryChipStack.removeArrangedSubview(view)
            view.removeFromSuperview()
        }

        let basePool = searchFilteredRawEntries
        guard !basePool.isEmpty || !cloudFiles.isEmpty || !libraryVideos.isEmpty || !libraryCategories.isEmpty else {
            controlBarContainer.isHidden = true
            controlBarHeightConstraint?.constant = 0
            return
        }

        var countsByCat: [NetdiskFileCategory: Int] = [:]
        for item in basePool {
            countsByCat[item.fileCategory, default: 0] += 1
        }

        // Always offer `.all` plus any category present in the current directory (or currently selected)
        let visibleCats = NetdiskFileCategory.allCases.filter { cat in
            cat == .all || (countsByCat[cat] ?? 0) > 0 || cat == selectedFileCategory
        }

        controlBarContainer.isHidden = false
        controlBarHeightConstraint?.constant = 38
        sortButton.isHidden = false
        chipTrailingToSuperConstraint?.isActive = false
        chipTrailingToSortConstraint?.isActive = true
        refreshSortButtonMenu()

        for cat in visibleCats {
            let count = (cat == .all) ? basePool.count : (countsByCat[cat] ?? 0)
            let isSelected = (cat == selectedFileCategory)
            let chip = UIButton(type: .system)
            chip.setTitle("\(cat.titleZh) \(count)", for: .normal)
            chip.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: isSelected ? .semibold : .medium)
            chip.setTitleColor(isSelected ? MarcoColors.primaryActionForeground : MarcoColors.primaryText, for: .normal)
            chip.backgroundColor = isSelected ? MarcoColors.accentTint : MarcoColors.subtleFill
            chip.applyContinuousCorners(14)
            chip.contentEdgeInsets = UIEdgeInsets(top: 5, left: 11, bottom: 5, right: 11)
            chip.accessibilityIdentifier = "marco.media_browser.type_chip.\(cat.rawValue)"
            chip.addAction(UIAction { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.selectedFileCategory = cat
                self.rebuildNetdiskFileTypeChips()
                self.updateEmptyBackgroundIfNeeded()
                self.collectionView.collectionViewLayout.invalidateLayout()
                self.collectionView.reloadData()
            }, for: .touchUpInside)
            categoryChipStack.addArrangedSubview(chip)
        }
    }

    private func rebuildServerCategoryChips() {
        for view in categoryChipStack.arrangedSubviews {
            categoryChipStack.removeArrangedSubview(view)
            view.removeFromSuperview()
        }

        guard isPosterMediaServer, !serverViewChips.isEmpty else {
            controlBarContainer.isHidden = true
            controlBarHeightConstraint?.constant = 0
            return
        }

        controlBarContainer.isHidden = false
        controlBarHeightConstraint?.constant = 40

        let activeId = selectedServerCategoryId ?? ""
        for cat in serverViewChips {
            let isSelected = (cat.id == activeId)
            let chip = UIButton(type: .system)
            chip.setTitle(cat.name, for: .normal)
            chip.titleLabel?.font = UIFont.systemFont(ofSize: 13.5, weight: isSelected ? .semibold : .medium)
            chip.setTitleColor(isSelected ? MarcoColors.primaryActionForeground : MarcoColors.primaryText, for: .normal)
            chip.backgroundColor = isSelected ? MarcoColors.accentTint : MarcoColors.subtleFill
            chip.applyContinuousCorners(15)
            chip.contentEdgeInsets = UIEdgeInsets(top: 6, left: 13, bottom: 6, right: 13)
            chip.accessibilityIdentifier = "marco.media_browser.chip.\(cat.id.isEmpty ? "all" : cat.id)"
            chip.addAction(UIAction { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.selectServerCategoryChip(cat)
            }, for: .touchUpInside)
            categoryChipStack.addArrangedSubview(chip)
        }
    }

    private func selectServerCategoryChip(_ category: CmsCategory) {
        guard case .mediaLibrary(let site, _, _) = mode else { return }
        selectedServerCategoryId = category.id
        activePaginationCategoryId = category.id
        rebuildServerCategoryChips()

        if !filterQuery.isEmpty {
            filterQuery = ""
            searchBar.text = ""
            isServerSearchActive = false
            serverSearchVideos = []
            serverSearchTask?.cancel()
        }

        loadTask?.cancel()
        isLoadingMore = false
        currentPage = 1
        hasMore = false
        if libraryVideos.isEmpty {
            spinner.startAnimating()
        }
        collectionView.backgroundView = nil
        updateLoadMoreFooter()
        let store = AppStateStore.shared

        loadTask = Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.spinner.stopAnimating()
                self.refreshControl.endRefreshing()
            }
            do {
                let listing = try await store.cmsClient.fetchCategory(
                    site: site,
                    categoryId: category.id,
                    page: 1,
                    storage: store.storage
                )
                guard !Task.isCancelled else { return }
                self.libraryVideos = listing.videos
                self.currentPage = max(1, listing.page)
                self.hasMore = listing.pageCount > self.currentPage && !listing.videos.isEmpty
                self.reloadUI()
            } catch {
                guard !Task.isCancelled else { return }
                self.showErrorBackground(error.localizedDescription)
            }
        }
    }

    private func setupCollectionView() {
        let layout = UICollectionViewCompositionalLayout { [weak self] sectionIndex, env in
            guard let self = self else { return nil }
            let isRegular = env.traitCollection.horizontalSizeClass == .regular
            let margin = MarcoSpacing.horizontalMargin(for: env.traitCollection)
            let availW = max(env.container.effectiveContentSize.width - margin * 2, 280)
            let sections = self.activeSections
            let secModel: BrowserSection? = (sectionIndex < sections.count) ? sections[sectionIndex] : nil
            let hasHeader = (secModel?.title != nil)

            func attachHeaderIfNeeded(_ sec: NSCollectionLayoutSection, bottomInset: CGFloat) {
                if hasHeader {
                    let headerSize = NSCollectionLayoutSize(
                        widthDimension: .fractionalWidth(1.0),
                        heightDimension: .absolute(34)
                    )
                    let header = NSCollectionLayoutBoundarySupplementaryItem(
                        layoutSize: headerSize,
                        elementKind: UICollectionView.elementKindSectionHeader,
                        alignment: .top
                    )
                    sec.boundarySupplementaryItems = [header]
                }
                sec.contentInsets = NSDirectionalEdgeInsets(
                    top: hasHeader ? 4 : 8,
                    leading: margin,
                    bottom: bottomInset,
                    trailing: margin
                )
            }

            let isLastSection = (sectionIndex >= max(0, sections.count - 1))
            let bottomPad: CGFloat = isLastSection ? 24 : 12

            if self.isGridLayout && self.isPosterMediaServer {
                let cols = isRegular ? max(4, min(6, Int(availW / 162))) : 3
                let spacing: CGFloat = isRegular ? 14 : 10
                let itemW = (availW - spacing * CGFloat(cols - 1)) / CGFloat(cols)
                let itemH = itemW * 1.5 + 58
                let item = NSCollectionLayoutItem(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0 / CGFloat(cols)), heightDimension: .absolute(itemH))
                )
                let group = NSCollectionLayoutGroup.horizontal(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0), heightDimension: .absolute(itemH)),
                    subitem: item,
                    count: cols
                )
                group.interItemSpacing = .fixed(spacing)
                let sec = NSCollectionLayoutSection(group: group)
                sec.interGroupSpacing = 16
                sec.contentInsets = NSDirectionalEdgeInsets(top: 10, leading: margin, bottom: 24, trailing: margin)
                return sec
            } else if self.isGridLayout {
                // Compact horizontal mini-cards for Folder / Subtitle / Audio / Other sections in Grid mode!
                let cat = secModel?.category ?? .all
                let useCompactMiniCards = (cat == .folder || cat == .subtitle || cat == .audio || cat == .other)
                if useCompactMiniCards {
                    let cols = isRegular ? max(3, min(4, Int(availW / 220))) : 2
                    let spacing: CGFloat = 10
                    let itemH: CGFloat = 68
                    let item = NSCollectionLayoutItem(
                        layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0 / CGFloat(cols)), heightDimension: .absolute(itemH))
                    )
                    let group = NSCollectionLayoutGroup.horizontal(
                        layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0), heightDimension: .absolute(itemH)),
                        subitem: item,
                        count: cols
                    )
                    group.interItemSpacing = .fixed(spacing)
                    let sec = NSCollectionLayoutSection(group: group)
                    sec.interGroupSpacing = 10
                    attachHeaderIfNeeded(sec, bottomInset: bottomPad)
                    return sec
                }

                // Cinema 16:9 Grid Cards for Videos (or mixed flat sort modes)
                let cols = isRegular ? max(3, min(5, Int(availW / 188))) : 2
                let spacing: CGFloat = 12
                let itemW = (availW - spacing * CGFloat(cols - 1)) / CGFloat(cols)
                let itemH = round(itemW * 0.58) + 60
                let item = NSCollectionLayoutItem(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0 / CGFloat(cols)), heightDimension: .absolute(itemH))
                )
                let group = NSCollectionLayoutGroup.horizontal(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0), heightDimension: .absolute(itemH)),
                    subitem: item,
                    count: cols
                )
                group.interItemSpacing = .fixed(spacing)
                let sec = NSCollectionLayoutSection(group: group)
                sec.interGroupSpacing = 12
                attachHeaderIfNeeded(sec, bottomInset: bottomPad)
                return sec
            } else {
                let item = NSCollectionLayoutItem(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0), heightDimension: .absolute(62))
                )
                let group = NSCollectionLayoutGroup.vertical(
                    layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1.0), heightDimension: .absolute(62)),
                    subitems: [item]
                )
                let sec = NSCollectionLayoutSection(group: group)
                sec.interGroupSpacing = 8
                attachHeaderIfNeeded(sec, bottomInset: bottomPad)
                return sec
            }
        }

        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        collectionView.backgroundColor = .clear
        collectionView.keyboardDismissMode = .onDrag
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(PosterCardCell.self, forCellWithReuseIdentifier: PosterCardCell.reuseIdentifier)
        collectionView.register(MediaBrowserListCell.self, forCellWithReuseIdentifier: MediaBrowserListCell.reuseIdentifier)
        collectionView.register(MediaBrowserGridCell.self, forCellWithReuseIdentifier: MediaBrowserGridCell.reuseIdentifier)
        collectionView.register(NetdiskCompactItemGridCell.self, forCellWithReuseIdentifier: NetdiskCompactItemGridCell.reuseIdentifier)
        collectionView.register(
            NetdiskBrowserSectionHeaderView.self,
            forSupplementaryViewOfKind: UICollectionView.elementKindSectionHeader,
            withReuseIdentifier: NetdiskBrowserSectionHeaderView.reuseIdentifier
        )

        refreshControl.addTarget(self, action: #selector(loadContents), for: .valueChanged)
        collectionView.refreshControl = refreshControl
        view.addSubview(collectionView)

        NSLayoutConstraint.activate([
            collectionView.topAnchor.constraint(equalTo: controlBarContainer.bottomAnchor, constant: 2),
            collectionView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
        ])
    }

    private func setupLoadMoreFooterBar() {
        loadMoreBar.translatesAutoresizingMaskIntoConstraints = false
        loadMoreBar.titleLabel?.font = MarcoTypography.cardTitle
        loadMoreBar.setTitleColor(MarcoColors.accentTint, for: .normal)
        loadMoreBar.backgroundColor = MarcoColors.cardSurface
        loadMoreBar.addTarget(self, action: #selector(loadMoreTapped), for: .touchUpInside)
        view.addSubview(loadMoreBar)

        let hConstraint = loadMoreBar.heightAnchor.constraint(equalToConstant: 0)
        loadMoreHeightConstraint = hConstraint

        NSLayoutConstraint.activate([
            loadMoreBar.topAnchor.constraint(equalTo: collectionView.bottomAnchor),
            loadMoreBar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            loadMoreBar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            loadMoreBar.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor),
            hConstraint,
        ])
    }

    // MARK: - Filtering, Grouping, Sorting & Data Loading

    private var searchFilteredRawEntries: [DisplayEntry] {
        let q = filterQuery.lowercased()
        switch mode {
        case .personalNetdisk:
            let base = q.isEmpty ? cloudFiles : cloudFiles.filter { $0.name.lowercased().contains(q) }
            return base.map { .cloudFile($0) }
        case .mediaLibrary:
            if supportsServerSearch && !q.isEmpty && isServerSearchActive {
                return serverSearchVideos.map { .mediaVideo($0) }
            }
            if isPosterMediaServer {
                if !q.isEmpty {
                    let pool = libraryVideos.filter {
                        $0.title.lowercased().contains(q) || $0.remarks.lowercased().contains(q)
                    }
                    return pool.map { .mediaVideo($0) }
                }
                return libraryVideos.map { .mediaVideo($0) }
            }
            let cats = q.isEmpty ? libraryCategories : libraryCategories.filter { $0.name.lowercased().contains(q) }
            let vids = q.isEmpty ? libraryVideos : libraryVideos.filter {
                $0.title.lowercased().contains(q) || $0.remarks.lowercased().contains(q)
            }
            return cats.map { .mediaCategory($0) } + vids.map { .mediaVideo($0) }
        }
    }

    private func sortEntries(_ items: [DisplayEntry], mode: NetdiskSortMode) -> [DisplayEntry] {
        items.sorted { lhs, rhs in
            let lFolder = (lhs.fileCategory == .folder)
            let rFolder = (rhs.fileCategory == .folder)
            if lFolder != rFolder { return lFolder }

            switch mode {
            case .groupedByType, .nameAsc:
                return lhs.displayName.localizedStandardCompare(rhs.displayName) == .orderedAscending
            case .sizeDesc:
                if lhs.byteSize != rhs.byteSize {
                    return lhs.byteSize > rhs.byteSize
                }
                return lhs.displayName.localizedStandardCompare(rhs.displayName) == .orderedAscending
            case .formatAsc:
                let lExt = lhs.fileExtensionLower
                let rExt = rhs.fileExtensionLower
                if lExt != rExt {
                    return lExt.localizedStandardCompare(rExt) == .orderedAscending
                }
                return lhs.displayName.localizedStandardCompare(rhs.displayName) == .orderedAscending
            }
        }
    }

    private var activeSections: [BrowserSection] {
        let base = searchFilteredRawEntries
        guard isDirectoryFileBrowser else {
            return base.isEmpty ? [] : [BrowserSection(category: .all, title: nil, items: base)]
        }

        let categoryFiltered: [DisplayEntry] = (selectedFileCategory == .all)
            ? base
            : base.filter { $0.fileCategory == selectedFileCategory }

        guard !categoryFiltered.isEmpty else { return [] }

        if selectedFileCategory != .all {
            let sorted = sortEntries(categoryFiltered, mode: sortMode)
            return [BrowserSection(category: selectedFileCategory, title: selectedFileCategory.sectionHeaderZh, items: sorted)]
        }

        switch sortMode {
        case .groupedByType:
            let orderedCategories: [NetdiskFileCategory] = [.folder, .video, .subtitle, .audio, .other]
            var grouped: [NetdiskFileCategory: [DisplayEntry]] = [:]
            for item in categoryFiltered {
                grouped[item.fileCategory, default: []].append(item)
            }
            var sections: [BrowserSection] = []
            for cat in orderedCategories {
                guard let bucket = grouped[cat], !bucket.isEmpty else { continue }
                let sortedBucket = sortEntries(bucket, mode: .nameAsc)
                sections.append(BrowserSection(category: cat, title: cat.sectionHeaderZh, items: sortedBucket))
            }
            return sections

        case .formatAsc:
            // Separate folders into a compact top section, then group files by uppercased extension!
            let folders = categoryFiltered.filter { $0.fileCategory == .folder }
            let files = categoryFiltered.filter { $0.fileCategory != .folder }
            var sections: [BrowserSection] = []
            if !folders.isEmpty {
                sections.append(
                    BrowserSection(
                        category: .folder,
                        title: NetdiskFileCategory.folder.sectionHeaderZh,
                        items: sortEntries(folders, mode: .nameAsc)
                    )
                )
            }
            var byExt: [String: [DisplayEntry]] = [:]
            for f in files {
                let ext = f.fileExtensionLower.isEmpty ? "其他格式" : f.fileExtensionLower.uppercased()
                byExt[ext, default: []].append(f)
            }
            for extKey in byExt.keys.sorted(by: { $0.localizedStandardCompare($1) == .orderedAscending }) {
                guard let bucket = byExt[extKey], !bucket.isEmpty else { continue }
                let dominantCat = bucket.first?.fileCategory ?? .other
                sections.append(
                    BrowserSection(
                        category: dominantCat,
                        title: "\(extKey) 文件",
                        items: sortEntries(bucket, mode: .nameAsc)
                    )
                )
            }
            return sections

        case .nameAsc, .sizeDesc:
            // Keep folders in compact top section in Grid mode so folders never inflate to tall boxes,
            // while sorting all files cleanly by name or size below!
            if isGridLayout {
                let folders = categoryFiltered.filter { $0.fileCategory == .folder }
                let files = categoryFiltered.filter { $0.fileCategory != .folder }
                var sections: [BrowserSection] = []
                if !folders.isEmpty {
                    sections.append(
                        BrowserSection(
                            category: .folder,
                            title: NetdiskFileCategory.folder.sectionHeaderZh,
                            items: sortEntries(folders, mode: .nameAsc)
                        )
                    )
                }
                if !files.isEmpty {
                    let headerTitle = (sortMode == .sizeDesc) ? "文件（按大小排序）" : "文件（按名称排序）"
                    sections.append(
                        BrowserSection(
                            category: .all,
                            title: folders.isEmpty ? nil : headerTitle,
                            items: sortEntries(files, mode: sortMode)
                        )
                    )
                }
                return sections
            } else {
                return [BrowserSection(category: .all, title: nil, items: sortEntries(categoryFiltered, mode: sortMode))]
            }
        }
    }

    private var totalDisplayedCount: Int {
        activeSections.reduce(0) { $0 + $1.items.count }
    }

    @objc private func loadContents() {
        loadTask?.cancel()
        serverSearchTask?.cancel()
        isServerSearchActive = false
        serverSearchVideos = []
        isLoadingMore = false
        currentPage = 1
        hasMore = false
        nextMarker = ""
        if !refreshControl.isRefreshing && totalDisplayedCount == 0 {
            spinner.startAnimating()
        }
        collectionView.backgroundView = nil
        updateLoadMoreFooter()
        let store = AppStateStore.shared

        loadTask = Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.spinner.stopAnimating()
                self.refreshControl.endRefreshing()
            }
            do {
                switch self.mode {
                case .personalNetdisk(let provider, let folderId, let driveId, _):
                    let page = try await store.personalNetdiskLibrary.listFolder(
                        provider: provider,
                        folderId: folderId,
                        page: 1,
                        marker: "",
                        driveId: driveId ?? ""
                    )
                    guard !Task.isCancelled else { return }
                    self.cloudFiles = page.items
                    self.currentPage = page.page
                    self.hasMore = page.hasMore
                    self.nextMarker = page.nextMarker
                    if !page.driveId.isEmpty { self.activeDriveId = page.driveId }
                    self.reloadUI()

                case .mediaLibrary(let site, let rawCategoryId, _):
                    let trimmedCat = rawCategoryId?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    if !trimmedCat.isEmpty {
                        let folderResult = try await store.cmsClient.fetchFolderListing(
                            site: site,
                            folderId: trimmedCat,
                            fallbackVideo: self.fallbackVideo,
                            page: 1,
                            storage: store.storage
                        )
                        guard !Task.isCancelled else { return }
                        switch folderResult {
                        case .listing(let listing):
                            self.libraryCategories = []
                            self.libraryVideos = listing.videos
                            self.currentPage = max(1, listing.page)
                            self.activePaginationCategoryId = trimmedCat
                            self.selectedServerCategoryId = trimmedCat
                            self.hasMore = listing.pageCount > self.currentPage && !listing.videos.isEmpty
                        case .playableVideo(let playable):
                            let detail = VideoDetailViewController(store: store, site: site, video: playable, autoResumeHistory: nil)
                            if let nav = self.navigationController, nav.topViewController === self {
                                var stack = nav.viewControllers
                                stack[stack.count - 1] = detail
                                nav.setViewControllers(stack, animated: false)
                            } else {
                                self.navigationController?.pushViewController(detail, animated: true)
                            }
                            return
                        }
                    } else {
                        let home = try await store.cmsClient.fetchHome(site: site, storage: store.storage)
                        guard !Task.isCancelled else { return }
                        if self.isPosterMediaServer {
                            var chips: [CmsCategory] = []
                            if !self.isPlexMediaServer && !home.categories.contains(where: { $0.id.isEmpty }) {
                                chips.append(CmsCategory(id: "", name: "全部"))
                            }
                            chips.append(contentsOf: home.categories)
                            self.serverViewChips = chips
                            self.libraryCategories = []
                            self.selectedServerCategoryId = home.categories.first?.id ?? ""
                            self.activePaginationCategoryId = self.selectedServerCategoryId
                        } else {
                            // Directory libraries (WebDAV/AList/SMB/Local/Cloud) already render root directory items directly;
                            // omit the single synthetic "根目录" category row to prevent duplicate root listing.
                            self.libraryCategories = home.categories.count > 1 ? home.categories : []
                            self.activePaginationCategoryId = home.categories.first?.id
                        }
                        self.libraryVideos = home.listing.videos
                        self.currentPage = max(1, home.listing.page)
                        self.hasMore = home.listing.pageCount > self.currentPage && !home.listing.videos.isEmpty && self.activePaginationCategoryId != nil
                    }
                    self.reloadUI()
                }
            } catch {
                guard !Task.isCancelled else { return }
                self.showErrorBackground(error.localizedDescription)
            }
        }
    }

    private func showErrorBackground(_ message: String) {
        let label = UILabel()
        label.text = message
        label.font = MarcoTypography.body
        label.textColor = MarcoColors.secondaryText
        label.textAlignment = .center
        label.numberOfLines = 0
        collectionView.backgroundView = label
        hasMore = false
        updateLoadMoreFooter()
    }

    @objc private func loadMoreTapped() {
        MarcoHaptics.selection()
        loadNextPage()
    }

    private func loadNextPage() {
        guard hasMore, !isLoadingMore else { return }
        isLoadingMore = true
        updateLoadMoreFooter()
        let nextPage = currentPage + 1
        let store = AppStateStore.shared

        loadTask = Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isLoadingMore = false
                self.updateLoadMoreFooter()
            }
            do {
                switch self.mode {
                case .personalNetdisk(let provider, let folderId, _, _):
                    let page = try await store.personalNetdiskLibrary.listFolder(
                        provider: provider,
                        folderId: folderId,
                        page: nextPage,
                        marker: self.nextMarker,
                        driveId: self.activeDriveId
                    )
                    guard !Task.isCancelled else { return }
                    let existingIds = Set(self.cloudFiles.map(\.id))
                    let appended = page.items.filter { !existingIds.contains($0.id) }
                    self.cloudFiles.append(contentsOf: appended)
                    self.currentPage = max(nextPage, page.page)
                    self.nextMarker = page.nextMarker
                    if !page.driveId.isEmpty { self.activeDriveId = page.driveId }
                    self.hasMore = page.hasMore && !appended.isEmpty
                    self.reloadUI()

                case .mediaLibrary(let site, _, _):
                    let catId: String
                    if self.isPosterMediaServer {
                        catId = self.selectedServerCategoryId ?? self.activePaginationCategoryId ?? ""
                        if self.isPlexMediaServer && catId.isEmpty {
                            self.hasMore = false
                            return
                        }
                    } else {
                        guard let nonEmpty = self.activePaginationCategoryId else {
                            self.hasMore = false
                            return
                        }
                        catId = nonEmpty
                    }
                    let listing = try await store.cmsClient.fetchCategory(
                        site: site,
                        categoryId: catId,
                        page: nextPage,
                        storage: store.storage
                    )
                    guard !Task.isCancelled else { return }
                    let existingIds = Set(self.libraryVideos.map(\.id))
                    let appended = listing.videos.filter { !existingIds.contains($0.id) }
                    self.libraryVideos.append(contentsOf: appended)
                    self.currentPage = max(nextPage, listing.page)
                    self.hasMore = listing.pageCount > self.currentPage && !appended.isEmpty
                    self.reloadUI()
                }
            } catch {
                // Keep previously loaded items visible; user can tap "加载更多" to retry.
            }
        }
    }

    private func triggerServerSearch(keyword: String, immediate: Bool) {
        guard supportsServerSearch, case .mediaLibrary(let site, _, _) = mode else { return }
        serverSearchTask?.cancel()

        let trimmed = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            isServerSearchActive = false
            serverSearchVideos = []
            reloadUI()
            return
        }

        let store = AppStateStore.shared
        serverSearchTask = Task { [weak self] in
            if !immediate {
                try? await Task.sleep(nanoseconds: 300_000_000)
            }
            guard !Task.isCancelled, let self = self else { return }
            do {
                let hits = try await store.cmsClient.search(
                    site: site,
                    keyword: trimmed,
                    page: 1,
                    storage: store.storage
                )
                guard !Task.isCancelled, self.filterQuery == trimmed else { return }
                self.serverSearchVideos = hits
                self.isServerSearchActive = true
                self.reloadUI()
            } catch {
                guard !Task.isCancelled else { return }
                // Fall back silently to already-loaded local filtering if server search fails.
            }
        }
    }

    private func reloadUI() {
        if selectedFileCategory != .all {
            let hasSelectedCat = searchFilteredRawEntries.contains { $0.fileCategory == selectedFileCategory }
            if !hasSelectedCat && filterQuery.isEmpty {
                selectedFileCategory = .all
            }
        }
        rebuildControlBar()
        updateEmptyBackgroundIfNeeded()
        updateLoadMoreFooter()
        collectionView.collectionViewLayout.invalidateLayout()
        collectionView.reloadData()
    }

    private func updateLoadMoreFooter() {
        if hasMore && filterQuery.isEmpty {
            loadMoreBar.setTitle(isLoadingMore ? "正在加载更多…" : "加载更多", for: .normal)
            loadMoreBar.isEnabled = !isLoadingMore
            loadMoreBar.isHidden = false
            loadMoreHeightConstraint?.constant = 46
        } else {
            loadMoreBar.isHidden = true
            loadMoreHeightConstraint?.constant = 0
        }
    }

    private func updateEmptyBackgroundIfNeeded() {
        if activeSections.isEmpty {
            let label = UILabel()
            if !filterQuery.isEmpty {
                label.text = "未找到匹配「\(filterQuery)」的目录或文件"
            } else if selectedFileCategory != .all {
                label.text = "当前目录暂无「\(selectedFileCategory.titleZh)」类型文件"
            } else {
                label.text = "当前目录暂无可显示的文件"
            }
            label.font = MarcoTypography.body
            label.textColor = MarcoColors.secondaryText
            label.textAlignment = .center
            label.numberOfLines = 0
            collectionView.backgroundView = label
        } else {
            collectionView.backgroundView = nil
        }
    }

    // MARK: - UISearchBarDelegate

    public func searchBar(_ searchBar: UISearchBar, textDidChange searchText: String) {
        filterQuery = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        if supportsServerSearch {
            if filterQuery.isEmpty {
                serverSearchTask?.cancel()
                isServerSearchActive = false
                serverSearchVideos = []
                reloadUI()
            } else {
                isServerSearchActive = false
                reloadUI()
                triggerServerSearch(keyword: filterQuery, immediate: false)
            }
        } else {
            reloadUI()
        }
    }

    public func searchBarSearchButtonClicked(_ searchBar: UISearchBar) {
        searchBar.resignFirstResponder()
        if supportsServerSearch && !filterQuery.isEmpty {
            triggerServerSearch(keyword: filterQuery, immediate: true)
        }
    }

    // MARK: - UICollectionViewDataSource & Delegate

    public func numberOfSections(in collectionView: UICollectionView) -> Int {
        activeSections.count
    }

    public func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        let sections = activeSections
        guard section < sections.count else { return 0 }
        return sections[section].items.count
    }

    public func collectionView(
        _ collectionView: UICollectionView,
        viewForSupplementaryElementOfKind kind: String,
        at indexPath: IndexPath
    ) -> UICollectionReusableView {
        let header = collectionView.dequeueReusableSupplementaryView(
            ofKind: kind,
            withReuseIdentifier: NetdiskBrowserSectionHeaderView.reuseIdentifier,
            for: indexPath
        ) as! NetdiskBrowserSectionHeaderView
        let sections = activeSections
        if indexPath.section < sections.count {
            let sec = sections[indexPath.section]
            header.configure(category: sec.category, count: sec.items.count, customTitle: sec.title)
        }
        return header
    }

    public func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let sections = activeSections
        let sectionModel = sections[indexPath.section]
        let entry = sectionModel.items[indexPath.item]

        if isGridLayout && isPosterMediaServer, case .mediaVideo(let vid) = entry {
            let cell = collectionView.dequeueReusableCell(
                withReuseIdentifier: PosterCardCell.reuseIdentifier,
                for: indexPath
            ) as! PosterCardCell
            let subtitleParts = [vid.year, vid.remarks]
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            let ratingText: String? = {
                guard let score = vid.doubanScore, score > 0 else { return nil }
                return String(format: "%.1f", score)
            }()
            let isPriv = (mediaLibrarySite?.isEffectivelyPrivate ?? false) || AppStateStore.shared.isPrivacySpaceUnlocked
            cell.configure(with: PosterCardModel(
                id: vid.id,
                title: vid.title,
                subtitle: subtitleParts.isEmpty ? nil : subtitleParts.joined(separator: " · "),
                badge: vid.remarks.isEmpty ? nil : vid.remarks,
                rating: ratingText,
                posterURL: vid.poster,
                headers: mediaLibrarySite?.headers ?? [:],
                isPrivate: isPriv,
                year: vid.year.isEmpty ? nil : vid.year
            ))
            return cell
        }

        let title: String
        let subtitle: String
        let symbol: String
        let fileCat = entry.fileCategory
        let thumbUrl: String?
        let badges: (formatBadge: String?, qualityBadge: String?)
        let isPriv = (mediaLibrarySite?.isEffectivelyPrivate ?? false) || AppStateStore.shared.isPrivacySpaceUnlocked

        switch entry {
        case .cloudFile(let file):
            title = file.name
            badges = NetdiskFileBadgeExtractor.extractBadges(fileName: file.name, isDir: file.isDir)
            if file.isDir {
                subtitle = "文件夹"
            } else {
                subtitle = formatBytes(file.size, fallbackLabel: fileCat.titleZh)
            }
            symbol = fileCat.symbolName
            thumbUrl = file.thumbnail

        case .mediaCategory(let cat):
            title = cat.name
            subtitle = "媒体库目录"
            symbol = "folder.fill"
            badges = (nil, nil)
            thumbUrl = nil

        case .mediaVideo(let vid):
            let folderFlag = vid.isBrowsableFolderItem
            title = vid.title
            badges = NetdiskFileBadgeExtractor.extractBadges(fileName: vid.title, isDir: folderFlag)
            let cleanRemarks = vid.sanitizedRemarks
            subtitle = folderFlag
                ? (cleanRemarks.isEmpty ? "目录" : cleanRemarks)
                : (cleanRemarks.isEmpty ? (vid.year.isEmpty ? fileCat.titleZh : vid.year) : cleanRemarks)
            symbol = folderFlag
                ? "folder.fill"
                : (vid.title.lowercased().hasSuffix(".iso") ? "opticaldisc" : "play.rectangle.fill")
            thumbUrl = vid.poster
        }

        if isGridLayout {
            let sectionUsesCompactCards = (sectionModel.category == .folder
                || sectionModel.category == .subtitle
                || sectionModel.category == .audio
                || sectionModel.category == .other)
            if sectionUsesCompactCards {
                let compact = collectionView.dequeueReusableCell(
                    withReuseIdentifier: NetdiskCompactItemGridCell.reuseIdentifier,
                    for: indexPath
                ) as! NetdiskCompactItemGridCell
                compact.configure(
                    title: title,
                    subtitle: subtitle,
                    category: fileCat,
                    formatBadge: badges.formatBadge
                )
                return compact
            }

            let cell = collectionView.dequeueReusableCell(
                withReuseIdentifier: MediaBrowserGridCell.reuseIdentifier,
                for: indexPath
            ) as! MediaBrowserGridCell
            cell.configure(
                title: title,
                subtitle: subtitle,
                symbol: symbol,
                category: fileCat,
                formatBadge: badges.formatBadge,
                qualityBadge: badges.qualityBadge,
                thumbUrl: thumbUrl,
                isPrivate: isPriv
            )
            return cell
        } else {
            let cell = collectionView.dequeueReusableCell(
                withReuseIdentifier: MediaBrowserListCell.reuseIdentifier,
                for: indexPath
            ) as! MediaBrowserListCell
            cell.configure(
                title: title,
                subtitle: subtitle,
                symbol: symbol,
                category: fileCat,
                formatBadge: badges.formatBadge,
                thumbUrl: thumbUrl,
                isPrivate: isPriv
            )
            return cell
        }
    }

    public func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        let sections = activeSections
        guard indexPath.section < sections.count,
              indexPath.item < sections[indexPath.section].items.count
        else { return }
        MarcoHaptics.selection()
        let store = AppStateStore.shared
        let entry = sections[indexPath.section].items[indexPath.item]

        switch entry {
        case .cloudFile(let file):
            guard case .personalNetdisk(let provider, _, _, _) = mode else { return }
            let cat = NetdiskFileCategory.classify(isDir: file.isDir, fileName: file.name)
            if file.isDir {
                let nextFolderId = (file.provider == .baidu && !file.path.isEmpty) ? file.path : file.id
                let next = NetdiskAndMediaBrowserViewController(
                    mode: .personalNetdisk(
                        provider: provider,
                        folderId: nextFolderId,
                        driveId: file.driveId.isEmpty ? activeDriveId : file.driveId,
                        title: file.name
                    )
                )
                navigationController?.pushViewController(next, animated: true)
            } else if cat == .video || cat == .audio {
                // Group sibling playable media files of the same category in natural episode order.
                let siblingMedia = cloudFiles
                    .filter { !$0.isDir && NetdiskFileCategory.classify(isDir: false, fileName: $0.name) == cat }
                    .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                let targetIndex = siblingMedia.firstIndex(where: { $0.id == file.id }) ?? 0
                let episodes: [CmsEpisode] = (siblingMedia.isEmpty ? [file] : siblingMedia).map { item in
                    let effectiveDrive = item.driveId.isEmpty ? activeDriveId : item.driveId
                    let qUrl = "mmcloudlib://\(provider.rawValue)/\(item.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? item.id)?name=\(item.name.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? item.name)&driveId=\(effectiveDrive)&path=\(item.path.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? item.path)&pickCode=\(item.pickCode)"
                    return CmsEpisode(
                        name: ExternalMediaLibraryDispatcher.cleanMediaTitle(item.name),
                        url: qUrl,
                        originalFileName: item.name,
                        directoryPath: item.path,
                        containerHint: (item.name as NSString).pathExtension.lowercased()
                    )
                }
                let line = CmsLine(name: "\(provider.displayName)原画", episodes: episodes)
                let video = CmsVideo(
                    id: file.id,
                    title: ExternalMediaLibraryDispatcher.cleanMediaTitle(file.name),
                    poster: file.thumbnail,
                    remarks: formatBytes(file.size, fallbackLabel: cat.titleZh),
                    lines: [line]
                )
                let site = CmsSite(
                    key: "cloud_\(provider.rawValue)",
                    name: provider.displayName,
                    type: 3,
                    api: "\(ExternalMediaLibraryDispatcher.cloudPrefix)\(provider.rawValue)",
                    isPrivate: store.isPrivacySpaceUnlocked
                )
                store.presentPlayer(
                    from: self,
                    video: video,
                    site: site,
                    lines: [line],
                    initialLineIndex: 0,
                    initialEpisodeIndex: targetIndex
                )
            } else {
                let extLabel = ((file.name as NSString).pathExtension).uppercased()
                let sizeLabel = formatBytes(file.size, fallbackLabel: cat.titleZh)
                let tip = (cat == .subtitle)
                    ? "类型：外挂字幕（\(extLabel.isEmpty ? "SUB" : extLabel)）· \(sizeLabel)\n播放同目录视频时可在播放器「字幕/弹幕」菜单中切换或使用 AI 在线搜索/精译字幕。"
                    : "类型：\(cat.titleZh)文件（\(extLabel.isEmpty ? "FILE" : extLabel)）· \(sizeLabel)"
                let alert = UIAlertController(title: file.name, message: tip, preferredStyle: .alert)
                alert.addAction(UIAlertAction(title: "知道了", style: .default))
                present(alert, animated: true)
            }

        case .mediaCategory(let cat):
            guard case .mediaLibrary(let site, _, _) = mode else { return }
            let next = NetdiskAndMediaBrowserViewController(
                mode: .mediaLibrary(site: site, categoryId: cat.id, title: cat.name)
            )
            navigationController?.pushViewController(next, animated: true)

        case .mediaVideo(let vid):
            guard case .mediaLibrary(let site, _, _) = mode else { return }
            if vid.isBrowsableFolderItem {
                let next = NetdiskAndMediaBrowserViewController(
                    mode: .mediaLibrary(site: site, categoryId: vid.id, title: vid.title),
                    fallbackVideo: vid
                )
                navigationController?.pushViewController(next, animated: true)
            } else {
                let detail = VideoDetailViewController(store: store, site: site, video: vid, autoResumeHistory: nil)
                if let posterCell = collectionView.cellForItem(at: indexPath) as? PosterCardCell {
                    MarcoZoomTransitionHelper.push(detail, on: navigationController, from: { [weak posterCell] in posterCell?.zoomSourceView })
                } else {
                    navigationController?.pushViewController(detail, animated: true)
                }
            }
        }
    }

    public func collectionView(
        _ collectionView: UICollectionView,
        willDisplay cell: UICollectionViewCell,
        forItemAt indexPath: IndexPath
    ) {
        guard hasMore, !isLoadingMore, filterQuery.isEmpty else { return }
        let sections = activeSections
        guard !sections.isEmpty, indexPath.section == sections.count - 1 else { return }
        let lastSectionCount = sections[indexPath.section].items.count
        if indexPath.item >= max(0, lastSectionCount - 4) {
            loadNextPage()
        }
    }

    private func formatBytes(_ bytes: Int64, fallbackLabel: String = "媒体文件") -> String {
        guard bytes > 0 else { return fallbackLabel }
        return ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    // MARK: - Adversarial Simulator Verification Hooks

    public var rightBarButtonItemsCountForTesting: Int {
        navigationItem.rightBarButtonItems?.count ?? 0
    }

    public var hasCustomSpinnerBarButtonForTesting: Bool {
        (navigationItem.rightBarButtonItems ?? []).contains { $0.customView != nil }
    }

    public var isBreadcrumbBarHiddenForTesting: Bool {
        breadcrumbScroll.isHidden || (breadcrumbHeightConstraint?.constant ?? 0) <= 0.5
    }

    public var breadcrumbTitlesForTesting: [String] {
        breadcrumbStack.arrangedSubviews.compactMap { ($0 as? UIButton)?.title(for: .normal) }
    }

    public var displayedSectionTitlesForTesting: [String] {
        activeSections.compactMap(\.title)
    }

    public var displayedItemTitlesForTesting: [String] {
        activeSections.flatMap { $0.items.map(\.displayName) }
    }

    public func injectCloudFilesForTesting(_ files: [PersonalCloudFile]) {
        loadTask?.cancel()
        spinner.stopAnimating()
        cloudFiles = files
        reloadUI()
        view.layoutIfNeeded()
    }

    public func selectFileCategoryForTesting(_ category: NetdiskFileCategory) {
        selectedFileCategory = category
        rebuildNetdiskFileTypeChips()
        updateEmptyBackgroundIfNeeded()
        collectionView.collectionViewLayout.invalidateLayout()
        collectionView.reloadData()
        view.layoutIfNeeded()
    }

    public func applySortModeForTesting(_ mode: NetdiskSortMode) {
        applySortMode(mode)
        view.layoutIfNeeded()
    }
}
