import 'models.dart';
import 'windows_titles.g.dart';

final _movie = RegExp(r'电影|電影|影片|^movie$', caseSensitive: false);
final _tv = RegExp(
    r'剧集|连续剧|电视剧|综艺|(?:[国美英日泰港台韩欧]|国产|海外|欧美|香港|台湾|内地)剧|^tv$|^show$',
    caseSensitive: false);
final _name = RegExp(r"^[A-Z][a-z]{1,20}(?:[ '-][A-Za-z]{1,20}){0,7}$");
final _private = RegExp(
    r'authorization|session|cookie|passwd|password|passcode|account|api.?key|bearer|secret|token|https?|www|user.?id|credential|private|signature|authkey|密钥|令牌|账号|私密|密码|口令|凭证',
    caseSensitive: false);

bool safeWindowsRatingTitle(String title) =>
    title.isNotEmpty &&
    title.length <= 120 &&
    !_private.hasMatch(title) &&
    !RegExp(r'[\x00-\x1f\\/?&%=@#]|://|[a-z0-9]{28,}', caseSensitive: false)
        .hasMatch(title);

WindowsRatingHint? windowsRatingHint(Map item) {
  final type = item['type_name'];
  final tv = type is String && _tv.hasMatch(type);
  final movie = type is String && _movie.hasMatch(type);
  final kind = tv == movie ? null : tv;
  // Never interpret vod_id, the site's local VOD number, as an external ID.
  final ids = {
    for (final field in ['vod_tmdb_id', 'vod_tmdb', 'tmdb_id', 'tmdbid'])
      if (RegExp(r'^[1-9]\d{0,9}$').hasMatch('${item[field]}')) '${item[field]}'
  };
  final tmdb = ids.length == 1 && kind != null ? ids.single : '';
  final imdbIds = {
    for (final field in ['vod_imdb_id', 'vod_imdb', 'imdb_id', 'imdbid'])
      if (RegExp(r'^tt\d{7,10}$').hasMatch('${item[field]}')) '${item[field]}'
  };
  final imdb = imdbIds.length == 1 && kind != null ? imdbIds.single : '';
  String alias = '';
  for (final field in [
    'vod_original_title',
    'original_title',
    'original_name',
    'vod_en'
  ]) {
    final value = item[field];
    if (value is! String || value.length > 72) continue;
    final name = value.trim();
    if (_name.hasMatch(name) && safeWindowsRatingTitle(name)) {
      alias = name;
      break;
    }
  }
  if (kind == null && alias.isEmpty && tmdb.isEmpty) return null;
  return (tv: kind, alias: alias, tmdb: tmdb, imdb: imdb);
}

// The Windows offline spelling dictionary already has all valid readings.
// Check only on a failed first lookup, never for each tile in a listing.
final _sounds = {
  for (final row in windowsReadingRows.split('\n'))
    if (row.contains('\t')) row.substring(0, row.indexOf('\t'))
};

bool safeWindowsRatingAlias(String title, String alias) {
  if (!_name.hasMatch(alias) ||
      !safeWindowsRatingTitle(alias) ||
      alias.length > 72 ||
      !RegExp(r'[\u3400-\u9fff]').hasMatch(title) ||
      RegExp(r'上下篇|[上下](?:部|篇|卷|集|半部)|[（(][上下][)）]|第.{1,4}[季部篇]|续集|外传|番外|剪辑|加长|特别版|[0-9ⅠⅡⅢⅣⅤ]')
          .hasMatch(title)) {
    return false;
  }
  final compact = alias.toLowerCase().replaceAll(RegExp(r"[ '-]"), '');
  final reachable = <int>{0};
  for (var i = 0; i < compact.length; i++) {
    if (!reachable.contains(i)) continue;
    for (int j = i + 1; j <= compact.length && j - i <= 6; j++) {
      if (_sounds.contains(compact.substring(i, j))) reachable.add(j);
    }
  }
  return !reachable.contains(compact.length);
}
