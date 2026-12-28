// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/ui/windows/windows_module_panel.dart';
import 'package:marco_movie/ui/windows/windows_fluent_tokens.dart';
import 'package:marco_movie/core/windows_modules.dart';
import 'package:marco_movie/ui/windows/windows_welcome_stage.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

void main() {
  test('Light Windows panels have no external shadow', () {
    for (final elevated in [true, false]) {
      final decoration = WinFluentTokens.ceramicDecoration(
          dark: false, radius: 12, elevated: elevated);
      expect(decoration.boxShadow, isNull);
      expect(decoration.border, isNotNull);
    }
  });

  for (final mode in ['dark', 'light']) {
    testWidgets(
        'Windows $mode import and module actions fit compact and wide panels',
        variant: TargetPlatformVariant.only(TargetPlatform.windows),
        (tester) async {
      final appearance = WindowsAppearance(Directory.systemTemp)..mode = mode;
      addTearDown(appearance.dispose);
      addTearDown(tester.view.resetDevicePixelRatio);
      addTearDown(tester.view.resetPhysicalSize);
      tester.view.devicePixelRatio = 1;
      var imports = 0;
      Future<void> show(Widget body) async {
        await tester.pumpWidget(WindowsAppearanceScope(
            controller: appearance,
            child: MaterialApp(home: Scaffold(body: body))));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      }

      for (final width in [406.0, 870.0]) {
        tester.view.physicalSize = Size(width, 520);
        await show(WindowsWelcomeStage(onImport: () => imports++));
        await tester.tap(find.text('添加内容来源'));
        await show(SingleChildScrollView(
            child: WindowsModulePanel(sites: const [], onChanged: () {})));
        for (final id in WindowsModule.values.map((m) => m.name)) {
          final row = find.byKey(ValueKey('windows-module-$id'));
          expect(row, findsOneWidget);
          final action =
              find.descendant(of: row, matching: find.byType(WinButton)).first;
          expect(
              tester.getRect(row).contains(tester.getCenter(action)), isTrue);
          expect(tester.getSize(action).height, greaterThanOrEqualTo(34));
        }
      }
      expect(imports, 2);
    });
  }
}
