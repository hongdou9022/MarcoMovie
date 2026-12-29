// SPDX-License-Identifier: GPL-3.0-only
part of '../adaptive_shell.dart';

void _showWindowsSearchProgress(
    BuildContext context, WindowsSearchSession session, CmsClient client) {
  if (!session.current) return;
  const ended = Text('本次搜索已结束');
  unawaited(showWinFluentDialog<void>(
    context: context,
    title: '线路进度',
    subtitle:
        '线路失败或等待满 ${WindowsSearchSession.slowAfter.inSeconds} 秒时可单独重试，其他线路的结果会保留。',
    maxWidth: 540,
    maxHeight: 460,
    builder: (context) => !session.current
        ? ended
        : ListenableBuilder(
            listenable: session,
            builder: (context, _) {
              if (!session.current) return ended;
              final lines = session.lines.toList(growable: false);
              if (lines.isEmpty) return const Text('暂无可搜索的线路');
              return ListView.separated(
                shrinkWrap: true,
                itemCount: lines.length,
                separatorBuilder: (_, __) => const Divider(height: 16),
                itemBuilder: (context, index) {
                  final line = lines[index];
                  return Row(key: ObjectKey(line), children: [
                    Expanded(
                        child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(line.label,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                                color: winInk(context),
                                fontWeight: FontWeight.w600)),
                        const SizedBox(height: 3),
                        Text(line.detail,
                            style: TextStyle(
                                fontSize: 13,
                                color: line.failed
                                    ? WinFluentTokens.of(context).warning
                                    : winMuted(context))),
                      ],
                    )),
                    const SizedBox(width: 8),
                    if (line.verification)
                      SourceVerificationButton(
                        client: client,
                        site: line.site,
                        onVerified: () async =>
                            session.retry(line, verified: true),
                      )
                    else if (line.canRetry)
                      TextButton.icon(
                        onPressed: () => session.retry(line),
                        icon: const Icon(Icons.refresh, size: 16),
                        label: const Text('重试'),
                      ),
                  ]);
                },
              );
            },
          ),
  ));
}
