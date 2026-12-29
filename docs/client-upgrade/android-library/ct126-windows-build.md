# CT-126 Windows 干净构建与验包

本次从 `75e3a5e4` 的独立副本复现 [CT-124](ct124.md) 的构建差异。保留 [流水线](../../../.github/workflows/build-multiplatform.yml) 的 Flutter 3.38.9、Dart 3.10.8 和 Windows 0.7.8（85）。仅调整 Windows 与鸿蒙共用的 [依赖锁](../../../flutter/pubspec.lock)、Windows 构建和验包。应用源码、独立 Apple 工程、更新通道均未改动。

## 复现结果

| 试验 | 实测结果 |
| --- | --- |
| 基线锁，已有缓存，`flutter pub get --offline --enforce-lockfile` | 退出码 65，提示需要改变 21 个依赖。锁中记录 Dart ≥3.13.0、Flutter ≥3.47.0。 |
| 基线锁，独立空 Pub 缓存，普通在线 `flutter pub get` | 成功，但重写 21 个包的版本和对应内容摘要。126 个包名保持不变。离线普通解析、在线普通解析和 CT-124 开发包隔离锁逐字节相同。 |
| 新锁，另一个独立空 Pub 缓存，`flutter pub get --enforce-lockfile` | 成功。新锁记录 Dart ≥3.10.0 且 <4.0.0、Flutter ≥3.38.0。随后离线严格解析、测试和构建均未改变锁文件。 |

新锁 SHA-256 为 `183861920f871051ffda8ff593163ed4a3713f7a819729d2be9474206df8fddd`。共享检查与 Windows 作业显式严格解析。生成 Windows runner、测试和构建均用 `--no-pub`，最后用 `git diff --exit-code -- pubspec.lock` 检查漂移。复现用的是空项目输出和独立 Pub 缓存，编译器与 Flutter SDK 已预装。

## Windows 复测

在全新检出中使用 x64 JDK 17、带 C++ 桌面组件的 Visual Studio 2022、CMake、Python 3.12 和上述 Flutter SDK。将 `JAVA_HOME` 指向 JDK 根目录，以下命令从仓库根目录开始，在 PowerShell 7.4 或更高版本中运行。完整运行时装配、安装程序编译和失败检查以流水线 `build-windows` 为准。

```powershell
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $true
$env:PUB_CACHE = Join-Path $env:TEMP ([guid]::NewGuid().ToString())
python scripts/test_windows_package.py
Set-Location flutter
python prepare_platform.py
flutter create --platforms=windows --project-name=marco_movie --no-pub .
python prepare_platform.py
flutter pub get --enforce-lockfile
cmake -S packages/quickjs_engine/native -B packages/quickjs_engine/native/build -A x64
cmake --build packages/quickjs_engine/native/build --config Release --parallel 4
flutter test --no-pub
$edition = (Get-Content edition-versions.json -Raw | ConvertFrom-Json).windows
flutter build windows --no-pub --release --build-name="$($edition.versionName)" --build-number="$($edition.buildNumber)"
git diff --exit-code -- pubspec.lock
```

- `jni` 1.2.1 的 Flutter 插件分支允许找不到 JVM 时跳过本机目标。Windows 作业配置 Zulu x64 JDK 17，检查 `javac.exe`、`jni.h`、`jni_md.h`、`jvm.lib` 和 `jvm.dll`。本机 CMake 缓存显示插件使用自己的头文件目录，`JAVA_JVM_LIBRARY` 指向所选 JDK 的 `lib/jvm.lib`。流水线核对该路径及成品中的 x64 `dartjni.dll`。
- 直接构建只生成 `data/flutter_assets/NativeAssetsManifest.json`。先跑测试再构建还会复制测试生成的 `native_assets.json`，它可能带有测试机绝对路径。制包前用发布清单生成根目录副本，验包时要求两份逐字节一致并检查 JSON 格式。当前 `native-assets` 是合法空对象。
- [验包脚本](../../../scripts/verify_windows_package.py) 检查安装程序输入目录的 x64 可执行文件、JNI、QuickJS、MPV、Node、Python、运行脚本及五个弹幕文件，再逐文件核对 ZIP 清单、大小、CRC 和 SHA-256。Python 自检使用 `-I -B`，后续运行时测试在解压副本中执行。实测消除了 111 份自检生成的字节码缓存。

在 `flutter` 目录复验已按流水线装配的发布目录和便携包可运行以下命令。

```powershell
$release = "build/windows/x64/runner/Release"
$version = (Get-Content edition-versions.json -Raw | ConvertFrom-Json).windows.versionName
python ../scripts/verify_windows_package.py --release "$release" --zip "dist/MarcoMovie-$version-windows-x64.zip"
```

## 本地验证与边界

- Windows x64 使用 JDK 17.0.21.1、Visual Studio 2022、CMake 3.31.6、宿主 Python 3.14.6 完成干净 Release 和测试后重构建。工作流 YAML 与 Windows PowerShell 语法解析通过，执行 JDK 预检时完整环境通过、残缺目录被拒绝。安装脚本静态检查通过。
- 全部 Flutter 测试通过 2,017 项，按环境条件跳过 23 项。随后单跑包内 MPV 相关测试 13 项、Windows Node 运行时 1 项，全部通过。便携 ZIP 与 Release 的 837 个文件全部一致。解压后 Node 22.22.3 离线弹幕测试通过，嵌入式 Python 3.11.9 桥接及原生音频的 10 项 Flutter 测试也通过。各轮有重叠，不累计计数。
- Python 构建测试通过 33 项，另有验包 8 项、嵌入式 Python 制包 5 项、平台包命名等 22 项通过。验包反例覆盖缺件、空文件、JNI 架构错误、无效或不一致的清单、重复 ZIP 路径、同尺寸替换和 CRC 损坏。
- 鸿蒙与共享 Flutter 回归在另一副本运行 30 个测试文件，189 项通过、1 项可选流程录制跳过。指定 `MARCO_FLOW_DIR` 与 `MARCO_FLOW_STILLS=1` 后该项单跑通过。另产出 8 张布局截图，折叠与原生停靠栏 Node 测试通过 8 项。`prepare_ohos.py --patch-pubspec` 隔离通用锁，`--restore-pubspec` 逐字节恢复锁文件及两份 pubspec。
- 未运行远端 GitHub Actions。本机无 Inno Setup 编译器，未编译和安装 Setup。鸿蒙独立作业使用单独的 `oh-3.35.7-release` 工具链，此处未构建 HAP 或操作设备。未发布任何制品。
