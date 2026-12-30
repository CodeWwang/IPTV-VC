# 维奇智能 VCTV

> 面向 Android TV 与手机 / 平板端原生直播播放器，基于 Kotlin 与 AndroidX Media3（ExoPlayer）构建。

维奇智能 VCTV 是一个轻量的 IPTV 直播客户端：读取 M3U 订阅源，按分组整理频道并缓存到本地，配合 XMLTV 节目单（EPG）展示正在播出和即将播出的节目，选中频道即可直接开始播放。应用同时面向两种场景做了交互适配——电视端使用遥控器方向键与频道键，手机 / 平板端使用触屏手势与可自动隐藏的边缘把手。

> **提示**：本项目只提供播放器与频道、节目单展示能力，**不提供、不托管、不分发任何直播视频内容**。代码中内置的订阅源与 EPG 地址仅为演示用途，可在源码中替换为你自己的合法数据源。

## 功能特性

- **直播播放**：基于 Media3 ExoPlayer，支持 HLS 直播流播放，横屏沉浸式全屏显示与加载动画。
- **频道订阅与本地缓存**：首次启动拉取 M3U 订阅，解析后写入本地磁盘缓存并生成索引；缓存有效期内优先使用本地数据，过期后自动刷新（默认 6 小时）。
- **分类浏览与搜索**：频道按分组归类并排序展示，支持分类切换及按频道名称关键词搜索。
- **多线路与故障自愈**：同一频道的多条播放线路自动合并；播放长时间卡缓冲或只听到静音时自动尝试其他线路，失败线路进入冷却，同时记住可用线路；支持手动切换音轨与线路。
- **EPG 节目单**：解析 XMLTV 格式节目单（支持 gzip 压缩），展示当前与后续节目并缓存，过期或缺失时自动从多个候补地址重新获取。
- **隐藏与恢复频道**：可将不关心的频道隐藏，隐藏记录本地持久化保存，不参与列表与播放顺序，并可随时恢复。
- **电视遥控器适配**：方向键与频道加减键切换频道，左右键打开频道抽屉 / 节目单抽屉，确定键确认播放，返回键收起面板；支持长按连发切台并做了防抖处理。
- **手机 / 平板触控适配**：触屏设备上默认隐藏控件，点击画面中心或从屏幕边缘滑动可唤出对应抽屉 / 把手，控件数秒后自动隐藏。
- **线路诊断**：内置诊断弹窗，可查看合并后频道与线路数量、本机隐藏数量、当前线路地址等运行信息。
- **隐私友好**：无账号体系，未集成广告、统计或埋点 SDK；仅申请网络相关权限，缓存数据只保存在设备本地。

## 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言 | Kotlin 2.0.21 |
| 构建工具 | Gradle 8.10.2、Android Gradle Plugin 8.7.3 |
| 播放内核 | AndroidX Media3 1.5.1（ExoPlayer、HLS、UI） |
| 网络 | OkHttp 4.12.0 |
| UI | 原生 Android View、AppCompat、RecyclerView、ViewBinding |
| 最低系统 | Android 6.0（API 23） |
| 目标 / 编译 SDK | API 35 |
| JDK | 17 |

## 项目结构

```text
IPTV-VC/
├── app/
│   ├── build.gradle.kts                 # 模块配置、版本号、依赖与发布任务
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/fnos/iptv/tv/
│       │   ├── MainActivity.kt          # 播放页与全部交互逻辑
│       │   ├── AudioMonitor.kt          # 播放音频静音检测（仅解码后观察，不录音）
│       │   ├── AudioSelection.kt        # 音轨选择
│       │   ├── crypto/CKeyManager.kt    # 部分线路的密钥生成实现
│       │   ├── data/                    # 订阅解析与缓存、EPG、线路探测、隐藏规则
│       │   ├── model/                   # 频道与节目数据模型
│       │   └── ui/                      # 频道 / 节目列表适配器与自定义视图
│       └── res/                         # 布局、主题、图标与字符串
├── gradle/wrapper/                      # Gradle Wrapper
├── build.gradle.kts                     # 根构建脚本
├── settings.gradle.kts                  # 仓库镜像与模块声明
├── gradle.properties
└── README.md
```

## 快速开始

### 环境要求

- JDK 17；
- Android SDK Platform 35 及对应 Build-Tools；
- Android Studio（支持 AGP 8.7.3 的版本），或命令行 Gradle 环境；
- 设备或模拟器系统为 Android 6.0 及以上。

