// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import 'windows_fluent_tokens.dart';

/// A static, self-contained opening frame. No ticker or backdrop filtering.
class WindowsWelcomeStage extends StatelessWidget {
  final VoidCallback onImport;
  const WindowsWelcomeStage({super.key, required this.onImport});

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    return Center(
        child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(22, 24, 32, 24),
            child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 930),
                child: LayoutBuilder(builder: (context, box) {
                  final tight = box.maxWidth < 670;
                  final inset = tight ? 28.0 : 48.0;
                  return RepaintBoundary(
                      child: ClipRRect(
                          borderRadius: BorderRadius.circular(22),
                          child: Stack(children: [
                            Positioned.fill(
                                child: CustomPaint(
                                    painter: _Evening(t.dark, tight))),
                            Padding(
                              padding: EdgeInsets.fromLTRB(inset,
                                  tight ? 36 : 72, inset, tight ? 106 : 72),
                              child: SizedBox(
                                  width: double.infinity,
                                  child: Align(
                                      alignment: Alignment.centerLeft,
                                      child: ConstrainedBox(
                                          constraints: BoxConstraints(
                                              maxWidth: tight ? 300 : 348),
                                          child: Column(
                                              mainAxisSize: MainAxisSize.min,
                                              crossAxisAlignment:
                                                  CrossAxisAlignment.start,
                                              children: [
                                                Row(children: [
                                                  Icon(CupertinoIcons.film,
                                                      size: 18,
                                                      color: t.accent),
                                                  const SizedBox(width: 10),
                                                  Text('MARCO MOVIE',
                                                      style: TextStyle(
                                                          color: t.accent,
                                                          fontWeight:
                                                              FontWeight.w600,
                                                          fontSize: 12,
                                                          letterSpacing: 2.1)),
                                                ]),
                                                const SizedBox(height: 20),
                                                Text('从一部影片开始。',
                                                    style: TextStyle(
                                                        color: t.inkPrimary,
                                                        fontWeight:
                                                            FontWeight.w600,
                                                        fontSize:
                                                            tight ? 29 : 38,
                                                        height: 1.25,
                                                        letterSpacing: -.6)),
                                                const SizedBox(height: 14),
                                                Text(
                                                    '添加内容来源，搜索想看的影片。\n收藏与观看记录会保存在这里。',
                                                    style: TextStyle(
                                                        color: t.inkSecondary,
                                                        height: 1.75,
                                                        fontSize: 14)),
                                                const SizedBox(height: 30),
                                                FilledButton.icon(
                                                  onPressed: onImport,
                                                  icon: const Icon(
                                                      CupertinoIcons.plus,
                                                      size: 17),
                                                  label: const Text('添加内容来源'),
                                                  style: FilledButton.styleFrom(
                                                      minimumSize:
                                                          const Size(0, 44),
                                                      padding:
                                                          const EdgeInsets.symmetric(
                                                              horizontal: 19),
                                                      backgroundColor:
                                                          t.ctaFill,
                                                      foregroundColor:
                                                          t.ctaForeground,
                                                      visualDensity: VisualDensity
                                                          .standard,
                                                      textStyle: Theme.of(context)
                                                          .textTheme
                                                          .labelLarge
                                                          ?.copyWith(
                                                              fontSize: 14,
                                                              fontWeight:
                                                                  FontWeight
                                                                      .w600),
                                                      shape: RoundedRectangleBorder(
                                                          borderRadius:
                                                              BorderRadius.circular(
                                                                  WinFluentTokens.radiusControl))),
                                                )
                                              ])))),
                            )
                          ])));
                }))));
  }
}

class _Evening extends CustomPainter {
  final bool dark, tight;
  const _Evening(this.dark, this.tight);

