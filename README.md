# TGReel

极简、高性能、低功耗的 Jetpack Compose 短视频版 Telegram 客户端（MVP）。

## 核心设计

- **纯黑 OLED 极简 UI**：仅 `刷刷` / `收藏` / `设置` 3 个视图，顶部复用 Telegram 原生 **Chat Folders（对话分组）**。
- **低功耗硬件直出**：使用 `PlayerView` 默认 **`SurfaceView`**（零 `TextureView` GPU 拷贝、零实时模糊背景），仅维护 **2 实例 LRU 播放器池** + 静置彻底释放。
- **零 HTTP 代理开销的边下边播**：自定义 Media3 [`TdLibDataSource`](app/src/main/java/app/tgreel/playback/TdLibDataSource.kt) 直读 TDLib 本地文件并按 512 KB 校验已下载窗口，不启动本地 `ServerSocket`。
- **极简手势**：
  - 上下滑动切帖子；`mediaAlbumId` 相册自动合并为单帖内横向轮播
  - 单击暂停/播放、双击静默点赞（轻触感反馈，无飘心动画）、长按左右边缘 25% 区域 `2.0x` 快进
  - 图片双指缩放时自动锁定外层横竖翻页
  - 右侧独立「横屏」按键，配合 `configChanges` 无缝旋转不断流
- **内容级去重 & 负反馈**：按 `remote.uniqueId` 跨群去重，「不感兴趣」屏蔽内容本身（带 3 秒撤销），不误伤来源群。
- **收藏直通 Telegram**：收藏直接转发至 **Telegram「我的收藏夹」（Saved Messages）**，同时在 Room 本地镜像索引实现秒开。
- **网络友好**：默认直连（开启 **Clash TUN / 系统 VPN** 即可直接连通），设置页保留可选 SOCKS5 / HTTP 代理配置。
- **保护账号与硬盘**：内置 `FloodGate` 限流退避熔断 + 前缀预载（不并发抢带宽）+ TDLib `OptimizeStorage` 缓存上限治理 + 蜂窝预载限制。

## 本地构建

环境要求：JDK 17+、Android SDK（API 35）、Gradle 8.8（TDLib 预编译库通过 Maven Central `io.github.tdlib-android` 自动拉取，无需 NDK 或手动下载 AAR）。

```bash
gradle testDebugUnitTest assembleDebug
```

产物路径：`app/build/outputs/apk/debug/app-debug.apk`

首次打开 App 填入自己在 [my.telegram.org](https://my.telegram.org) 申请的 `API ID` 和 `API Hash` 即可登录。

## GitHub Actions

仓库已内置 [`.github/workflows/build.yml`](.github/workflows/build.yml)，推送到 GitHub 后会自动执行单测并打包上传 Debug APK。
