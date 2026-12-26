<p align="center">
  <img src="docs/banner.svg" alt="X · TV Banner" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-1D9BF0?style=flat-square" alt="MIT License" /></a>
  <a href="https://github.com/noesisforio/x-tv/releases/latest"><img src="https://img.shields.io/badge/Download-v0.1.0_APK-EFF3F4?style=flat-square&logo=android&logoColor=0F1419" alt="Download APK" /></a>
  <img src="https://img.shields.io/badge/Android_TV-5.0%2B_(API_21)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 5.0+" />
  <img src="https://img.shields.io/badge/Kotlin-Pure_Native-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Media3-ExoPlayer-FF6F00?style=flat-square" alt="Media3" />
</p>

## 实机画面预览

<p align="center">
  <img src="docs/screenshots/home.jpg" alt="X · TV 首页两列瀑布流实机截图" width="100%" />
</p>

> 纯黑 OLED 背景 + 精简左侧图标栏 + 两列瀑布流 + 外文自动中文翻译 + 引用推文完整呈现，全部在客厅电视真机上逐像素打磨。

## 为什么会做 X · TV？

老实说，最初只是想在晚上窝在沙发里，拿电视遥控器安安静静地刷一会儿 X —— 看看关注的人发了什么、点个赞、存个书签、顺手刷几个短视频，**不发帖、不折腾**。

但真去电视上试了一圈，结果全是一言难尽：
- 手机版直接装电视上，竖屏拉伸、焦点全乱，按两下方向键就不知道光标飞哪去了；
- 套壳浏览器方案在老旧电视（1GB/2GB 内存、老款 ARMv7 芯片）上卡成幻灯片，光加载页面就能把系统内存吃干；
- 更别提拿遥控器在电视上打字搜索了，输个英文词能把人逼疯。

所以干脆从零写了一个 **真正为大屏和遥控器而生的 X 客户端 —— X · TV**。

它没有任何花里胡哨的引导弹窗和废话小字，纯 OLED 全黑底色、`#1A1A1A` 极细分割线，每一处焦点走向、每一段滚动动画、甚至连「连按方向键时该不该跳出信息流」都在客厅真实的小米电视上一遍遍拿遥控器按着磨出来的。

---

## 核心特性一览

### 1. 纯净大屏体验 & 两列瀑布流信息流
- **精简左侧图标栏**：为你推荐 / 正在关注 / 搜索 / 书签 / 底部个人头像，无冗余文字干扰，激活态自动切换实心白色图标。
- **高密度两列瀑布流**：支持引用推文（完整展示被引用帖子的图片、视频封面、时长与多图角标）、多图、GIF、短视频，底部自带「加载更多」20 条/页无缝分页。
- **遥控器上下键严格锁定**：只要还在信息流里，上下键就 100% 为信息流滚动负责，绝不会中途误跳去左侧栏或刷新按钮；只有在**滚到最顶部继续按上**，或在**最右侧列按右**时才会切去顶部刷新按钮。

### 2. 50:50 左右分屏帖子详情 & 上下切图
- **左侧主贴区**：支持独立选中作者头像进个人中心、独立选中并点开引用推文、多图网格逐张精准选图，配 `TvSmoothScrollView` 平滑缓动滚动。
- **右侧独立评论区**：严格过滤只显示真实回复，无评论时展示清爽缺省页，右侧栏与主贴区左右键自由穿梭。
- **全屏看图器**：遥控器「上 / 下」键丝滑垂直切换多图并预加载相邻原图。

### 3. 沉浸式短视频 & 60fps 左右分屏评论
- 信息流、搜索或个人中心里点开任意视频即可进入沉浸式播放，上下键带阻尼动画切下一个视频，支持后台预拉队列与自动连播。
- 视频出首帧后 **1 秒无操作自动隐去 UI**，只在主动按确认暂停时显示暂停标识，缓冲加载不遮画面。
- 右侧紧凑功能栏（作者头像 / 评论 / 喜欢 / 书签 / 静音），点开评论采用**纯 GPU 硬件层动画**平滑左右分屏（不触发布局重排掉帧），顶部还会完整展示视频原帖全文。

### 4. 手机扫码实时搜索（告别电视打字）
- 搜索页**没有热搜、没有推荐垃圾流**，左侧只留本地「最近搜索」记录，右侧常驻一个局域网二维码。
- 手机扫一次码打开暗黑搜索页，输入关键词点发送，电视立刻同步开搜；同一页面还能连续发新词、点历史词，不用反复扫码。
- 支持 **热门 / 最新 / 媒体** 三个结果分类筛选。

### 5. 统一的个人中心（看自己也看别人）
- 在短视频右侧栏或详情页主贴里，遥控器直接选中作者头像按确认即可进入 TA 的主页。
- 无论看自己还是看别人，统一提供 **帖子 / 回复 / 转贴 / 视频 ⇄ 图片（再按确认一键切换）** 四个带左侧图标的 Tab，向下滚动后顶栏才会淡入显示作者名字。

### 6. 无痛阅读外文：自动翻译 + 一键还原原文
- 自动将英文、日文、韩文等外文推文、引用与评论直接替换为中文，**不做啰嗦的双语堆叠**，只在右侧留一个清爽的「原文」按钮按需切换。
- 在任意推文或详情正文字区**长按确认键**，随时强制翻译或切回原文。

