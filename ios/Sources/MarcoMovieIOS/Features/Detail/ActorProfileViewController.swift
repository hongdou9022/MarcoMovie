// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Actor Profile Library (Official HD Rotating Hero, Extended Bio Metrics, Top-Right Avatar Badge & 3-Column Works)

import MarcoIOSCore
import UIKit

// MARK: - Structured Biography Layout Metrics Helper

private enum ActorBiographyLayoutHelper {
    static let bodyFont = UIFont.systemFont(ofSize: 13.5, weight: .regular)
    static let lineSpacing: CGFloat = 4.0

    static var collapsedFourLineMaxHeight: CGFloat {
        ceil(bodyFont.lineHeight * 4.0 + lineSpacing * 3.0) + 2.0
    }

    static func makeAttributedBiography(_ text: String, color: UIColor = MarcoColors.secondaryText) -> NSAttributedString {
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = lineSpacing
        return NSAttributedString(
            string: text,
            attributes: [
                .font: bodyFont,
                .foregroundColor: color,
                .paragraphStyle: paragraph,
            ]
        )
    }

    static func fullRows(for detail: ActorProfileDetail) -> [(symbol: String, label: String, value: String)] {
        var rows: [(String, String, String)] = []
        if !detail.profession.isEmpty {
            rows.append(("person.fill", "身份", detail.profession))
        }
        if !detail.birthday.isEmpty {
            rows.append(("calendar", "出生", detail.birthday))
        }
        if !detail.birthplace.isEmpty {
            rows.append(("mappin.and.ellipse", "出生地", detail.birthplace))
        }
        if !detail.almaMater.isEmpty {
            rows.append(("graduationcap.fill", "毕业院校", detail.almaMater))
        }
        return rows
    }

    static func metricPills(for detail: ActorProfileDetail) -> [(symbol: String, label: String, value: String)] {
        var pills: [(String, String, String)] = []
        if !detail.height.isEmpty {
            pills.append(("ruler", "身高", detail.height))
        }
        if !detail.weight.isEmpty {
            pills.append(("scalemass", "体重", detail.weight))
        }
        if !detail.measurements.isEmpty {
            pills.append(("figure.stand", "三围", detail.measurements))
        }
        if !detail.bloodType.isEmpty {
            pills.append(("drop.fill", "血型", detail.bloodType))
        }
        if !detail.constellation.isEmpty {
            pills.append(("sparkles", "星座", detail.constellation))
        }
        if !detail.mbti.isEmpty {
            pills.append(("person.text.rectangle", "MBTI", detail.mbti))
        }
        return pills
    }

    static func measureBiography(
        displayBio: String,
        hasRealBio: Bool,
        innerWidth: CGFloat,
        isExpanded: Bool
    ) -> (measuredHeight: CGFloat, shouldOfferExpand: Bool) {
        let attr = makeAttributedBiography(displayBio)
        let fullRect = attr.boundingRect(
            with: CGSize(width: max(120, innerWidth), height: 12_000),
            options: [.usesLineFragmentOrigin, .usesFontLeading],
            context: nil
        )
        let fullHeight = ceil(fullRect.height)
        let collapsedLimit = collapsedFourLineMaxHeight
        let shouldOfferExpand = hasRealBio && (fullHeight > collapsedLimit + 2.0)

        if !shouldOfferExpand {
            return (max(20, fullHeight + 4.0), false)
        }
        if isExpanded {
            return (max(20, fullHeight + 6.0), true)
        }
        return (min(fullHeight, collapsedLimit) + 4.0, true)
    }
}

// MARK: - Upper Hero Showcase + Middle Rich Biography + Sort Header Cell

private final class ActorProfileOverviewCell: UICollectionViewCell {
    static let reuseIdentifier = "ActorProfileOverviewCell"

    var onTapShuffleHero: (() -> Void)?
    var onTapToggleBio: (() -> Void)?
    var onSelectSortOrder: ((ActorWorksSortOrder) -> Void)?

    // Upper Hero Showcase
    let heroContainer = UIView()
    private var heroHeightConstraint: NSLayoutConstraint!
    private let monogramBackdropLayer = CAGradientLayer()
    private let monogramLabel = UILabel()
    private let ambientBackdropImageView = UIImageView()
    private let ambientBlurView = UIVisualEffectView(effect: UIBlurEffect(style: .systemChromeMaterialDark))
    private let heroImageView = UIImageView()
    private let topScrimView = MarcoScrimOverlayView(
        colors: [
            UIColor.black.withAlphaComponent(0.50),
            UIColor.black.withAlphaComponent(0.14),
            .clear,
        ],
        locations: [0.0, 0.45, 1.0]
    )
    private let bottomScrimView = MarcoScrimOverlayView(
        colors: [
            .clear,
            UIColor.black.withAlphaComponent(0.45),
            UIColor(red: 0.04, green: 0.05, blue: 0.07, alpha: 0.96),
            UIColor(red: 0.04, green: 0.05, blue: 0.07, alpha: 1.0),
        ],
        locations: [0.0, 0.50, 0.86, 1.0]
    )
    let actorTitleLabel = UILabel()
    let foreignSubtitleLabel = UILabel()
    private let roleBadgeLabel = UILabel()
    private let shuffleHeroButton = UIButton(type: .system)

    // Middle Personal Profile Card
    private let bioCard = UIView()
    private var bioLeadingConstraint: NSLayoutConstraint!
    private var bioTrailingConstraint: NSLayoutConstraint!
    private let bioSectionTitleLabel = UILabel()
    private let metaChipsStack = UIStackView()
    private let metricPillsGridStack = UIStackView()
    let biographyLabel = UILabel()
    let expandBioButton = UIButton(type: .system)

    // Lower Works Header + 3-Option Sort Bar
    private let worksHeaderRow = UIView()
    private var worksHeaderLeadingConstraint: NSLayoutConstraint!
    private var worksHeaderTrailingConstraint: NSLayoutConstraint!
    private let worksTitleLabel = UILabel()
    private let worksCountBadge = UILabel()
    private let sortControl = UISegmentedControl(items: ActorWorksSortOrder.allCases.map(\.title))

    private var currentHeroImage: UIImage?

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        contentView.backgroundColor = .clear

        // 1. Upper Hero Container
        heroContainer.translatesAutoresizingMaskIntoConstraints = false
        heroContainer.backgroundColor = UIColor(red: 0.06, green: 0.07, blue: 0.11, alpha: 1.0)
        heroContainer.clipsToBounds = true
        heroContainer.accessibilityIdentifier = "marco.actor_profile.hero_container"
        contentView.addSubview(heroContainer)

        monogramBackdropLayer.colors = [
            UIColor(red: 0.16, green: 0.22, blue: 0.44, alpha: 1.0).cgColor,
            UIColor(red: 0.06, green: 0.08, blue: 0.14, alpha: 1.0).cgColor,
        ]
        monogramBackdropLayer.startPoint = CGPoint(x: 0.15, y: 0.0)
        monogramBackdropLayer.endPoint = CGPoint(x: 0.85, y: 1.0)
        heroContainer.layer.addSublayer(monogramBackdropLayer)

        monogramLabel.translatesAutoresizingMaskIntoConstraints = false
        monogramLabel.font = UIFont.systemFont(ofSize: 78, weight: .heavy)
        monogramLabel.textColor = UIColor.white.withAlphaComponent(0.22)
        monogramLabel.textAlignment = .center
        heroContainer.addSubview(monogramLabel)

        ambientBackdropImageView.translatesAutoresizingMaskIntoConstraints = false
        ambientBackdropImageView.contentMode = .scaleAspectFill
        ambientBackdropImageView.clipsToBounds = true
        ambientBackdropImageView.isHidden = true
        heroContainer.addSubview(ambientBackdropImageView)

        ambientBlurView.translatesAutoresizingMaskIntoConstraints = false
        ambientBlurView.alpha = 0.88
        ambientBlurView.isHidden = true
        heroContainer.addSubview(ambientBlurView)

        heroImageView.translatesAutoresizingMaskIntoConstraints = false
        heroImageView.contentMode = .scaleAspectFill
        heroImageView.clipsToBounds = true
        heroImageView.accessibilityIdentifier = "marco.actor_profile.hero_image"
        heroContainer.addSubview(heroImageView)

        topScrimView.translatesAutoresizingMaskIntoConstraints = false
        topScrimView.isUserInteractionEnabled = false
        heroContainer.addSubview(topScrimView)

        bottomScrimView.translatesAutoresizingMaskIntoConstraints = false
        bottomScrimView.isUserInteractionEnabled = false
        heroContainer.addSubview(bottomScrimView)

        roleBadgeLabel.translatesAutoresizingMaskIntoConstraints = false
        roleBadgeLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        roleBadgeLabel.textColor = UIColor(red: 0.72, green: 0.86, blue: 1.0, alpha: 1.0)
        roleBadgeLabel.backgroundColor = UIColor(red: 0.16, green: 0.44, blue: 0.88, alpha: 0.34)
        roleBadgeLabel.applyContinuousCorners(8)
        roleBadgeLabel.clipsToBounds = true
        heroContainer.addSubview(roleBadgeLabel)

        actorTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        actorTitleLabel.font = UIFont.systemFont(ofSize: 30, weight: .heavy)
        actorTitleLabel.textColor = .white
        actorTitleLabel.numberOfLines = 2
        actorTitleLabel.layer.shadowColor = UIColor.black.cgColor
        actorTitleLabel.layer.shadowOpacity = 0.65
        actorTitleLabel.layer.shadowRadius = 6
        actorTitleLabel.layer.shadowOffset = CGSize(width: 0, height: 2)
        heroContainer.addSubview(actorTitleLabel)

        foreignSubtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        foreignSubtitleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .medium)
        foreignSubtitleLabel.textColor = UIColor.white.withAlphaComponent(0.78)
        foreignSubtitleLabel.numberOfLines = 1
        foreignSubtitleLabel.accessibilityIdentifier = "marco.actor_profile.hero_subtitle"
        heroContainer.addSubview(foreignSubtitleLabel)

        shuffleHeroButton.translatesAutoresizingMaskIntoConstraints = false
        shuffleHeroButton.setImage(MarcoSymbols.image("arrow.triangle.2.circlepath", pointSize: 11.5, weight: .bold), for: .normal)
        shuffleHeroButton.setTitle(" 换张形象照", for: .normal)
        shuffleHeroButton.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        shuffleHeroButton.tintColor = .white
        shuffleHeroButton.setTitleColor(.white, for: .normal)
        shuffleHeroButton.backgroundColor = UIColor.white.withAlphaComponent(0.16)
        shuffleHeroButton.contentEdgeInsets = UIEdgeInsets(top: 6, left: 11, bottom: 6, right: 11)
        shuffleHeroButton.applyContinuousCorners(14)
        shuffleHeroButton.applyHairlineBorder(color: UIColor.white.withAlphaComponent(0.24))
        shuffleHeroButton.accessibilityIdentifier = "marco.actor_profile.shuffle_hero_button"
        shuffleHeroButton.addAction(UIAction { [weak self] _ in
            MarcoHaptics.selection()
            self?.onTapShuffleHero?()
        }, for: .touchUpInside)
        heroContainer.addSubview(shuffleHeroButton)

        // 2. Middle Biography & Extended Personal Metrics Card
        bioCard.translatesAutoresizingMaskIntoConstraints = false
        bioCard.backgroundColor = MarcoColors.cardSurface
        bioCard.applyContinuousCorners(18)
        bioCard.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        bioCard.accessibilityIdentifier = "marco.actor_profile.bio_card"
        contentView.addSubview(bioCard)

        bioSectionTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        bioSectionTitleLabel.text = "个人资料"
        bioSectionTitleLabel.font = UIFont.systemFont(ofSize: 16, weight: .bold)
        bioSectionTitleLabel.textColor = MarcoColors.primaryText
        bioCard.addSubview(bioSectionTitleLabel)

        let bioBodyStack = UIStackView()
        bioBodyStack.translatesAutoresizingMaskIntoConstraints = false
        bioBodyStack.axis = .vertical
        bioBodyStack.spacing = 10
        bioCard.addSubview(bioBodyStack)

        metaChipsStack.axis = .vertical
        metaChipsStack.spacing = 6
        bioBodyStack.addArrangedSubview(metaChipsStack)

        metricPillsGridStack.axis = .vertical
        metricPillsGridStack.spacing = 6
        metricPillsGridStack.accessibilityIdentifier = "marco.actor_profile.metrics_grid"
        bioBodyStack.addArrangedSubview(metricPillsGridStack)

        biographyLabel.font = ActorBiographyLayoutHelper.bodyFont
        biographyLabel.textColor = MarcoColors.secondaryText
        biographyLabel.numberOfLines = 4
        biographyLabel.accessibilityIdentifier = "marco.actor_profile.biography_label"
        bioBodyStack.addArrangedSubview(biographyLabel)

        expandBioButton.translatesAutoresizingMaskIntoConstraints = false
        expandBioButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        expandBioButton.setTitleColor(MarcoColors.accentTint, for: .normal)
        expandBioButton.contentHorizontalAlignment = .leading
        expandBioButton.accessibilityIdentifier = "marco.actor_profile.expand_bio_button"
        expandBioButton.heightAnchor.constraint(equalToConstant: 26).isActive = true
        expandBioButton.addAction(UIAction { [weak self] _ in
            MarcoHaptics.light()
            self?.onTapToggleBio?()
        }, for: .touchUpInside)
        bioBodyStack.addArrangedSubview(expandBioButton)

        // 3. Works Poster Wall Header + Sort Control
        worksHeaderRow.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(worksHeaderRow)

        worksTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        worksTitleLabel.text = "个人作品"
        worksTitleLabel.font = MarcoTypography.sectionHeader
        worksTitleLabel.textColor = MarcoColors.primaryText
        worksHeaderRow.addSubview(worksTitleLabel)

        worksCountBadge.translatesAutoresizingMaskIntoConstraints = false
        worksCountBadge.font = MarcoTypography.monospacedDigits(size: 12.5, weight: .semibold, textStyle: .caption1)
        worksCountBadge.textColor = MarcoColors.tertiaryText
        worksHeaderRow.addSubview(worksCountBadge)

        sortControl.translatesAutoresizingMaskIntoConstraints = false
        sortControl.selectedSegmentIndex = 0
        sortControl.accessibilityIdentifier = "marco.actor_profile.sort_control"
        sortControl.addAction(UIAction { [weak self] _ in
            guard let self = self else { return }
            let all = ActorWorksSortOrder.allCases
            let idx = max(0, min(all.count - 1, self.sortControl.selectedSegmentIndex))
            MarcoHaptics.selection()
            self.onSelectSortOrder?(all[idx])
        }, for: .valueChanged)
        worksHeaderRow.addSubview(sortControl)

        heroHeightConstraint = heroContainer.heightAnchor.constraint(equalToConstant: 420)
        bioLeadingConstraint = bioCard.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16)
        bioTrailingConstraint = bioCard.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16)
        worksHeaderLeadingConstraint = worksHeaderRow.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16)
        worksHeaderTrailingConstraint = worksHeaderRow.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16)

        NSLayoutConstraint.activate([
            heroContainer.topAnchor.constraint(equalTo: contentView.topAnchor),
            heroContainer.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            heroContainer.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            heroHeightConstraint,

            monogramLabel.centerXAnchor.constraint(equalTo: heroContainer.centerXAnchor),
            monogramLabel.centerYAnchor.constraint(equalTo: heroContainer.centerYAnchor, constant: -18),

            ambientBackdropImageView.topAnchor.constraint(equalTo: heroContainer.topAnchor),
            ambientBackdropImageView.leadingAnchor.constraint(equalTo: heroContainer.leadingAnchor),
            ambientBackdropImageView.trailingAnchor.constraint(equalTo: heroContainer.trailingAnchor),
            ambientBackdropImageView.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor),

            ambientBlurView.topAnchor.constraint(equalTo: heroContainer.topAnchor),
            ambientBlurView.leadingAnchor.constraint(equalTo: heroContainer.leadingAnchor),
            ambientBlurView.trailingAnchor.constraint(equalTo: heroContainer.trailingAnchor),
            ambientBlurView.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor),

            heroImageView.topAnchor.constraint(equalTo: heroContainer.topAnchor),
            heroImageView.leadingAnchor.constraint(equalTo: heroContainer.leadingAnchor),
            heroImageView.trailingAnchor.constraint(equalTo: heroContainer.trailingAnchor),
            heroImageView.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor),

            topScrimView.topAnchor.constraint(equalTo: heroContainer.topAnchor),
            topScrimView.leadingAnchor.constraint(equalTo: heroContainer.leadingAnchor),
            topScrimView.trailingAnchor.constraint(equalTo: heroContainer.trailingAnchor),
            topScrimView.heightAnchor.constraint(equalToConstant: 112),

            bottomScrimView.leadingAnchor.constraint(equalTo: heroContainer.leadingAnchor),
            bottomScrimView.trailingAnchor.constraint(equalTo: heroContainer.trailingAnchor),
            bottomScrimView.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor),
            bottomScrimView.heightAnchor.constraint(equalTo: heroContainer.heightAnchor, multiplier: 0.56),

            roleBadgeLabel.leadingAnchor.constraint(equalTo: actorTitleLabel.leadingAnchor),
            roleBadgeLabel.bottomAnchor.constraint(equalTo: actorTitleLabel.topAnchor, constant: -8),
            roleBadgeLabel.heightAnchor.constraint(equalToConstant: 22),

            actorTitleLabel.leadingAnchor.constraint(equalTo: heroContainer.safeAreaLayoutGuide.leadingAnchor, constant: 18),
            actorTitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: shuffleHeroButton.leadingAnchor, constant: -12),
            actorTitleLabel.bottomAnchor.constraint(equalTo: foreignSubtitleLabel.topAnchor, constant: -3),

            foreignSubtitleLabel.leadingAnchor.constraint(equalTo: actorTitleLabel.leadingAnchor),
            foreignSubtitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: shuffleHeroButton.leadingAnchor, constant: -12),
            foreignSubtitleLabel.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor, constant: -16),

            shuffleHeroButton.trailingAnchor.constraint(equalTo: heroContainer.safeAreaLayoutGuide.trailingAnchor, constant: -18),
            shuffleHeroButton.bottomAnchor.constraint(equalTo: heroContainer.bottomAnchor, constant: -18),

            bioCard.topAnchor.constraint(equalTo: heroContainer.bottomAnchor, constant: 10),
            bioLeadingConstraint,
            bioTrailingConstraint,

            bioSectionTitleLabel.topAnchor.constraint(equalTo: bioCard.topAnchor, constant: 15),
            bioSectionTitleLabel.leadingAnchor.constraint(equalTo: bioCard.leadingAnchor, constant: 16),
            bioSectionTitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: bioCard.trailingAnchor, constant: -16),

            bioBodyStack.topAnchor.constraint(equalTo: bioSectionTitleLabel.bottomAnchor, constant: 12),
            bioBodyStack.leadingAnchor.constraint(equalTo: bioCard.leadingAnchor, constant: 16),
            bioBodyStack.trailingAnchor.constraint(equalTo: bioCard.trailingAnchor, constant: -16),
            bioBodyStack.bottomAnchor.constraint(equalTo: bioCard.bottomAnchor, constant: -15),

            worksHeaderRow.topAnchor.constraint(equalTo: bioCard.bottomAnchor, constant: 20),
            worksHeaderLeadingConstraint,
            worksHeaderTrailingConstraint,
            worksHeaderRow.heightAnchor.constraint(equalToConstant: 38),

            worksTitleLabel.leadingAnchor.constraint(equalTo: worksHeaderRow.leadingAnchor),
            worksTitleLabel.centerYAnchor.constraint(equalTo: worksHeaderRow.centerYAnchor),

            worksCountBadge.leadingAnchor.constraint(equalTo: worksTitleLabel.trailingAnchor, constant: 6),
            worksCountBadge.centerYAnchor.constraint(equalTo: worksHeaderRow.centerYAnchor),

            sortControl.trailingAnchor.constraint(equalTo: worksHeaderRow.trailingAnchor),
            sortControl.centerYAnchor.constraint(equalTo: worksHeaderRow.centerYAnchor),
            sortControl.leadingAnchor.constraint(greaterThanOrEqualTo: worksCountBadge.trailingAnchor, constant: 10),
        ])
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        monogramBackdropLayer.frame = heroContainer.bounds
        CATransaction.commit()
        applyAdaptiveHeroFraming()
    }

    func configure(
        detail: ActorProfileDetail,
        containerWidth: CGFloat,
        heroHeight: CGFloat,
        horizontalMargin: CGFloat,
        heroImage: UIImage?,
        canShuffleHero: Bool,
        isBioExpanded: Bool,
        sortOrder: ActorWorksSortOrder,
        isLoading: Bool
    ) {
        if abs(heroHeightConstraint.constant - heroHeight) > 0.5 {
            heroHeightConstraint.constant = heroHeight
        }
        bioLeadingConstraint.constant = horizontalMargin
        bioTrailingConstraint.constant = -horizontalMargin
        worksHeaderLeadingConstraint.constant = horizontalMargin
        worksHeaderTrailingConstraint.constant = -horizontalMargin

        actorTitleLabel.text = detail.actorName
        monogramLabel.text = detail.actorName.first.map { String($0).uppercased() } ?? "★"

        let profText = detail.profession.isEmpty ? "演职员" : detail.profession
        roleBadgeLabel.text = "  \(profText)  "

        let formattedSubtitle = ActorProfileService.displaySubtitle(for: detail)
        if !formattedSubtitle.isEmpty {
            foreignSubtitleLabel.text = formattedSubtitle
        } else if !detail.birthplace.isEmpty {
            foreignSubtitleLabel.text = detail.birthplace
        } else {
            foreignSubtitleLabel.text = isLoading ? "正在同步高清资料与作品库…" : "演职员档案"
        }

        updateHero(heroImage, canShuffleHero: canShuffleHero)

        // 1. Rebuild structured full-width metadata rows (身份 / 出生 / 出生地 / 毕业院校)
        for v in metaChipsStack.arrangedSubviews {
            metaChipsStack.removeArrangedSubview(v)
            v.removeFromSuperview()
        }
        let rows = ActorBiographyLayoutHelper.fullRows(for: detail)
        for pair in rows {
            metaChipsStack.addArrangedSubview(Self.makeMetaRow(symbol: pair.symbol, label: pair.label, value: pair.value))
        }
        metaChipsStack.isHidden = rows.isEmpty

        // 2. Rebuild 2-column compact metric pills grid (身高 / 体重 / 三围 / 血型 / 星座 / MBTI)
        for v in metricPillsGridStack.arrangedSubviews {
            metricPillsGridStack.removeArrangedSubview(v)
            v.removeFromSuperview()
        }
        let pills = ActorBiographyLayoutHelper.metricPills(for: detail)
        if !pills.isEmpty {
            var idx = 0
            while idx < pills.count {
                let rowStack = UIStackView()
                rowStack.axis = .horizontal
                rowStack.distribution = .fillEqually
                rowStack.spacing = 8
                rowStack.translatesAutoresizingMaskIntoConstraints = false
                rowStack.heightAnchor.constraint(equalToConstant: 30).isActive = true

                let left = pills[idx]
                rowStack.addArrangedSubview(Self.makeMetricPill(symbol: left.symbol, label: left.label, value: left.value))
                if idx + 1 < pills.count {
                    let right = pills[idx + 1]
                    rowStack.addArrangedSubview(Self.makeMetricPill(symbol: right.symbol, label: right.label, value: right.value))
                } else {
                    let spacer = UIView()
                    spacer.backgroundColor = .clear
                    rowStack.addArrangedSubview(spacer)
                }
                metricPillsGridStack.addArrangedSubview(rowStack)
                idx += 2
            }
            metricPillsGridStack.isHidden = false
        } else {
            metricPillsGridStack.isHidden = true
        }

        // 3. Biography + exact measured overflow detection (never clips multi-paragraph bios without an expand button!)
        let bioText = detail.biography.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayBio: String
        if !bioText.isEmpty {
            displayBio = bioText
        } else if isLoading {
            displayBio = "正在检索演员个人简介与代表作品…"
        } else {
            displayBio = "暂无更多文字简介，可在下方按时间、热度或评分浏览参演作品。"
        }

        let bioInnerW = max(140, containerWidth - horizontalMargin * 2 - 32)
        let (_, shouldOfferExpand) = ActorBiographyLayoutHelper.measureBiography(
            displayBio: displayBio,
            hasRealBio: !bioText.isEmpty,
            innerWidth: bioInnerW,
            isExpanded: isBioExpanded
        )

        biographyLabel.attributedText = ActorBiographyLayoutHelper.makeAttributedBiography(displayBio)
        biographyLabel.numberOfLines = (!shouldOfferExpand || isBioExpanded) ? 0 : 4

        expandBioButton.isHidden = !shouldOfferExpand
        expandBioButton.setTitle(isBioExpanded ? "收起简介 ▲" : "展开全部简介 ▼", for: .normal)

        worksCountBadge.text = detail.works.isEmpty ? "" : "\(detail.works.count)"
        if let idx = ActorWorksSortOrder.allCases.firstIndex(of: sortOrder), sortControl.selectedSegmentIndex != idx {
            sortControl.selectedSegmentIndex = idx
        }
    }

    /// Adapts how the HD portrait or character still fills the hero viewport:
    /// - Vertical portrait inside wide landscape/tablet viewport (`boxAspect > 1.25 && imgAspect < 0.92`) activates
    ///   dual-layer blurred cinema backdrop + sharp centered portrait so faces are never chopped off.
    /// - Matched orientation uses full-bleed `.scaleAspectFill` with top-weighted `contentsRect` headroom bias.
    func updateHero(_ heroImage: UIImage?, canShuffleHero: Bool) {
        shuffleHeroButton.isHidden = !canShuffleHero

        currentHeroImage = heroImage
        if let img = heroImage {
            heroImageView.image = img
            heroImageView.isHidden = false
            monogramLabel.isHidden = true
            applyAdaptiveHeroFraming()
        } else {
            heroImageView.image = nil
            heroImageView.isHidden = true
            ambientBackdropImageView.image = nil
            ambientBackdropImageView.isHidden = true
            ambientBlurView.isHidden = true
            monogramLabel.isHidden = false
        }
    }

    private func applyAdaptiveHeroFraming() {
        guard let img = currentHeroImage else { return }
        let boxW = max(1, heroContainer.bounds.width)
        let boxH = max(1, heroContainer.bounds.height)
        let boxAspect = boxW / boxH
        let imgW = max(1, img.size.width)
        let imgH = max(1, img.size.height)
        let imgAspect = imgW / imgH

        if boxAspect > 1.25 && imgAspect < 0.92 {
            ambientBackdropImageView.image = img
            ambientBackdropImageView.isHidden = false
            ambientBlurView.isHidden = false
            heroImageView.contentMode = .scaleAspectFit
            heroImageView.layer.contentsRect = CGRect(x: 0, y: 0, width: 1, height: 1)
        } else {
            ambientBackdropImageView.isHidden = true
            ambientBlurView.isHidden = true
            heroImageView.contentMode = .scaleAspectFill
            if imgAspect < boxAspect {
                let visibleHeightRatio = min(1.0, max(0.35, imgAspect / boxAspect))
                let topOffset = max(0.0, (1.0 - visibleHeightRatio) * 0.14)
                heroImageView.layer.contentsRect = CGRect(x: 0, y: topOffset, width: 1.0, height: visibleHeightRatio)
            } else {
                heroImageView.layer.contentsRect = CGRect(x: 0, y: 0, width: 1, height: 1)
            }
        }
    }

    private static func makeMetaRow(symbol: String, label: String, value: String) -> UIView {
        let row = UIStackView()
        row.axis = .horizontal
        row.alignment = .top
        row.spacing = 8

        let icon = UIImageView(
            image: MarcoSymbols.image(
                symbol,
                pointSize: 12,
                weight: .semibold,
                hierarchicalColor: MarcoColors.accentTint
            )
        )
        icon.contentMode = .scaleAspectFit
        icon.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            icon.widthAnchor.constraint(equalToConstant: 16),
            icon.heightAnchor.constraint(equalToConstant: 18),
        ])

        let keyLbl = UILabel()
        keyLbl.text = "\(label)："
        keyLbl.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        keyLbl.textColor = MarcoColors.tertiaryText
        keyLbl.setContentHuggingPriority(.required, for: .horizontal)
        keyLbl.setContentCompressionResistancePriority(.required, for: .horizontal)

        let valLbl = UILabel()
        valLbl.text = value
        valLbl.font = UIFont.systemFont(ofSize: 12.5, weight: .medium)
        valLbl.textColor = MarcoColors.primaryText
        valLbl.numberOfLines = 2

        row.addArrangedSubview(icon)
        row.addArrangedSubview(keyLbl)
        row.addArrangedSubview(valLbl)
        return row
    }

    private static func makeMetricPill(symbol: String, label: String, value: String) -> UIView {
        let pill = UIView()
        pill.backgroundColor = UIColor.white.withAlphaComponent(0.05)
        pill.applyContinuousCorners(9)
        pill.applyHairlineBorder(color: UIColor.white.withAlphaComponent(0.09))

        let icon = UIImageView(
            image: MarcoSymbols.image(
                symbol,
                pointSize: 11,
                weight: .semibold,
                hierarchicalColor: MarcoColors.accentTint
            )
        )
        icon.contentMode = .scaleAspectFit
        icon.translatesAutoresizingMaskIntoConstraints = false

        let keyLbl = UILabel()
        keyLbl.translatesAutoresizingMaskIntoConstraints = false
        keyLbl.text = label
        keyLbl.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        keyLbl.textColor = MarcoColors.tertiaryText
        keyLbl.setContentHuggingPriority(.required, for: .horizontal)
        keyLbl.setContentCompressionResistancePriority(.required, for: .horizontal)

        let valLbl = UILabel()
        valLbl.translatesAutoresizingMaskIntoConstraints = false
        valLbl.text = value
        valLbl.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        valLbl.textColor = MarcoColors.primaryText
        valLbl.lineBreakMode = .byTruncatingTail

        pill.addSubview(icon)
        pill.addSubview(keyLbl)
        pill.addSubview(valLbl)

        NSLayoutConstraint.activate([
            icon.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 9),
            icon.centerYAnchor.constraint(equalTo: pill.centerYAnchor),
            icon.widthAnchor.constraint(equalToConstant: 14),
            icon.heightAnchor.constraint(equalToConstant: 14),

            keyLbl.leadingAnchor.constraint(equalTo: icon.trailingAnchor, constant: 5),
            keyLbl.centerYAnchor.constraint(equalTo: pill.centerYAnchor),

            valLbl.leadingAnchor.constraint(equalTo: keyLbl.trailingAnchor, constant: 6),
            valLbl.trailingAnchor.constraint(lessThanOrEqualTo: pill.trailingAnchor, constant: -8),
            valLbl.centerYAnchor.constraint(equalTo: pill.centerYAnchor),
        ])
        return pill
    }
}

