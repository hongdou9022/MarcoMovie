// SPDX-License-Identifier: GPL-3.0-only
import '../csp_bridge.dart';
import '../models.dart';
import '../work_aggregation.dart';
import 'provider.dart';

/// Keep the source's date, issue, part and edition together. A display index
/// cannot distinguish two programmes aired on the same day.
abstract final class WindowsDanmuContext {
  // A movie's year and resolution (e.g. 2023.2160p) are not a date.
  static final _programme = RegExp(r'沉浸版|抢鲜|抢先|加更|先导片|会员版|纯享|超前点播');
  static final _date = RegExp(
      r'(?:^|\D)(?:(?:19|20)\d{2}[-./年](?:0?[1-9]|1[0-2])[-./月](?:0?[1-9]|[12]\d|3[01])|(?:19|20)?\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01]))(?!\d)');
  static final _wideDigit = RegExp(r'[０-９]');
  static bool _hasDate(String value) => _date.hasMatch(value.replaceAllMapped(
      _wideDigit, (m) => String.fromCharCode(m[0]!.codeUnitAt(0) - 0xfee0)));
  static final _issue = RegExp(r'(?:第\s*)?[零〇一二三四五六七八九十百两0-9０-９]{1,4}\s*期');
  static final _safeLabel = RegExp(r'^[\u3400-\u9fff0-9０-９ ()（）【】·，：、._-]+$');
  static final _private = RegExp(r'密钥|口令|授权|凭证|提取码|密码|令牌|私密|私有|私人|隐私|账号|私藏');

  // A complete air date is a useful manual filter, never a choice of cut.
  static String airDate(String label, {bool bare = false}) {
    final text = label.trim().replaceAllMapped(
        _wideDigit, (m) => String.fromCharCode(m[0]!.codeUnitAt(0) - 0xfee0));
    final matches = RegExp(
            r'(?<!\d)((?:19|20)\d\d)(?:[-./年](\d{1,2})[-./月](\d{1,2})|(\d\d)(\d\d))(?!\d)')
        .allMatches(text);
    if (matches.length != 1) return '';
    final m = matches.single;
    if (bare &&
        (m.start != 0 || !const {'', '日', '期'}.contains(text.substring(m.end)))) {
      return '';
    }
    final y = int.parse(m[1]!),
        month = int.parse(m[2] ?? m[4]!),
        day = int.parse(m[3] ?? m[5]!);
    final d = DateTime.utc(y, month, day);
    if (d.year != y || d.month != month || d.day != day) return '';
    return d.toIso8601String().substring(0, 10).replaceAll('-', '');
  }

  static List<String> hints(
      List<CmsLine> lines, CmsLine current, CmsEpisode episode) {
    if (episode.nameIsGenerated || !_hasDate(episode.name)) {
      return const [];
    }
    final rows = <String>{};
    for (final line in lines) {
      if (identical(line, current) || _private.hasMatch(line.name)) continue;
      for (final other in line.episodes) {
        final label = other.name.trim();
        if (other.nameIsGenerated ||
            label.length > 96 ||
            !_safeLabel.hasMatch(label) ||
            !_hasDate(label) ||
            !_issue.hasMatch(label) ||
            _private.hasMatch(label) ||
            isPersonalFile(other)) {
          continue;
        }
        rows.add(label);
        // Truncation could turn an ambiguous date into an apparently unique one.
        if (rows.length > 32) return const [];
      }
    }
    return rows.toList(growable: false);
  }

  static bool programme(String name) =>
      _programme.hasMatch(name) || _issue.hasMatch(name) || _hasDate(name);
  static bool isPersonalFile(CmsEpisode episode) {
    final raw = episode.url.trimLeft().toLowerCase();
    return episode.isLocalFile ||
        raw.startsWith('mmcloudlib:') ||
        raw.startsWith(r'\\') ||
        raw.startsWith('content:');
  }

  static bool allowed(CmsSite site, CmsEpisode episode,
          {required bool live, required bool private}) =>
      !live &&
      !private &&
      !site.isEffectivelyPrivate &&
      !site.isEmby &&
      !site.isExternalMediaLibrary &&
      !CspBridge.isMyDriveSite(site) &&
      !isPersonalFile(episode);

  static DanmuMatchQuery query({
    required CmsVideo video,
    required CmsEpisode episode,
    required DanmuMatchQuery context,
    required bool single,
    String? title,
    int? calibrated,
    List<String> hints = const [],
  }) {
    final label = episode.name.trim();
    final explicit = calibrated != null && calibrated > 0 && !programme(label);
    final generated = !explicit && (episode.nameIsGenerated || label.isEmpty);
    final movie = single &&
        !programme(label) &&
        (WorkAggregation.extractIdentity(video).workType ==
                AggregatedWorkType.movie ||
            label == '正片' ||
            label == '电影正片');
    return DanmuMatchQuery(
      title:
          title?.trim().isNotEmpty == true ? title!.trim() : video.title.trim(),
      episodeTitle: generated
          ? ''
          : explicit
              ? '第$calibrated集'
              : label,
      episodeIndex: generated ? 0 : calibrated ?? context.episodeIndex,
      durationSec: context.durationSec,
      seasonNumber: context.seasonNumber,
      isMotionComic: context.isMotionComic,
      isMovie: movie,
      generated: generated,
      hints: hints,
      year: context.year,
      animeIdOverride: context.animeIdOverride,
      originOverride: context.originOverride,
    );
  }
}
