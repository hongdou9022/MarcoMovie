// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../core/ohos_runtime.dart';

/// Immutable snapshot of local device-only player HUD & gesture preferences.
///
/// Stored strictly in local [SharedPreferences] under snake_case keys and never
/// serialized into cross-device backup payloads.
@immutable
class PlayerHudPrefsData {
  final String doubleTapCenter;
  final String doubleTapSides;
  final String longPressRestoreMode;
  final bool startSpecHud;
  final bool slimProgress;
  final bool skipCountdown;
  final int desktopHudAutoHideMs;
  final String artisticTitleMode;
  final String artisticTitlePosition;
  final int artisticTitleScale;

  const PlayerHudPrefsData({
    required this.doubleTapCenter,
    required this.doubleTapSides,
    required this.longPressRestoreMode,
    required this.startSpecHud,
    required this.slimProgress,
    required this.skipCountdown,
    this.desktopHudAutoHideMs = PlayerHudPrefs.defaultDesktopHudAutoHideMs,
    this.artisticTitleMode = PlayerHudPrefs.defaultArtisticTitleMode,
    this.artisticTitlePosition = PlayerHudPrefs.defaultArtisticTitlePosition,
    this.artisticTitleScale = PlayerHudPrefs.defaultArtisticTitleScale,
  });

  factory PlayerHudPrefsData.defaultsFor({required bool isDesktop}) {
    return PlayerHudPrefsData(
      doubleTapCenter: isDesktop ? 'fullscreen' : 'play_pause',
      doubleTapSides: isDesktop ? 'fullscreen' : 'seek_10s',
      longPressRestoreMode: 'previous',
      startSpecHud: true,
      slimProgress: true,
      skipCountdown: true,
      desktopHudAutoHideMs: PlayerHudPrefs.defaultDesktopHudAutoHideMs,
      artisticTitleMode: PlayerHudPrefs.defaultArtisticTitleMode,
      artisticTitlePosition: PlayerHudPrefs.defaultArtisticTitlePosition,
      artisticTitleScale: PlayerHudPrefs.defaultArtisticTitleScale,
    );
  }

  /// Side double-tap seek step in seconds (`5`, `10`, `15`), or `0` if side
  /// double-tap is configured for play/pause or fullscreen.
  int get sideSeekSeconds => switch (doubleTapSides) {
        'seek_5s' => 5,
        'seek_10s' => 10,
        'seek_15s' => 15,
        _ => 0,
      };

  PlayerHudPrefsData copyWith({
    String? doubleTapCenter,
    String? doubleTapSides,
    String? longPressRestoreMode,
    bool? startSpecHud,
    bool? slimProgress,
    bool? skipCountdown,
    int? desktopHudAutoHideMs,
    String? artisticTitleMode,
    String? artisticTitlePosition,
    int? artisticTitleScale,
  }) {
    return PlayerHudPrefsData(
      doubleTapCenter: doubleTapCenter ?? this.doubleTapCenter,
      doubleTapSides: doubleTapSides ?? this.doubleTapSides,
      longPressRestoreMode: longPressRestoreMode ?? this.longPressRestoreMode,
      startSpecHud: startSpecHud ?? this.startSpecHud,
      slimProgress: slimProgress ?? this.slimProgress,
      skipCountdown: skipCountdown ?? this.skipCountdown,
      desktopHudAutoHideMs: desktopHudAutoHideMs ?? this.desktopHudAutoHideMs,
      artisticTitleMode: artisticTitleMode ?? this.artisticTitleMode,
      artisticTitlePosition:
          artisticTitlePosition ?? this.artisticTitlePosition,
      artisticTitleScale: artisticTitleScale ?? this.artisticTitleScale,
    );
  }

  @override
  bool operator ==(Object other) =>
      other is PlayerHudPrefsData &&
      other.doubleTapCenter == doubleTapCenter &&
      other.doubleTapSides == doubleTapSides &&
      other.longPressRestoreMode == longPressRestoreMode &&
      other.startSpecHud == startSpecHud &&
      other.slimProgress == slimProgress &&
      other.skipCountdown == skipCountdown &&
      other.desktopHudAutoHideMs == desktopHudAutoHideMs &&
      other.artisticTitleMode == artisticTitleMode &&
      other.artisticTitlePosition == artisticTitlePosition &&
      other.artisticTitleScale == artisticTitleScale;