// MARK: - Empty Filmography Placeholder Cell

private final class ActorWorksEmptyStateCell: UICollectionViewCell {
    static let reuseIdentifier = "ActorWorksEmptyStateCell"
    private let messageLabel = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        let card = UIView()
        card.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(16)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        contentView.addSubview(card)

        messageLabel.translatesAutoresizingMaskIntoConstraints = false
        messageLabel.font = UIFont.systemFont(ofSize: 13, weight: .medium)
        messageLabel.textColor = MarcoColors.secondaryText
        messageLabel.textAlignment = .center
        messageLabel.numberOfLines = 0
        card.addSubview(messageLabel)

        NSLayoutConstraint.activate([
            card.topAnchor.constraint(equalTo: contentView.topAnchor),
            card.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            card.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            card.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),
            card.heightAnchor.constraint(greaterThanOrEqualToConstant: 88),

            messageLabel.topAnchor.constraint(equalTo: card.topAnchor, constant: 18),
            messageLabel.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 16),
            messageLabel.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -16),
            messageLabel.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -18),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(text: String) {
        messageLabel.text = text
    }
}

// MARK: - Actor Profile Library View Controller

public final class ActorProfileViewController: UIViewController, UICollectionViewDataSource, UICollectionViewDelegate, UICollectionViewDataSourcePrefetching, UIGestureRecognizerDelegate {
    private let store: AppStateStore
    private let seedMember: CastMember
    private let originSite: CmsSite?
    private let localCatalogVideos: [CmsVideo]
    private let isPrivateContext: Bool
    private let onSearchQuery: ((String) -> Void)?

