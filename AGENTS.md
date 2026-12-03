# LingDaily 项目地图

本文件适用于整个仓库。目标是让后续开发者或 agent 在修改代码前，能快速理解
产品功能、运行边界、数据模型和不能破坏的兼容契约。

## 项目是什么

LingDaily 是一个以实时新闻和角色扮演场景为素材的多语言口语学习应用。核心能力是：

- 用 Gemini Live 进行浏览器端双向实时语音对话。
- 用当日新闻或预设/用户场景作为对话上下文。
- 保存对话、生词/短语/语法点，并计算连续学习天数与练习量。
- 每日生成 LL/DD 双主播中英双语新闻播客，发布到 COS、网页和 RSS。
- 支持邮箱密码登录，以及可选的 Google 和 Linux.do OAuth。

当前技术栈：Next.js 15 App Router、React 19、NextAuth v5 beta、Supabase
Auth/Postgres/PostgREST、Gemini Live/HTTP/TTS、Tencent COS、Vitest、Docker。Node.js 基线为
20.19+，应用端口固定为 `8000`。

## 一分钟架构图

```mermaid
flowchart LR
  Browser[Next.js 浏览器 UI] --> Auth[NextAuth]
  Browser --> API[App Router API]
  Browser <-->|WebSocket + ephemeral token| Live[Gemini Live]
  API --> Gemini[Gemini HTTP / TTS]
  API --> DB[(Supabase Postgres / PostgREST)]
  API --> News[Kagi News RSS]
  Cron[服务器 crontab] -->|POST /api/podcast/generate| API
  API --> COS[Tencent COS]
  API --> Volume[/public/podcasts 持久化卷]
```

这是一个单体 Next.js 应用，没有独立后端服务。浏览器与 Supabase 之间的业务请求
基本都经过 `app/api/`；Gemini Live 的音频流是例外，浏览器先向本应用取一次性
token，再直接连 Gemini WebSocket 或配置的 WebSocket 代理。

## 仓库导航

