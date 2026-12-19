# ClipDownloader — 剪贴板下载器

> **更新说明**：本版本（v1.5.0）源码更新来自 [chen-rl/ClipDownloader](https://github.com/chen-rl/ClipDownloader) 项目，并参考 [HSSkyBoy/AppMarket](https://github.com/HSSkyBoy/AppMarket) 完成 COUI（ColorOS 17）风格 UI 改造与外观主题设置。

安卓原生 App（Kotlin）。粘贴或分享抖音/快手/B站/小红书/微博/YouTube/TikTok/Instagram/Twitter-X/Facebook/Pinterest 等平台的链接，解析后选择画质批量下载视频/图片，并支持按平台分文件夹、博主主页批量下载、实况图（动图）保存。

## 核心功能

| 功能 | 说明 |
|------|------|
| 首页解析下载 | 粘贴链接或整段分享文案 → 解析 → 勾选媒体 + 选画质 → 下载 |
| 博主主页批量下载 | 粘贴 B站 / 抖音 / 快手 的主页地址或分享短链，批量下载全部作品（增量去重，已下载的自动跳过）。**可一次粘贴多个链接**（换行 / 空格 / 逗号分隔），逐个串行解析后汇总；不是主页的链接、解析失败的博主、没有新作品的博主都会明确列出来。下载过的博主自动记入「已下载的博主」，支持单博主一键「拉新」、顶部「全部拉新」与安全分页早停（清空历史记录不丢博主）。抖音需在应用内登录网页版后才能翻页获取全部，游客身份只返回最新作品 |
| 分享到本应用 | 分享菜单选「下载到本机」，或选中文字后用 `PROCESS_TEXT`，即使不打开首页也能直接解析 |
| 复制后自动解析 | 复制链接后打开 App 自动读取剪贴板并解析（`打开时自动读剪贴板` 可关闭） |
| 实况图（动图）保存 | 平台侧的 live 图（抖音 / 小红书图集中的动图）保存为「`_NN.mp4` 视频 + `_NN_cover.jpg` 静态原图」两个文件，同序号配对，在列表里标注为「动图」 |
| 记录作品发布时间 | 作品目录名以发布日期开头（`2026-11-17_作品文案_标识/`，按名称排序即按发布时间排序）；下载记录显示发布日期（主页批量为日期范围）；图片写入 EXIF 拍摄时间，相册与文件管理器按发布日期归档。目前覆盖抖音、B站，其他平台与走云端通道解析的单作品不显示 |
| 一链多媒体 | 单条链接内的多图 / 多动图 / 多视频全部下载 |
| 按平台分文件夹 | 可开关；开=按平台（或博主名）分文件夹，关=全部直接存根目录 |
| 一个作品一个文件夹 | 文件夹名「发布日期_作品文案_作品标识」，文件名只有「作品文案_作品标识」：视频 `….mp4`（另存封面 `…_01_cover.jpg`），图集 `…_01.jpg`、`…_02.jpg`，实况 `…_02.mp4` + `…_02_cover.jpg`。命名规则借鉴 DYDownloader（只借鉴规则，代码独立实现） |
| 图集背景音乐 | 默认不下载（设置里可打开）；首页解析列表里的音乐条目默认不勾选，手动勾上仍会下载 |
| 作品库 | 底部「作品库」页签，默认**按博主**展示：每位博主一行（封面头像位、名字、平台、作品数、评论数），下面是横向滑动的作品封面；点博主一行看 TA 的全部作品，点封面进作品详情。右上角可切到「全部」（两列卡片墙），搜索框按博主名或作品文案实时过滤。已保存评论的作品卡片右下角显示 `评 N`；详情页以「文件 / 评论」双页签浏览，可打开、分享、删除单个文件或整个作品。作品库以磁盘上的文件为准，清空下载记录不会让它变空 |
| 抖音评论与配图归档 | 抖音作品默认开启评论自动保存，且**默认不设上限**：主评翻到抖音说「没有更多」为止，每个有回复的楼层都翻到底（抖音实际一个作品最多给到约 700 条主评，页面显示的总评论数有一部分取不到）。单链接下载后立即抓取；主页批量下载后交给**后台补齐**——所有还没评论的作品自动排队慢慢补（可暂停、可续传，触发风控熔断后冷却 15 分钟自动继续），作品库顶部显示进度；退到后台或熄屏时靠一条常驻通知继续，补完自动消失。点开未抓评作品的「评论」页签会插队立即拉取。评论配图/表情贴纸一并保存到作品目录（`comments.json` + 记事本直接可读的 `comments.txt` + `comments_media/`）。作品 ID 单独登记，下载记录清空或旧作品迁入私有空间后仍能补评论 |
| 隐私空间 | 默认把作品、评论与配图保存到应用私有空间（`filesDir/vault`），系统相册、文件管理器、微信选图、USB/MTP 与其他 App 均不可见；私有空间内不扫描媒体库，图片 / 视频 / 音频用 App 内置查看器打开。设置页可一键把公共目录旧作品迁入、导出备份，或在作品详情里单个导出到相册。注意：卸载 App 或清除数据会清空私有空间 |
| 应用锁 | 可开启 4–6 位应用密码或系统指纹 / 面容解锁：冷启动与从后台切回都要验证，锁屏界面拦截返回键，连错 5 次冷却 30 秒。配套「防截屏与后台遮罩」（默认开，禁止截屏录屏并隐藏多任务预览）与「通知栏隐藏作品标题」（默认开，通知不显示文案） |
| 解析通道可选 | 国内/国外分别走本地解析器或云端通道；云端通道可增删、可指定每个通道支持的平台 |
| 下载页 | 实时进度 + 历史记录，支持重新下载、清除失败项。统计按**作品**计数（「44 个作品 · 成功 41 · 部分失败 1 · 失败 2」，与解析汇总同一个维度）；一批里有多个作品或出现失败时，卡片上有「明细」按钮，逐个作品列出 成功 / 已存在 / 部分失败 / 失败 与失败原因。旧版本下载的记录没有作品归属信息，只显示文件数 |
| 仅 WiFi 下载 | 可选，避免消耗流量 |
| 主题 | 跟随系统 / 浅色 / 深色 |
| 日志导出 | 一键导出或清除解析/下载日志，用于排查解析失败原因 |
| Material Design 3 | 原生 Android 风格，支持深色模式 |

## 项目结构

```
ClipDownloader/
├── build.gradle                    # 项目级（AGP 8.1.0 / Kotlin 1.9.0）
├── settings.gradle
├── gradle.properties
├── local.properties                # 本机 SDK 路径（不入库）
├── clipdownloader.jks              # 固定签名 keystore（debug/release 共用）
├── THIRD_PARTY_NOTICES.md           # 第三方声明（抖音签名代码的移植来源与许可证）
├── licenses/                        # 第三方许可证副本（Apache-2.0）
├── gradlew
├── gradle/wrapper/
├── docs/
│   ├── 需求文档.md                  # 功能规格与设置项总览
│   ├── 解析源接入指南.md             # 逆向并接入新云端解析源的完整流程
│   └── 项目记忆.md                  # 各平台解析要点、构建踩坑、已废弃结论
├── .github/workflows/
│   ├── ci.yml                      # main/PR 编译校验
│   └── build.yml                   # tag 触发的自动构建与 Release
└── app/
    ├── build.gradle                # 模块级（versionName / versionCode 在此）
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/clipdownloader/
        │   ├── App.kt                        # Application：通知渠道
        │   ├── MainActivity.kt               # 主界面：底部五个页签（首页 / 下载 / 主页下载 / 作品库 / 设置）+ 权限引导 + 剪贴板读取
        │   ├── ShareActivity.kt              # 分享入口（ACTION_SEND / PROCESS_TEXT）
        │   ├── DouyinLoginDialog.kt          # 抖音网页版登录对话框（登录后主页作品可翻页获取全部）
        │   ├── DownloadResultActivity.kt     # 下载完成通知点击跳转
        │   ├── DownloadsAdapter.kt           # 下载页列表（进度 / 历史）
        │   ├── MediaPickAdapter.kt           # 解析结果勾选列表
        │   ├── LibraryAdapter.kt             # 作品库卡片墙（一个作品一张卡片，含评论数角标）
        │   ├── AuthorWorksAdapter.kt         # 按博主视图里，每位博主下面横向滑动的作品封面
        │   ├── LibraryAuthorAdapter.kt       # 作品库「按博主」列表（一位博主一行 + 横向封面 + 进入该博主全部作品）
        │   ├── WorkDetailActivity.kt         # 作品详情：「文件 / 评论」双页签（打开 / 分享 / 删除 / 拉取与浏览评论 / 导出）
        │   ├── MediaViewerActivity.kt        # 应用内隐私媒体查看器（看图 / 播放，不经外部相册与播放器）
        │   ├── WorkStatusDialog.kt           # 一批下载里每个作品的状态明细（成功 / 已存在 / 部分失败 / 失败 + 原因）
        │   ├── LockActivity.kt               # 应用锁：数字密码 / 指纹解锁与设置
        │   ├── CommentsAdapter.kt            # 作品详情评论列表（楼中楼折叠展开 / 评论配图 / 长按复制）
        │   ├── SavedProfilesAdapter.kt       # 主页下载「已下载的博主」列表（单条拉新 / 手动解析 / 全量扫描 / 移出）
        │   ├── download/
        │   │   ├── DownloadManager.kt         # 下载调度中心（全局单例，含批量状态与并发控制）
        │   │   ├── PlatformParser.kt          # 链接识别 → Platform 枚举
        │   │   ├── ParsedMedia 相关模型       # 见 model/
        │   │   ├── DouyinParser.kt            # 抖音
        │   │   ├── DouyinUserParser.kt        # 抖音博主主页（桌面站作品接口：签名请求 + 翻页 + 增量早停）
        │   │   ├── DouyinCommentFetcher.kt    # 抖音作品评论（v1 一级评论 / v2 二级回复 + 配图下载；一次抓全 / 只抓主评 / 只补回复）
        │   │   ├── CommentArchiveQueue.kt     # 全局串行评论队列（去重 / 作品间冷却 / 用户任务插队 / 进度与完成实时回推）
        │   │   ├── CommentBackfill.kt         # 后台补齐评论驱动器：扫出还没翻到底的作品，排队慢速补
        │   │   ├── CommentBackfillService.kt  # 补齐期间的常驻通知前台服务：退到后台 / 熄屏继续，正在发请求时持唤醒锁
        │   │   ├── DouyinWebCookieSeeder.kt   # 抖音网页身份：WebView 取 ttwid / UIFID_TEMP，登录态判断
        │   │   ├── sign/                      # 抖音网页端签名，纯 Kotlin（移植来源见 THIRD_PARTY_NOTICES.md）
        │   │   │   ├── Sm3.kt                 # 国密 SM3 哈希
        │   │   │   ├── ABogus.kt              # 请求参数 a_bogus
        │   │   │   ├── DouyinWebSign.kt       # x-secsdk-web-signature 与完整签名流程
        │   │   │   └── SignHex.kt             # 十六进制 / MD5 小工具
        │   │   ├── KuaishouParser.kt          # 快手
        │   │   ├── KuaishouUserParser.kt      # 快手博主主页
        │   │   ├── BilibiliParser.kt          # B站
        │   │   ├── BilibiliUserParser.kt      # B站博主主页
        │   │   ├── XiaohongshuParser.kt       # 小红书
        │   │   ├── WeiboParser.kt             # 微博（PC / 移动端两套端点）
        │   │   ├── YouTubeInnerTubeParser.kt  # YouTube（InnerTube）
        │   │   ├── IiiLabParser.kt            # iiiLab 通道
        │   │   ├── UniversalParser.kt         # 通用兜底解析
        │   │   ├── CloudParser.kt             # 云端通道：多通道轮询 + 各站加密协议实现
        │   │   ├── PoTokenGenerator.kt        # YouTube PoToken 生成
        │   │   └── MotionPhotoUtils.kt        # Motion Photo 打包工具（当前未调用，见「技术要点」）
        │   ├── model/
        │   │   ├── ParsedMedia.kt             # 数据模型 + Platform 枚举
        │   │   ├── DownloadRecord.kt          # 下载记录 / 批量状态模型
        │   │   ├── PublishTime.kt             # 作品发布时间的归一与展示（纯 Kotlin）
        │   │   ├── WorkLayout.kt              # 落盘排版规则：目录名 / 文件名 / 序号与实况配对（纯 Kotlin）
        │   │   ├── LibraryWorks.kt            # 作品库：把下载记录与磁盘文件归并成作品（纯 Kotlin）
        │   │   ├── SavedProfile.kt            # 已下载博主模型：规范主页链 / 老记录迁移 / 增量早停判据（纯 Kotlin）
        │   │   ├── CommentBackfillPlan.kt     # 后台补齐评论的计划：先补主评、再补回复，跳过多次没进展的作品（纯 Kotlin）
        │   │   ├── WorkComments.kt            # 作品评论归档：JSON/TXT 落盘 / 按 ID 增量合并 / 排序筛选 / 待补标记（纯 Kotlin）
        │   │   ├── CommentGuard.kt            # 评论防风控策略：两档节奏 / 楼层精选 / 熔断冷却 / 补齐等待计算（纯 Kotlin）
        │   │   ├── StorageVault.kt            # 私有空间与公共目录之间的迁移 / 导出 / 路径重映射（纯 Kotlin）
        │   │   ├── PrivacyLock.kt             # 应用锁密码哈希校验、会话锁定与防爆破退避（纯 Kotlin）
        │   │   ├── WorkStatus.kt              # 把一批下载的媒体条目聚合回作品：状态 / 汇总文案（纯 Kotlin）
        │   │   └── LibraryGroups.kt           # 作品库按博主分组与搜索过滤（纯 Kotlin）
        │   ├── util/
        │   │   ├── PreferencesManager.kt      # SharedPreferences 封装 + 云端通道默认定义
        │   │   ├── DownloadRecordStore.kt     # 下载历史（JSON 持久化，异步写 / 内存读）
        │   │   ├── SavedProfileStore.kt       # 已下载博主持久化（filesDir/saved_profiles.json，独立于下载历史）
        │   │   ├── PrivacyLockManager.kt      # 应用锁会话管理：切后台自动重锁 / FLAG_SECURE / 拉起锁屏
        │   │   ├── WorkIdRegistry.kt         # 作品 ID 登记表：作品标识 → 作品 ID，记录清空 / 旧作品迁入后仍能拉评论
        │   │   ├── LogFile.kt                 # 日志文件（单后台线程写入）
        │   │   ├── ThumbLoader.kt             # 统一缩略图加载（本地优先 + 带 Referer）
        │   │   └── FileActions.kt             # 打开 / 分享 / 定位已下载文件所在文件夹（下载页与作品详情共用）
        │   └── view/
        │       └── SquareFrameLayout.kt       # 高度跟随宽度的容器（作品库卡片与文件网格的正方形封面位）
        └── res/
            ├── layout/
            │   ├── activity_main.xml          # 骨架：Toolbar + 内容区 + 底部导航
            │   ├── view_home.xml              # 首页
            │   ├── view_downloads.xml         # 下载页
            │   ├── view_profile.xml           # 主页下载（含「登录抖音」入口）
            │   ├── view_settings.xml          # 设置页
            │   ├── view_library.xml           # 作品库（封面卡片墙 + 空态）
            │   ├── item_download.xml          # 下载条目（单/多文件两种布局）
            │   ├── item_media_pick.xml        # 解析结果条目
            │   ├── item_setting.xml           # 设置行（标题 + 摘要 + 箭头），被设置页 include
            │   ├── item_platform_channel.xml  # 平台首选通道行（代码动态生成）
            │   ├── item_library_work.xml      # 作品库卡片
            │   ├── item_library_author.xml    # 作品库「按博主」视图里的博主行
            │   ├── activity_work_detail.xml   # 作品详情（文件 / 评论双页签）
            │   ├── item_work_file.xml         # 作品详情里的文件卡片
            │   ├── item_comment.xml           # 作品详情评论条目（含配图与楼中楼回复）
            │   ├── item_saved_profile.xml     # 主页下载「已下载的博主」条目
            │   ├── activity_lock.xml          # 应用锁数字键盘界面
            │   └── activity_media_viewer.xml  # 应用内隐私媒体查看器
            ├── menu/
            │   ├── menu_bottom_nav.xml        # 底部导航：首页 / 下载 / 主页下载 / 作品库 / 设置
            │   └── menu_work_detail.xml       # 作品详情右上角菜单（删除作品）
            ├── drawable/                      # bg_badge / bg_reply_box / ic_music / ic_notification / ic_library / ic_launcher_foreground
            ├── mipmap-anydpi-v26/             # 自适应图标
            ├── values/                        # colors / strings / themes / ids
            ├── values-night/colors.xml        # 深色模式
            └── xml/                           # file_paths / network_security_config
    └── src/test/
        ├── java/com/clipdownloader/download/sign/DouyinSigningGoldenTest.kt  # 抖音签名黄金向量测试
        ├── java/com/clipdownloader/model/PublishTimeTest.kt                  # 发布时间归一 / 格式化
        ├── java/com/clipdownloader/model/WorkLayoutTest.kt                   # 落盘排版：命名 / 序号 / 标识识别 / 覆盖替换范围
        ├── java/com/clipdownloader/model/LibraryWorksTest.kt                 # 作品库归并（新旧两版文件名、只凭磁盘列出作品）
        ├── java/com/clipdownloader/model/DownloadRecordTest.kt               # 下载记录按文件裁剪
        ├── java/com/clipdownloader/model/SavedProfilesTest.kt                # 已保存博主规范化 / 老记录迁移 / 分页早停判据
        ├── java/com/clipdownloader/model/WorkCommentsTest.kt                 # 作品评论落盘 / TXT 排版 / 增量合并 / 排序筛选
        ├── java/com/clipdownloader/model/CommentGuardTest.kt                 # 评论防风控：两档节奏 / 楼层挑选 / 熔断冷却 / 补齐等待与网络退避
        ├── java/com/clipdownloader/model/CommentBackfillPlanTest.kt          # 后台补齐计划：先主评后回复 / 待补标记 / 跳过多次失败
        ├── java/com/clipdownloader/util/WorkIdRegistryTest.kt               # 作品 ID 登记表的读写 / 重建 / 损坏兜底
        ├── java/com/clipdownloader/model/StorageVaultTest.kt                 # 私有空间迁移 / 导出 / 记录路径重映射
        ├── java/com/clipdownloader/model/PrivacyLockTest.kt                  # 应用锁密码哈希 / 会话锁定 / 防爆破退避
        ├── java/com/clipdownloader/model/WorkStatusTest.kt                   # 条目聚合回作品：成功 / 已存在 / 失败 / 部分失败、旧记录兜底
        ├── java/com/clipdownloader/model/LibraryGroupsTest.kt                # 按博主归并与排序、按博主名 / 文案搜索
        ├── java/com/clipdownloader/download/PlatformParserMultiLinkTest.kt  # 主页下载多链接拆分 / 去重 / 非主页识别
        └── resources/douyin_signing_golden.json                               # 由参考实现生成的向量
```

## 构建方法

### 方式一：Android Studio（推荐）

1. Android Studio → File → Open → 选择本项目根目录
2. 等待 Gradle Sync 完成（需本机已装 Android SDK 34）
3. 连接手机或模拟器 → Run

### 方式二：命令行

```bash
./gradlew assembleRelease    # APK 输出到 app/build/outputs/apk/release/
./gradlew assembleDebug      # 调试版 APK
./gradlew testDebugUnitTest  # 单元测试（抖音签名 / 发布时间 / 落盘排版 / 作品库 / 下载记录 / 已保存博主 / 评论归档）
```

APK 文件名固定为 `ClipDownloader_v{versionName}.apk`。若走命令行构建，需设置 `ANDROID_HOME` 环境变量，或在 `local.properties` 里写好 `sdk.dir`（注意用正斜杠）。

### 方式三：GitHub Actions

仓库有两个工作流：

**`.github/workflows/ci.yml` — 日常编译校验**
push 到 `main` 或发起 PR 时触发，跑一次 `assembleDebug` 确认能编译通过。目的是把编译错误拦在打 tag 之前。同一分支连续推送会取消上一次仍在跑的校验（`cancel-in-progress: true`）。

**`.github/workflows/build.yml` — 发版**
打 tag（形如 `v1.5.0`）触发：校验 tag 与 `app/build.gradle` 的 `versionName` 一致 → 构建 Release APK → 上传产物 → 备份版本分支 `v{版本号}` → 创建/更新 Release，更新说明自动取上一版本以来的提交摘要。同一 tag 的重复发版会**串行排队**而非并发，避免 force push 版本分支互相覆盖。

> 发布前记得同步递增 `app/build.gradle` 里的 `versionName` 和 `versionCode`，否则工作流会因 tag 不一致而失败。

## 使用说明

1. **安装后**打开 App，按引导依次授予通知权限（Android 13+）与媒体/存储权限
2. 触发下载有三种方式：
   - **首页粘贴**：复制链接后回到 App 点「剪贴板」填入，或直接粘贴；点「解析」查看作品与画质，勾选媒体后点「下载」
   - **复制后自动解析**：复制链接后打开 App 会自动读取剪贴板（可在设置关闭）
   - **直接分享**：在平台 App 里点「分享 → 下载到本机」
3. 带文案、带口令的整段分享文本都能识别，会自动从中提取链接
4. **博主主页链接**请到「主页下载」栏目解析，可批量下载 TA 的全部作品。分享或复制的短链（`v.douyin.com` / `v.kuaishou.com` / `b23.tv`）也会自动展开并转到该栏目。**一次可以粘贴多个主页链接**（每行一个，或空格、逗号分隔都行）：App 会逐个串行解析（相邻请求之间留随机间隔，请求数和分开贴完全一样，不会更容易触发风控），再把所有博主的新作品汇总到一起，点一次「下载」即可。其中不是主页的链接、解析失败的博主会单独列出来提醒，不会悄悄丢掉
5. **抖音主页**：不登录时只能拿到博主的最新作品（平台对游客只开放首页）。点「登录抖音」在应用内扫码或用手机号登录网页版，再重新解析即可获取全部；登录态保存在应用内，可随时点同一按钮退出
6. 下载的文件默认保存在**应用私有空间**（系统相册、文件管理器、微信选图与 USB 都看不到），每个作品单独一个文件夹。需要拿到相册或分享给别人时，在作品详情点「导出到相册 / Download」，或在设置页「导出私有作品到 Download（备份）」整体导出。⚠️ 卸载 App 或清除系统里的应用数据会一并清空私有空间，重要内容请先导出。从旧版本升级的用户，可在设置页「隐私与安全」里一键把公共目录里的旧作品迁入私有空间（原件若不是本 App 创建的，系统会弹一次删除确认）
7. **发布时间**：抖音、B站的作品会把发布日期记在作品文件夹名的最前面（`2026-11-17_作品文案_标识`），下载记录卡片底部显示「发布 2026-11-17」（主页批量显示日期范围），图片的拍摄时间也写成发布时间。平台没给时间、或作品经云端通道解析时，这部分不显示，文件夹名也不带日期
8. **作品库**：默认按博主展示——每位博主一行，下面横向滑动看 TA 的作品封面；点博主那一行进入 TA 的全部作品，点封面进作品详情。右上角可切换「按博主 / 全部」，上方搜索框可按博主名或作品文案查找。作品详情里可在「文件」与「评论」两个页签之间切换；抖音作品默认在单作品 / 小批量下载后自动保存评论，点开未抓评的作品「评论」页签也会自动补拉，同时内置全局串行队列、随机抖动、批量防风控上限与 15 分钟风控熔断冷却。支持更新评论、搜索、筛选「仅看作者」、分享 `comments.txt`。旧版本下载的平铺文件、清空记录之前下载的文件也会列出来
9. **主页一键拉新**：在「主页下载」下载过的博主会自动记入「已下载的博主」（清空下载历史也不会丢失）。点单行「拉新」或顶部「全部拉新」即可增量拉取最新作品并按最高画质自动下载，已下载或删掉的旧作品不会重下；长按或点 `⋮` 可手动选画质解析、全量重新扫描或移出列表
10. **评论自动补齐**：抖音作品下载完成后自动保存评论。单链接下载的作品马上抓；主页批量下载的作品在 App 打开时于后台慢慢补（先每个作品的主评，再楼中楼回复），作品库顶部能看到「还差多少」并可暂停。默认不设上限：主评翻到底、每个楼的回复也翻到底（抖音实际一个作品最多给到约 700 条主评）。退到后台或熄屏时靠一条常驻通知继续补；想让熄屏久了也不断，在设置里点「熄屏时也继续补齐 → 去设置」允许不受电池优化影响，部分手机还要在系统里允许后台运行。旧版本下载或迁入私有空间的作品如果认不出抖音 ID，到「主页下载」对该博主点一次「拉新」即可重新认出最近的作品（更早的先点「登录抖音」再「解析」主页）。最早版本下载的平铺作品（文件直接放在博主文件夹里、没有作品文件夹）不支持补评论

### 实况图（动图）处理规则

解析器对平台侧带 live 视频的图集项打上「动图」标记后，下载时会**同时保存两个独立文件**，不做合并：

| 情况 | 处理 |
|------|------|
| 动态视频与静态原图都下载成功 | 保存 `…_NN.mp4` + `…_NN_cover.jpg`（NN 是这张图在作品里的序号，两份同序号配对） |
| 静态原图下载失败 | 仅保存 `…_NN.mp4` |
| 动态视频下载失败 | 仅保存 `…_NN_cover.jpg` |
| 两者都失败 | 该条目记为失败 |

> 不使用「合成单文件 Motion Photo」方案，是为了避免部分机型/相册识别异常导致用户混淆。

## 解析通道说明

设置页把解析分成**国内平台解析**和**国外平台解析**两块，每个平台可单独指定首选通道：

- **本地解析**：App 内直接实现，仅下列平台提供 —— 抖音、快手、B站、小红书、微博、TikTok、YouTube
- **云端通道**：其余平台（Instagram / Twitter-X / Facebook / Pinterest）以及本地解析失败的兜底，走云端通道轮询

内置 8 个云端通道（协议均已在 App 内逆向实现）：MaxHelper、Hellotik、DownCats、SnapAny、Oivo、SnapTok、XiaZaiTool、Kukutool，另有 VidDown（异步任务制）。各通道支持平台不同，可在「云解析通道 → 管理」里新增、删除、勾选支持的平台。

| 平台 | 默认通道 | 备注 |
|------|----------|------|
| 抖音 / 快手 / B站 / 小红书 / 微博 | 本地解析 | 微博可切换 PC 端 / 移动端端点 |
| YouTube | 本地解析（InnerTube） | 含 PoToken 生成 |
| TikTok | 本地解析（tikwm） | — |
| Instagram / Twitter-X / Facebook / Pinterest | 云端通道 | 逐通道回落 |
| 其他（未知链接） | 云端通道 | 分「国内其他 / 国外其他」两个兜底范围 |

接入新解析源的完整逆向流程见 [docs/解析源接入指南.md](docs/解析源接入指南.md)。

## 技术要点

- **剪贴板读取**：Android 12+ 要求 App 拥有输入焦点才能 `getPrimaryClip()`，因此读取放在获焦回调中；已消费的剪贴板内容记入 `consumed_clips` 去重（上限 200），避免同一链接反复触发
- **下载调度**：`DownloadManager` 全局单例，内部维护 `DownloadBatchState` 列表（解析中/下载中/完成/失败/已取消 + 字节级进度），通过监听器推送给 UI
- **历史持久化**：`DownloadRecordStore` 以 JSON 文件保存下载历史，异步写盘、内存直读；带读取失败标志，避免瞬时故障后用空快照覆盖全部历史
- **动态照片打包工具**：`MotionPhotoUtils.pack()` 可把「封面 JPEG + 内嵌 mp4」合成单文件 Motion Photo（JPEG APP1 段写 `Camera:MicroVideo` / `MicroVideoOffset` XMP，尾部拼 mp4），采用流式读写与迭代求 offset、先写临时文件再 rename。**当前未被调用**：实况图改走双文件保存，此工具留作备用
- **缩略图**：`ThumbLoader` 本地文件优先，远程封面按平台带 Referer / 桌面 UA（微博 sinaimg 等图床无来源请求直接 403），失败后冷却重试
- **云端通道协议**：各站加密协议（AES-GCM 信封、HMAC 签名、SHA-256 签名、异步任务轮询等）以 Android 原生加密实现，零额外依赖
- **抖音主页作品**（`DouyinUserParser` 通道 1）：请求桌面站作品接口 `/aweme/v1/web/aweme/post/`。该接口在抖音的签名保护清单里，请求需要两道纯 Kotlin 签名——`a_bogus`（SM3 摘要链 + 非标准 RC4 + 自定义 base64）与 `x-secsdk-web-signature`（`md5(uifid_timestamp_盐_query)`）——外加 `x-tt-argus` / `uifid` 请求头，以及**服务端签发**的 `ttwid`、`UIFID_TEMP` cookie（随机 uifid 会被网关以 `Validate Error` 拒绝）。身份 cookie 由系统 WebView 访问一次用户页取得（页面受 acrawler 挑战保护，需执行 JS；WebView 取到即销毁），之后全部走 OkHttp。平台对游客只返回首页作品，翻页被登录墙截断；应用内登录抖音网页版后可翻到底。签名实现与 Python 参考实现逐位一致，由黄金向量单元测试保证
- **作品发布时间**：各平台的时间单位不同（抖音 `create_time`、B站 `pubdate` / 投稿列表 `created` 均为秒），入口统一经 `PublishTime.toMillis` 归一成毫秒存进 `ParsedMedia.publishTimeMs`（0 = 未知），同一作品的多个媒体共用。落盘时三处体现：作品文件夹名以 `yyyy-MM-dd` 开头（`WorkLayout.folderName`；本地已有识别与去重只认文件名、目录名末尾的作品标识）；`stampPublishTime` 在通知媒体扫描之前把文件修改时间设为发布时间，图片再用 ExifInterface 写入 EXIF 拍摄时间；`DownloadRecord` 按条目保存 `publishTimes`，卡片底部显示。主页逐作解析只有缺直链的作品才重解析，重解析的结果归属到列表里的作品（`belongToWork`），云端通道不回传时间时沿用列表条目的值。视频不改写 MP4 元数据
- **作品库**（`LibraryWorks`，纯 Kotlin，附单测）：把下载记录与保存目录里的文件归并成「作品」。新版排版的文件按作品标识归并；旧版平铺文件按「所在目录 + 文案」归并（旧版把图集逐条送云端重解析，同一作品的文件带着两套标识）。记录只用来补充类型、时长、文案、作者，磁盘才是作品是否存在的依据。删除文件时，清除过应用数据之后（或不是本应用下载的）文件系统不再允许直接删除，App 会如实提示改用文件管理器——没有为此申请「所有文件访问」权限
- **Material 3 (Material You)** 设计语言，支持深色模式
- **Android 10+ Scoped Storage** 兼容，使用 `Download/` 公共目录

## 权限说明

| 权限 | 用途 |
|------|------|
| INTERNET | 下载视频/图片、访问解析接口 |
| ACCESS_NETWORK_STATE | 判断网络类型（「仅 WiFi 下载」） |
| POST_NOTIFICATIONS | 下载进度与完成通知（Android 13+） |
| READ_MEDIA_IMAGES / READ_MEDIA_VIDEO | 媒体扫描（Android 13+） |
| READ_EXTERNAL_STORAGE | 同上，`maxSdkVersion=32` 兼容旧版本 |
| WRITE_EXTERNAL_STORAGE | 写入公共下载目录，`maxSdkVersion=29` |

Manifest 中另用 `<queries>` 声明了各厂商相册/文件管理器包名，用于「优先相册打开」与「点击跳转文件夹」。

## 注意事项

1. 云端通道均为第三方公共服务，实例地址或接口协议可能随时变更，建议在设置中自建或替换为可用通道
2. 抖音/快手等平台 API 可能随时变化，本地解析逻辑需要相应更新
3. 抖音网页端签名算法（`a_bogus` / `x-secsdk-web-signature`）与盐值随抖音前端 SDK 版本变化；接口返回空 body 或 `403 Blocked by ArgusSecurityPlugin …` 时，需要对照社区维护的参考实现更新 `download/sign/` 下的实现并重新生成黄金向量
4. `clipdownloader.jks` 与其中的口令为固定签名，用于保证各版本可覆盖安装；请勿替换，否则老版本无法升级
5. 下载大文件时建议连接 WiFi，或在设置中开启「仅 WiFi 下载」