  @override
  int get hashCode => Object.hash(
        doubleTapCenter,
        doubleTapSides,
        longPressRestoreMode,
        startSpecHud,
        slimProgress,
        skipCountdown,
        desktopHudAutoHideMs,
        artisticTitleMode,
        artisticTitlePosition,
        artisticTitleScale,
      );
}

/// Manages local player HUD preferences with OHOS isolation guards.
class PlayerHudPrefs extends ChangeNotifier {
  static const String keyDoubleTapCenter = 'player_double_tap_center';
  static const String keyDoubleTapSides = 'player_double_tap_sides';
  static const String keyLongPressRestoreMode =
      'player_long_press_restore_mode';
  static const String keyStartSpecHud = 'player_start_spec_hud';
  static const String keySlimProgress = 'player_slim_progress';
  static const String keySkipCountdown = 'player_skip_countdown';
  static const String keyDesktopHudAutoHideMs =
      'player_desktop_hud_auto_hide_ms';
  static const String keyArtisticTitleMode = 'player_artistic_title_mode';
  static const String keyArtisticTitlePosition =
      'player_artistic_title_position';
  static const String keyArtisticTitleScale = 'player_artistic_title_scale';

  static const int defaultDesktopHudAutoHideMs = 2200;

  static const String artisticModeAlways = 'always';
  static const String artisticModeFade = 'fade';
  static const String artisticModeOff = 'off';
  static const String defaultArtisticTitleMode = artisticModeAlways;

  static const String artisticPosTopLeft = 'top_left';
  static const String artisticPosTopRight = 'top_right';
  static const String artisticPosBottomLeft = 'bottom_left';
  static const String artisticPosBottomRight = 'bottom_right';
  static const String defaultArtisticTitlePosition = artisticPosTopLeft;

  static const int minArtisticTitleScale = 50;
  static const int maxArtisticTitleScale = 180;
  static const int defaultArtisticTitleScale = 100;

  static const List<String> artisticTitleModes = <String>[
    artisticModeAlways,
    artisticModeFade,
    artisticModeOff,
  ];

  static const List<String> artisticTitlePositions = <String>[
    artisticPosTopLeft,
    artisticPosTopRight,
    artisticPosBottomLeft,
    artisticPosBottomRight,
  ];

  /// Cross-instance change revision so Settings changes apply live to active
  /// players and vice versa.
  static final ValueNotifier<int> sharedRevision = ValueNotifier<int>(0);

  static String clampArtisticTitleMode(String? raw) {
    final v = (raw ?? '').trim().toLowerCase();
    return artisticTitleModes.contains(v) ? v : defaultArtisticTitleMode;
  }

  static String clampArtisticTitlePosition(String? raw) {
    final v = (raw ?? '').trim().toLowerCase();
    return artisticTitlePositions.contains(v) ? v : defaultArtisticTitlePosition;
  }

  static int clampArtisticTitleScale(int? raw) {
    if (raw == null) return defaultArtisticTitleScale;
    return raw.clamp(minArtisticTitleScale, maxArtisticTitleScale);
  }

  static String artisticTitleModeLabel(String mode) {
    return switch (clampArtisticTitleMode(mode)) {
      artisticModeAlways => '常显',
      artisticModeFade => '渐隐',
      artisticModeOff => '隐藏',
      _ => '常显',
    };
  }

  static String artisticTitlePositionLabel(String pos) {
    return switch (clampArtisticTitlePosition(pos)) {
      artisticPosTopLeft => '左上角',
      artisticPosTopRight => '右上角',
      artisticPosBottomLeft => '左下角',
      artisticPosBottomRight => '右下角',
      _ => '左上角',
    };
  }

  static String describeArtisticTitleSummary({
    required String mode,
    required String position,
    required int scale,
  }) {
    final m = clampArtisticTitleMode(mode);
    if (m == artisticModeOff) return '已隐藏';
    return '${artisticTitleModeLabel(m)} · ${artisticTitlePositionLabel(position)} · ${clampArtisticTitleScale(scale)}%';
  }

  static const List<int> desktopHudAutoHidePresetsMs = <int>[
    1500,
    2200,
    2500,
    4000,
  ];

  static const Set<int> validDesktopHudAutoHideMs = <int>{
    1500,
    2200,
    2500,
    4000,
  };