### 编译调试版本

在项目根目录执行：

```powershell
# Windows
.\gradlew.bat :app:assembleDebug

# macOS / Linux
./gradlew :app:assembleDebug
```

构建产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

也可以直接使用 Android Studio 打开项目根目录，等待 Gradle 同步完成后运行 `app` 配置。

> 首次构建需要联网下载 Gradle 与依赖。仓库已在 `settings.gradle.kts` 与 Gradle Wrapper 中配置了国内镜像地址，如你的网络环境不同可自行调整。

### 构建发布版本

```powershell
# Windows
.\gradlew.bat :app:deliverRelease

# macOS / Linux
./gradlew :app:deliverRelease
```

`deliverRelease` 会执行 `assembleRelease`，并把生成的 APK 复制到 `dist/VCTV<版本号>.apk`（当前版本为 `dist/VCTV2.0.apk`）。

> **签名说明**：当前仓库中的 release 构建沿用了调试签名（`app/build.gradle.kts` 中 `signingConfig = signingConfigs.getByName("debug")`），仅适合本地安装测试。如需公开分发，请配置你自己的 keystore，且不要将签名文件提交到仓库。

### 安装到设备

通过 ADB 安装：

```bash
adb install -r dist/VCTV2.0.apk
```

也可以把 APK 拷贝到电视 / 电视盒子后，用文件管理器安装（需允许“安装未知来源应用”）。

## 配置说明

本项目没有独立的配置文件，常用配置都位于源码中：

| 配置项 | 位置 |
| --- | --- |
| 订阅源地址（M3U） | `app/src/main/java/com/fnos/iptv/tv/data/ChannelRepository.kt` 中的 `SUBSCRIPTION` |
| 订阅刷新周期 | 同上文件中的 `REFRESH_MS`（默认 6 小时） |
| EPG 地址 | `app/src/main/java/com/fnos/iptv/tv/data/EpgRepository.kt` 中的 `DEFAULT_EPG` 及候选列表 |
| 版本号、版本名、包名 | `app/build.gradle.kts` 中的 `iptvVersion`、`versionCode`、`applicationId` |
| 应用显示名称 | `app/build.gradle.kts` 中的 `resValue("string", "app_name", ...)` |

> 仓库自带的订阅源、EPG 地址均为第三方公开地址，仅作演示，**不保证长期可用、内容合法或稳定**。请在构建前替换为你拥有合法使用权限的数据源。

## 使用方式

- **遥控器**：`←` 打开频道抽屉，`→` 打开节目单，`↑ / ↓` 或遥控器频道键快速切台，确定键确认 / 播放，返回键收起面板；在频道抽屉内可用方向键移动并确认。
- **触屏设备**：点击画面中央显示边缘把手，从左右边缘滑动可打开频道抽屉或节目单；无操作一段时间后控件自动隐藏。
- **频道搜索**：在频道抽屉顶部的搜索框输入关键词即可筛选频道。
- **隐藏频道**：在频道操作中选择隐藏，之后可通过“已隐藏”入口恢复。

## 注意事项

- 直播源地址可能随时失效或变更，播放失败时应用会自动尝试其他线路，但最终仍取决于数据源本身。
- 为兼容部分以明文 HTTP 提供的线路，清单中开启了 `usesCleartextTraffic`；如你的数据源全部为 HTTPS，可自行关闭。
- 当前项目尚未配置持续集成（CI）与自动化测试，主要构建流程在离线 / 隔离环境中验证，真机表现请自行测试。

## 免责声明

- 本项目仅供学习、研究与个人技术测试使用，请勿用于任何商业用途或违法用途。
- 本项目不提供任何视频内容、直播源或节目数据，也不对第三方内容的版权、准确性与可用性负责。
- 代码中涉及的第三方订阅源、EPG 地址、服务名称及商标归其各自权利人所有；本项目与其无任何关联。
- 使用本项目前请确认你所在地区的相关法律法规，以及所使用数据源的授权情况。因使用本项目产生的任何版权纠纷或法律责任由使用者自行承担。

## 许可证

本项目基于 [MIT License](LICENSE) 开源，你可以自由使用、修改和分发本项目的代码，但需保留版权与许可声明。第三方数据源、节目数据及相关商标不随本项目授权。
