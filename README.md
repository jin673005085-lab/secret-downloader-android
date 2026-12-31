# 不能说的秘密 · Android

独立运行的 Kotlin / Android 原生 App：链接下载、本地视频库、视频转 GIF 与实况照片。最低 Android 7.0，本版仅提供 `arm64-v8a`。

当前版本 **0.1.14**，版本号 15，包名 `cn.secret.downloader`。安装时保留原应用与数据，直接打开签名一致的新 APK 进行更新。

[下载 Android 0.1.14 安装包](https://github.com/jin673005085-lab/secret-downloader-android/releases/download/v0.1.14/secret-downloader-0.1.14-arm64-v8a.apk) · [更新说明和 SHA-256 校验文件](https://github.com/jin673005085-lab/secret-downloader-android/releases/tag/v0.1.14)

<p>
  <img src="docs/screenshots/home.png" width="280" alt="下载首页">
  <img src="docs/screenshots/settings.png" width="280" alt="设置和平台登录">
  <img src="docs/screenshots/auto-sync.png" width="280" alt="授权时开启自动同步">
</p>

## 0.1.14 自动同步登录文件

在「设置 → 平台登录 → 管理」点「导入 cookies.txt」，选择本人导出的 Netscape 格式 cookie.txt 或 cookies.txt，然后点「自动同步」。以后每次下载和检查登录前，应用都会读取所选文件中对应站点的有效记录。更新时请覆盖原文件。如果文件管理器创建了同名新文件，或移动、删除了原文件，请重新选择。

- 仅申请所选文件的只读权限。原文件仍是明文，请妥善保管。文件无法同步时，应用会提示并保留上次的加密副本。
- 可选「仅导入一次」，或在「管理」中关闭自动同步并保留上次的授权。扫码成功或重新导入会替换该站的设置。解除授权会停止同步、移除本机副本，原文件不受影响。

## 0.1.13 更新

- 更新 X / Twitter 解析，支持常见分享链接、图片视频混排、卡片和 GIF 动图。选择后短暂复用解析结果，优先使用匹配清晰度的 MP4。公开动图下载保留完整时长，手动创作 GIF 仍可裁剪最多 15 秒。
- 新版首页支持手动粘贴、显示识别到的平台和滚动进度数字。点缩略图可放大，左右滑动或点箭头切换。预览中能直接勾选，关闭预览保留选择。无缩略图时仍能选择。
- App 随包更新下载引擎。首次使用时会检查本地副本并在需要时替换。可在设置中填写手机可访问的 HTTP 代理，用于 X 和 YouTube。留空时跟随系统网络。手机上的 `127.0.0.1` 指向手机本机。

### 平台登录

1. 点击下载页右上角的设置，在「平台登录」中选择「管理」。B 站可用哔哩哔哩 App 扫码并确认。只有一部手机时可选「本机截图扫码」，截图后在哔哩哔哩中从相册识别，再回到下载器确认并删除截图。二维码仅限本人使用。
2. YouTube 使用系统浏览器登录。从可信的本地工具导出自己账号对应站点的 Netscape 格式 `cookies.txt`，用系统文件选择器导入并确认保存。也可以在电脑上导出该站文件，安全传到手机后导入。B 站同样支持文件导入。
3. 可以主动检查登录状态、重新授权或解除授权。应用用 Android Keystore 保护本机副本。单次导入后可删除原文件。自动同步时请保留所选文件。不要向他人发送登录文件或二维码。无网络时不会自动删除已保存授权。画质以片源及账号权限为准。

### 以往更新

0.1.12 为 Instagram 公开作品提供下载前预览。0.1.11 新增任务详情中的输出预览和 GIF 标记。

0.1.10 修复混淆 Release 在新设备首次解压下载引擎时失败、任务一直停在“解析中”的问题；引擎初始化异常会显示失败原因，后台服务停止时未完成任务标记为“已中断”。沿用原签名覆盖更新，不清空已有任务和媒体记录。

## 功能

- 下载：粘贴链接或分享文字，支持抖音、哔哩哔哩、YouTube、X / Twitter、TikTok、Pornhub、Instagram；使用原生解析、系统 WebView 和 yt-dlp。抖音循环动图 / 实况保存为实况照片，X 动图保存为 GIF。
- 转换：GIF 支持裁剪、帧率、宽度、画质、速度与循环，最长 15 秒；实况保留完整视频及声音，不限制时长，封面可选视频帧或相册图片。
- 视频库仅收录普通视频；转换作品库仅收录 GIF 与实况。支持搜索、筛选、排序、收藏、多选、全选及删除确认。
- Media3 本地播放、手势、续播、全屏与画中画；实况自动播一次、按钮重播、长按播放与松开回封面。
- 统一任务中心、进度、暂停 / 继续 / 重试 / 取消、通知与 SQLite 持久化；进程重启后未完成任务显示为已中断。
- 浅深色主题、弹簧动画及系统关闭动画时降级。正式启动不生成演示数据。

普通下载保存到 `Download/不能说的秘密`，GIF 保存到 `Pictures/不能说的秘密/GIF`，实况保存到 `Pictures/不能说的秘密`。Android 10+ 使用 MediaStore，不申请“所有文件访问权限”；Android 7–9 首次保存申请写入权限。扫描仅处理本应用指定目录中可访问、能确认类型的文件。

粘贴或分享 Instagram 公开帖子、Reel 与官方分享短链，预览后勾选下载项。解析使用手机上的下载引擎，无需登录或导入 Cookie。遇到解析或下载错误时，可点「打开 Instagram 原帖」确认访问权限。主页、Stories 和需要登录的私密作品无法下载。抖音、X 与 Instagram 的多媒体作品按原帖顺序列出，默认全选。点缩略图可放大预览，点复选框调整下载项；没有可用封面或预览加载失败时仍可勾选。单张图片也可先预览，取消不会创建下载任务。普通图片保存在公共下载目录，不加入 App 的视频库。

## 导入解析插件

在右上角打开「设置 → 导入解析插件」，选择 UTF-8 编码的 JSON 文件。随后回到下载页粘贴匹配的链接，预览并选择要保存的媒体。同一域名再次导入会替换已有规则。

```json
{
  "version": 1,
  "name": "公开商品图示例",
  "host": "dummyjson.com",
  "pathPrefix": "/products",
  "itemsPath": "products",
  "urlField": "thumbnail",
  "mediaType": "image"
}
```

导入示例后可在下载页输入 `https://dummyjson.com/products?limit=3`。`host` 匹配具体域名，`pathPrefix` 可省略，默认匹配该域名的所有路径。`itemsPath` 默认 `items`，用点号定位嵌套字段，顶层数组用空字符串。每项默认读取 `url`、`thumbnail`（可省略）和 `type`，分别可用 `urlField`、`thumbnailField` 和 `typeField` 指定字段名。同类媒体也可以用 `mediaType` 指定统一类型。

如果需要自行解析网页，可以在规则里设置 `endpoint` 为你自己的 HTTPS 接口。App 会用 `GET` 请求该接口，并将匹配的原始链接编码为 `url` 参数。接口返回与上述字段一致的 JSON 媒体列表。媒体直链和封面须为 HTTPS，`image` 支持常见图片格式，`gif` 对应 GIF 文件，`video` 对应 MP4 文件。如果媒体直链带有会变化的签名参数，可在每项中返回稳定且唯一的 `id`（字符串或数字），以便将勾选项对应到同一媒体。

## 构建

需要 **JDK 17–23、Android SDK 36**，联网下载 Google Maven / Maven Central 依赖。仓库包含 Gradle 8.13 Wrapper，依赖版本固定在构建文件中，无需电脑上的下载服务。

1. 用 Android Studio 打开本仓库根目录，安装 SDK 36。X 解析器已包含在 `app/src/main/assets/x_resolver.py`，克隆本仓库即可构建。
2. 配置 `JAVA_HOME`、`ANDROID_HOME`，或在不入库的 `local.properties` 中设置 `sdk.dir`。
3. Windows 执行 `build-apk.cmd`；其他系统执行：

```sh
./gradlew --no-daemon testDebugUnitTest testReleaseUnitTest assembleDebug lintDebug assembleRelease lintRelease
node scripts/test-pornhub-resolver.cjs
```

标准输出路径：

```text
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release.apk
```

Windows 脚本将输出放到 `%GRADLE_USER_HOME%\secret-downloader-build`，未设置时使用 `%USERPROFILE%\.gradle`。部分 Windows JDK 无法从中文路径启动 Wrapper，请将整个源码目录放到纯英文路径；测试输出也可通过 `-PandroidBuildRoot=一个纯英文绝对路径` 指定。完整构建可能需要数分钟，首次依赖解压与下载更久。

**签名：** 发布包沿用维护者现有本地签名，便于原用户覆盖更新。私钥不入库；自行构建使用自己电脑的 debug keystore，通常不能覆盖安装官方 Release。请勿为解决签名冲突直接卸载而丢失应用记录，先备份需要保留的数据。

## 验证

[验收记录](ACCEPTANCE.md) 与 [手工测试清单](MANUAL_TEST_CHECKLIST.md) 包含问题清单、修复和具体边界。0.1.10 的 Debug / Release 各 104 项单元测试通过，Release lint 无错误。此前 0.1.9 在一加真机验证了导航、两库隔离、全选、播放器、真实下载、真实 GIF / 实况转换、服务状态与杀进程恢复；混淆 Release 另通过真实界面黑盒测试。新版本增加不依赖旧引擎缓存的 ZIP 解压回归探针，避免已初始化的测试设备掩盖首次解压错误。

0.1.10 已在 OPPO Pad OPD2506（Android 16、4 KB 内存页）覆盖安装验证：首次引擎准备、ZIP 探针及三个引擎初始化通过；用户提供的同一链接真实下载 630.6 MB 成功，自动入库并打开 Media3 播放页；高画质 GIF 与完整 9 秒实况转换、查看器播放通过。另一抖音样本得到明确平台失败，任务正常转为失败，没有继续停在“解析中”；不代表所有平台链接均可下载。

2026-11-12，维护者确认最新版生成的实况在微信好友与朋友圈均能播放。其他手机、相册和微信版本需分别验证。旧格式实况需重新生成或下载，不自动覆盖原文件。

测试素材来自受控生成视频，不包含用户手机照片、数据库、录屏或登录态。`app/src/androidTest/generate-fixtures.ps1` 可通过 FFmpeg 重新生成测试视频。在线下载测试会访问公开作品，默认单元测试不访问它们。

## 依赖与限制

应用代码按 [GPLv3](LICENSE) 发布，与使用的下载引擎许可保持一致；第三方组件与素材保留各自权利声明。

- Media3 ExoPlayer **1.11.1**；youtubedl-android / FFmpeg / aria2c **0.18.1**。下载和转换引擎随 APK 提供，首次启动在本机解压。
- `app/src/main/res/raw/ytdlp` 使用 [yt-dlp 2026.12.12 官方发布文件](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12)，SHA-256 为 `64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf`。
- 实况采用 [Android Motion Photo](https://developer.android.com/media/platform/motion-photo-format)，同时写入 OPlus EXIF / XMP / MPF；布局参考 [oppo-live-photo-maker](https://github.com/Young-Spark/oppo-live-photo-maker)。作品查看器优先使用生成时记录的动态视频片段，不猜测厂商私有格式。
- 许可证及上游源码见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

平台登录、会员、地域和反爬限制可能影响下载，需手机自身可以访问相应网络。Instagram 现已停用历史版本导入的 Cookie。下载续传依赖服务器 Range / 引擎分片恢复。转换继续时重新编码。

当前 FFmpeg 预构建包部分内部库仍采用 4 KB ELF 对齐，16 KB 内存页设备未经实测；中低端机、长时内存曲线、TalkBack 全流程和 200% 字号仍需补充验收。可选的后台音频模式尚未加入。