    private var collectionView: UICollectionView!
    private let floatingBackButton = UIButton(type: .system)

    // Top-Right Floating Actor Avatar Badge + Name (replaces old centered text bar on downward scroll)
    private let floatingActorBadgePill = UIVisualEffectView(effect: UIBlurEffect(style: .systemThinMaterialDark))
    private let floatingAvatarContainer = UIView()
    private let floatingAvatarMonogramLabel = UILabel()
    private let floatingAvatarImageView = UIImageView()
    private let floatingTitleLabel = UILabel()

    private var measuredOverview: (width: CGFloat, height: CGFloat, expanded: Bool, result: CGFloat)?
    private var lastBadgeProgress: CGFloat?
    private var workCards: [Int: PosterCardModel] = [:]
    private var profileDetail: ActorProfileDetail {
        didSet { measuredOverview = nil }
    }
    private var sortedWorks: [ActorFilmographyItem] = [] {
        didSet { workCards.removeAll(keepingCapacity: true) }
    }
    private var sortOrder: ActorWorksSortOrder = .popularity
    private var isBioExpanded: Bool = false
    private var isLoadingProfile: Bool = true

    private var selectedHeroPhoto: ActorHeroPhoto?
    private var loadedHeroImage: UIImage?
    private var loadedBadgeAvatarImage: UIImage?
    private var failedHeroUrls = Set<String>()
    private var lastHeroOrientationIsLandscape: Bool?
    private var pendingOrientationRelayout: Bool = false
    private let autoLoadOnMount: Bool

    private var profileLoadTask: Task<Void, Never>?
    private var heroImageTask: Task<Void, Never>?
    private var avatarBadgeTask: Task<Void, Never>?
    private weak var previousPopGestureDelegate: UIGestureRecognizerDelegate?

