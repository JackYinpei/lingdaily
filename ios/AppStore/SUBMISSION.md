# LingDaily App Store 发布记录

## 2.0（构建 45）：2026-12-03

**2026-12-03 22:50:17（Asia/Shanghai）本机签名 Release 归档（版本提交 `b17273e`）上传成功（`Upload succeeded`），取代从未送审的构建 35。App Store Connect 里的 2.0 商店版本（准备提交）需改选构建 45、填写更新说明并提交审核。**

- 相比构建 35：接口设置只选一家服务商（文字和语音都用它），模型预填最新的、接口地址留空默认走东京中转，改动点「保存」才生效；「对方的声音」（八个音色，准备页可单场换，用实时语音模型试听）；练习结束的「零母语挑战」；Gemini 实时语音默认 `gemini-4-live`；OpenAI 实时语音的学习者字幕改用 `gpt-transcribe`（`gpt-4o-mini-transcribe` 2027-02-26 下线）；场景清单改从 `lingdaily.shiying.sh.cn/scenario-catalog.json` 刷新——该地址在等备案、目前返回 503，App 使用打包的清单（与线上 v5 相同，25 个场景）。
- 服务端 `7b90141` 已于 2026-12-03 22:24 部署（送审前提已满足；本次无 schema 变更）。同日 Android 2.0（versionCode 11）已发布到 COS，`latest.json` 与公开 APK 的 SHA-256 已核对，签名证书与 1.7 相同。
- 审核备注沿用 `ios/AppStore/REVIEW_NOTES.md`（实时语音预填已改为 gemini-4-live），仍需填入一个限额的审核专用 Gemini Key，审核结束后作废。
- 验证：Swift 137 项（3 个联网测试跳过，0 失败）；Android 单测 89 项；全量 Vitest 489 通过 1 跳过；ESLint 零 warning；生产构建通过。gemini-4-live 的握手与开场（受约束 token、v1beta 直连、东京中转）和 `gpt-transcribe` 均用真实 Key 抽查通过。
- 发布包核实为 `com.qcy.LingDaily` / `2.0` / `45`，最低 iOS 15，包含隐私清单与 `ScenarioCatalog.json`，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`。
- 未验证：真机上的实时语音（Gemini 4 Live、OpenAI GA Realtime）与「对方的声音」试听。
- 归档及日志：`/tmp/LingDaily-2.0-45.xcarchive`、`/tmp/lingdaily-20-45-*.log`，不纳入 Git。

## 2.0（构建 35，已上传、未送审，由构建 45 取代）：2026-11-26

**2026-11-26 22:40:33（Asia/Shanghai）本机签名 Release 归档（版本提交 `822327e`）上传成功（`Upload succeeded`）。App Store Connect 里已有 2.0 商店版本（准备提交），尚未选择构建、填写更新说明和提交审核。1.9（构建 30）没有送审，由 2.0 取代。**

- 2.0 改为自带接口（BYOK）的口语练习工具：App 不内置任何模型、API Key 或服务端 AI 调用。不登录、不填 Key 也能浏览全部 25 个内置场景（打包在 App 内）和收听每日播客；在「我的 → 接口设置」填入 Google Gemini 和/或 OpenAI 的 Key 与模型后，文字练习、实时语音、复盘、新建场景、翻译和卡壳提示都由手机直连所填接口。OpenAI 实时语音使用 GA Realtime 接口（旧的 `OpenAI-Beta: realtime=v1` 已于 2026-05-12 下线）。
- Apple 登录改为可选，只用于云同步；接口设置在服务端按用户加密保存（`user_ai_settings`）。去掉了 AI 数据授权页、模型选择与用量页。
- 服务端已部署（送审前提已满足）：2.0 的同步会带 `aiSettings`，旧服务端会返回 400。`822327e`、`fa81d21` 两次部署都在「Deploy to server」失败，原因是东京服务器根分区被 13 个无标签旧镜像（约 1.77GB/个）占满（`no space left on device`）；`docker image prune -f` 后从 100% 降到 34%，`a42f3a3` 于 2026-11-26 23:27 部署成功，线上 `/privacy` 已是新文案。同日 Android 1.7（versionCode 8）已发布到 COS，`latest.json` 与公开 APK 的 SHA-256 已核对。
- 数据库迁移 `202611260001_user_ai_settings` 已于 2026-11-26 在生产执行（从东京服务器经 Supabase 的 SQL 接口整份执行）。preflight 唯一的 BLOCKER `chat_history_invalid_sources=8` 是 iOS `practice` 行，生产 CHECK 自 `202610050001` 起已允许，属于 preflight 脚本没跟上，已修正；迁移后 postflight 19 项 PASS、0 项非 PASS，各表行数与 preflight 一致，`user_ai_settings` 开启 RLS 且 anon/authenticated 无权限。
- 送审前还需：在 App Store Connect 更新「App 隐私」（开发者不再收集音频数据；AI 请求内容由用户自己的接口处理）；审核备注见 `ios/AppStore/REVIEW_NOTES.md`，需填入一个限额的审核专用 Gemini Key，审核结束后作废。
- 验证：Swift 126 项（3 个联网测试跳过，0 失败）；Android 单测 74 项；iOS/Android API Vitest 130 项；ESLint 零 warning；生产构建通过；全量 Vitest 424 通过 1 跳过（5 个网页测试文件因本机缺 `jsdom` 未运行）；隔离迁移测试本机无 Docker 未运行，GitHub Actions 上通过。
- 发布包核实为 `com.qcy.LingDaily` / `2.0` / `35`，最低 iOS 15，包含隐私清单与 `ScenarioCatalog.json`，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`；二进制里没有服务端 AI 接口路径，也没有写死东京中转域名。
- 可选的 iOS 27 创意素材（产品页标题 3840 × 1646、搜索结果 3840 × 2560）由 `marketing/appstore-2026-11-26/render_creative.py` 生成，不纳入 Git。
- 未验证：用真实 Key 在真机上的 Gemini / OpenAI 文字与实时语音（尤其 OpenAI GA Realtime）。
- 归档及日志：`/tmp/LingDaily-2.0-35.xcarchive`、`/tmp/lingdaily-20-*.log`，不纳入 Git。