### 7. 老电视也能登录：进程隔离的 GeckoView 认证
- 很多老旧 Android 5.0–9.0 电视自带的系统 WebView 太老，打开 X 登录页直接白屏。
- X · TV 将 Mozilla GeckoView 独立隔离在 `:webauth` 子进程，仅用于官方网页登录并安全提取会话凭证（`auth_token` / `ct0`）；**登录完成后立即销毁子进程，日常刷贴主进程 0 WebView、内存占用极低**。

---

## 遥控器快捷键速查

| 场景 | 按键 | 效果 |
|---|---|---|
| 任意信息流 / 个人中心 / 搜索结果 | `菜单键 (MENU)` | 一键刷新并回到顶部 |
| 任意推文卡片 / 详情正文 / 引用 / 评论 | `长按确认键 (OK)` | 强制翻译或切换「译文 / 原文」 |
| 信息流最左侧列 | `左键` | 切回左侧导航栏 |
| 信息流最右侧列 / 信息流最顶部 | `右键` / `上键` | 切至顶部刷新按钮（按左或下回到原卡片） |
| 短视频播放中 | `上 / 下` | 切换上 / 下一个视频 |
| 短视频播放中 | `右键` | 呼出右侧操作栏（头像 / 评论 / 赞 / 书签 / 静音） |
| 短视频播放中 | `左键` / `确认键` | 快退 5 秒 / 暂停与继续播放 |
| 个人中心「视频 / 图片」Tab | 选中后再按 `确认键` | 在「视频」与「图片」之间切换 |

---

## 架构设计

```mermaid
flowchart LR
    subgraph Main["主进程（纯原生 Kotlin · 零 WebView）"]
        UI["UI 层\nMainActivity / Feed / Search / Profile / Detail / ShortVideo"]
        RV["TvFeedRecyclerView +\nWaterfallTweetVH（极扁平布局）"]
        API["XApiClient\n2026 Relay GraphQL 直连"]
        BOOT["XBootstrap + XClientTransaction\n实时解析 queryId 与交易签名"]
        MEDIA["Media3 ExoPlayer +\nGlide (RGB_565 低内存解码)"]
        LAN["LanSearchServer\n局域网手机扫码搜索服务"]
        TRANS["TweetTranslator\n外文检测与中文翻译缓存"]
    end

    subgraph Auth["独立子进程 :webauth（用完即毁）"]
        GECKO["Mozilla GeckoView 138\n官方 X 登录页"]
        EXT["WebExtension cookie_bridge\n捕获 HttpOnly auth_token + ct0"]
    end

    UI --> RV
    UI --> API
    UI --> MEDIA
    UI --> LAN
    RV --> TRANS
    API --> BOOT
    GECKO --> EXT
    EXT -- "同步会话后立即销毁 :webauth" --> API
```

---

## 老电视真实性能压测

在真实 **小米电视（`MiTV_MTEQ0`，Android 10，ARMv7）** 上使用 `adb shell dumpsys gfxinfo framestats` 对信息流执行 **30 步连续快速滑动** 实测：

| 压测指标 | 实测结果 | 说明 |
|---|---|---|
| **Missed Vsync（丢同步）** | **0** | 零垂直同步丢失 |
| **Slow UI thread（主线程卡顿）** | **0** | 独立扁平布局 + 零绑定期对象分配 |
| **Slow bitmap uploads** | **0** | `RGB_565` 420×236 低内存解码 |
| **Slow issue draw commands** | **0** | 消除 6 层冗余全黑 Overdraw |
| **帧耗时 p50 / p90 / p95** | **10.8ms / 15.0ms / 16.3ms** | 96.7% 帧稳锁 60fps（预算 `16.67ms`） |

---

## 自行编译与安装

### 环境要求
- JDK 17+（推荐 JDK 21）
- Android SDK（`compileSdk = 37`，`minSdk = 21`）
- Gradle 9.x

### 编译步骤

```bash
git clone git@github.com:noesisforio/x-tv.git
cd x-tv

# 配置你的 Android SDK 路径（或设置 ANDROID_HOME 环境变量）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 编译 Release 包
gradle assembleRelease
```

生成的安装包位于：
```text
app/build/outputs/apk/release/app-release.apk
```

### 通过 ADB 安装到电视

```bash
adb connect <电视局域网IP>:5555
adb install -r app/build/outputs/apk/release/app-release.apk
```

---

## 常见问题

**Q：支持在电视上发帖、回复或私信吗？**
A：刻意没做。电视遥控器本质上是消费型设备，X · TV 专注于把「刷帖、搜索、看图、刷视频、点赞、收藏、看主页」做到极致顺手，保持体量轻巧。

**Q：网络连通性怎么解决？**
A：直接走你电视或路由器本身的全局网络 / 旁路由即可，App 内已去掉繁琐的内置代理配置项，保持设置页清爽干净。

**Q：接口变动导致加载失败怎么办？**
A：进入 **个人中心 → 设置 → 刷新接口配置**，App 会自动从 `x.com` 实时同步最新 Relay GraphQL `queryId` 与签名参数，无需等待发新版。

---

## 免责声明与开源协议

- 本项目为第三方开源学习与个人电视端浏览工具，与 X Corp. 无任何官方关联；请遵守 X 平台服务条款与当地法律法规，切勿用于自动化抓取或滥用。
- 本项目基于 [MIT License](LICENSE) 开源，欢迎提 Issue 或 PR 一起打磨更好的客厅刷推体验。