  static String formatDesktopHudAutoHideLabel(int ms) {
    return switch (ms) {
      1500 => '1.5秒',
      2200 => '2.2秒',
      2500 => '2.5秒',
      4000 => '4秒',
      _ => '${(ms / 1000.0).toStringAsFixed(1)}秒',
    };
  }

  static const Set<String> validCenterActions = <String>{
    'play_pause',
    'fullscreen',
    'none',
  };

  static const Set<String> validSideActions = <String>{
    'seek_5s',
    'seek_10s',
    'seek_15s',
    'play_pause',
    'fullscreen',
  };

  static const Set<String> validRestoreModes = <String>{
    'previous',
    '1.0x',
  };

  final bool isDesktop;
  final bool _persist;
  SharedPreferences? _prefs;
  PlayerHudPrefsData _data;
  bool _disposed = false;

  PlayerHudPrefs({
    required this.isDesktop,
    PlayerHudPrefsData? initial,
    SharedPreferences? prefs,
    bool persist = true,
  })  : _prefs = prefs,
        _persist = persist,
        _data = initial ?? PlayerHudPrefsData.defaultsFor(isDesktop: isDesktop);

  /// Synchronous test/in-memory factory that never hits platform storage.
  factory PlayerHudPrefs.inMemory({
    bool isDesktop = false,
    PlayerHudPrefsData? initial,
  }) {
    return PlayerHudPrefs(
      isDesktop: isDesktop,
      initial: initial,
      persist: false,
    );
  }

  PlayerHudPrefsData get data => _data;

  /// Whether enhanced Wave 1 M2 player HUD features are active (always off on
  /// HarmonyOS NEXT per cross-platform isolation rules).
  bool get enhancedHudEnabled => !OhosRuntime.isOhos;

  bool get effectiveStartSpecHud => enhancedHudEnabled && _data.startSpecHud;
  bool get effectiveSlimProgress => enhancedHudEnabled && _data.slimProgress;
  bool get effectiveSkipCountdown => enhancedHudEnabled && _data.skipCountdown;

  Future<void> load() async {
    if (!_persist || _disposed) return;
    try {
      final prefs = _prefs ??= await SharedPreferences.getInstance();
      if (_disposed) return;
      final defaults = PlayerHudPrefsData.defaultsFor(isDesktop: isDesktop);
      final rawCenter = prefs.getString(keyDoubleTapCenter);
      final rawSides = prefs.getString(keyDoubleTapSides);
      final rawRestore = prefs.getString(keyLongPressRestoreMode);
      final rawAutoHideMs = prefs.getInt(keyDesktopHudAutoHideMs);
      final rawArtMode = prefs.getString(keyArtisticTitleMode);
      final rawArtPos = prefs.getString(keyArtisticTitlePosition);
      final rawArtScale = prefs.getInt(keyArtisticTitleScale);
      final next = PlayerHudPrefsData(
        doubleTapCenter:
            rawCenter != null && validCenterActions.contains(rawCenter)
                ? rawCenter
                : defaults.doubleTapCenter,
        doubleTapSides: rawSides != null && validSideActions.contains(rawSides)
            ? rawSides
            : defaults.doubleTapSides,
        longPressRestoreMode:
            rawRestore != null && validRestoreModes.contains(rawRestore)
                ? rawRestore
                : defaults.longPressRestoreMode,
        startSpecHud: prefs.getBool(keyStartSpecHud) ?? defaults.startSpecHud,
        slimProgress: prefs.getBool(keySlimProgress) ?? defaults.slimProgress,
        skipCountdown:
            prefs.getBool(keySkipCountdown) ?? defaults.skipCountdown,
        desktopHudAutoHideMs: rawAutoHideMs != null &&
                validDesktopHudAutoHideMs.contains(rawAutoHideMs)
            ? rawAutoHideMs
            : defaults.desktopHudAutoHideMs,
        artisticTitleMode: clampArtisticTitleMode(rawArtMode),
        artisticTitlePosition: clampArtisticTitlePosition(rawArtPos),
        artisticTitleScale: clampArtisticTitleScale(rawArtScale),
      );
      if (next != _data && !_disposed) {
        _data = next;
        notifyListeners();
      }
    } catch (_) {
      // Keep safe platform defaults when SharedPreferences is unavailable.
    }
  }