## 1.9（构建 30，已上传、未送审，由 2.0 取代）：2026-11-23

**2026-11-23 11:11:21（Asia/Shanghai）本机签名 Release 归档（版本提交 `d20c0fa`）上传成功（`Upload succeeded`）。尚未在 App Store Connect 创建 1.9 商店版本、关联构建和提交审核。1.8（构建 21）上传后没有送审，直接由 1.9 取代。**

- 相比 1.8 新增：首次进入选练习兴趣（目的 + 最怕的场面），首页按兴趣排序并标「适合你」，「换一批」按兴趣出题；准备页「和谁练」，每个内置场景 2–3 个不同口吻、各自音色的人；对方说话更像真人（`dea5880`）。修复 main 上 `LearningView` 编译错误（`58254d2`）。
- 构建号跳到 30，避开 Xcode Cloud 每次推送 main 自动上传的构建号。
- 服务端 `d20c0fa` 已部署：线上 `/api/ios/scenarios` 为 v5（含 `cast`/`tags`），`scenario-ideas` 接受 `interests`。
- 验证：iOS API Vitest 109 项；Swift 120 项（3 个联网测试跳过，0 失败）；ESLint 零 warning；生产构建通过；全量 Vitest 中 5 个网页测试文件因本机缺 `jsdom` 未运行，`tests/podcast/tts-rest.test.js` 并发顺序用例偶发失败（与本次无关）；隔离迁移测试未运行（无 schema 变更）。模拟器验证了首次引导、授权顺序、首页排序与「和谁练」；真实模型文字抽查对方口吻明显不同。
- 发布包核实为 `com.qcy.LingDaily` / `1.9` / `30`，最低 iOS 15，包含隐私清单，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`。
- 同一提交的开发签名 Release 包已安装到用户 iPhone 16 Pro（1.9 / 30）；安装时手机锁屏，未自动启动。
- 未验证：Live 语音里不同角色的语气与音色、真机上的引导与换人交互。
- 归档及日志：`/tmp/LingDaily-1.9-30.xcarchive`、`/tmp/lingdaily-19-*.log`，不纳入 Git。

## 1.8（构建 21，已上传、未送审，由 1.9 取代）：2026-11-09

**2026-11-09 13:55:55（Asia/Shanghai）本机签名 Release 归档（版本提交 `ebab6b4`）上传成功（`Upload succeeded`）。尚未在 App Store Connect 创建 1.8 商店版本、关联构建和提交审核。1.7（构建 20）上传后没有送审，直接由 1.8 取代。**

- 相比 1.6 新增：逐句复盘（`11face6`）；对方性格（`4a9b666`）；准备页「对方的脾气」二维面板，拖动对方头像，横轴好商量 ↔ 不让步、纵轴冷静 ↔ 情绪外放，取代 1.7 的三段态度选择（`22ad43d`）。
- 服务端 `22ad43d` 已在上传前部署成功；1.7 的 `attitude` 字段继续兼容。
- 验证：Swift 113 项（3 个显式联网测试跳过，0 失败）；`npm run check` 通过（零 warning ESLint、JS 254 通过 1 跳过、隔离迁移测试、生产构建）；iPhone 16 Pro 模拟器截图确认面板正中、右上（浅色）、右下（深色）三种状态。
- 第一次导出时与 App Store Connect 的连接断开（-1005），网络恢复后重试成功。
- 发布包核实为 `com.qcy.LingDaily` / `1.8` / `21`，最低 iOS 15，包含隐私清单，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`。
- 未验证：真机上的拖动手感、与页面滚动的手势冲突、震动反馈；Live 语气。本轮发布准备未调用真实模型。
- 归档及日志：`/tmp/LingDaily-1.8-21.xcarchive`、`/tmp/lingdaily-18-*.log`，不纳入 Git。