  @override
  void paint(Canvas c, Size size) {
    final w = size.width, h = size.height, horizon = h * (tight ? .75 : .64);
    final sky = Offset.zero & size;
    final ink = dark ? const Color(0xff1d1c1b) : const Color(0xfff5ecdc);
    final sun = Offset(w * .785, h * (tight ? .53 : .37));
    final r = math.min(w * .083, h * .178);
    final p = Paint();
    c.drawRect(
        sky,
        p
          ..shader = LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: dark
                  ? const [
                      Color(0xff182339),
                      Color(0xff905c52),
                      Color(0xfff5b070),
                      Color(0xff392e3e),
                      Color(0xff131b26)
                    ]
                  : const [
                      Color(0xffa2c6c9),
                      Color(0xfff9d0a0),
                      Color(0xffffe7b5),
                      Color(0xff92b0ad),
                      Color(0xff476775)
                    ],
              stops: [
                0,
                horizon / h * .69,
                horizon / h,
                horizon / h + .04,
                1
              ]).createShader(sky));
    final random = math.Random(142);
    p.shader = null;
    if (dark)
      for (int i = 0; i < 68; i++) {
        c.drawCircle(
            Offset(random.nextDouble() * w, random.nextDouble() * sun.dy),
            .25 + random.nextDouble() * .7,
            p
              ..color = Colors.white
                  .withValues(alpha: .18 + random.nextDouble() * .52));
      }
    c.drawCircle(
        sun,
        r * 2.6,
        p
          ..shader = const RadialGradient(
                  colors: [Color(0xafffc16f), Color(0x00ffb24c)])
              .createShader(Rect.fromCircle(center: sun, radius: r * 2.6)));
    p.shader = null;
    c.drawCircle(sun, r, p..color = const Color(0xffffedbb));
    for (int i = 0; i < 72; i++) {
      final d = random.nextDouble(),
          x = sun.dx + (random.nextDouble() - .5) * r * (1.3 + d * 1.6);
      c.drawRect(
          Rect.fromCenter(
              center: Offset(x, horizon + d * (h - horizon)),
              width: random.nextDouble() * r * .74,
              height: 1.2),
          p..color = const Color(0xffffd69c).withValues(alpha: (1 - d) * .76));
    }
    final ridges = dark
        ? const [0xff895858, 0xff594254, 0xff302d40, 0xff161e2a]
        : const [0xffc99879, 0xff9a8171, 0xff597881, 0xff2c4853];
    for (int i = 0; i < 4; i++) {
      final path = Path();
      final left = i.isEven;
      final start = left ? 0.0 : w;

      path.moveTo(start, h);
      final reach = w * [.90, .35, .72, .255][i];
      var noise = 0.0;
      for (int k = 0; k <= 240; k++) {
        final u = k / 240, x = start + (left ? 1 : -1) * u * reach;
        noise = noise * .83 + (random.nextDouble() - .5) * .014;
        final slope = (1 - u) *
            (.32 +
                .072 * math.sin(u * 17 + i) +
                .019 * math.sin(u * 37) +
                noise);
        final y = horizon + h * ((i - 1) * .048 - slope);
        path.lineTo(x, y);
        if (i >= 2 && u < .91 && k % 3 == 0) {
          final height = (1 - u) * (4 + random.nextDouble() * h * .055);
          path
            ..lineTo(x, y - height)
            ..lineTo(x + (left ? 2 : -2), y);
        }
      }
      path.lineTo(start, horizon + h * ((i - 1) * .048 + .08));
      c.drawPath(path..close(), p..color = Color(ridges[i]));
    }
    c.drawRect(
        sky,
        p
          ..shader = LinearGradient(colors: [
            ink,
            ink.withValues(alpha: .97),
            ink.withValues(alpha: 0)
          ], stops: [
            0,
            tight ? .39 : .34,
            tight ? .75 : .69
          ]).createShader(sky));
    p.shader = null;
    c.drawRRect(
        RRect.fromRectAndRadius(sky.deflate(.5), const Radius.circular(22)),
        p
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1
          ..color =
              (dark ? Colors.white : Colors.black).withValues(alpha: .12));
  }

  @override
  bool shouldRepaint(_Evening old) => dark != old.dark || tight != old.tight;
}