| 位置 | 职责 |
| --- | --- |
| `app/page.js` | SEO 首页与产品入口 |
| `app/components/HomePageClient.jsx` | 首页服务端 UI：标语、功能舞台、使用步骤和语言入口；子组件在 `app/components/home/` |
| `app/components/home/` | 首页专用组件：`copy.js` 三语文案、`FeatureStage` 功能舞台（标签页 + 示例纸页）、`SceneArt` 两侧的手绘插画、`HomeStart` 语言与开始入口、`HomeNav` 响应式导航；`home.css` 布局与动效 |
| `app/globals.css` | 主题单一来源：shadcn CSS 变量 + 品牌配色 + `.bg-aurora`/`.grain-overlay` 工具类 |
| `app/talk/page.jsx` | 主对话页：新闻/场景、Live 连接、文本流、历史同步 |
| `app/lib/GeminiLiveService.js` | WebSocket、麦克风 PCM、模型音频播放、打断、Live tool call |
| `app/talk/_lib/` | 对话 identity/合并/压缩、prompt 和连接小工具 |
| `app/progress/progress-client.jsx` | 学习看板：今日进度环、词汇掌握、本周量表（复用 progress + items API） |
| `app/api/` | 认证、新闻、翻译、历史、学习项、场景和播客 API |
| `app/lib/history/` | PostgREST 请求、历史合并、复合游标和 DTO |
| `app/lib/supabaseEnv.js`、`app/lib/server/supabaseRest.js` | Supabase 配置唯一来源：CommonJS env 读取（`NEXT_PUBLIC_*` 优先，sitemap 也 require 它）；PostgREST 请求按显式 credentials 模式（service role / +session / +anon）选 key，及 Auth admin/匿名 headers。新代码不要再直接读 Supabase env |
| `app/lib/news/` | 纯函数：Kagi RSS → 新闻卡片 article（`parseKagiRss`、`cleanKagiDescription`），由 `NewsFeed` 调用 |
| `app/lib/podcast/` | 新闻抓取、脚本验证、TTS、COS、DB repository、shownotes/RSS |
| `app/lib/languages.js` | 唯一语言目录、归一化与语言对规则 |
| `app/auth.js` | NextAuth providers、Supabase 密码登录、OAuth 用户映射 |
| `supabase/migrations/` | 规范数据库 schema、RLS、RPC、索引和系统场景 seed |
| `scripts/` | 生产 preflight/postflight 与隔离迁移测试 |
| `tests/` | Live 音频、对话合并、播客脚本/shownotes/RSS 单测 |
| `.github/workflows/` | PR 质量门禁与 main 分支镜像部署 |
| `ios/` | 原生 SwiftUI 口语练习工具，最低 iOS 15。**不内置任何模型或 API Key（BYOK）**：开箱只有场景库（打包 `Resources/ScenarioCatalog.json`，可从公开 `/api/ios/scenarios` 刷新）和公开播客；用户在「我的 → 接口设置」填 Google Gemini 和/或 OpenAI 的 Key、可选 Base URL（留空默认走东京中转）、文字模型与实时语音模型后，App 直连供应商（`Core/Network/DirectAIProvider.swift`、`AISettings.swift`），不经过本项目服务端。Apple 登录可选，只用于云同步（练习、词库、自建场景和加密的接口设置），可删除账号 |
| `app/api/ios/auth/apple/` | 原生 Sign in with Apple：验证 Apple identity token（JWKS、bundle ID audience、nonce），按 Apple 验证邮箱复用 `ensureAuthUser()` 映射 Supabase UUID，签发 60 天 iOS 会话 JWT（AUTH_SECRET 经 HKDF 派生的独立密钥） |
| `app/api/ios/practice/`、`app/api/ios/scenario/`、`app/api/ios/live-token/` | 服务端代调 Gemini 的旧接口（逐句练习、新场景生成、受约束 Live 临时 token）。BYOK 版 iOS/Android 已不再调用，只为已安装的旧版本保留；同一套 prompt/schema 已移植到两端（`DirectAIProvider.swift`、`DirectAI.kt`），改 prompt 时两端和 `app/lib/ios/*.js` 要一起改 |
| `app/api/ios/scenarios/`、`app/api/ios/today/` | 内置场景清单（公开、无模型调用，内容在 `app/lib/ios/scenarioCatalog.js`，上新无需发版；数组顺序即默认首页顺序，生活/学习/社交在前、职场在后；每个场景有 `tags`（兴趣 id，见 `app/lib/ios/interests.js`，App 按首次引导的选择排序）和 `cast`（2–3 个可「换个人」的角色，`cast[0]` 为默认；所有名字全清单唯一，各自在 `app/lib/ios/live.js` 固定音色）；`tags`/`cast` 不进会话快照与同步）；「今日」最新每日播客 + 按期共享生成一次的「聊聊这条新闻」场景（`app/lib/server/iosToday.js`，只用节目稿事实） |
| `instrumentation.js`、`instrumentation-node.js` | 服务端启动钩子（Node 部分单独文件，不进 Edge bundle）：Supabase 在国内、服务器在东京，新建 TLS 约 250–360ms、复用约 85ms，故把 fetch 空闲连接保持 45s（数据库网关约 60s 断开）；仅 Node 自带 undici 6.x（Node 20）时生效，`undici` 依赖须与之同一大版本 |
| `relay/`（Go，东京 systemd `ldrelay`） | 东京中转服务：nginx 把 `lingdailyapi-jp.yasobi.xyz` 全部转给 `127.0.0.1:8090`。`ld-` 开头的 Key 是管理员在网站 `/admin/relay` 生成发给学习者的：按 SHA-256 在 `relay_keys` 校验，检查停用/到期/token 额度/每分钟请求数，换成服务器上的真实 Gemini/OpenAI Key 转发，并把内容（练习文字、模型回复、语音通话双方字幕与工具调用，不含音频）和用量写入 `relay_requests`；同一个 Key 两家通用（`/openai/*` 走 OpenAI，其余走 Google；App 的「接口设置」填了 `ld-` Key 会自动带给另一家服务商，只要那一家接口地址留空且没填自己的 Key）。连上游时每个地址最多等 4 秒（覆盖第 1、3 秒的 SYN 重传），连不上就重新解析、优先换一个没试过的 IPv4，最多 3 次（`relay/dial.go`），因为东京偶尔连不上 Google 的个别入口 IP。写 `relay_requests` 被数据库拒绝（4xx）时逐行补写，只丢坏的那条，日志带 PostgREST 的 code/message、不带 details。其他 Key 是学习者自己的，原样透传、不记录。只放行 App 用到的接口（generateContent、Live、chat/completions、audio speech/transcriptions、models）。部署见 `docs/release.md`，环境变量在服务器 `/etc/ldrelay.env`（从 `~/lingdaily/.env` 生成，0600） |
| `nginx/lingdaily-site.conf` | 主站 nginx 参考配置：HTTP/2、JSON/XML gzip、TLS 会话复用、上游 keepalive、8MB 请求体（iOS 同步）；不改应用行为，部署前 `nginx -t` |
| `app/lib/ios/liveEndpoint.mjs`、`nginx/gemini-proxy.conf` | 东京中转 `lingdailyapi-jp.yasobi.xyz`：`/ws/`、`/v1beta/` 等转发 Google，`/openai/*` 转发 OpenAI（HTTP + Realtime WebSocket；不另开 `/v1/*`，以免和 Gemini 的 `/v1` 路径冲突）。线上配置在服务器 `/etc/nginx/conf.d/generative.conf`（Certbot 管理 443），本文件是其中 location 的参考；请求带用户自己的 Key，全部 location 关闭访问/错误日志。BYOK App 在接口地址留空时默认走这里（Gemini 用根地址，OpenAI 用 `/openai`），用户填了自己的地址才用他的 |
| `ios/.../Core/Realtime/`、`Core/Network/LiveWebSocketClient.swift`、`Core/Audio/LiveAudioController.swift` | 原生 Live 编解码/字幕/有界待转录工具/generation/PCM（共享 LiveMicrophonePipeline 大缓冲拆分、静音批次失效、采集图重启与路由重排输出、opt-in有界数字诊断），URLSession WebSocket 与 AVAudioEngine；收到 setupComplete 才开采集，后台/中断需用户手动重连 |
| `ios/.../Core/Models/DictationTranscript.swift`、`Core/Audio/SpeechController.swift` | 文字模式设备听写按音频窗口累积，停止/发送等待末句；系统TTS仅供文字/记录朗读，Live音频直传模型，不经过本地ASR/TTS |
| `scripts/ios-dev.mjs` | 旧的本机 iOS AI 服务（调试服务端 `/api/ios/*` AI 接口用）。BYOK 版 App 已移除配对，不再读取它生成的配对文件 |
| `android/` | 原生 Android 版（Kotlin + Jetpack Compose，最低 Android 8.0 / API 26），与 iOS 版同为 BYOK 工具：不内置模型/Key，场景库打包在 `res/raw/scenario_catalog.json`，填入 Gemini/OpenAI 接口后直连（`core/network/DirectAI.kt`、`AISettings.kt`）文字练习、实时语音、总结复盘、新建场景、翻译与听写/朗读。账号可选（网页账号的邮箱或手机号 + 密码），只用于云同步与删除账号；与 iOS 共用 `/api/ios/sync` 和同一份同步 JSON。结构、运行与验证见 `android/README.md` |
| `app/api/android/`、`app/lib/server/androidAuth.js` | Android 登录/注册/删除账号：用 Supabase 校验邮箱密码后签发与 iOS 相同的原生会话（`issueIOSSession`），因此 `/api/ios/*` 对两端通用；按邮箱/手机号限流；手机号账号不发短信，由 `app/lib/phoneAccount.js` 映射为 Admin API 建的已确认邮箱账号（`<号码>@phone.lingdaily.yasobi.xyz`，号码存 `user_metadata.phone`），网页登录框也接受手机号；删除账号需再次输入密码，密码错误返回 403（App 把 401 当作会话失效并退出登录） |
| `docs/ios/` | iOS 设计、架构、数据契约、阶段计划与待选择的产品创意；实现前阅读总览，区分现状与提案。iOS 视觉单一来源是 `ios/.../DesignSystem/Brand.swift`（纸墨 + 单一强调色，与网页紫色主题分开），改 UI 前先读 `02-design-system.md` 的设计原则 |

## 用户功能

### 主题与首页

- 主题是集中式的：所有颜色都是 `app/globals.css` 里的 shadcn CSS 变量，`:root` 为浅色、
  `.dark` 为深色，两套都包含品牌紫粉配色（`--brand-from/via/to` 等）。改配色只改这一处，
  全项目自动生效——不要在组件里写死颜色。
- `ThemeContext` + `layout.js` 内联无闪烁脚本负责 system/dark/light 三态切换；
  `ThemeToggle` 循环这三态。
