# TGReel

极简、高性能、低功耗的 Jetpack Compose 短视频版 Telegram 客户端（MVP）。

## 核心设计

- **纯黑 OLED 极简 UI**：仅 `刷刷` / `收藏` / `设置` 3 个视图，顶部复用 Telegram 原生 **Chat Folders（对话分组）**。
- **低功耗硬件直出**：使用 `PlayerView` 默认 **`SurfaceView`**（零 `TextureView` GPU 拷贝、零实时模糊背景），最多同时保留两个播放器。一个播放当前视频，另一个静音预热。离开播放页 25 秒后释放播放器。
- **零 HTTP 代理开销的边下边播**：自定义 Media3 [`TdLibDataSource`](app/src/main/java/app/tgreel/playback/TdLibDataSource.kt) 直读 TDLib 本地文件，仅消费已确认下载的连续区间，不启动本地 `ServerSocket`。
- **极简手势**：
  - 上下滑动切帖子；`mediaAlbumId` 相册自动合并为单帖内横向轮播
  - 单击暂停/播放、双击静默点赞（轻触感反馈，无飘心动画）、长按左右边缘 25% 区域 `2.0x` 快进
  - 图片双指缩放时自动锁定外层横竖翻页
  - 右侧独立「横屏」按键，配合 `configChanges` 无缝旋转不断流
- **内容级去重 & 负反馈**：按 `remote.uniqueId` 跨群去重，「不感兴趣」屏蔽内容本身（带 3 秒撤销），不误伤来源群。
- **收藏直通 Telegram**：收藏直接转发至 **Telegram「我的收藏夹」（Saved Messages）**，同时在 Room 本地镜像索引实现秒开。
- **网络友好**：默认直连（开启 **Clash TUN / 系统 VPN** 即可直接连通），设置页保留可选 SOCKS5 / HTTP 代理配置。
- **保护账号与硬盘**：内置 `FloodGate` 限流退避熔断 + 分优先级预载 + TDLib `OptimizeStorage` 缓存上限治理 + 蜂窝预载限制。

## 用 GitHub Actions 构建和更新

本地无需安装 Android SDK。仓库的 [Build Android APK](.github/workflows/build.yml) 在推送到 `main` 或 `master` 时自动运行，也可以在 GitHub 的 **Actions → Build Android APK → Run workflow** 选择这两个分支之一。PR 只执行单测和编译检查。

**需要覆盖安装时请保留旧 APK 使用的签名私钥。** 当前安装包沿用 `app.tgreel.debug`，版本为 `0.5.0`（versionCode 6），支持 Android 8 及以上的 arm64-v8a 设备。CI 分发包关闭调试模式，普通本地 Debug 构建仍可调试。

在仓库 **Settings → Secrets and variables → Actions → Secrets** 中保留或设置以下四项。已有配置且匹配旧版时无需更改。不要提交密钥库、密码或 Base64 内容。

| Repository secret | 填写内容 |
| --- | --- |
| `DEBUG_KEYSTORE_BASE64` | 原签名密钥库文件的 Base64 编码 |
| `DEBUG_KEYSTORE_PASSWORD` | 密钥库密码 |
| `DEBUG_KEY_ALIAS` | 原密钥别名 |
| `DEBUG_KEY_PASSWORD` | 该别名对应的私钥密码 |

建议在 **Variables** 添加 `DEBUG_CERT_SHA256`，填入手机上已安装版本的签名证书 SHA-256 指纹，可带冒号。未设置时，工作流会查找同分支最近 20 次成功运行中的推送或手动构建，使用最近一次有 `tgreel-debug-apk` 的 APK 作签名基准。只有手机上安装的也是该签名的版本，才具备覆盖更新的签名条件。GitHub 无法直接读取手机上已安装应用的证书。

- 签名验证通过后，在该次运行的 **Artifacts** 下载 `tgreel-debug-apk`，解压后安装。证书指纹见运行摘要。
- 四项全空，或者没有指定指纹且没有可用的历史 APK 时，只做编译和测试。配置不完整、旧包签名无效、证书不匹配或新包验签失败时，工作流报错。上述情况都不会上传 APK。
- 如果旧包是临时密钥签名且原私钥已丢失，仅有旧 APK 或证书指纹无法恢复更新能力。请勿为尝试覆盖安装而直接卸载，卸载会清除应用本地数据。

## 播放与滑动

首页和收藏全屏页使用同一套翻页逻辑。拖动时保留原音频，停稳后按实际显示的相册项切换。当前视频显示首帧并进入就绪状态后，等可播放缓冲达到 1.2 秒或播放器已停止加载，再按滚动方向准备后续媒体。此时快速翻页，对未预热的目标最多试取 512 KiB 前缀。当前视频再次缓冲超过 250 毫秒时暂停相邻视频预载，缓冲恢复后再继续。拖动进度条时，如可能命中已下载的其他片段，先向 TDLib 查询该位置的连续缓存长度。

| 用途 | TDLib 优先级 | 非计费网络 | 计费网络 |
| --- | --- | --- | --- |
| 当前视频 | 32 | 连续读取 | 连续读取 |
| 静音预热 | 20 | 前 4 MiB | 前 2 MiB |
| 后续一条 | 4 | 前 1 MiB | 前 512 KiB |

预热允许额外访问文件末尾 512 KiB 内的 MP4 索引，实际流量还受 TDLib 下载块大小和已有缓存影响。计费网络仅预载已知大小且符合设置上限的视频。VPN 的计费状态以 Android 报告为准。首次打开、拖动到未缓存处及高码率视频的等待时间也受 Telegram 节点、媒体封装和设备解码能力影响。

相关开源实现与接口可查阅 [Media3 短视频示例](https://github.com/androidx/media/tree/release/demos/shortform)、[Telegram Android 流式文件读取](https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/java/org/telegram/messenger/FileStreamLoadOperation.java) 和 [TDLib 文件 API](https://github.com/tdlib/td/blob/master/td/generate/scheme/td_api.tl)。

## 可选的本地构建

环境要求：JDK 17+、Android SDK（API 35）、Gradle 8.8（TDLib 预编译库通过 Maven Central `io.github.tdlib-android` 自动拉取，无需 NDK 或手动下载 AAR）。

```bash
gradle testDebugUnitTest assembleDebug
```

产物路径：`app/build/outputs/apk/debug/app-debug.apk`

首次打开 App 填入自己在 [my.telegram.org](https://my.telegram.org) 申请的 `API ID` 和 `API Hash` 即可登录。