    public init(
        store: AppStateStore = .shared,
        member: CastMember,
        originSite: CmsSite? = nil,
        localCatalogVideos: [CmsVideo] = [],
        isPrivate: Bool = false,
        autoLoadOnMount: Bool = true,
        onSearchQuery: ((String) -> Void)? = nil
    ) {
        self.store = store
        self.seedMember = member
        self.originSite = originSite
        self.localCatalogVideos = localCatalogVideos
        self.isPrivateContext = isPrivate || store.isPrivacySpaceUnlocked || (originSite?.isEffectivelyPrivate == true)
        self.autoLoadOnMount = autoLoadOnMount
        self.onSearchQuery = onSearchQuery

        let effectivePrivate = isPrivate || store.isPrivacySpaceUnlocked || (originSite?.isEffectivelyPrivate == true)
        let seedPhotos: [ActorHeroPhoto] = {
            guard !effectivePrivate else { return [] }
            let hd = ActorProfileService.upgradeToHdPhotoUrl(member.avatarUrl, forHero: true)
            return hd.isEmpty ? [] : [ActorHeroPhoto(url: hd, width: 720, height: 1020, source: "seed")]
        }()
        let seedWorks = ActorProfileService.extractLocalCatalogWorks(forActorName: member.name, from: localCatalogVideos)
        self.profileDetail = ActorProfileDetail(
            actorName: member.name,
            profession: member.role.isEmpty ? "演员" : ActorProfileService.sanitizeChineseWorkRole(member.role),
            avatarUrl: effectivePrivate ? "" : CastAvatarService.normalizePortraitUrl(member.avatarUrl),
            heroPhotos: seedPhotos,
            works: seedWorks
        )
        self.sortedWorks = ActorProfileService.sortWorks(seedWorks, by: .popularity)
        super.init(nibName: nil, bundle: nil)
        if #available(iOS 18.0, *) {
            preferredTransition = nil
        }
    }

    @available(*, unavailable)
    public required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        profileLoadTask?.cancel()
        heroImageTask?.cancel()
        avatarBadgeTask?.cancel()
    }

    // MARK: - Lifecycle

    public override func viewDidLoad() {
        super.viewDidLoad()
        overrideUserInterfaceStyle = .dark
        view.backgroundColor = MarcoColors.canvasBackground
        view.accessibilityIdentifier = "marco.actor_profile.root"
        navigationItem.largeTitleDisplayMode = .never
        navigationItem.backButtonTitle = "返回"
        navigationItem.backButtonDisplayMode = .minimal
        // Hard-disable system back button item so even during transitions or standalone nav hosts
        // a second system back button never stacks above `floatingBackButton`.
        navigationItem.hidesBackButton = true
        navigationItem.leftBarButtonItems = []
        navigationController?.setNavigationBarHidden(true, animated: false)

        setupCollectionView()
        setupFloatingTopControls()

        if autoLoadOnMount {
            if !profileDetail.avatarUrl.isEmpty {
                loadFloatingBadgeAvatar(from: profileDetail.avatarUrl)
            }
            if !profileDetail.heroPhotos.isEmpty {
                pickAndLoadAdaptiveHeroPhoto(forceRotate: false)
            }
            startFetchingFullActorProfile()
        }
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        navigationController?.setNavigationBarHidden(true, animated: animated)
    }

    public override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if let nav = navigationController {
            if nav.topViewController === self && !nav.isNavigationBarHidden {
                nav.setNavigationBarHidden(true, animated: false)
            }
            if MarcoInteractivePopCoordinator.hasInstalledDelegate(on: nav) {
                MarcoInteractivePopCoordinator.ensureActive(on: nav)
            } else if let popGesture = nav.interactivePopGestureRecognizer {
                if popGesture.delegate !== self {
                    previousPopGestureDelegate = popGesture.delegate
                    popGesture.delegate = self
                }
                popGesture.isEnabled = nav.viewControllers.count > 1
            }
        }
    }

    public override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        if let nav = navigationController,
           let prev = previousPopGestureDelegate,
           nav.interactivePopGestureRecognizer?.delegate === self
        {
            nav.interactivePopGestureRecognizer?.delegate = prev
        }
    }

    public override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let viewport = currentHeroViewportSize()
        let isLandscapeViewport = (viewport.width / max(1, viewport.height)) >= 1.08
        if let last = lastHeroOrientationIsLandscape, last != isLandscapeViewport {
            lastHeroOrientationIsLandscape = isLandscapeViewport
            guard !pendingOrientationRelayout else { return }
            pendingOrientationRelayout = true
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.pendingOrientationRelayout = false
                if self.autoLoadOnMount && self.profileDetail.heroPhotos.count > 1 {
                    self.pickAndLoadAdaptiveHeroPhoto(forceRotate: false)
                }
                guard self.isViewLoaded else { return }
                UIView.performWithoutAnimation {
                    self.collectionView.collectionViewLayout.invalidateLayout()
                    self.collectionView.reloadData()
                }
            }
        } else if lastHeroOrientationIsLandscape == nil {
            lastHeroOrientationIsLandscape = isLandscapeViewport
        }
    }

    public func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        (navigationController?.viewControllers.count ?? 0) > 1
    }

    // MARK: - Layout & Subviews

    private func currentHorizontalMargin(for containerWidth: CGFloat? = nil) -> CGFloat {
        let w = containerWidth ?? (view.bounds.width > 1 ? view.bounds.width : UIScreen.main.bounds.width)
        if w >= 900 { return 32 }
        if w >= 640 { return 24 }
        return 16
    }

    /// Computes the upper Hero display area dimensions adapted to the active device's screen size & posture.
    private func currentHeroViewportSize(for targetSize: CGSize? = nil) -> CGSize {
        let boundsSize = targetSize ?? (view.bounds.width > 1 ? view.bounds.size : UIScreen.main.bounds.size)
        let w = max(320, boundsSize.width)
        let h = max(320, boundsSize.height)

        let heroH: CGFloat
        if w > h && h < 500 {
            heroH = min(max(round(h * 0.66), 220), 300)
        } else if w >= 640 {
            heroH = w >= h
                ? min(max(round(w * 0.44), 340), 470)
                : min(max(round(w * 0.60), 390), 520)
        } else {
            heroH = min(max(round(w * 1.15), 370), round(h * 0.56))
        }
        return CGSize(width: w, height: heroH)
    }

    /// Pure deterministic height calculator for Section 0 (Hero + Rich Bio Card + Works Sort Header) so
    /// `UICollectionViewCompositionalLayout` uses `.absolute` sizing with zero self-sizing solver churn.
    private func computeOverviewSectionHeight(for containerWidth: CGFloat) -> CGFloat {
        let w = max(320, containerWidth)
        let refH = view.bounds.height > 1 ? view.bounds.height : UIScreen.main.bounds.height
        if let cached = measuredOverview, cached.width == w, cached.height == refH,
           cached.expanded == isBioExpanded { return cached.result }
        let heroH = currentHeroViewportSize(for: CGSize(width: w, height: refH)).height
        let margin = currentHorizontalMargin(for: w)
        let bioInnerW = max(140, w - margin * 2 - 32)

        var stackBlockHeights: [CGFloat] = []

        // 1. Full-width structured rows (身份 / 出生 / 出生地 / 毕业院校)
        let fullRows = ActorBiographyLayoutHelper.fullRows(for: profileDetail)
        if !fullRows.isEmpty {
            let metaFont = UIFont.systemFont(ofSize: 12.5, weight: .medium)
            let keyFont = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
            var rowsHeight: CGFloat = 0
            for pair in fullRows {
                let keyWidth = ceil(("\(pair.label)：" as NSString).size(withAttributes: [.font: keyFont]).width)
                let availValW = max(80, bioInnerW - 16 - 16 - keyWidth)
                let rect = (pair.value as NSString).boundingRect(
                    with: CGSize(width: availValW, height: 42),
                    options: [.usesLineFragmentOrigin, .usesFontLeading],
                    attributes: [.font: metaFont],
                    context: nil
                )
                rowsHeight += max(18, ceil(rect.height))
            }
            rowsHeight += CGFloat(max(0, fullRows.count - 1)) * 6
            stackBlockHeights.append(rowsHeight)
        }

        // 2. 2-column compact metric pills grid (身高 / 体重 / 三围 / 血型 / 星座 / MBTI)
        let pills = ActorBiographyLayoutHelper.metricPills(for: profileDetail)
        if !pills.isEmpty {
            let pillRowCount = (pills.count + 1) / 2
            let pillsHeight = CGFloat(pillRowCount) * 30 + CGFloat(max(0, pillRowCount - 1)) * 6
            stackBlockHeights.append(pillsHeight)
        }

        // 3. Biography + optional Expand button
        let bioText = profileDetail.biography.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayBio: String
        if !bioText.isEmpty {
            displayBio = bioText
        } else if isLoadingProfile {
            displayBio = "正在检索演员个人简介与代表作品…"
        } else {
            displayBio = "暂无更多文字简介，可在下方按时间、热度或评分浏览参演作品。"
        }

        let (measuredBioH, shouldOfferExpand) = ActorBiographyLayoutHelper.measureBiography(
            displayBio: displayBio,
            hasRealBio: !bioText.isEmpty,
            innerWidth: bioInnerW,
            isExpanded: isBioExpanded
        )
        stackBlockHeights.append(measuredBioH)
        if shouldOfferExpand {
            stackBlockHeights.append(26)
        }

        let stackTotalH = stackBlockHeights.reduce(0, +) + CGFloat(max(0, stackBlockHeights.count - 1)) * 10
        // bioCard = 15 (top) + 21 (title) + 12 (gap) + stackTotalH + 15 (bottom)
        let bioCardH = 15 + 21 + 12 + stackTotalH + 15
        // total = heroH + 10 (bioCard top) + bioCardH + 20 (worksHeader top) + 38 (worksHeader) + 10 (bottom breathing)
        let result = heroH + 10 + bioCardH + 20 + 38 + 10
        measuredOverview = (w, refH, isBioExpanded, result)
        return result
    }

    private func setupCollectionView() {
        let layout = UICollectionViewCompositionalLayout { [weak self] sectionIndex, env in
            guard let self = self else { return nil }
            let containerW = env.container.effectiveContentSize.width
            let margin = self.currentHorizontalMargin(for: containerW)

            if sectionIndex == 0 {
                let overviewH = self.computeOverviewSectionHeight(for: containerW)
                let itemSize = NSCollectionLayoutSize(
                    widthDimension: .fractionalWidth(1.0),
                    heightDimension: .absolute(overviewH)
                )
                let item = NSCollectionLayoutItem(layoutSize: itemSize)
                let group = NSCollectionLayoutGroup.horizontal(layoutSize: itemSize, subitems: [item])
                let section = NSCollectionLayoutSection(group: group)
                section.contentInsets = .zero
                return section
            }

            if self.sortedWorks.isEmpty {
                let emptySize = NSCollectionLayoutSize(
                    widthDimension: .fractionalWidth(1.0),
                    heightDimension: .absolute(104)
                )
                let item = NSCollectionLayoutItem(layoutSize: emptySize)
                let group = NSCollectionLayoutGroup.horizontal(layoutSize: emptySize, subitems: [item])
                let section = NSCollectionLayoutSection(group: group)
                section.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: margin, bottom: 36, trailing: margin)
                return section
            }

            let interItemSpacing: CGFloat = containerW >= 640 ? 16 : 10
            let availableW = max(180, containerW - margin * 2 - interItemSpacing * 2)
            let cardW = floor(availableW / 3.0)
            let footerH = PosterCardCell.recommendedFooterHeight(isPad: UIDevice.current.userInterfaceIdiom == .pad)
            let cardH = ceil(cardW * 1.50 + footerH)

            let itemSize = NSCollectionLayoutSize(
                widthDimension: .fractionalWidth(1.0 / 3.0),
                heightDimension: .absolute(cardH)
            )
            let item = NSCollectionLayoutItem(layoutSize: itemSize)
            let groupSize = NSCollectionLayoutSize(
                widthDimension: .fractionalWidth(1.0),
                heightDimension: .absolute(cardH)
            )
            let group = NSCollectionLayoutGroup.horizontal(layoutSize: groupSize, subitem: item, count: 3)
            group.interItemSpacing = .fixed(interItemSpacing)

            let section = NSCollectionLayoutSection(group: group)
            section.interGroupSpacing = containerW >= 640 ? 20 : 16
            section.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: margin, bottom: 40, trailing: margin)
            return section
        }

        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        collectionView.backgroundColor = .clear
        collectionView.contentInsetAdjustmentBehavior = .never
        collectionView.alwaysBounceVertical = true
        collectionView.dataSource = self
        collectionView.prefetchDataSource = self
        collectionView.delegate = self
        collectionView.accessibilityIdentifier = "marco.actor_profile.collection_view"
        collectionView.register(ActorProfileOverviewCell.self, forCellWithReuseIdentifier: ActorProfileOverviewCell.reuseIdentifier)
        collectionView.register(PosterCardCell.self, forCellWithReuseIdentifier: PosterCardCell.reuseIdentifier)
        collectionView.register(ActorWorksEmptyStateCell.self, forCellWithReuseIdentifier: ActorWorksEmptyStateCell.reuseIdentifier)
        view.addSubview(collectionView)

        NSLayoutConstraint.activate([
            collectionView.topAnchor.constraint(equalTo: view.topAnchor),
            collectionView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            collectionView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
    }

    private func setupFloatingTopControls() {
        floatingBackButton.translatesAutoresizingMaskIntoConstraints = false
        floatingBackButton.setImage(MarcoSymbols.image("chevron.left", pointSize: 16, weight: .bold), for: .normal)
        floatingBackButton.tintColor = .white
        floatingBackButton.backgroundColor = UIColor.black.withAlphaComponent(0.38)
        floatingBackButton.layer.cornerRadius = 19
        floatingBackButton.applyHairlineBorder(color: UIColor.white.withAlphaComponent(0.22))
        floatingBackButton.accessibilityIdentifier = "marco.actor_profile.back_button"
        floatingBackButton.accessibilityLabel = "返回"
        floatingBackButton.addAction(UIAction { [weak self] _ in
            guard let self = self else { return }
            MarcoHaptics.light()
            if let nav = self.navigationController, nav.viewControllers.count > 1 {
                nav.popViewController(animated: true)
            } else {
                self.dismiss(animated: true)
            }
        }, for: .touchUpInside)
        view.addSubview(floatingBackButton)

        // Top-Right Floating Actor Photo Avatar Badge + Name Capsule (revealed on downward scroll)
        floatingActorBadgePill.translatesAutoresizingMaskIntoConstraints = false
        floatingActorBadgePill.applyContinuousCorners(19)
        floatingActorBadgePill.clipsToBounds = true
        floatingActorBadgePill.applyHairlineBorder(color: UIColor.white.withAlphaComponent(0.20))
        floatingActorBadgePill.alpha = 0
        floatingActorBadgePill.isUserInteractionEnabled = false
        floatingActorBadgePill.accessibilityIdentifier = "marco.actor_profile.floating_actor_badge"
        view.addSubview(floatingActorBadgePill)

        floatingAvatarContainer.translatesAutoresizingMaskIntoConstraints = false
        floatingAvatarContainer.backgroundColor = UIColor(red: 0.18, green: 0.25, blue: 0.45, alpha: 1.0)
        floatingAvatarContainer.layer.cornerRadius = 14
        floatingAvatarContainer.clipsToBounds = true
        floatingAvatarContainer.applyHairlineBorder(color: UIColor.white.withAlphaComponent(0.28))
        floatingActorBadgePill.contentView.addSubview(floatingAvatarContainer)

        floatingAvatarMonogramLabel.translatesAutoresizingMaskIntoConstraints = false
        floatingAvatarMonogramLabel.text = seedMember.name.first.map { String($0).uppercased() } ?? "★"
        floatingAvatarMonogramLabel.font = UIFont.systemFont(ofSize: 12, weight: .heavy)
        floatingAvatarMonogramLabel.textColor = .white
        floatingAvatarMonogramLabel.textAlignment = .center
        floatingAvatarContainer.addSubview(floatingAvatarMonogramLabel)

        floatingAvatarImageView.translatesAutoresizingMaskIntoConstraints = false
        floatingAvatarImageView.contentMode = .scaleAspectFill
        floatingAvatarImageView.clipsToBounds = true
        floatingAvatarImageView.isHidden = true
        floatingAvatarImageView.accessibilityIdentifier = "marco.actor_profile.floating_actor_avatar"
        floatingAvatarContainer.addSubview(floatingAvatarImageView)

        floatingTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        floatingTitleLabel.text = seedMember.name
        floatingTitleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .bold)
        floatingTitleLabel.textColor = .white
        floatingTitleLabel.lineBreakMode = .byTruncatingTail
        floatingTitleLabel.accessibilityIdentifier = "marco.actor_profile.floating_actor_name"
        floatingActorBadgePill.contentView.addSubview(floatingTitleLabel)

        NSLayoutConstraint.activate([
            floatingBackButton.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 8),
            floatingBackButton.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 16),
            floatingBackButton.widthAnchor.constraint(equalToConstant: 38),
            floatingBackButton.heightAnchor.constraint(equalToConstant: 38),

            floatingActorBadgePill.centerYAnchor.constraint(equalTo: floatingBackButton.centerYAnchor),
            floatingActorBadgePill.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -16),
            floatingActorBadgePill.heightAnchor.constraint(equalToConstant: 38),
            floatingActorBadgePill.leadingAnchor.constraint(greaterThanOrEqualTo: floatingBackButton.trailingAnchor, constant: 16),

            floatingAvatarContainer.leadingAnchor.constraint(equalTo: floatingActorBadgePill.contentView.leadingAnchor, constant: 5),
            floatingAvatarContainer.centerYAnchor.constraint(equalTo: floatingActorBadgePill.contentView.centerYAnchor),
            floatingAvatarContainer.widthAnchor.constraint(equalToConstant: 28),
            floatingAvatarContainer.heightAnchor.constraint(equalToConstant: 28),

            floatingAvatarMonogramLabel.centerXAnchor.constraint(equalTo: floatingAvatarContainer.centerXAnchor),
            floatingAvatarMonogramLabel.centerYAnchor.constraint(equalTo: floatingAvatarContainer.centerYAnchor),

            floatingAvatarImageView.topAnchor.constraint(equalTo: floatingAvatarContainer.topAnchor),
            floatingAvatarImageView.leadingAnchor.constraint(equalTo: floatingAvatarContainer.leadingAnchor),
            floatingAvatarImageView.trailingAnchor.constraint(equalTo: floatingAvatarContainer.trailingAnchor),
            floatingAvatarImageView.bottomAnchor.constraint(equalTo: floatingAvatarContainer.bottomAnchor),

            floatingTitleLabel.leadingAnchor.constraint(equalTo: floatingAvatarContainer.trailingAnchor, constant: 8),
            floatingTitleLabel.trailingAnchor.constraint(equalTo: floatingActorBadgePill.contentView.trailingAnchor, constant: -13),
            floatingTitleLabel.centerYAnchor.constraint(equalTo: floatingActorBadgePill.contentView.centerYAnchor),
            floatingTitleLabel.widthAnchor.constraint(lessThanOrEqualToConstant: 156),
        ])
    }

    private func applyFloatingBadgeAvatarImage(_ image: UIImage) {
        floatingAvatarImageView.image = image
        floatingAvatarImageView.isHidden = false
        floatingAvatarMonogramLabel.isHidden = true
        // Top-bias circular face framing for vertical studio portraits
        let imgW = max(1, image.size.width)
        let imgH = max(1, image.size.height)
        if imgH > imgW * 1.12 {
            let ratio = imgW / imgH
            let topOffset = max(0.0, (1.0 - ratio) * 0.12)
            floatingAvatarImageView.layer.contentsRect = CGRect(x: 0, y: topOffset, width: 1.0, height: ratio)
        } else {
            floatingAvatarImageView.layer.contentsRect = CGRect(x: 0, y: 0, width: 1.0, height: 1.0)
        }
    }

    private func loadFloatingBadgeAvatar(from rawUrl: String) {
        guard !isPrivateContext else { return }
        let clean = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let storageRef = store.storage

        avatarBadgeTask?.cancel()
        avatarBadgeTask = Task { [weak self] in
            var data = await CastAvatarService.shared.fetchPortraitBytes(url: clean)
            if data == nil {
                data = await ActorProfileService.shared.fetchHdHeroImageBytes(url: clean, storage: storageRef)
            }
            guard let bytes = data, !Task.isCancelled,
                  let decoded = await Self.decodePhoto(bytes, maximum: 160), !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.loadedBadgeAvatarImage = decoded
                self.applyFloatingBadgeAvatarImage(decoded)
            }
        }
    }

    // MARK: - Profile & Adaptive HD Hero Loading

    private nonisolated static func decodePhoto(_ bytes: Data, maximum: CGFloat) async -> UIImage? {
        guard !Task.isCancelled else { return nil }
        return PosterImageLoader.decodeDownsampledImage(from: bytes, maxPixelDimension: maximum)
    }

    private func actorRotationKey() -> String {
        "\(seedMember.name)|\(seedMember.doubanCelebrityId)"
    }

    private func startFetchingFullActorProfile() {
        profileLoadTask?.cancel()
        let memberSnapshot = seedMember
        let tmdbKey = store.storage.tmdbApiKey()
        let storageRef = store.storage
        let localVideos = localCatalogVideos
        let privateFlag = isPrivateContext

        profileLoadTask = Task { [weak self] in
            let fetched = await ActorProfileService.shared.fetchActorProfile(
                member: memberSnapshot,
                tmdbApiKey: tmdbKey,
                storage: storageRef,
                localCatalogVideos: localVideos,
                isPrivate: privateFlag
            )
            guard !Task.isCancelled, let order = self?.sortOrder else { return }
            let prepared = await Task.detached(priority: .userInitiated) {
                let works = ActorProfileService.sortWorks(fetched.works, by: order)
                let models = works.map { Self.card(for: $0, isPrivate: privateFlag) }
                return (works, models)
            }.value
            // Defer the only structural change until the finger and inertial scroll have stopped.
            while let list = self?.collectionView, list.isDragging || list.isDecelerating {
                guard !Task.isCancelled else { return }
                try? await Task.sleep(nanoseconds: 80_000_000)
            }
            await MainActor.run { [weak self] in
                guard let self = self, !Task.isCancelled else { return }
                let anchor = self.visibleWorkAnchor()
                self.isLoadingProfile = false
                self.profileDetail = fetched
                self.floatingTitleLabel.text = fetched.actorName
                self.floatingAvatarMonogramLabel.text = fetched.actorName.first.map { String($0).uppercased() } ?? "★"
                let normSeedAvatar = CastAvatarService.normalizePortraitUrl(self.seedMember.avatarUrl)
                if !fetched.avatarUrl.isEmpty && (self.loadedBadgeAvatarImage == nil || fetched.avatarUrl != normSeedAvatar) {
                    self.loadFloatingBadgeAvatar(from: fetched.avatarUrl)
                }
                if self.sortOrder == order {
                    self.sortedWorks = prepared.0
                    self.workCards = Dictionary(uniqueKeysWithValues: prepared.1.enumerated().map { ($0.offset, $0.element) })
                } else {
                    self.sortedWorks = ActorProfileService.sortWorks(fetched.works, by: self.sortOrder)
                }
                self.pickAndLoadAdaptiveHeroPhoto(forceRotate: true)
                UIView.performWithoutAnimation {
                    self.collectionView.collectionViewLayout.invalidateLayout()
                    self.collectionView.reloadData()
                    self.restoreWorkAnchor(anchor)
                }
            }
        }
    }

    private func visibleWorkAnchor() -> (id: String, offset: CGFloat)? {
        guard let path = collectionView.indexPathsForVisibleItems.filter({ $0.section == 1 }).min(),
              sortedWorks.indices.contains(path.item),
              let frame = collectionView.layoutAttributesForItem(at: path)?.frame,
              frame.minY <= collectionView.contentOffset.y + 2 else { return nil }
        return (sortedWorks[path.item].id, collectionView.contentOffset.y - frame.minY)
    }

    private func restoreWorkAnchor(_ anchor: (id: String, offset: CGFloat)?) {
        guard let anchor, let index = sortedWorks.firstIndex(where: { $0.id == anchor.id }) else { return }
        collectionView.layoutIfNeeded()
        let path = IndexPath(item: index, section: 1)
        guard let frame = collectionView.layoutAttributesForItem(at: path)?.frame else { return }
        let limit = max(0, collectionView.contentSize.height - collectionView.bounds.height)
        collectionView.contentOffset.y = max(0, min(limit, frame.minY + anchor.offset))
    }

    private func pickAndLoadAdaptiveHeroPhoto(forceRotate: Bool) {
        guard !isPrivateContext else { return }
        let eligible = profileDetail.heroPhotos.filter { !failedHeroUrls.contains($0.url) }
        guard !eligible.isEmpty else { return }

        let viewport = currentHeroViewportSize()
        let viewportRatio = Double(viewport.width / max(1, viewport.height))
        let maxPixels = min(2400, max(960, max(viewport.width, viewport.height) * traitCollection.displayScale))
        let actorKey = actorRotationKey()
        let storageRef = store.storage

        heroImageTask?.cancel()
        heroImageTask = Task { [weak self] in
            let chosen: ActorHeroPhoto?
            if forceRotate {
                chosen = await ActorProfileService.shared.pickNextAdaptiveHeroPhoto(
                    forActorKey: actorKey,
                    from: eligible,
                    viewportAspectRatio: viewportRatio
                )
            } else {
                let lastUrl = await ActorProfileService.shared.lastShownHeroUrl(forActorKey: actorKey)
                chosen = ActorProfileService.selectAdaptiveHeroPhoto(
                    from: eligible,
                    viewportAspectRatio: viewportRatio,
                    previousUrl: lastUrl
                )
            }
            guard let targetPhoto = chosen, !Task.isCancelled else { return }

            await MainActor.run { [weak self] in
                if !Task.isCancelled { self?.selectedHeroPhoto = targetPhoto }
            }

            guard let bytes = await ActorProfileService.shared.fetchHdHeroImageBytes(
                url: targetPhoto.url,
                storage: storageRef
            ),
                  !Task.isCancelled,
                  let decoded = await Self.decodePhoto(bytes, maximum: maxPixels)
            else {
                await MainActor.run { [weak self] in
                    guard let self, !Task.isCancelled, self.selectedHeroPhoto?.url == targetPhoto.url else { return }
                    self.failedHeroUrls.insert(targetPhoto.url)
                    if self.failedHeroUrls.count < self.profileDetail.heroPhotos.count {
                        self.pickAndLoadAdaptiveHeroPhoto(forceRotate: false)
                    }
                }
                return
            }

            guard !Task.isCancelled, self?.selectedHeroPhoto?.url == targetPhoto.url else { return }
            // Enforce crisp HD visual clarity: skip blurry low-res images (< 520px max edge) whenever
            // higher-resolution candidates remain in `heroPhotos`.
            let pixelMaxEdge = max(decoded.size.width * decoded.scale, decoded.size.height * decoded.scale)
            let remainingAlternatives = eligible.count - 1
            if pixelMaxEdge < 520 && remainingAlternatives > 0 {
                await MainActor.run { [weak self] in
                    guard let self, !Task.isCancelled, self.selectedHeroPhoto?.url == targetPhoto.url else { return }
                    self.failedHeroUrls.insert(targetPhoto.url)
                    self.pickAndLoadAdaptiveHeroPhoto(forceRotate: false)
                }
                return
            }

            guard let self, !Task.isCancelled else { return }
            self.installHeroPhoto(decoded, for: targetPhoto.url)
        }
    }

    @discardableResult
    func installHeroPhoto(_ image: UIImage, for url: String) -> Bool {
        guard !isPrivateContext, selectedHeroPhoto?.url == url else { return false }
        loadedHeroImage = image
        if loadedBadgeAvatarImage == nil { applyFloatingBadgeAvatarImage(image) }
        reloadOverviewSection()
        return true
    }

    private func reloadOverviewSection() {
        // Off-screen cells read loadedHeroImage at the next bind. Never invalidate the works grid for an image.
        guard isViewLoaded,
              let cell = collectionView.cellForItem(at: IndexPath(item: 0, section: 0)) as? ActorProfileOverviewCell else { return }
        cell.updateHero(loadedHeroImage, canShuffleHero: profileDetail.heroPhotos.filter { !failedHeroUrls.contains($0.url) }.count > 1)
    }

    private func applySortOrder(_ nextOrder: ActorWorksSortOrder) {
        guard sortOrder != nextOrder else { return }
        sortOrder = nextOrder
        sortedWorks = ActorProfileService.sortWorks(profileDetail.works, by: nextOrder)
        guard isViewLoaded else { return }
        UIView.performWithoutAnimation {
            collectionView.collectionViewLayout.invalidateLayout()
            collectionView.reloadData()
        }
    }

    private func triggerSearch(for query: String) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let onSearchQuery = onSearchQuery {
            onSearchQuery(trimmed)
        } else if let coordinator = marcoRootCoordinator {
            coordinator.openSearch(withQuery: trimmed)
        } else {
            let searchVC = SearchViewController(store: store, initialQuery: trimmed)
            navigationController?.setNavigationBarHidden(false, animated: false)
            navigationController?.pushViewController(searchVC, animated: true)
        }
    }

    private func openFilmographyWork(_ item: ActorFilmographyItem) {
        if let localVideo = item.matchedLocalVideo,
           let targetSite = originSite ?? store.activeSite
        {
            let detailVC = VideoDetailViewController(
                store: store,
                site: targetSite,
                video: localVideo,
                onActorSearch: onSearchQuery
            )
            navigationController?.pushViewController(detailVC, animated: true)
            return
        }

        if isPrivateContext {
            triggerSearch(for: item.title)
            return
        }

        let curatedSite = CmsSite(
            key: "curated",
            name: "演员作品库",
            type: 3,
            api: ""
        )
        let placeholderVideo = CmsVideo(
            id: "curated_\(item.id)",
            title: item.title,
            poster: item.posterUrl,
            remarks: item.rating > 0 ? String(format: "%.1f", item.rating) : item.year,
            year: item.year,
            area: item.countryArea,
            actor: profileDetail.actorName,
            description: item.formattedCardSubtitle,
            tag: item.workCategory.displayTitle
        )
        let detailVC = VideoDetailViewController(
            store: store,
            site: curatedSite,
            video: placeholderVideo,
            onActorSearch: onSearchQuery
        )
        navigationController?.pushViewController(detailVC, animated: true)
    }

    // MARK: - UICollectionViewDataSource & Delegate

    public func numberOfSections(in collectionView: UICollectionView) -> Int {
        2
    }

    public func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        if section == 0 { return 1 }
        return max(1, sortedWorks.count)
    }

    private func configureOverviewCell(_ cell: ActorProfileOverviewCell) {
        let heroSize = currentHeroViewportSize()
        let margin = currentHorizontalMargin(for: heroSize.width)
        let canShuffle = !isPrivateContext && profileDetail.heroPhotos.filter({ !failedHeroUrls.contains($0.url) }).count > 1

        cell.configure(
            detail: profileDetail,
            containerWidth: heroSize.width,
            heroHeight: heroSize.height,
            horizontalMargin: margin,
            heroImage: loadedHeroImage,
            canShuffleHero: canShuffle,
            isBioExpanded: isBioExpanded,
            sortOrder: sortOrder,
            isLoading: isLoadingProfile
        )
        cell.onTapShuffleHero = { [weak self] in
            self?.pickAndLoadAdaptiveHeroPhoto(forceRotate: true)
        }
        cell.onTapToggleBio = { [weak self] in
            guard let self = self else { return }
            self.isBioExpanded.toggle()
            UIView.performWithoutAnimation {
                self.collectionView.collectionViewLayout.invalidateLayout()
                self.collectionView.reloadData()
            }
        }
        cell.onSelectSortOrder = { [weak self] order in
            self?.applySortOrder(order)
        }
    }

    public func collectionView(
        _ collectionView: UICollectionView,
        cellForItemAt indexPath: IndexPath
    ) -> UICollectionViewCell {
        if indexPath.section == 0 {
            let cell = collectionView.dequeueReusableCell(
                withReuseIdentifier: ActorProfileOverviewCell.reuseIdentifier,
                for: indexPath
            ) as! ActorProfileOverviewCell
            configureOverviewCell(cell)
            return cell
        }

        if sortedWorks.isEmpty {
            let emptyCell = collectionView.dequeueReusableCell(
                withReuseIdentifier: ActorWorksEmptyStateCell.reuseIdentifier,
                for: indexPath
            ) as! ActorWorksEmptyStateCell
            let msg = isLoadingProfile
                ? "正在加载 \(profileDetail.actorName) 的个人作品海报墙…"
                : "暂未检索到公开参演作品海报。"
            emptyCell.configure(text: msg)
            return emptyCell
        }

        let cell = collectionView.dequeueReusableCell(
            withReuseIdentifier: PosterCardCell.reuseIdentifier,
            for: indexPath
        ) as! PosterCardCell
        cell.configure(with: card(at: indexPath.item))
        return cell
    }

    private nonisolated static func card(for work: ActorFilmographyItem, isPrivate: Bool) -> PosterCardModel {
        PosterCardModel(
            id: work.id, title: work.title, subtitle: work.formattedCardSubtitle,
            badge: work.year.isEmpty ? work.workCategory.displayTitle : work.year,
            rating: work.rating > 0 ? String(format: "%.1f", work.rating) : nil,
            posterURL: work.posterUrl.isEmpty ? nil : work.posterUrl, isPrivate: isPrivate,
            year: work.year.isEmpty ? nil : work.year
        )
    }

    private func card(at index: Int) -> PosterCardModel {
        if let model = workCards[index] { return model }
        let model = Self.card(for: sortedWorks[index], isPrivate: isPrivateContext)
        workCards[index] = model
        return model
    }

    public func collectionView(_ collectionView: UICollectionView, prefetchItemsAt indexPaths: [IndexPath]) {
        guard autoLoadOnMount, !isPrivateContext, !store.isPrivacySpaceUnlocked,
              !ProcessInfo.processInfo.isLowPowerModeEnabled else { return }
        for path in indexPaths.prefix(9) where path.section == 1 && sortedWorks.indices.contains(path.item) {
            let model = card(at: path.item)
            guard let url = model.posterURL else { continue }
            PosterImageLoader.shared.prefetch(urlString: url, title: model.title, year: model.year, maxPixelDimension: 540)
        }
    }

    public func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.section == 1, !sortedWorks.isEmpty, indexPath.item < sortedWorks.count else { return }
        MarcoHaptics.selection()
        openFilmographyWork(sortedWorks[indexPath.item])
    }

    private func updateFloatingActorBadgeAppearance(forScrollOffsetY offsetY: CGFloat) {
        let heroH = currentHeroViewportSize().height
        let threshold = max(110, heroH - 96)
        let progress = max(0, min(1, (offsetY - threshold) / 48.0))
        guard lastBadgeProgress != progress else { return }
        lastBadgeProgress = progress
        floatingActorBadgePill.alpha = progress
        if progress <= 0.001 {
            floatingActorBadgePill.transform = CGAffineTransform(translationX: 0, y: 6).scaledBy(x: 0.96, y: 0.96)
        } else if progress >= 0.999 {
            floatingActorBadgePill.transform = .identity
        } else {
            let scale = 0.96 + 0.04 * progress
            floatingActorBadgePill.transform = CGAffineTransform(translationX: 0, y: (1.0 - progress) * 6.0)
                .scaledBy(x: scale, y: scale)
        }
    }

    public func scrollViewDidScroll(_ scrollView: UIScrollView) {
        updateFloatingActorBadgeAppearance(forScrollOffsetY: scrollView.contentOffset.y)
    }

    // MARK: - Testing Hooks

    public var heroViewportSizeForTesting: CGSize {
        loadViewIfNeeded()
        return currentHeroViewportSize()
    }

    public var currentHeroPhotoUrlForTesting: String? {
        selectedHeroPhoto?.url
    }

    public var currentSortOrderForTesting: ActorWorksSortOrder {
        sortOrder
    }

    public var displayedWorkTitlesForTesting: [String] {
        sortedWorks.map(\.title)
    }

    public var displayedWorkSubtitlesForTesting: [String] {
        sortedWorks.map(\.formattedCardSubtitle)
    }

    public var worksGridColumnCountForTesting: Int {
        3
    }

    public var displayedHeroSubtitleForTesting: String? {
        loadViewIfNeeded()
        collectionView.layoutIfNeeded()
        return (collectionView.cellForItem(at: IndexPath(item: 0, section: 0)) as? ActorProfileOverviewCell)?.foreignSubtitleLabel.text
    }

    public var isExpandBioButtonVisibleForTesting: Bool {
        loadViewIfNeeded()
        collectionView.layoutIfNeeded()
        guard let cell = collectionView.cellForItem(at: IndexPath(item: 0, section: 0)) as? ActorProfileOverviewCell else {
            return false
        }
        return !cell.expandBioButton.isHidden
    }

    public var displayedMetricPillLabelsForTesting: [String] {
        ActorBiographyLayoutHelper.metricPills(for: profileDetail).map(\.label)
    }

    public var displayedFullRowLabelsForTesting: [String] {
        ActorBiographyLayoutHelper.fullRows(for: profileDetail).map(\.label)
    }

    public var hasSingleBackButtonForTesting: Bool {
        loadViewIfNeeded()
        let navBarHidden = navigationController?.isNavigationBarHidden ?? true
        return navBarHidden && navigationItem.hidesBackButton && !floatingBackButton.isHidden
    }

    public var floatingActorBadgeAlphaForTesting: CGFloat {
        loadViewIfNeeded()
        return floatingActorBadgePill.alpha
    }

    public var isFloatingActorBadgeTopRightAlignedForTesting: Bool {
        loadViewIfNeeded()
        view.layoutIfNeeded()
        let badgeMidX = floatingActorBadgePill.frame.midX
        let backMaxX = floatingBackButton.frame.maxX
        return badgeMidX > view.bounds.midX && floatingActorBadgePill.frame.minX >= backMaxX + 12
    }

    public func simulateScrollOffsetYForTesting(_ offsetY: CGFloat) {
        loadViewIfNeeded()
        updateFloatingActorBadgeAppearance(forScrollOffsetY: offsetY)
    }

    public func injectProfileForTesting(_ detail: ActorProfileDetail, viewportSize: CGSize? = nil) {
        loadViewIfNeeded()
        profileLoadTask?.cancel()
        heroImageTask?.cancel()
        avatarBadgeTask?.cancel()
        isLoadingProfile = false
        profileDetail = detail
        floatingTitleLabel.text = detail.actorName
        floatingAvatarMonogramLabel.text = detail.actorName.first.map { String($0).uppercased() } ?? "★"
        sortedWorks = ActorProfileService.sortWorks(detail.works, by: sortOrder)
        let vp = currentHeroViewportSize(for: viewportSize)
        let ratio = Double(vp.width / max(1, vp.height))
        selectedHeroPhoto = ActorProfileService.selectAdaptiveHeroPhoto(
            from: detail.heroPhotos,
            viewportAspectRatio: ratio,
            previousUrl: nil,
            randomIndexSelector: { _ in 0 }
        )
        UIView.performWithoutAnimation {
            collectionView.collectionViewLayout.invalidateLayout()
            collectionView.reloadData()
            collectionView.layoutIfNeeded()
        }
    }

    public func selectSortOrderForTesting(_ order: ActorWorksSortOrder) {
        loadViewIfNeeded()
        applySortOrder(order)
        UIView.performWithoutAnimation {
            collectionView.layoutIfNeeded()
        }
    }

    public func workPosterCellForTesting(at itemIndex: Int) -> PosterCardCell? {
        loadViewIfNeeded()
        guard itemIndex >= 0, itemIndex < sortedWorks.count else { return nil }
        let indexPath = IndexPath(item: itemIndex, section: 1)
        UIView.performWithoutAnimation {
            collectionView.layoutIfNeeded()
            collectionView.scrollToItem(at: indexPath, at: .centeredVertically, animated: false)
            collectionView.layoutIfNeeded()
        }
        let cell = collectionView.cellForItem(at: indexPath) as? PosterCardCell
        cell?.setNeedsLayout()
        cell?.layoutIfNeeded()
        return cell
    }
}