- 首页使用 `.home-editorial` 范围内的纸墨配色（`--home-*`），仍统一定义在 `globals.css` 并支持深浅主题，不影响练习页品牌色。
- `FeatureStage` 把口语练习、每日播客、生词本做成三个可切换的场景：中间纸页是明确标注的静态示例（不录音、不调用模型或后端），真实能力在 `/talk`、`/podcasts`、`/vocabulary`。未操作时每 7 秒自动换一幕，鼠标悬停或键盘聚焦时暂停，访客选过标签后不再自动切换；`prefers-reduced-motion` 下不自动切换也不播放动效。
- `SceneArt` 的人物是分节的 SVG「皮影」：四肢是先描墨线、再上色的圆头线段，关节是带 CSS `transform: rotate()` 过渡的 `<g>`。换场景只改姿势角度（`*_POSES`）和道具的 `data-on`，转场动作由 CSS 完成，不要改成整幅替换或淡入淡出。插画颜色只用 `globals.css` 的 `--home-art-*`。
- 首页的语言选择在 `HomeStart`，桌面与手机共用；仅明确点击开始后保存偏好，未登录时保留 `/talk` 登录回跳。

### 登录与账号

- Credentials 登录直接调 Supabase Auth 密码 token 接口。
- Google 和 Linux.do 只在对应环境变量存在时启用。
- OAuth 登录后，`ensureAuthUser()` 按 email 在 Supabase `auth.users` 中创建/查找用户，
  优先把 Supabase UUID 放入 NextAuth session。
- 数据表的 `user_id` 通常是 Supabase UUID。但生产旧 `user_preferences.user_id`
  是 `text`，迁移会保留这个类型以兼容旧 OAuth ID。
- 管理员不是数据库 role；`ADMIN_EMAILS` 是逗号分隔的 NextAuth email allowlist。
- 登录后的默认落点是 `/talk`：`sign-in` 的 `getSafeCallbackUrl()` 只接受同源 `callbackUrl`，
  缺省或不安全时回退 `/talk`；邮箱注册成功后跳 `/sign-in?callbackUrl=%2Ftalk`，注册页的
  OAuth 按钮也直接回 `/talk`。
- `/talk` 首次进入显示 `OnboardingGuide`；「跳过（使用新闻模式）」调用 `onSkipToNews`
  切到新闻模式并记住已完成引导。

### 语言偏好

- 支持的 code：`zh-CN`, `en`, `ja`, `es`, `fr`, `de`, `ko`, `pt`, `it`。
- 学习语言不允许 `zh-CN`；母语可以是上述任意语言。学习语言与母语必须不同。
- 这些 code 表示练习、翻译和数据 identity 支持，不等于有 9 套 UI 文案；当前 UI
  只专门适配中文、日文和英文，其他母语回退英文界面。
- 加载顺序：登录用户的 DB 偏好 → `localStorage` → HTTP `Accept-Language` →
  默认 `en` 学习 / `zh-CN` 母语。
- 选择器只更新本地 state；用户明确点击开始时才通过
  `/api/user/preferences` 持久化。
- 增加语言时，必须同时更新 `app/lib/languages.js`、数据库 CHECK、
  Live/scenario prompt 与相关测试。

### 新闻和场景

- 新闻由 `/api/news?category=...` 代理 Kagi RSS，category 必须在后端 allowlist 中。
- 标题翻译由鉴权后的 `/api/translate` 调 Gemini HTTP 模型完成。
- 场景分为系统场景（`user_id IS NULL`）和用户场景（`user_id = auth UUID`）。
- 用户可以用 Gemini 生成场景草稿，再保存为公开或私有场景。
- 管理页维护系统场景；应用的分类信息已嵌入 `scenarios`，
  `scenario_categories` 仅是保留的历史表。
- 对话 identity 不能改：场景的 `news_key` 是 `scenario:<scenario_uuid>`。
- 用户创建的 title、description 和 system prompt 都是不可信数据。只有当前系统场景
  feed 明确标记 `_isUserGenerated === false` 且没有用户 owner 时，briefing 才能作为
  应用生成内容拼入 Live prompt；未知来源和旧缓存必须按用户内容处理。

### Gemini Live 双向语音

连接时序是一个必须保持的产品不变量：

1. 用户点击连接按钮的同步调用栈中，立即调
   `GeminiLiveService.primeOutputAudio()`。
2. `primeOutputAudio()` 创建/恢复 24 kHz `AudioContext`，并播放一个静音 sample。
3. 只有完成触摸手势内的解锁后，才能 `await` `/api/realtime-token`。
4. 用一次性 token 建立 Gemini Live WebSocket，发送 setup，收到 `setupComplete`
   后才启动 16 kHz 麦克风 PCM16 上传。
5. Gemini 返回的 24 kHz PCM16 块按 `audioPlaybackChain` 顺序解码和调度。

修改这条链路时必须保留：

- `primeOutputAudio()` 必须在任何 `fetch`/`await` 之前同步执行，否则首段 AI 音频
  会被浏览器 autoplay 策略吞掉。
- 首段音频到达时输出 `AudioContext` 可能仍是 `suspended`（连接手势里获取麦克风常把它压回挂起）。
  此时 `playAudioParts()` 不得丢弃音频，而是把 parts 存入 `pendingAudioParts` 并监听
  `statechange`，context 变为 `running` 后自动补播；`startMic()` 成功后也会主动
  `resumeOutputAudio()`。这是“第一段音频不播放、发下一句后才响”问题的根因修复，不能回退成直接抛错。
- `playbackEpoch` 使打断/断开前排队的异步音频工作失效（含 `pendingAudioParts` 与 flush 监听）。
- `connectionEpoch` 使旧 WebSocket 的迟到 `open/message/close/error` 无法影响新连接。
- 输入静音只代表麦克风 mute，不得同时将模型输出静音。
- 20 秒 setup 超时只覆盖 token/WebSocket/`setupComplete`；`setupComplete` 后清除超时，
  麦克风授权是单独可取消的阶段（`onConnectionPhase('microphone')`），授权成功、麦克风启动后
  才算连接完成。不要把 `getUserMedia()` 重新放进 setup 超时。
- `micStreamHold`：从 setup 到模型首个 `turnComplete`，麦克风帧照常采集但不上传，避免环境
  噪音打断开场问候；10 秒兜底自动解除。
- 开场上下文由 `sendContextMessage()` 发送：先用 `clientContent` 发完整新闻/场景背景并
  `turnComplete: false`，再在同一通道发一句简短提示并 `turnComplete: true`。若把长背景作为
  一个已完成 turn 发出，模型只回文字转录（没有 `inlineData` 音频）；改用 `realtimeInput.text`
  发提示则会丢失背景。Live 的内部指令由 `buildLiveInstructions()` 固定生成英文版本（与 UI
  语言无关），长篇中文内部指令同样会导致无音频开场。
