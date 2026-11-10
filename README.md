# miniPlayer

基于 **libVLC 3.7.7** 的 Android 全格式音视频播放器。目标:手机上播放各种视频资料,格式兼容性优先。

## 功能

- **全格式播放**:MKV / MP4 / AVI / RM/RMVB / WMV / FLV / TS / WebM / MPG / VOB…(libVLC 软/硬解,硬解失败自动回退软解)
- **音频播放**:MP3 / FLAC / AAC / OGG / OPUS / WAV…;后台播放 + 通知栏/锁屏/耳机蓝牙控制(系统 MediaSession)
- **字幕**:内封字幕轨道切换,外挂 srt/ass/vtt 即时加载(播放中点视频轨旁的字幕按钮)
- **倍速播放**:0.25×–4×
- **手势操作**:横向滑动 seek(预览时间),左侧上下调亮度,右侧上下调音量,单击开关控制条,双击播放/暂停
- **断点续播**:自动记住每个文件的播放位置,历史页可直接续播
- **媒体库**:MediaStore 自动扫描(视频/音频列表、缩略图、按名称/时间/大小排序)
- **文件浏览**:通过 SAF(Storage Access Framework)授权任意文件夹,逐目录浏览播放 MediaStore 扫不到的文件
- **网络流**:http/https、HLS(m3u8)、RTSP、UDP 组播,顶栏 🔗 按钮按地址播放
- **音量增强**:支持 0–200% 音量
- **画面比例**:适应 / 填充 / 原始 循环切换

## 构建与安装

环境要求:JDK 21(`gradle.properties` 已指定本机路径)、Android SDK(compileSdk 36.1,platform 已装)、Gradle wrapper 8.13(自动使用)。

```bash
# Debug 包(默认只打 arm64-v8a,约 70MB,真机安装用)
./gradlew assembleDebug

# 模拟器(x86_64)
./gradlew assembleDebug -PtargetAbi=x86_64

# 全 ABI
./gradlew assembleDebug -PtargetAbi=all

# 安装到已连接设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> libVLC 的 92MB 大包已预置在 `~/.m2/repository/org/videolan/android/libvlc-all/3.7.7/`,仓库配置(`settings.gradle.kts`)里 `mavenLocal()` 优先,避免每次全量下载。

## 技术栈

| 项 | 选择 |
|---|---|
| 语言 | Kotlin 2.3.21 |
| UI | Jetpack Compose + Material3(BOM 2026.02.00),无 XML 布局 |
| 构建 | AGP 8.13.2 / Gradle 8.13,本机已验证 |
| 播放 | `org.videolan.android:libvlc-all:3.7.7` |
| 后台 | 普通前台服务 + 平台 `android.media.session.MediaSession`(minSdk 26) |
| 存储 | SharedPreferences(JSON):断点续播 LRU、播放历史、SAF 授权根目录、设置 |
| SDK | minSdk 26 / targetSdk 36 |

## 代码结构

```
app/src/main/java/com/wenbo/miniplayer/
├── MainActivity.kt              # 单 Activity;处理 VIEW 分享打开与通知点击
├── core/
│   ├── PlaybackEngine.kt        # 全局单例引擎:LibVLC/MediaPlayer 持有者、队列、
│   │                            #   倍速/音量/轨道/字幕、续播、硬解→软解回退、StateFlow
│   ├── MediaEntry.kt            # 媒体条目/历史条目数据模型 + 格式化工具
│   ├── MediaScanner.kt          # MediaStore 视频/音频扫描
│   └── Prefs.kt                 # 持久层(历史/续播/SAF roots/设置)
├── playback/
│   └── PlaybackService.kt       # 前台服务:通知栏三键、MediaSession 锁屏/蓝牙、
│                                #   音频焦点、WakeLock/WifiLock、拔耳机暂停
└── ui/
    ├── AppRoot.kt               # 页面状态机(Home/Player/Settings)+ 权限请求
    ├── MainViewModel.kt         # 扫描状态、SAF 文件浏览栈、历史、排序
    ├── HomeScreen.kt            # 四页签:视频/音频/文件/历史 + URL 对话框
    ├── PlayerScreen.kt          # 播放页:VLCVideoLayout(AndroidView)+ 手势 + 面板
    ├── SettingsScreen.kt        # 硬解开关、清空历史
    ├── Thumbnails.kt            # 视频缩略图(loadThumbnail,带 LruCache)
    └── theme/Theme.kt
```

### 设计要点

- **引擎单例 + 服务镜像**:`PlaybackEngine` 是全应用唯一持有 LibVLC/MediaPlayer 的对象(单进程);
  `PlaybackService` 不驱动播放,只 collect `engine.state`,镜像到系统 MediaSession 与通知。
  UI 直接调用引擎方法,通知栏/锁屏控制走 MediaSession.Callback,两条路径互不冲突。
- **content:// 的读取**:`MediaStore` 与 SAF 的 URI 不能直接交给 libVLC,统一用
  `openFileDescriptor` 转 `FileDescriptor` 喂给 `Media(lib, fd)`;网络 URL 直接传字符串。
- **硬解回退**:每次加载先按设置启硬解,收到 `EncounteredError` 事件自动以软解重载一次。
- **续播**:位置在暂停/切歌/Activity `ON_STOP` 时写入(>3s 才记,片尾 15s 内视为看完自动清除)。
- **Surface 生命周期**:进入播放页 `attachViews(VLCVideoLayout, null, false, false)`,
  离开页面 `detachViews()`,音频继续后台播放不受影响。

## 权限

`INTERNET` / `ACCESS_NETWORK_STATE` / `WAKE_LOCK` / `POST_NOTIFICATIONS` /
`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` /
`READ_MEDIA_VIDEO` + `READ_MEDIA_AUDIO`(API 33+)/ `READ_EXTERNAL_STORAGE`(≤32)。

文件浏览走 SAF 持久授权,不需要 `MANAGE_EXTERNAL_STORAGE`。

## 已知限制 / 后续

- 历史/续播存于 prefs,条目有上限(历史 200、断点 800),超出丢弃最旧。
- 字幕样式(字号/颜色/位置)尚未提供设置项。
- 视频缩略图仅 MediaStore 来源;SAF 文件浏览列表无缩略图。
- 尚无 release 签名配置(调试期全部跑 debug 包)。
