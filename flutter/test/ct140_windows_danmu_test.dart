// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/danmu/windows_danmu_provider.dart';
import 'package:marco_movie/core/danmu/windows_danmu_worker.dart';

const query = DanmuMatchQuery(
    title: '后会友期', episodeTitle: '20261225', episodeIndex: 1, year: '2026');
const page = '/b/317/14.html';
const show = {
  'source': 'imgo',
  'title': '后会友期(2026)【综艺】from imgo',
  'year': 2026,
  'episodes': [
    {'title': '2026-12-25 第11期:冬日', 'url': 'https://fixture.invalid/b/317/14.html'}
  ]
};

Future<void> verify(BuiltinJob job) async {
  final events = <String>[];
  final provider = WindowsDanmuProvider(job: (q, token) async* {
    if (q['method'] == 'window') {
      events.add('${Uri.parse(q['url']).path}#${q['index']}');
      yield {
        'done': {
          'first': 1,
          'last': 1,
          'full': false,
          'rows': [
            for (int i = 0; i < 40; i++) [33001 + i * 20, 1, 0xffffff, '样本$i']
          ]
        }
      };
      return;
    }
    events.add(q['supplement'] == true ? 'supplement' : 'main');
    await for (final reply in job(q, token)) {
      if (reply['group'] != null) {
        events.add("group:${reply['group'].single['auto']}");
      }
      if (reply['done'] != null) {
        events.add("done:${reply['done']['shows'].single['auto']}");
      }
      yield reply;
    }
  });
  addTearDown(provider.close);
  final selected = await provider.select(
      query, const DanmuSettings(enabled: true), () => 33001);
  expect(events, ['main', 'group:null', 'done:0', '$page#1']);
  expect(selected?.sourceOrigin, 'builtin:imgo');
  expect(selected?.episodeTitle, '2026-12-25 第11期:冬日');
  final session = await provider.openSession(selected!.boundEpisodeId);
  final rows = await provider.fetchWindow(session, 1);
  expect(rows, hasLength(40));
  expect(rows.first.timeMs, 33001);
  expect(events, hasLength(4));
}

// Run the packaged VM through the actual worker with an offline transport.
// The shim is written only into a dedicated, disposable test directory.
const fixture = r"""
"use strict";
const {run}=require("../assets/danmu_runner.cjs");
const json=value=>({status:200,headers:{},bodyText:JSON.stringify(value)});
async function send(request) {
  switch(new URL(request.url).hostname){
    case "mobileso.bz.mgtv.com":
      return json({data:{contents:[{type:"mediaRebirthV2",data:[{clipId:317,title:"后会友期",desc:"综艺/2026"}]}]}});
    case "pcweb.api.mgtv.com":
      return json({data:{list:[{src_clip_id:"317",video_id:14,t1:"第11期:冬日",t2:"2026-12-25"}]}});
    default: return {error:"unavailable"};
  }
}
const emit=x=>process.stdout.write(JSON.stringify(x)+"\n");
let text="";
process.stdin.setEncoding("utf8");
process.stdin.on("data",chunk=>text+=chunk);
process.stdin.on("end",async()=>emit({done:await run(JSON.parse(text),{send,emit})}));
""";
void main() {
  test('CT140 unmatched preview does not consume the final automatic page ID',
      () async {
    await verify((q, t) async* {
      yield {
        'group': [show]
      };
      await Future<void>.delayed(const Duration(milliseconds: 12));
      yield {
        'done': {
          'shows': [
            {...show, 'auto': 0}
          ]
        }
      };
    });
  });
  const root = 'build/windows/x64/runner/Release/data/node';
  test(
      'CT140 packaged Windows worker: streamed preview then final dated match supplies the resume window',
      () async {
    final dir = await Directory.systemTemp.createTemp('ct140-worker-');
    addTearDown(() async => dir.delete(recursive: true));
    await File('$root/node.exe').copy('${dir.path}/node.exe');
    final assets = await Directory('${dir.path}/assets').create();
    for (final name in ['danmu_runner.cjs', 'protocol.js', 'engine.js']) {
      await File('$root/danmu/$name').copy('${assets.path}/$name');
    }
    await Directory('${dir.path}/danmu').create();
    await File('${dir.path}/danmu/danmu_runner.cjs').writeAsString(fixture);
    final stopped = Completer<void>();
    final worker = WindowsDanmuWorker(runtime: dir.path);
    await verify((q, token) async* {
      try {
        yield* worker.run(q, token);
      } finally {
        if (!stopped.isCompleted) stopped.complete();
      }
    });
    // A dense segment can win before the subprocess closes its streams.
    await stopped.future.timeout(const Duration(seconds: 5));
  }, skip: !Platform.isWindows || !File('$root/node.exe').existsSync());
}