- 文字消息 `sendText()` 返回是否被 socket 接受；输入框草稿只在发送成功后清空。
- 账号或语言对变更时，必须取消正在连接的 socket，并清除旧账号的
  上下文与待保存数据。

Live 声明两个 tool，都遵循“先立即回 `accepted`，再异步处理”避免阻塞实时会话：

- `record_unfamiliar_learning_items`：抽取用户不会的学习项，异步写 `/api/learning/items`。
- `record_language_correction`：用户表达有可改进处时给一条地道改写
  （`original/corrected/explanation/category`）。通过 `config.onCorrection` 回调推给
  UI，在对话流里渲染为 `CorrectionCard`；以 `type === 'correction'` 写入
  `chat_history.history`，恢复时仍显示为纠错卡。客户端与服务端校验字段：original/corrected
  各最多 2000 字符，explanation 最多 4000 字符，category 为 grammar/vocabulary/phrasing/other。
  纠错不是对话轮次，不得进入 Live prompt/上下文重播、进度计数、历史摘要或真实用户消息判定。
  iOS 同步只读取 source_type=practice 的 news.session，不读取网页 history 中的纠错项。

### 原生 App：对方的声音与零母语挑战

iOS 与 Android 同规则（`PartnerVoice` / `NativeLanguageScore` / `ZeroNativeStanding` 两端同名，
`ios/Tests/ZeroNativeAndVoiceTests.swift` 与 `android/app/src/test/kotlin/com/qcy/lingdaily/ZeroNativeAndVoiceTest.kt` 用同一组用例和数字）：

- **对方的声音**：八个预置音色，`id` 是 Gemini 名（Aoede…Orus），OpenAI 播对应音色（coral…ballad，即
  `geminiToOpenAI` 映射）。优先级：会话 `voice` → 「我的 → 对方的声音」（本机 `partnerVoice`，空 = 跟随角色）
  → 角色自己的固定音色。准备页「声音」横排可为单场换；只有在没有偏好且选的就是角色原声时才不写 `voice`，
  否则写入，避免以后改偏好时改掉已开始的练习。「再练一次」沿用。iOS 文字朗读始终用系统声音；Android 只有在
  没有英文 TTS、改用接口合成时才用到它。
- **试听**：用同一个实时语音模型单独开一条连接（`LiveConnectionSpec.sample` / `LiveConnectionConfig(sample = true)`：
  只有音色和一句指令，无工具、不开麦克风），收到 `turnComplete` 前的音频存成本机缓存
  `voice-samples/<sha(provider, model, voice, 句子)>.wav`，再点不再消耗额度。开始通话前必须先停掉试听
  （iOS 会话音频、Android 音频焦点），否则会和 Live 抢音频。
- **零母语挑战**（总结页）：只按学习者自己的字幕/打字计算，英文按词、中文 1.5 字算一个词；有中文至少 1%，
  有英文至多 99%；不足 8 个词不打分。段位 0% 全英通关（白文实心印章）、1–5 几乎全英、6–15 英多中少、
  16–40 中英混搭、>40 再接再厉。新纪录与连胜只看这次之前、已完成且计分的练习（同场景 `scenario.id` 比最好成绩），
  所以旧总结重看结果不变。动效只在刚完成时播一次（分数滚动 → 印章落下 + 重震 → 墨点 → 徽章），
  从记录里打开或系统减弱动态效果时直接显示结果。没有新表或同步字段，全部由会话消息派生。

### 对话历史、生词和进度

- 只有包含真实用户消息的对话才会保存或显示在历史列表。
- 流式转录通过 `itemId` 合并；同一消息优先保留已 final 或文本更完整的版本。
- 客户端串行化保存；DB 用 `revision` 做乐观并发。冲突时合并服务端和客户端历史，
  最多重试一次。
- 页面隐藏/卸载时使用 compact keepalive payload；必须保留最近的真实用户轮次及其后的
  AI 回复（截断而非丢弃），并合并卸载前最新的 `historyRef`。导航 keepalive 会取代排队中的旧保存。
- `POST /api/chat-history` 必须带 `expectedUserId`，与当前 session 不一致时返回
  `403 ACCOUNT_MISMATCH`，防止旧账号排队的保存写进新账号；`newsContentIsCompact` 保证
  完整文章能替换已存的压缩快照，反之不行；409 重试用 `mergeOnServer` 在服务端合并。
- 历史列表游标是 `updated_at|id`，生词列表游标是 `timestamp|id`。
  不能退回只用时间戳，否则同一毫秒内的记录会重复或丢失。
- `unfamiliar_english` 是历史表名，现在存储任意学习语言的 word/phrase/grammar/other，
  不能因为表名而把业务限制回英语。
- 进度页不有独立表；`/api/learning/progress` 实时扫描当前用户的
  `chat_history`，按请求时区计算活跃天、streak、用户轮次与来源分布。进度看板
  （`progress-client.jsx`）在此基础上加了今日进度环、本周量表，并额外拉
  `/api/learning/items` 统计去重词汇数用于“词汇掌握”卡。

### 每日播客

生成链路：

1. 服务器 crontab 调 `POST /api/podcast/generate`。
2. RPC `claim_podcast_generation` 获取 `(date_folder, daily)` 租约；DB/RPC 不可用时
   退回本地 manifest 兼容模式。
3. 抓取 world/tech/business 新闻（每类目最多 4 次退避重试；任一类目最终为空则
   整次失败，避免模型凭空编新闻），调 Gemini 生成严格 JSON 脚本。
4. 逐句用 OpenAI Realtime 配音（`app/lib/podcast/tts-openai.js`，默认 `gpt-realtime-2.1-mini`，LL=`marin`、
   DD=`cedar`；OpenAI 的 Speech API TTS 模型 2027-01-06 下线，官方替代只走 Realtime）。每句开一个新 WebSocket
   会话（音色一旦出声就不能改），朗读规则与 `PODCAST_TTS_STYLE` 放在会话 instructions，句子本身只作为
   out-of-band response 的 user 输入，不拼进指令。实时模型是“说话”不是“照读”，所以每个 take 都用模型
   自己的输出字幕和原稿比对（只比字母和数字）：完全一致直接用；相似度 ≥ 0.9 的近似 take 先保留、再最多
   试两次求逐字一致；更低算读错并重试（每句最多 3 个坏 take）。认证/权限/无效请求错误不重试，错误只记
   type.code，不带供应商原文。另按文稿估算时长校验（下限约 0.4x 朗读时长，上限 1.6x + 10 秒），通过的原始
   PCM 写入私有缓存，失败重跑只补缺的句子。拼接前每句按说话音量（有声 50 ms 帧 RMS 中位数）统一到
   −19 dBFS 并软限幅（`PODCAST_OPENAI_TTS_MODEL` / `PODCAST_OPENAI_VOICE_LL/DD` / `PODCAST_TTS_CONCURRENCY`
   可覆盖，运维说明见 `docs/podcast-tts.md`）。
