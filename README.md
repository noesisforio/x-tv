<p align="center">
  <img src="docs/banner.svg" alt="X · TV" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-1D9BF0?style=flat-square" alt="MIT License" /></a>
  <a href="https://github.com/noesisforio/x-tv/releases/latest"><img src="https://img.shields.io/badge/Download-v1.0.1_APK-EFF3F4?style=flat-square&logo=android&logoColor=0F1419" alt="Download APK" /></a>
  <img src="https://img.shields.io/badge/Android_TV-5.0%2B_(API_21)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 5.0+" />
  <img src="https://img.shields.io/badge/Kotlin-Pure_Native-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
</p>

<p align="center">
  <img src="docs/screenshots/home.jpg" alt="X · TV 实机截图" width="100%" />
</p>

一个专为客厅大屏和遥控器从零写的纯原生 X 客户端。不套壳、不发帖、没有多余废话，只把「窝在沙发上刷推、看图、刷视频、点赞收藏」做到顺手，老旧 Android 5.0 电视也能稳跑 60 帧。

## 特性

- **两列瀑布流**：为你推荐、正在关注、书签一站齐备；引用推文直接展示配图、视频封面与时长；上下键严格锁定在信息流内防跑焦。
- **50:50 分屏详情**：左侧看主贴、选多图、点引用或进作者主页，右侧独立刷评论；全屏看图支持上下键切图。
- **沉浸式短视频**：首帧出图 1 秒自动隐去 UI，评论区采用 GPU 硬件层左右分屏动画，支持上下连刷。
- **手机扫码搜索**：无热搜干扰，仅留最近搜索记录，扫一下屏幕二维码即可在手机上打字实时推到电视开搜。
- **统一个人中心**：看自己和看别人都提供 `帖子 / 回复 / 转贴 / 视频⇄图片` 四个 Tab。
- **自动中文翻译**：外文直接替换为中文，不做双语堆叠；点击右侧「原文」或长按确认键随时切换。
- **老电视友好登录**：GeckoView 隔离在 `:webauth` 子进程里专司官方网页登录，登完即毁，日常主进程零 WebView。

## 遥控器快捷键

| 按键 | 作用 |
|---|---|
| `菜单键` | 任意信息流 / 搜索 / 个人中心刷新并置顶 |
| `长按确认键` | 任意帖子或评论强制翻译 / 切换原文 |
| `最顶部按上` / `最右侧按右` | 切至顶部刷新按钮 |
| `短视频内左 / 右 / 确认` | 快退 5 秒 / 呼出右侧操作栏 / 暂停播放 |
| `个人中心「视频/图片」Tab 再按确认` | 切换视频与图片列表 |

## 架构概览

```mermaid
flowchart LR
    subgraph Main["主进程（纯原生 Kotlin · 零 WebView）"]
        UI["Feed / Search / Profile / Detail / ShortVideo"]
        API["XApiClient (Relay GraphQL) + XBootstrap"]
        MEDIA["Media3 ExoPlayer + Glide RGB_565"]
        EXTRA["LanSearchServer (扫码搜) + TweetTranslator"]
    end

    subgraph Auth["独立子进程 :webauth（登完即毁）"]
        GECKO["GeckoView 138 + cookie_bridge"]
    end

    UI --> API
    UI --> MEDIA
    UI --> EXTRA
    GECKO -- "同步 auth_token + ct0" --> API
```

> 小米电视（`MiTV_MTEQ0`，ARMv7）30 步连续快滑 `framestats` 实测：`Missed Vsync = 0`、`Slow UI = 0`、`Slow GPU Draw = 0`，帧耗时 `p50 10.8ms / p95 16.3ms`。

## 安装与编译

直接前往 [Releases](https://github.com/noesisforio/x-tv/releases/latest) 下载 APK，或自行编译：

```bash
git clone git@github.com:noesisforio/x-tv.git
cd x-tv
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
gradle assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

## 说明与协议

- 网络直连电视或路由器既有环境；若遇 X 接口变动，在 **个人中心 → 设置 → 刷新接口配置** 同步即可。
- 第三方开源学习工具，与 X Corp. 无关，基于 [MIT License](LICENSE) 开源。
