import 'dart:async';
import 'dart:io' show Platform;
import 'models.dart';

import 'catpaw_host.dart';
import 'cms_client.dart' show CmsClient, WindowsGatewayException;

/// User-facing search failures use trusted messages, never server response text,
/// subscription addresses, or download credentials.
String searchSourceNotice(Object error, {CmsSite? site}) {
  if (error is WindowsGatewayException) return error.message;
  if (error is DrpySourceException) {
    if (error.code == 'drpy_verification_required') {
      return '需要完成网站验证码，暂时无法搜索';
    }
    if (error.code == 'drpy_source_unavailable') {
      return '原站连接失败，当前片源暂时不可用';
    }
    if (Platform.isWindows) {
      if (site != null &&
          const {'drpy_crypto_invalid', 'drpy_source_response'}.contains(error.code) &&
          CmsClient.canSuggestWindowsGateway(site)) {
        return '本机暂不兼容，可在「设置 → 蜘蛛扩展与网关」配对安卓设备';
      }
      switch (error.code) {
        case 'drpy_crypto_invalid':
          return '此片源的加密协议暂不兼容，请更换片源';
        case 'drpy_source_response':
          return '无法识别片源返回的响应，请更换片源';
        case 'drpy_http_timeout':
        case 'drpy_execution_timeout':
          return '片源请求超时，请稍后重试';
        case 'drpy_http_connection_failed':
          return '无法连接片源服务器，请稍后重试';
      }
    }
  }
  if (Platform.isWindows && error is GuardBootstrapException) {
    switch (error.code) {
      case 'guard_artifact_unsupported':
        return 'Windows 暂不支持此插件版本，请更换片源';
      case 'guard_artifact_integrity':
        return '插件文件校验失败，请刷新片源目录后重试';
      case 'guard_artifact_invalid':
        return '无法识别插件文件，请刷新片源目录后重试';
      case 'bootstrap_timeout':
        return '插件解析超时，请稍后重试';
    }
  }
  if (error is TimeoutException) return '请求超时，请稍后重试';
  return '暂时无法读取，请稍后重试或更换片源';
}

/// Disambiguate imported sources without exposing configuration URLs or IDs.
String searchSourceLabel(
    CmsSite site, List<CmsSite> sites, List<SubscriptionEntry> subscriptions) {
  final duplicates = sites.where((s) => s.name == site.name).toList();
  if (duplicates.length < 2) return site.name;
  final owners = subscriptions.where((s) => s.id == site.subscriptionId);
  final owner = owners.isEmpty ? '' : owners.first.name.trim();
  final index = duplicates.indexWhere(
      (s) => s.key == site.key && s.subscriptionId == site.subscriptionId);
  return '${site.name}（${owner.isEmpty ? '线路' : owner} ${index + 1}）';
}