5. PCM 在 Node 内用 lamejs 编码为 96 kbps MP3，不依赖 ffmpeg。
6. MP3 上传 COS，DB 更新为 `completed`，再尽力更新本地 TXT/MP3/manifest/RSS 镜像。

脚本不变量：

- 每个双语 pair 都是中文在前、英文在后，两句传达相同信息。
- pair 0：LL 说中文，DD 说英文；pair 1：DD 说中文，LL 说英文；交替循环。
- 前四个 chunk 必须有偶数个 pair，outro 必须有奇数个 pair，以保持 chunk 边界上的交替。
- 告别只能在最后两句出现：LL 中文句最后一次“拜拜”，DD 英文句最后一次“Bye”。
- shownotes 必须有 `summary_zh`、`summary_en` 和恰好 8 个唯一生词。每个生词含
  `term`, `meaning_zh`, `definition_en`, `example_en`。
- Gemini 首次 JSON 校验失败后只允许一次纠正重试。

生产 cron 兼容契约不得破坏：

- path 仍是 `POST /api/podcast/generate`。
- header 仍是 `x-podcast-secret`，无必需 body/query。
- 成功响应中不得出现名为 `error` 的字段，也不应回传模型正文；旧脚本用字符串
  `"error"` 判定是否重试。
- 服务端 curl 超时是 350 秒，route `maxDuration` 是 300 秒。
- GitHub 播客 cron 必须保持注释/禁用；真实调度由服务器 crontab 负责。

## API 速查

| API | 权限 | 作用 |
| --- | --- | --- |
| `POST /api/auth/register` | 公开 | Supabase 邮箱注册 |
| `GET/POST /api/auth/[...nextauth]` | NextAuth | 登录、OAuth callback、session |
| `POST /api/realtime-token` | 登录 | Gemini Live 一次性 token |
| `POST /api/ios/auth/apple` | 公开（需有效 Apple token） | iOS Apple 登录，签发 iOS 会话 |
| `POST /api/ios/practice`、`/scenario`、`/live-token` | iOS 会话 | 原生练习、场景生成、Live 临时 token；对方按场景 `persona` 演真实的人（理亏会嘴硬、甩锅），可选 `temperament: {pushback, emotion}`（−2…2，准备页二维「脾气」面板；1.7 的 `attitude: friendly\|tough` 仍兼容，temperament 优先）覆盖，有不辱骂/不威胁的底线 |
| `GET /api/ios/models` | iOS 会话 | App 可选模型清单（按功能：practice/suggest/translate/live），见 `app/lib/ios/models.js` |
| `POST /api/ios/scenario-ideas` | iOS 会话 | 新建场景页「换一批」：生成 3 条不重复的场景灵感；可选 `interests`（首次引导选的兴趣 id，只存本机），未知 id 丢弃 |
| `GET /api/ios/scenarios` | 公开 | App 内置场景清单（version + 对方 `persona` + 三步练习计划），App 缓存，离线回退内置 4 个 |
| `GET /api/ios/today` | iOS 会话 | 最近 7 天内最新一期播客（摘要、音频、8 个生词）及共享的新闻练习场景；无则 `today: null` |
| `GET/POST /api/ios/usage` | iOS 会话 | 本人近 30 天 token 用量（不含价格）；POST 为 App 上报一次 Live 连接的用量（reportId 幂等） |
| `GET /api/admin/usage`（页面 `/admin/usage`） | `ADMIN_EMAILS` | iOS AI 用量后台：按天/功能/模型/用户汇总 token 与估算花费 |
| `POST /api/ios/suggest` | iOS 会话 | 通话中卡住时的回复建议：中文提示 + 关键词 + 学习者视角英文参考句及中文意思 |
| `POST /api/ios/translate` | iOS 会话 | 按需把对方一句话译成中文（Live 字幕没有自带翻译），结果存进该消息并随云同步 |
| `POST /api/ios/review` | iOS 会话 | 对话结束后的逐句表达复盘：每批最多 4 条用户原话，按消息 ID 返回自然改写/中文意思/解释；已自然则保留原句。沿用 practice 模型选择、鉴权、按用户缓存/限流和用量统计 |
| `GET/POST /api/ios/sync` | iOS 会话 | 原生云同步：上传待同步改动并返回账号云端快照（写入下方共享表）；POST 带 `knownSessions` 时只回传有变化的会话，其余列在 `unchangedSessions`。可选 `aiSettings`（BYOK Key/Base URL/模型，`updatedAt` 新者胜）加密存入 `user_ai_settings`，快照解密后只回给本人 |
| `POST /api/ios/account/delete` | iOS 会话 + Apple 二次确认 | 永久删除账号（含网页数据）与 Supabase auth 用户，可选撤销 Apple 授权 |
| `POST /api/android/auth/password`、`/register` | 公开（需有效邮箱密码） | Android 登录/注册，签发与 iOS 相同的原生会话；注册需邮件确认时返回 `confirmationRequired: true` |
| `POST /api/android/auth/phone`、`/phone/register` | 公开（需手机号+密码） | Android 手机号登录/注册，无短信验证，注册即登录；登录带 `autoRegister: true`（App 默认）时未注册号码直接注册 |
| `POST /api/android/account/delete` | 原生会话 + 再次输入密码 | 永久删除账号（含网页与 iOS 数据） |
| `POST /api/ios/speech`、`/transcribe` | 原生会话 | 文字模式的朗读与听写，都走 Gemini（`app/lib/server/iosSpeech.js`）：朗读返回 MP3（音色与该角色的 Live 音色一致，同一句按进程内缓存只合成一次）；听写接收 16 kHz 单声道 WAV（≤2MB）返回文字，不保存录音。用量记在 `practice` 下（`ai_usage.feature` 有 CHECK 约束，新增取值需先迁移） |
| `GET /api/ios/podcasts` | 公开 | App 播放页的近 30 期播客，与「今日」同一结构（不含练习场景） |
| `POST /api/gemini-token` | 登录，已弃用 | 上一个接口的兼容别名，带 Deprecation/Sunset header |
| `GET /api/news` | 公开 | 受 allowlist 限制的 Kagi RSS 代理 |
| `POST /api/translate` | 登录 | 用 Gemini 翻译新闻标题 |
| `GET/POST /api/user/preferences` | 登录 | 读取/upsert 语言偏好 |
| `GET/POST/DELETE /api/chat-history` | 登录 | 历史详情/列表/保存/删除、revision 冲突 |
| `GET/POST /api/learning/items` | 登录 | 学习项事件写入与复合游标分页 |
| `GET /api/learning/progress` | 登录 | 由历史实时聚合学习进度 |
| `GET/POST/DELETE /api/scenarios` | 混合 | 公开读、用户场景创建/删除 |
| `POST /api/scenarios/generate` | 登录 | Gemini 生成场景草稿 |
| `/api/admin/scenarios` | `ADMIN_EMAILS` | 系统场景 CRUD |
| `GET /api/podcasts` | 公开 | 已完成播客列表/详情 |
| `POST /api/podcast/generate` | `PODCAST_SECRET` | 生成、租约、发布每日播客 |
| `GET /podcasts/feed.xml` | 公开 | RSS feed |