  Future<void> setDoubleTapCenter(String value) async {
    if (!validCenterActions.contains(value) || _disposed) return;
    _update(_data.copyWith(doubleTapCenter: value));
    await _writeString(keyDoubleTapCenter, value);
  }

  Future<void> setDoubleTapSides(String value) async {
    if (!validSideActions.contains(value) || _disposed) return;
    _update(_data.copyWith(doubleTapSides: value));
    await _writeString(keyDoubleTapSides, value);
  }

  Future<void> setLongPressRestoreMode(String value) async {
    if (!validRestoreModes.contains(value) || _disposed) return;
    _update(_data.copyWith(longPressRestoreMode: value));
    await _writeString(keyLongPressRestoreMode, value);
  }

  Future<void> setStartSpecHud(bool value) async {
    if (_disposed) return;
    _update(_data.copyWith(startSpecHud: value));
    await _writeBool(keyStartSpecHud, value);
  }

  Future<void> setSlimProgress(bool value) async {
    if (_disposed) return;
    _update(_data.copyWith(slimProgress: value));
    await _writeBool(keySlimProgress, value);
  }

  Future<void> setSkipCountdown(bool value) async {
    if (_disposed) return;
    _update(_data.copyWith(skipCountdown: value));
    await _writeBool(keySkipCountdown, value);
  }

  Future<void> setDesktopHudAutoHideMs(int ms) async {
    if (!validDesktopHudAutoHideMs.contains(ms) || _disposed) return;
    _update(_data.copyWith(desktopHudAutoHideMs: ms));
    await _writeInt(keyDesktopHudAutoHideMs, ms);
    sharedRevision.value += 1;
  }

  Future<void> setArtisticTitleMode(String mode) async {
    if (_disposed) return;
    final clamped = clampArtisticTitleMode(mode);
    _update(_data.copyWith(artisticTitleMode: clamped));
    await _writeString(keyArtisticTitleMode, clamped);
    sharedRevision.value += 1;
  }

  Future<void> setArtisticTitlePosition(String position) async {
    if (_disposed) return;
    final clamped = clampArtisticTitlePosition(position);
    final nextMode = _data.artisticTitleMode == artisticModeOff
        ? artisticModeAlways
        : _data.artisticTitleMode;
    _update(_data.copyWith(
      artisticTitleMode: nextMode,
      artisticTitlePosition: clamped,
    ));
    await _writeString(keyArtisticTitleMode, nextMode);
    await _writeString(keyArtisticTitlePosition, clamped);
    sharedRevision.value += 1;
  }

  Future<void> setArtisticTitleScale(int scale) async {
    if (_disposed) return;
    final clamped = clampArtisticTitleScale(scale);
    _update(_data.copyWith(artisticTitleScale: clamped));
    await _writeInt(keyArtisticTitleScale, clamped);
    sharedRevision.value += 1;
  }

  Future<void> resetArtisticTitleDefaults() async {
    if (_disposed) return;
    _update(_data.copyWith(
      artisticTitleMode: defaultArtisticTitleMode,
      artisticTitlePosition: defaultArtisticTitlePosition,
      artisticTitleScale: defaultArtisticTitleScale,
    ));
    await _writeString(keyArtisticTitleMode, defaultArtisticTitleMode);
    await _writeString(keyArtisticTitlePosition, defaultArtisticTitlePosition);
    await _writeInt(keyArtisticTitleScale, defaultArtisticTitleScale);
    sharedRevision.value += 1;
  }

  void _update(PlayerHudPrefsData next) {
    if (next == _data || _disposed) return;
    _data = next;
    notifyListeners();
  }

  Future<void> _writeString(String key, String value) async {
    if (!_persist || _disposed) return;
    try {
      final prefs = _prefs ??= await SharedPreferences.getInstance();
      await prefs.setString(key, value);
    } catch (_) {}
  }

  Future<void> _writeBool(String key, bool value) async {
    if (!_persist || _disposed) return;
    try {
      final prefs = _prefs ??= await SharedPreferences.getInstance();
      await prefs.setBool(key, value);
    } catch (_) {}
  }

  Future<void> _writeInt(String key, int value) async {
    if (!_persist || _disposed) return;
    try {
      final prefs = _prefs ??= await SharedPreferences.getInstance();
      await prefs.setInt(key, value);
    } catch (_) {}
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }
}
