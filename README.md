# BiliHD Portrait

> 本模块完全由 **DSH（DeepSeek Harness）** 与 **DeepSeek 4.1 Flash** 开发。
>
> 目前仍有部分功能存在问题，欢迎提交 Issue 或 PR 一起完善。

一个给 **哔哩哔哩 HD**（`tv.danmaku.bilibilihd`）用的 LSPosed 模块：让平板/HD 界面在手机上以竖屏为主显示，并把几个写死的左右分栏改成上下布局。

> 非官方项目，与哔哩哔哩官方无关。仅供个人学习、研究和自己设备上的界面适配使用。

## 功能

- 首页、动态、我的、搜索等页面锁定竖屏；
- 首页信息流强制 2 列（HD 包默认是 4 列）；
- 视频详情页：上播放器、下简介/评论；播放器全屏时自动切横屏并铺满屏幕（v4.5 修复全屏底部留黑）；
- 「我的」页：左侧导航可收起，右侧内容全宽，左上角有「侧栏 / 收起」按钮；
- 动态页：保留左侧直播头像栏，贴左并加宽，右侧动态流占满剩余宽度；
- 首页顶部：隐藏分类标签栏，只保留搜索框（隐藏标签后不能在这排切换分区）；
- 搜索页：把输入控件固定到顶部浮层，热搜与搜索历史改为上下单列；
- 直播间：隐藏右侧「更多直播」推荐；播放器容器缩小到 82% 屏宽、16:9 并在内容区居中；
- 已声明 LSPosed 静态作用域，只作用于 `tv.danmaku.bilibilihd`。

## 环境要求

- Android 8.1+，已 root 并安装 **LSPosed**（API 93+）；
- 哔哩哔哩 HD **2.0.1**（`versionCode 2001100`）；
- 安装模块后在 LSPosed 里启用，作用域已由模块固定，无需手动勾选；
- 启用后强行停止哔哩哔哩 HD，必要时重启手机。

## 安装

从 Releases 下载 APK 安装即可；也可以自己构建：

```bash
sudo apt install -y aapt apksigner zipalign android-sdk-build-tools openjdk-17-jdk
ANDROID_JAR=/usr/lib/android-sdk/platforms/android-23/android.jar \
BUILD_TOOLS=/usr/lib/android-sdk/build-tools/29.0.3 \
./build.sh
```

产物在 `dist/bilihd-portrait.apk`。首次构建会生成一个本地开发签名 `keystore.jks`（不会提交到仓库）；正式发布请使用你自己的签名，并通过环境变量传入：

```bash
KEYSTORE=/path/to/release.jks KS_PASS='your-pass' ./build.sh
```

## 项目结构

```
AndroidManifest.xml        模块清单（legacy Xposed 元数据）
assets/xposed_init         入口类
META-INF/xposed/           LSPosed 静态作用域与模块信息
src/                       Hook 源码
stubs/                     编译期 Xposed API 桩，不打包
build.sh                   无 Gradle 构建脚本
```

## 实现方式

模块走 LSPosed 的 legacy Xposed API，入口签名使用 `de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam`。主要 Hook 点：

| 目标 | 方式 |
| --- | --- |
| 全局方向 | Hook `Activity.setRequestedOrientation`，默认改竖屏；全屏视频放行横屏 |
| UGC 视频页 | Hook `TheseusScreenStateService` 使用的 `ScreenState.a()`，按 `isFullscreen` 返回竖屏/横屏 |
| 番剧页 | Hook `OGVDetailScreenStateLayoutHelper` 使用的 `ScreenState.a()` |
| 视频详情布局 | 找到 `theseus_ancestor_layout` / 内容面板，改写 ConstraintLayout 约束为上下布局 |
| 视频全屏 | 监听 `bbplayer_fullscreen_back` 是否存在判断全屏，切入时把播放器面板改为 `match_parent` 铺满，退出时恢复竖屏布局 |
| 首页列数 | Hook `PegasusExtKt.b()` 返回 2 |
| 我的页侧栏 | 改写 `bili_app_fragment_hd_mine` 左右面板宽度，按钮挂在右侧内容容器里 |
| 动态页 | 隐藏左侧固定栏的占位、把头像栏移到最左并加宽 |
| 直播间 | 隐藏 `hdRecommendView`；调整播放器容器尺寸并居中 |

这些类名、资源 ID 和混淆名都来自 **2.0.1**，升级客户端后可能失效。

## 已知限制

- 强依赖当前版本的混淆类名和资源 ID，客户端更新后大概率需要重新逆向定位；
- 首页分类标签被隐藏后，不能通过顶部标签切换分区；
- 直播间竖屏布局本身不是 HD 的强项，播放器尺寸/位置属于运行时改布局的折中方案；
- 模块不修改 APK、不联网、不收集数据；
- 不同 ROM、LSPosed 版本、屏幕比例下效果可能不同。

## 反馈与贡献

- 遇到问题请先附上：手机型号、Android 版本、LSPosed 版本、哔哩哔哩 HD 版本、截图和 LSPosed 日志。
- 欢迎直接提交 PR；修改布局 Hook 时请尽量说明对应的 Activity / 布局 / 资源 ID。
- 这个项目是非官方实验性项目，不保证所有页面在所有设备上都完美适配。

## 许可证

MIT，见 [LICENSE](LICENSE)。