## 规范数据模型

除明确标为历史兼容表的对象外，以 `supabase/migrations/` 下全部九个迁移（`202607110001...007`、`202610050001_native_practice_sync`、`202610050002_ai_usage`）
全部执行后的结构为准。生产库在
2026-07-11 被确认为早期手工建表并且没有
`supabase_migrations.schema_migrations`；不要仅根据 CI 通过就假设生产已迁移。

### `auth.users`

Supabase Auth 管理的账号表。`unfamiliar_english`、`chat_history`和用户场景的
UUID owner 都应对应这里的 `id`。业务迁移不创建或修改真实 Supabase Auth schema。

### `user_preferences`

| 字段 | 类型/语义 |
| --- | --- |
| `user_id` | fresh 库是 UUID FK/PK；旧生产保留 `text` PK |
| `native_language_code/label` | 母语 code 和展示名 |
| `learning_language_code/label` | 学习语言 code 和展示名 |
| `created_at`, `updated_at` | `timestamptz`，update trigger 维护 `updated_at` |

约束：每用户一行，code 必须在语言目录内，两种语言不同，label 非空。
RLS 只允许 authenticated 读、插入和更新自己的行；不提供用户删除。

### `unfamiliar_english`

表名是历史兼容名，实际是多语言学习项事件表。

| 字段 | 类型/语义 |
| --- | --- |
| `id` | UUID PK |
| `user_id` | UUID owner；fresh 库是已验证的 `auth.users` FK，旧表补建时为 `NOT VALID` FK |
| `items` | JSONB array，一次 tool call 可包多个项 |
| `context`, `user_message` | 提取语境与用户原句 |
| `learning_language_*`, `native_language_*` | 该事件的语言 identity |
| `timestamp` | 事件时间，分页主排序键 |
| `created_at` | DB 创建时间；历史行由 `timestamp` 回填 |

`items[]` 元素的应用形状是
`{ text, type: word|phrase|grammar|other, meaning?, original? }`。新写入每个事件最多 20 项，
读取时不截断旧数据。索引为 `(user_id, timestamp DESC, id DESC)` 以及带学习语言的
同类索引。RLS 只允许 owner SELECT/INSERT。

### `chat_history`

| 字段 | 类型/语义 |
| --- | --- |
| `id` | UUID PK |
| `user_id` | UUID owner，对 `auth.users` 的 `NOT VALID` FK |
| `news_key` | 用户内的主题 identity；场景必须是 `scenario:<uuid>` |
| `news_title` | 列表标题 |
| `news` | JSONB 主题快照，用于恢复对话 |
| `history` | JSONB array，消息、system context 和经过校验的 correction 卡 |
| `summary` | 可选摘要 |
| `source_type` | `news`、`scenario` 或 `practice`（iOS 原生练习，只由 `/api/ios/sync` 写入，网页只读、不能续聊） |
| `revision` | 从 1 开始的乐观并发版本 |
| `created_at`, `updated_at` | `timestamptz` |

`practice` 行的 `news_key` 必须是 `practice:<session uuid>`（CHECK 双向约束），`news` 存 `{ _isPractice, schemaVersion, title, session }` 完整 iOS 会话，`history` 是从中派生的网页消息格式，因此网页历史列表、进度/连续天数会计入 iOS 练习。

唯一键是 `(user_id, news_key)`。列表索引是 `(user_id, updated_at DESC, id DESC)`
及带 `source_type` 的变体。RLS 是 owner CRUD。

`save_chat_history(...)` 是仅 `service_role` 可执行的 SECURITY DEFINER RPC。新增时
`p_expected_revision=0`；更新时必须等于当前 revision，成功后加 1；不匹配抛
`CHAT_HISTORY_REVISION_CONFLICT`。RPC 不存在时 API 暂时有兼容写入路径，但迁移完成后
应以 RPC 为主。

### `scenarios`

| 字段组 | 语义 |
| --- | --- |
| `id` | UUID PK，被 `chat_history.news_key` 逻辑引用 |
| `category_slug/name_*/icon/sort` | 嵌入式分类快照，不依赖分类表 FK |
| `title_zh/en/ja`, `description_zh/en/ja` | 旧 UI 兼容的多语标题/描述 |
| `title_target`, `description_target` | 当前学习语言的主展示内容 |
| `target_language_code`, `native_language_code` | 场景的学习/支持语言 identity |
| `difficulty` | `beginner`, `intermediate`, `advanced` |
| `system_prompt` | Live 角色扮演提示词 |
| `sort_order`, `is_active` | 排序与启用状态 |
| `user_id` | NULL = 系统场景；UUID = 用户场景 |
| `is_public` | 用户场景是否公开；系统场景的可读性主要由 NULL owner + active 决定 |
| `practice_plan` | 可空 JSONB；iOS 自建场景的完整三步练习计划（仅私有用户行可有）。这些行同时带生成的英文 `system_prompt`，网页也能当作用户场景使用 |
| `created_at`, `updated_at` | `timestamptz` |

系统场景有 partial unique index：
`(category_slug, title_en, target_language_code, native_language_code) WHERE user_id IS NULL`。
RLS 允许 anon/authenticated 读 active 系统场景、active 公开用户场景，owner 可读自己的场景；
authenticated 只能写自己的行。