## 1.7（构建 20，已上传、未送审，由 1.8 取代）：2026-11-09

**2026-11-09 11:19:44（Asia/Shanghai）本机签名 Release 归档（版本提交 `9991a15`）上传成功（`Upload succeeded`）。尚未在 App Store Connect 创建 1.7 商店版本、关联构建和提交审核；这几步需要在网页上手动完成。**

- 相比 1.6 新增：对话结束后的逐句表达复盘（`11face6`）；对方性格与「对方态度：好说话 / 按场景 / 难缠」，场景卡显示并可临时修改对方性格（`4a9b666`）。服务端部分已随 main 部署上线，线上场景目录为 version 4、25 个场景。
- 构建号跳到 20：`11face6`、`4a9b666` 推送 main 后 Xcode Cloud 按 1.6 继续构建（从 10 起，具体用到几号未在后台核实），这些上传会因 1.6 train 已关闭而失败。用 20 避免与 Cloud 撞号。
- 验证：Swift 110 项（3 个显式联网测试跳过，0 失败）；`npm run check` 通过（零 warning ESLint、JS 252 通过 1 跳过、隔离迁移测试、生产构建）；签名真机归档与上传成功。
- 发布包核实为 `com.qcy.LingDaily` / `1.7` / `20`，最低 iOS 15，包含隐私清单，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`；后台 audio 模式保持用于播客。
- 未验证：真机 Live 通话中「难缠」角色的语气情绪。本轮发布准备未调用真实模型。
- 归档及日志位于 `/tmp/LingDaily-1.7-20.xcarchive`、`/tmp/lingdaily-17-*.log`，不纳入 Git；未跟踪的 `marketing/` 未改动。

## 1.6（构建 9）：2026-11-06

2026-11-07 复核：**1.6（9）已可分发**；价格与销售范围逐地区列表中，中国大陆为「可供应」，共 175 个地区。Apple 国区 lookup 与 `search?term=LingDaily&country=cn&entity=software` 均返回本 App 1.6（`id6824758752`）。此前「中国大陆缺少 ICP」是历史状态，不再代表当前供应情况。

**2026-11-06 20:53（Asia/Shanghai）正式送审，Apple 回执「已提交 1 个项目」，审核详情显示「等待审核」，通过后自动向所有用户发布。**

- [本次审核详情](https://appstoreconnect.apple.com/apps/6824758752/distribution/reviewsubmissions/details/fa1889c0-7397-4881-9937-e1d393a41e6c)；提交 ID：`fa1889c0-7397-4881-9937-e1d393a41e6c`。
- TestFlight 构建 ID：`9fe4f7f9-39f0-43ac-b139-a917bc40f06b`；审核项目核实为 `1.6 (9)`。
- 发布前已 fetch，最新业务代码 `c4e958b` 与 `origin/main` 一致；包含首页场景分类、云同步与连接复用优化、安静等待时的 Live 心跳。线上公开场景目录已核实为 version 3、21 个场景、五个分类。
- 1.5 已可分发；之前 Cloud 上传的 `1.5 (5)/(7)/(8)` 因已批准的 1.5 train 关闭而失败（Apple 90186/90062）。本次将 Debug/Release 工程版本改为 `1.6 (9)`，版本提交为 `3dfefa7`，使用本机签名 Release 归档，于 20:49:16 上传成功，并等待 Apple 处理完成后关联商店版本。
- 已保存中文更新说明及英文审核操作说明；沿用现有 iPhone/iPad 各两张截图和审核联系人；自动发布、立即向所有用户发布更新、保留评分均已核实。
- 验证：Swift 99 项（96 通过、3 个显式联网测试跳过），JS 240 通过、1 跳过，ESLint 零 warning；Docker 启动后隔离迁移测试和生产构建通过；Debug/Release 模拟器构建及签名真机归档上传成功。Release 模拟器实测线上场景加载、日常/学习分类切换及筛选结果正常。本轮未调用真实模型，未重新验证真人音频。
- 发布包核实为 `com.qcy.LingDaily` / `1.6` / `9`，最低 iOS 15，包含隐私清单，`ITSAppUsesNonExemptEncryption=false`，不包含本机配对 `AIConnection.json`；后台 audio 模式保持用于播客。
- Xcode Cloud 下一个构建版本编号已改为 **10**，避免和本机上传的构建 9 冲突；版本号已同步到仓库，后续 Cloud 不再继续上传到已关闭的 1.5 train。
- 归档及验证日志位于 `/tmp/LingDaily-1.6-9.xcarchive`、`/tmp/lingdaily-16-*.log`，不纳入 Git；已有未跟踪的 `marketing/` 未改动。

## 1.5（构建 3）：2026-10-29

**2026-10-29 22:18（Asia/Shanghai）正式送审，Apple 显示「已提交 1 个项目」和「等待审核」，审核通过后自动发布。**

- [本次审核详情](https://appstoreconnect.apple.com/apps/6824758752/distribution/reviewsubmissions/details/43d37525-7a3f-4844-a69d-2b726744c6fb)；提交 ID：`43d37525-7a3f-4844-a69d-2b726744c6fb`。
- TestFlight 构建 ID：`f71942ac-6ad5-415d-a1e6-be481e460ae2`；送审项目核实为 `1.5 (3)`。
- 之前的 iOS 改进（`e11c40c`、`c9070b3`）已在 GitHub main，但 LingDaily 当时未配置 Xcode Cloud，Apple 后台只有 1.0 的构建 1、2。工程原为 1.1（3），与用户创建的商店 1.5 不匹配。本次将工程对齐为 1.5（3），代码 `7afd381` 已推送。
- 本次使用本机 Release 真机归档，22:07 上传成功；新构建处理完成后关联商店版本，保存中文更新说明及包含播客后台播放、可选本地提醒的审核说明，再正式提交。
- 验证：Swift 96 项（93 通过、3 个联网测试跳过）；JS 228 通过、1 跳过；ESLint 零 warning；隔离迁移测试、生产构建和签名归档上传通过。完整 check 首次因 Docker 未启动停在迁移步骤，启动后分别完成迁移与生产构建。未调用真实模型。
- 发布包核实为 `com.qcy.LingDaily` / `1.5` / `3`，最低 iOS 15，包含隐私清单，`ITSAppUsesNonExemptEncryption=false`，不包含 `AIConnection.json`；后台音频模式用于播客。
- 1.0 已可分发；销售范围显示 174 个地区可供应，中国大陆为「缺少 ICP 备案号」。用户提供的是已有主体备案号；腾讯云仅列出网站服务，APP 列表暂无数据，没有将网站/主体号填作 LingDaily 的 App 备案号。[Apple 备案信息要求](https://developer.apple.com/help/app-store-connect/reference/app-information/app-information)。
- 用户亲自接受了更新后的 Apple Developer Program 许可协议，并登录 Xcode 开发者账号；此前协议更新阻挡 Xcode Cloud，Xcode 未登录阻挡本机上传。
- 经用户要求配置了 [LingDaily Xcode Cloud](https://appstoreconnect.apple.com/teams/c4b10a53-eda5-4e5b-b385-e2b18b0e121c/xcode-cloud/products/6f77c7a0-8a53-4090-a296-d4ae0c15f700/groups)。工作流 `main App Store` 启用 main 分支变更触发和手动触发，使用共享 `LingDaily` scheme，包含 iOS Build 和 Archive，Archive 的 Distribution Preparation 为 **App Store Connect**。初次仅 Build 的 Cloud 构建 1 成功；后续构建号从 4 开始，避开已上传的本机构建 3。Cloud 自动构建/上传不等于自动送审，商店新版本仍需选择构建并提交审核。

以下保留 1.0 的历史送审回执。

## 1.0（构建 2）：2026-10-20

更新：2026-10-20 12:56（Asia/Shanghai）。使用 Chrome 的 `yoasobi996@gmail.com` 配置文件。

**版本 1.0（构建 2）已正式送审，当前「等待审核」，通过后自动发布。** Apple 回执为「已提交 1 个项目」。

- 提交 ID：`8ab13458-5fcf-4dfa-b3d8-acec5973a3cd`。
- [审核详情](https://appstoreconnect.apple.com/apps/6824758752/distribution/reviewsubmissions/details/8ab13458-5fcf-4dfa-b3d8-acec5973a3cd)。
- 用户已在本会话确认沿用 DriveCinema 的审核联系人、发布隐私答复及必要内容使用权。私人联系人只在 Apple 后台读取和填写，未保存到仓库。

## 商店与构建

- 商店名：LingDaily - 英语口语练习。
- Apple ID：`6824758752`；[App Store Connect](https://appstoreconnect.apple.com/apps/6824758752/distribution)。
- Bundle ID / SKU：`com.qcy.LingDaily`；团队：`8AJ84729BZ`。
- 首发版本 `1.0`，构建 `2`，最低 iOS 15，支持 iPhone / iPad。
- Xcode 27.0 (27A266a)，Release 模拟器 build、真机 archive、分发签名和上传均成功。构建 2 于本机时间 11:12:36 上传完成；Apple 后台已处理完成，已在商店版本中选中构建 2 并正式送审。
- 构建 1 是中间构建；正式提交应选包含年龄确认的构建 2。
- Release 含 `PrivacyInfo.xcprivacy`，无 `AIConnection.json` 或本机 ATS 例外，`ITSAppUsesNonExemptEncryption=false`。
- 归档、IPA 和上传日志保留在 `/tmp/LingDaily-AppStore2.xcarchive`、`/tmp/lingdaily-appstore-upload2` 等临时路径，不进 Git。

## 发布准备

- 商店记录已创建；中文介绍、推广文本、关键词、支持 URL、版权、英文审核操作说明及完整审核联系人已保存，Apple 最终提交检查通过。
- 教育分类；18+ 分级已保存（韩国 19+；旧版 OS 按 Apple 地区规则显示 17+）。Gemini 年龄限制见 [官方条款](https://ai.google.dev/gemini-api/terms)。
- AI 授权说明 Google Gemini、发送内容、东京中转及 Supabase 同步，并要求确认 18 岁。可拒绝和撤回；未授权的六类 AI 内容请求在发送前被拦截。账号、同步、用量及模型目录无需 AI 授权。
- 「我的」提供 `/privacy`、`/support` 入口；公开联系邮箱沿用 `yoasobi996@gmail.com`。代码 `707f6c0` 已推送 main；[生产部署 39363579251](https://github.com/JackYinpei/lingdaily/actions/runs/39363579251) 的质量、镜像和部署三个 job 均成功。线上两页返回 200，已核对政策文本及成人说明。
- 隐私标签选择姓名、邮箱、用户 ID、其他用户内容、音频数据、产品交互六类，与 App 隐私清单一致；六类均已保存为 App 功能、关联身份、不追踪。用户确认后已点击最终「发布」，后台显示由当前账号发布的记录。
- `screenshots/` 为真实 Release 界面的原始 PNG：预设场景和准备页，无虚构 AI 消息、私人对话或账号资料。iPhone 1206×2622、iPad 2064×2752 各两张已上传，后台均显示 2/10；Apple 已提示将用于其他选定尺寸。尺寸与 SHA-256 见 `screenshots/manifest.json`。
- 免费价格已确认，175 个国家或地区为「App 发布时供应」。Mac 和 Vision Pro 分发关闭，仅准备 iPhone / iPad。

## 验证

- Swift：86 项，83 通过、3 项真实网络测试默认跳过。
- iOS API Vitest：62 项通过。
- `PATH="/opt/homebrew/bin:$PATH" npm run check`：通过（零 warning ESLint、115 项 JS 测试、全部隔离迁移测试、生产构建）。本机最初缺 Bash 4+ 且 Docker 未启动，修复环境后已完整重跑。
- iPad 模拟器：未确认成年时授权按钮不可用；勾选只启用按钮，拒绝可关闭弹窗。单测验证拒绝、撤回、旧授权版本与六类 AI 请求拦截。
- 本轮未调用真实模型；此前真人音频验收限制仍见 `docs/ios/10-ai-integration.md`。

## 最终提交核验

- 审核项目为 iOS App `1.0 (2)`；不是中间构建 1，也不是仅创建审核草稿。
- Apple 回执「已提交 1 个项目」；审核详情已显示「等待审核」，提交时间为 2026-10-20 12:56（Asia/Shanghai）。
- 姓名、邮箱、用户 ID、其他用户内容、音频和产品交互六类隐私答复均已发布，功能用途、关联身份、不追踪。
- 经用户确认，内容版权选择包含第三方内容并拥有必要权利；已完成并保存。
- 审核联系人经用户授权沿用 DriveCinema，仅填写 Apple 后台；没有编造测试账号。审核说明告知使用审核人员自己的 Apple ID 登录，AI 数据授权和麦克风权限独立。
- iPhone / iPad 各两张截图、构建 2、中文资料和免费定价均已保存；175 个国家或地区为 App 发布时供应。审核通过后自动发布。
- 未代为接受新的 Apple Developer Program 许可协议；本次送审没有因此被阻挡。

等待 Apple 审核不等于已经上架。若 Apple 要求补充资料、修改或拒绝，应以本提交 ID 的反馈为准继续处理，不能将成功上传当成审核通过。

## 另外两项上架任务

2026-10-20 在同一 Chrome / Apple 账号核实：

| 项目 | App / 版本 | 当前状态 |
| --- | --- | --- |
| `/Users/qcy/proj/maxuse` | [DriveCinema 1.0](https://appstoreconnect.apple.com/apps/6824460570/distribution) | 正在等待审核；构建 6，10 月 19 日 20:24 送审，通过后自动发布 |
| `/Users/qcy/proj/RabbitHole` | [守株待兔 - 奇妙发现 1.0.0](https://appstoreconnect.apple.com/apps/6824426925/distribution) | 正在等待审核；构建 3，10 月 19 日 16:54 送审，通过后自动发布 |
