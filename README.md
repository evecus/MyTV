# MyTV — 聚合短视频 TV 版（第三方）· Kotlin 工程

一个面向 Android TV / 盒子的**聚合短视频**应用，把 **抖音 / 小红书 / 快手** 三家的内容整合进同一个沉浸式播放流。默认进入为抖音，可在「我的 → 播放设置 → 视频平台」中一键切换，切换后视频来源与历史/收藏同步切换。

> 本项目为第三方技术验证工程，仅用于学习研究，不隶属于任何平台官方。

## 核心特性

| 特性 | 说明 |
|---|---|
| **三平台聚合** | 抖音 / 小红书 / 快手统一数据源接口 `VideoSource`，一套 UI 播三家内容 |
| **平台切换** | 播放设置里左右键切换平台；切换后清空当前流并重新加载对应平台推荐流 |
| **历史/收藏隔离** | 按 `platformId` 隔离，切到哪个平台就只看哪个平台的记录，互不混淆 |
| **沉浸式播放** | VerticalPager 上下切换、自动连播、进度续播、收藏、快进快退 |
| **播放设置** | 清晰度（抖音多档）、倍速、自动连播、影视横屏优先 |
| **体积优化** | R8 压缩 + 资源收缩 + ARM ABI 过滤，Release APK 约 2MB |

## 数据源对比

| 平台 | 接口链路 | 鉴权 | 直链 | 清晰度 | 按 ID 回源 |
|---|---|---|---|---|---|
| 抖音（默认） | 移动 Feed `aweme/v1/feed` | 免签名/免 Cookie | 一步返回 | 多档可选 | 支持 |
| 小红书 | Web SSR（发现页 → 详情） | xsecToken + 浏览器头 | 两步提取 | 单一直链 | 支持 |
| 快手 | Web GraphQL `visionNewRecoFeed` | 免签名/免 Cookie | 一步返回 | 单一直链 | 详情需验证码，走缓存兜底 |

> 三家均免登录。快手详情接口触发验证码，历史/收藏回源依赖本地缓存的 `playUrl`；直链有时效，失效时需回到推荐流重新拉取。

## 平台切换实现

- `Platform` 枚举：`DOUYIN(0)` / `XIAOHONGSHU(1)` / `KUAISHOU(2)`，默认抖音。
- `VideoSource` 接口：`loadFeed(page,count)` + `resolveVideo(id)`，三家各自实现。
- `FeedRepository.setSource()`：切换时清空列表、去重集合与分页游标。
- `StreamViewModel.collectSettings()`：监听平台变化 → 换源 → `loadInitial()`。
- `WatchHistory` 联合主键 `awemeId + platformId`，所有 DAO 查询按平台过滤。

## 遥控器操作

**沉浸流：**

| 按键 | 行为 |
|---|---|
| 上 / 下 | 切换视频，自动播放 |
| OK / 中心键 | 暂停/播放 + 信息浮层；错误态重试 |
| 左 / 右 | 快退 / 快进 10 秒 |
| 菜单键 | 收藏 / 取消收藏 |
| GUIDE / F 键 | 进入「我的」页 |
| 返回键 | 回到导航主页（小窗续播） |

**「我的」页（历史 / 收藏 / 播放设置）：**

| 按键 | 历史/收藏页 | 设置页 |
|---|---|---|
| 上 / 下 | 列表项间移动（±3） | 设置项间移动 |
| 左 / 右 | 切换 Tab | 调整当前项数值（平台项：左右切平台） |
| OK | 播放选中视频 | 循环切换当前项 |
| 删除键 | 删除选中记录 | — |
| 返回键 | 回到视频流 | 回到视频流 |

## 工程结构

```
app/src/main/java/com/mytv/
├── MainActivity.kt
├── data/
│   ├── VideoInfo.kt              # 统一视频模型（含 platformId / 清晰度）
│   ├── FeedRepository.kt         # 仓库：持有 VideoSource，支持 setSource 换源
│   ├── source/
│   │   ├── Platform.kt           # 平台枚举
│   │   ├── VideoSource.kt        # 统一数据源接口
│   │   ├── DouyinSource.kt / DouyinFeedApi.kt
│   │   ├── XiaohongshuSource.kt / XhsFeedApi.kt
│   │   └── KuaishouSource.kt / KuaishouFeedApi.kt
│   ├── settings/SettingsRepository.kt   # DataStore：清晰度/倍速/连播/横屏/平台
│   └── history/                  # Room 观看历史（联合主键 + platformId）
├── player/                       # StreamViewModel / MyViewModel / PlayerViewModel
└── ui/                           # StreamScreen / MyScreen / HomeScreen / theme
```

## 技术栈

| 层 | 选型 | 版本 |
|---|---|---|
| 语言 | Kotlin | 2.0.20 |
| 构建 | Gradle / AGP | 8.9 / 8.6.1 |
| UI | Compose + Material3 | BOM 2024.09.03 |
| 播放器 | Media3 ExoPlayer | 1.4.1 |
| 网络 | OkHttp + kotlinx-serialization | 4.12.0 / 1.7.3 |
| 图片 | Coil | 2.7.0 |
| 本地存储 | Room 2.6.1 + DataStore 1.0.0 | — |
| SDK | compileSdk / minSdk | 35 / 24 |

## 编译

```bash
# 1. 修改 local.properties 的 sdk.dir 为本机 Android SDK 路径
# 2. 编译
./gradlew assembleDebug          # macOS/Linux
gradlew.bat assembleDebug        # Windows

# 产物
app/build/outputs/apk/debug/app-debug.apk
```

Release：`./gradlew assembleRelease`（无签名）；CI 里配置签名 secrets 后产出签名包。

## GitHub Actions 自动构建

[`.github/workflows/release.yml`](.github/workflows/release.yml) 推送 `master` 或手动 `workflow_dispatch` 触发，产物命名：
- `mytv-*-signed.apk`（配置了签名 secrets）
- `mytv-*-unsigned.apk`（未配置）

签名 secrets：`SIGNING_KEYSTORE_BASE64` / `SIGNING_STORE_PASSWORD` / `SIGNING_KEY_ALIAS` / `SIGNING_KEY_PASSWORD`。

## 已知限制

- 三家接口均为第三方非官方链路，可能随平台风控变化而失效。
- 快手详情接口需验证码，历史回源走缓存直链，有时效性。
- 清晰度设置仅抖音多档有效；小红书/快手为单一直链。
- Feed 接口不支持服务端分类/搜索过滤，"影视横屏优先"为端上加权排序实现。
- 抖音 Web 接口（`aweme/v2/web/module/feed` 等）需 a_bogus + x-secsdk 签名且每周跟版本，App 内未接入；`tools/douyin_web_probe.py` 可在本机验证其横屏占比后再决定是否接入。

## 工具：抖音 Web 横屏占比探测

`tools/douyin_web_probe.py` 用 Playwright 驱动浏览器正常访问抖音，被动监听 feed 响应并统计横屏/影视长视频占比，用来验证「Web 接口横屏视频多」的前提（不造签名、不需登录）：

```bash
pip install playwright && python -m playwright install chromium
python tools/douyin_web_probe.py                 # 首页推荐流，滚动 20 秒
python tools/douyin_web_probe.py --mode cinema    # 放映厅频道
python tools/douyin_web_probe.py --seconds 40 --json report.json
```

报告按接口分组输出横屏占比，并与 App 现有移动 Feed 的约 20~25% 做对照。若 Web 通用推荐流横屏 <30%，则换 Web 接口并不能解决横屏少的问题。