seed 只插入缺失的系统场景，不覆盖生产已有 prompt/description。如果发现同语言对的
重复系统场景，迁移必须回滚；不得自动选一条并删除其余场景或对话。

### `ai_usage`

iOS App 的 AI token 用量（仅 iOS）。文字类功能（practice/scenario/ideas/translate/suggest）由服务端每次模型调用后按 `usageMetadata` 写一行（含纠错重试的计费尝试）；Live 由 App 按每轮 `usageMetadata` 累加，挂断时上报一行，`report_id` 与 `user_id` 组成唯一键保证幂等。字段：`user_id`（auth.users FK，cascade）、`source='ios'`、`feature`、`model`、`input/output/thinking/input_audio/output_audio/total_tokens`、`report_id`、`created_at`。RLS 只允许 owner SELECT；写入只走 service_role。`ai_usage_summary(p_since, p_user_id)` 为 service_role 专用 SECURITY DEFINER RPC，按北京日期×功能×模型×用户分组。估算花费只对 `AI_PRICING_JSON` 中配置了价格（USD/1M token，可分 audioInput/audioOutput）的模型计算，思考 token 按输出计价，未配置的模型只显示 token。

### `user_ai_settings`

BYOK 接口设置的云端副本（每用户一行）：`user_id`（auth.users FK，cascade，PK）、`encrypted_config`、`updated_at`。`encrypted_config` 是 `v1:<iv>:<tag>:<ciphertext>`，AES-256-GCM，密钥由 `AUTH_SECRET` 按用户 HKDF 派生（`app/lib/server/iosSync.js`），Postgres 里没有明文 Key；轮换 `AUTH_SECRET` 会使旧密文无法解密（服务端当作没有设置，下次设备上传时覆盖）。RLS 开启且没有 policy，anon/authenticated 无任何权限，只走 service_role。删除账号时一并删除。

### `relay_keys` / `relay_requests`

东京中转发放的 Key 与其调用记录（迁移 `202611280001_relay_gateway`）。`relay_keys` 只存 `key_hash`（SHA-256）和展示用 `key_prefix`，明文只在管理后台创建时显示一次；限制字段 `status`、`token_quota`（空=不限）、`rate_limit_per_minute`、`expires_at`，用量 `used_tokens`/`request_count` 由中转通过 service-role RPC `relay_add_usage` 原子累加。`relay_requests` 每次调用一行：provider、kind（text/live/speech/transcribe/models）、模型、状态、token、时长、请求内容（去掉系统提示与媒体）、回复、语音字幕 `transcript`；永久保存，删 Key 时级联删除。两表 RLS 开启无 policy，只走 service_role。

### `scenario_categories`

生产旧库保留的历史分类表：`id`, unique `slug`, `name_zh/en/ja`, `icon`,
`sort_order`, timestamps。001–007 不会在 fresh 库创建它。当前应用从 `scenarios`
嵌入字段派生分类；旧库升级时迁移必须保留该表及现有数据，因为旧部署可能仍引用它。

### `podcasts`

| 字段 | 类型/语义 |
| --- | --- |
| `id` | UUID PK |
| `date_folder`, `category` | 业务唯一键；每日节目使用 `category='daily'` |
| `title`, `summary`, `script` | 标题、兼容摘要、TXT 完整文稿 |
| `content` | JSONB 结构化脚本，含 shownotes/chunks |
| `image_url` | `text[]` 新闻图片兼容字段 |
| `audio_url` | COS 公开 MP3 URL，生成中允许 NULL |
| `generation_id` | 每次生成租约 UUID，防止旧 worker 覆盖新 worker |
| `status` | `in_progress`, `script_generated`, `completed`, `failed` |
| `error_message` | 最近失败摘要 |
| `audio_bytes`, `audio_duration_seconds` | RSS/播放器元数据 |
| `created_at`, `updated_at` | `timestamptz`；旧北京无时区墙钟值在迁移时按 Asia/Shanghai 解读 |

RLS 只允许 anon/authenticated SELECT `status='completed'` 的行。
`claim_podcast_generation(date, force, generation_id)` 仅 `service_role` 可执行：failed 可重领，
completed 只有 force 可重领，进行中租约超过 30 分钟可重领。

## 数据库迁移规则

- 十一个规范迁移必须按文件名顺序执行（`202610050001_native_practice_sync` 必须在 iOS 云同步代码上线前执行；未执行时同步接口返回 502，iOS 数据保留在本机等待重试。`202611260001_user_ai_settings` 未执行时同步照常，只是不保存接口设置）。
- 每个 migration 自带 `BEGIN`/`COMMIT`。在 SQL Editor 必须整份执行，不得去掉事务
  边界或只运行局部；保护性异常必须回滚本文件此前的 DDL/DML。
- 2026-07-11 生产 catalog 的合成等价 fixture 是
  `scripts/fixtures/production-20260711-schema.sql`。修改 schema 时必须让这条升级路径继续通过。
- `scripts/preflight-production.sql` 只读。任何 `BLOCKER` 非零时不得迁移。
- `scripts/postflight-production.sql` 只读。迁移后所有非 `INFO` 项必须是 `PASS`，
  且数据行数必须与 preflight 对比。
- migration 可对“缺失列”做无歧义默认回填，但不能对已有的未知语言、重复行、
  非数组正文或场景 prompt 猜测修复。这类异常必须 `RAISE EXCEPTION` 并使当前文件整体回滚。
- FK 可用 `NOT VALID` 保留历史 orphan；清理与 `VALIDATE CONSTRAINT` 应是单独、经审查的数据任务。
- 生产目前没有 Supabase migration history。在建立 baseline 前，使用 SQL Editor 逐文件执行，
  不要和 `supabase db push` 混用。
- `scripts/test-migrations.sh` 只会启动唯一名称的 `lingdaily-pgsql-*` 容器，不发布宿主端口，
  不得修改它去复用、停止或删除宿主上其他 PostgreSQL 进程。

## 环境变量与安全边界

完整模板见 `.env.example`。关键分组：

- 站点/认证：`NEXT_PUBLIC_SITE_URL`, `AUTH_URL`, `AUTH_SECRET`, `ADMIN_EMAILS`,
  可选 Google/Linux.do OAuth。
- Gemini 服务端：`GEMINI_API_KEY`，可选 `GEMINI_BASE_URL`。`GOOGLE_API_KEY` 和
  `GOOGLE_GEMINI_BASE_URL` 仅是旧别名。
