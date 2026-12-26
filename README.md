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

为电视大屏和遥控器从零写的纯原生 X 客户端。只做刷帖、看图、刷视频和点赞收藏，老旧 Android 5.0 电视也能稳跑 60 帧。

## 亮点

- **老电视也能稳跑 60 帧**：纯原生 Kotlin、扁平瀑布流卡片、零过度绘制与连滑节流，在小米老电视（ARMv7）连续快滑实测 `p95 16.3ms`。
- **手机扫码即搜**：告别遥控器戳字母，扫一下二维码即可在手机上打字，关键词实时推送到电视开搜。
- **真正顺手的遥控器交互**：信息流上下键严格防跑焦、帖子详情 50:50 左右分屏、短视频 GPU 硬件层平滑分屏评论，全程单手盲操。
- **外文无感阅读**：外文推文、引用与评论自动译成中文，长按确认或点「原文」随时切回对照。
- **用完即毁的登录隔离**：独立 `:webauth` 子进程内嵌 GeckoView 解决老电视 WebView 登录白屏，登录完成后立即释放，主进程零 WebView 驻留。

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
