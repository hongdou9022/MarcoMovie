// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
part of 'player_screen.dart';

class _WindowsPictureInPicture extends StatefulWidget {
  const _WindowsPictureInPicture({
    required this.video,
    required this.playing,
    required this.progress,
    required this.onDrag,
    required this.onClose,
    required this.onPlay,
    required this.onRestore,
    required this.onNext,
  });
  final Widget video;
  final bool playing;
  final double? progress;
  final VoidCallback onDrag, onClose, onPlay, onRestore;
  final VoidCallback? onNext;

  @override
  State<_WindowsPictureInPicture> createState() => _PipState();
}

class _PipState extends State<_WindowsPictureInPicture> {
  bool visible = true;
  Timer? timer;

  @override
  void initState() {
    super.initState();
    reveal();
  }

  void reveal() {
    if (!visible) setState(() => visible = true);
    timer?.cancel();
    timer = Timer(const Duration(seconds: 2), () {
      if (mounted) setState(() => visible = false);
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  Widget button(String label, IconData icon, VoidCallback action, String id) =>
      IconButton(
        key: Key('windows-pip-$id'),
        tooltip: label,
        color: Colors.white,
        padding: EdgeInsets.zero,
        iconSize: 20,
        constraints: const BoxConstraints.tightFor(width: 38, height: 38),
        onPressed: () {
          reveal();
          action();
        },
        icon: Icon(icon),
      );

  @override
  Widget build(BuildContext context) {
    final show = visible || !widget.playing;
    return MouseRegion(
      onHover: (_) => reveal(),
      onEnter: (_) => reveal(),
      child: Stack(fit: StackFit.expand, children: [
        widget.video,
        GestureDetector(
          key: const Key('windows-pip-drag'),
          behavior: HitTestBehavior.opaque,
          onPanStart: (_) => widget.onDrag(),
          onDoubleTap: widget.onRestore,
          onTap: reveal,
        ),
        IgnorePointer(
          ignoring: !show,
          child: AnimatedOpacity(
            opacity: show ? 1 : 0,
            duration: const Duration(milliseconds: 130),
            child: Stack(children: [
              const Positioned.fill(
                  child: IgnorePointer(
                      child: DecoratedBox(
                decoration: BoxDecoration(
                    gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [
                    Color(0x99000000),
                    Colors.transparent,
                    Colors.transparent,
                    Color(0xBD000000)
                  ],
                  stops: [0, .32, .65, 1],
                )),
              ))),
              Positioned(
                  top: 3,
                  right: 4,
                  child: Row(children: [
                    button('还原窗口 (Esc)', CupertinoIcons.fullscreen_exit,
                        widget.onRestore, 'restore'),
                    button(
                        '关闭播放', CupertinoIcons.xmark, widget.onClose, 'close'),
                  ])),
              Positioned(
                  bottom: 5,
                  left: 6,
                  child: Row(children: [
                    button(
                        widget.playing ? '暂停' : '播放',
                        widget.playing
                            ? CupertinoIcons.pause_fill
                            : CupertinoIcons.play_fill,
                        widget.onPlay,
                        'play'),
                    if (widget.onNext != null)
                      button('下一集', CupertinoIcons.forward_end_fill,
                          widget.onNext!, 'next'),
                  ])),
              if (widget.progress != null)
                Positioned(
                    bottom: 0,
                    left: 0,
                    right: 0,
                    child: LinearProgressIndicator(
                      value: widget.progress,
                      minHeight: 2,
                      color: Colors.white,
                      backgroundColor: Colors.white24,
                    )),
            ]),
          ),
        ),
      ]),
    );
  }
}