- Gemini 浏览器代理：`NEXT_PUBLIC_GEMINI_BASE_URL`。
- 原生Live中转：服务端`GEMINI_LIVE_WS_BASE_URL`，独立于网页配置，默认官方直连；仅受控JP/旧代理或官方origin，签发仍官方，代理不接收API Key。
- 原生Live音色：每个角色按名字固定一个预置音色（`app/lib/ios/live.js`），签发被拒时回退 `Aoede`；`GEMINI_LIVE_VOICE` 可强制所有角色同一音色。BYOK App 不经过这里，学习者选的音色见上文「对方的声音」。
- Supabase 公开配置：`NEXT_PUBLIC_SUPABASE_URL`, `NEXT_PUBLIC_SUPABASE_ANON_KEY`。
- Supabase 服务端密钥：`SUPABASE_SERVICE_ROLE_KEY`。
- 播客：`PODCAST_SECRET`, `PODCAST_TIMEZONE`, `PODCAST_PUBLIC_URL`, COS 配置；配音用的 `OPENAI_API_KEY`（仅服务端，可选 `OPENAI_BASE_URL`）。脚本仍走 Gemini。

不变规则：

- 不得创建 `NEXT_PUBLIC_GEMINI_API_KEY`或将任何私钥放入 `NEXT_PUBLIC_*`。
- `SUPABASE_SERVICE_ROLE_KEY`、`PODCAST_SECRET`、COS/OAuth secret 只能在服务端环境。
- 不得在日志、API 错误、commit、fixture 或文档中回显真实密钥。
- `NEXT_PUBLIC_*` 是镜像构建时值，变更后必须重建镜像，仅重启容器无效。
- 访问用户私有数据的 server API 即使用 service role，也必须先根据 NextAuth session
  限定 `user_id`。公开读取、管理员接口和播客 cron 则必须分别执行公开数据过滤、
  `ADMIN_EMAILS` 校验或 `PODCAST_SECRET` 校验；service role 不是跳过业务授权的理由。

## 兼容路径

这些分支是为了先部署代码、后迁移数据库，删除前必须确认生产已完成迁移：

- `/api/gemini-token` → `/api/realtime-token` 的弃用别名。
- 对话 API 在 `revision/source_type` 列或 `save_chat_history` RPC 缺失时有兼容路径。
- 播客生成接口的租约/归档和 RSS 可以使用本地 manifest/feed 兼容路径；公开
  `/api/podcasts`、列表页和详情页仍只读数据库，DB 不可用时返回 503，不会从本地
  manifest 回退展示。

## 测试与发布

iOS 当前实现边界、运行命令和已知验证限制见 `docs/ios/10-ai-integration.md` 与 `ios/README.md`，09 为旧原型记录。
修改纯 Swift 练习状态/归档后执行 `swift test --package-path ios`；修改原生页面或音频后执行模拟器构建与对应交互验证。不得把本机体验版 JSON 直接上传为 Web 历史，或把预设对话当成真实 AI 能力。
修改 Android 代码后执行 `cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug`；修改 `/api/android/*` 执行 `npx vitest run tests/android`。两端同步的会话 JSON 必须保持一致：改动 `PracticeSession` 等同步字段时，iOS、Android（`android/app/src/test/resources/ios-sync-changes.json` 由 iOS 编码器生成）和服务端要一起改（会话可选 `voice` 已在基准里）。
修改 iOS AI 接口执行 `npx vitest run tests/ios`；真实模型测试需显式设置 `LINGDAILY_AI_TEST_CONFIG`（BYOK 后指向本机一份 `AISettings` JSON，含自己的 Key，绝不提交），使用合成对话，不能在普通测试中自动消耗模型额度。Live 真联调另外必须显式 `LINGDAILY_LIVE_TEST=1`（共享 Swift 的 `LiveNetworkTests` 或 `scripts/ios-live-smoke.mjs`）；不得打印临时 token、带凭据的 WebSocket URL 或供应商正文。正式部署不能开启本机配对入口（`IOS_PRACTICE_DEV_ENABLED`）；生产只通过 Apple 登录签发的 iOS 会话访问。

常用命令：

```bash
npm run dev
npm test
npm run test:migrations
npm run build
npm run check
```

`npm run check` 是提交/发布前的完整门禁：零 warning ESLint → Vitest → 隔离迁移测试 →
生产构建。

修改不同模块时的最低验证：

- Live/音频：`tests/lib/GeminiLiveService.test.js` 和 `tests/talk/liveConnection.test.js`。
- 对话 identity/合并/keepalive：`tests/talk/conversation.test.js`、`tests/talk/persistence.test.js`、
  `tests/api/conversationPersistence.test.js`。
- Live 内部指令/开场：`tests/talk/liveInstructions.test.js`；文字发送：`tests/talk/textSubmission.test.js`。
- 首页：`tests/home.test.js`；注册落点与新手引导：`tests/lib/signupOnboarding.test.js`。
- 播客 prompt/shownotes/RSS：`tests/podcast/*.test.js`。
- 播客真实配音抽查（会花 OpenAI 额度，只在明确需要时跑）：`LINGDAILY_LIVE_TTS=1 LINGDAILY_SAMPLE_SCRIPT=<含 chunks 的脚本 JSON>
  LINGDAILY_SAMPLE_DIR=<输出目录> npx vitest run tests/podcast/tts-live.test.js`，需要 `OPENAI_API_KEY`；第二遍必须全部命中缓存。
- 任何 schema/RLS/RPC/SQL 变更：`npm run test:migrations`，并更新生产 fixture、
  preflight 和 postflight。

完整发版顺序（服务端 → iOS 上传/装机 → Android COS 更新）与凭据位置见 `docs/release.md`。

GitHub PR 和 main push 都会先跑同类质量门禁。main 通过后构建
`ghcr.io/jackyinpei/lingdaily:latest`，再 SSH 到服务器执行 compose pull/up。CI/CD
不会自动迁移 Supabase。

Docker Compose 只运行应用，不包 PostgreSQL。`./podcasts` 挂载到
`/app/public/podcasts`，更新镜像时不得删除该目录。

## 修改前的最后检查

1. 确定修改属于浏览器、server API、Supabase、Gemini Live 还是播客链路。
2. 检查是否有旧 schema/API/cron 兼容分支，不要只修新路径。
3. 评估是否会改变 `news_key`、游标、revision、场景 ID、播客 date/category 或音频 epoch。
4. 数据库变更先更新 fixture/测试，再考虑生产 SQL；不要在真实库上试错。
5. 运行与风险成比例的测试，提交前优先运行 `npm run check`。
6. 确认没有新密钥、用户数据、生成物或临时播客文件进入 Git。
