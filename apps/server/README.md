# 用户服务端

## 人物精选与多选筛选（2026-12-19）

五类素材的多选条件由服务端统一匹配、排序和分页。使用新版小程序前先更新用户服务。主动筛选传 `range=all` 或 `range=favorites`，仅选择人数时也能查到全部匹配项。见[多选查询](../../docs/02-需求文档/2026-12-18-兴趣频道与个性化推荐/02-推荐服务与数据库设计.md#多选查询)和[隔离验证](../../docs/testing/02-checks/2026-12-19-图库多选筛选.md)。本次筛选没有新增迁移。

启动新版 server 前，先在目标库核对并应用 [V2 增量迁移](../../ops/README.md)。五类素材依赖 [Lookmate 推荐程序](../recommend/README.md) 预先发布的目录。双方配置同一 `LOOKMATE_RECOMMEND_RELEASE`（默认 `lm1`）。关注修改后立即安排计算，选用后默认合并 600 秒内的变化，配置项为 `lookmate.recommend.use-delay-seconds`。推荐程序暂停时仍可读已有批次。尚未发布对应目录时，精选返回 503 CATALOG_NOT_READY，原图库仍可查询。

## 形象设计后台队列（2026-12-17）

形象设计按账号顺序执行，[队列服务](src/main/java/cc/riskswap/lookmate/service/StudioQueueService.java)在账号锁内处理取消与名额交接。取消不会撤回已发送的外部请求。等待和取消中状态沿用现有工作室库，无新增迁移。接口和状态见[后台任务契约](../../docs/02-需求文档/2026-12-17-小程序多轮形象设计/01-需求说明.md#后台任务契约)，验证范围见[本机验证](../../docs/testing/02-checks/2026-12-17-小程序多轮形象设计.md)。

## Compose 交付部署

生产使用本目录的 `docker-compose.yml`，固定 Java 21 JRE 镜像只读挂载版本 JAR 与外部配置，生成暂存独立持久化。实际部署模板与步骤见 [deploy/README.md](deploy/README.md)。本机开发继续使用下述 Maven/IDE 和 dev profile；生产不加载 `.env.dev`，也不自动执行数据库迁移。

Java 21 + Spring Boot 单 Maven 工程，根包 `cc.riskswap.lookmate`。已实现登录注册、Redis 会话、内存限流、统一错误响应和工作台只读查询；设计记录、收藏与收藏夹已实现，衣橱与私有文件接口也已实现，多人工作室正在分阶段实施。

注册在事务内创建默认人物「我」。`GET /api/workspace?personId=…` 载入指定的人物，省略参数时使用账号默认人物。`/api/people` 的可用档案上限由 `lookmate.people.max-active` 设置，默认 20。照片、尺寸、偏好、衣物和搭配使用[人物资源契约](../../docs/01-项目总览/05-接口契约.md#人物资源的读写)。工作室、文字评价和上身图共用[设计提交入口](../../docs/01-项目总览/05-接口契约.md#b-阶段联调约定)。组图、继续创作、收藏和保存搭配见[分镜协议](../../docs/01-项目总览/05-接口契约.md#e-阶段联调约定)。[多人同框](../../docs/01-项目总览/05-接口契约.md#c-阶段联调约定)默认最多 4 人，使用 `lookmate.generation.max-participants` 调低，图片容量可进一步限制实际人数。多人首次预览局部参考图会调用视觉规划模型分析角色，正式提交复验角色和场景设置。提交时校验预览、输入版本及账号名额，冻结输入、参与人和文件引用。规划与生图使用 `StudioExecutor`，生成结果经暂存、保存后由组详情返回。`lookmate.generation.preview-secret` 至少 32 个字符，请使用独立的强随机密钥。生成画幅为 3:4，未指定尺寸时请求 768×1024。设置其他比例会阻止图片预览。文字评价不校验画幅。本阶段使用本机模拟供应商，见[实施记录](../../docs/02-需求文档/2026-12-15-多人资料管理与场景动作设计/07-分阶段实施与验证.md)。

[平台图库与模板套用](../../docs/01-项目总览/05-接口契约.md#d-阶段联调约定)使用 `catalog_favorite` 保存五类收藏。写真模板由 `lookmate.studio-catalog.current-version` 选择版本，默认 v1。多人模板的 `hair` 和 `clothing` 按 `roles` 的顺序填写，每个位置使用独立标签和说明，如 `左侧：长卷发；右侧：短发`。展开时仅取对应位置的说明。

[动作库](src/main/resources/studio-catalog/v3/catalog.json)由 `lookmate.studio-catalog.pose-version` 选择，默认 v3。在仓库根目录运行 `node tools/register-pose-photo.mjs <动作键> <AI|PHOTO> <本地图片路径>` 为未发布的文字动作登记 3:4 竖版示范图。先检查人物位置与来源。登记不自动上传或验收。只同步动作图时按下文筛选 `POSE` 和 `v3`。

[场景库](src/main/resources/studio-catalog/v2/catalog.json)由 `lookmate.studio-catalog.scene-version` 独立选择版本，默认 v2。规划和生图读取本地场景照片作为环境参考。小程序通过服务端取得七牛私有图片的签名地址。启动服务不会自动上传图片。照片来源见[首批样片](../../docs/02-需求文档/2026-12-17-场景库扩充与写实摄影/03-样片来源.md)和[补充照片](../../docs/02-需求文档/2026-12-17-场景库扩充与写实摄影/04-补充照片来源.json)。

在仓库根目录运行 `node tools/register-scene-photo.mjs <场景键> <本地照片路径>` 可为未发布的 v2 空图条目登记 JPEG、PNG 或 WebP 照片。先人工核对来源、画面及取景描述。工具按文件特征识别格式，不校验实际地标，也不负责上传或批准。已发布目录保持不可变，后续变更另建版本并保留历史文件。

用 `node tools/sync-catalog-assets.mjs --dry-run` 离线核对。正式验收后，在相应版本目录的 `approved.json` 用 `种类/键` 对应图片的 SHA-256。`node tools/sync-catalog-assets.mjs --check-release` 默认检查 v2 场景、v3 动作和 v1 模板，数量不足时退出码为 1。可用 `--scene-version` 和 `--pose-version` 单独选择版本。仅传 `--studio-version v1` 时盘点原 v1 全部类型。

以下为早期单人功能记录。接口与图片依赖边界见 [工作台需求](../../docs/02-需求文档/2026-10-20-工作台/01-需求说明.md)，开发证据见 [验证记录](../../docs/testing/02-checks/2026-10-20-工作台.md)。

## 本地启动

使用 Java 21，将 JAVA_HOME 指向对应安装目录。在 `apps/server/` 运行：

```sh
./mvnw verify
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

本版本使用 MySQL 和 Redis。已移除旧版 Flyway 历史检查及旧表探测，应用启动不迁移。开发、生产库已清空，本阶段只在隔离环境按[初始化说明](../../ops/README.md)准备数据库和独立 Redis。启动前将 `LOOKMATE_DEV_CONFIG` 指向该隔离配置，避免使用默认远程库。

2026-10-21 曾在隔离验证后按用户授权将共享开发库迁移至 V2，并重启开发后端。

`dev` profile 默认加载 `../../.env.dev`；从 `apps/server/` 启动时，读取项目根目录的 `.env.dev`。文件为 Java properties 格式，不可通过 shell source；也可用 `LOOKMATE_DEV_CONFIG` 指定其他配置文件的绝对路径。首次配置可参考 [接入配置示例](integrations.example.properties) 和 `application.yml`，填写数据库、Redis 及所需供应商连接信息，将私有配置权限设为 600。识别、生成和后台调度默认运行，供应商配置完整后即可处理任务。VS Code 后端与数据迁移均指向 `.env.dev`；Maven 和 JAR 从 `apps/server/` 启动，其他启动目录须用 `LOOKMATE_DEV_CONFIG` 指定绝对路径。该私有文件已被 Git 忽略。

默认监听 `127.0.0.1:8080`。打包后运行：

```sh
java -jar target/lookmate-server.jar --spring.profiles.active=dev
```

运行中的 JAR 不应被构建覆盖；重新构建前停进程，或将产物复制到独立运行目录。

## 认证与配置

接口和失败行为见 [登录注册需求](../../docs/02-需求文档/2026-10-20-登录注册/01-需求说明.md)。注册默认开放，Cookie 为 Secure、HttpOnly、SameSite=Lax；dev 关闭 Secure 以支持本地 HTTP。未启用默认账号、表单登录或 HTTP Basic，所有写接口保留 CSRF。

| 配置 | 默认值 |
| --- | --- |
| spring.session.timeout | 2h |
| spring.session.data.redis.namespace | lookmate:server:sessions |
| lookmate.auth.absolute-timeout | 7d |
| lookmate.auth.remember-me-timeout | 30d（须为 1～2147483647 的整数秒） |
| lookmate.auth.login-requests / login-window | 30 / 1m |
| lookmate.auth.registration-requests / registration-window | 10 / 1h |
| lookmate.auth.failed-attempts / failure-window / lock-duration | 5 / 15m / 15m |
| lookmate.auth.max-rate-entries | 10000 |

限流只放有界内存，重启清空；达到容量后拒绝新计数项，保留仍有效的限制。开发默认使用连接地址，不信任客户端转发头。生产模板启用 Tomcat 原生代理头处理，由宿主机 Nginx 覆盖转发头、web 代理保留真实客户端地址；实际代理链验证按部署说明执行。

记住登录使用当前 Redis 会话与持久 Cookie，普通登录仍为会话 Cookie。remember-me-timeout 同时决定记住会话绝对期限和首次 TTL；之后 TTL 与 Cookie 写出期限按剩余时间计算，不随访问延长。Cookie 名称、域、路径及安全属性沿用 server.servlet.session.cookie；max-age 不作为全局期限使用。登录失败不创建记住身份，成功登录重建会话，退出与密码变更沿用原失效规则。配置变化重启生效，页面从 /api/auth/config 获取实际期限。

密码使用 Spring Security PBKDF2（v5.8 默认参数，带算法标识），支持完整的 64 码点密码。只把账号 ID 与登录时间放入会话认证信息，不保存密码哈希。账号有效性与绝对期限由服务端每次校验。MyBatis-Plus/MySQL/Spring Session Redis 已接入，Spring AI 仍只引入 BOM；衣物视觉识别使用独立 HTTP 适配，详见下文。

公开 `/actuator/health/liveness` 用于存活检查；`/actuator/health` 现在包含 MySQL、Redis 健康状态，依赖故障可能返回 503，不等于进程死亡。响应不暴露组件详情。

## Java 格式检查

生产代码和测试代码统一使用 Spotless 3.0.0 + google-java-format 1.28.0 的 AOSP 风格（四空格缩进），配置在 `pom.xml`。声明注解独占一行，非空方法体展开，成员方法之间留空行。Spotless 在 google-java-format 后补充声明注解换行规则，避免字段注解被重新合并；字段逐项声明仍需在 diff 审阅时核对。交付前还需审阅 diff，确认逻辑分段便于阅读。

在 `apps/server/`、Java 21 环境执行：

```sh
./mvnw spotless:check
./mvnw spotless:apply '-DspotlessFiles=.*/src/main/java/cc/riskswap/lookmate/controller/ProfileController\.java'
./mvnw verify
```

第二条是单文件修复示例，`spotlessFiles` 按绝对路径匹配正则表达式，保留 `.*/` 前缀并替换实际文件路径；全模块统一格式时才使用不带 `spotlessFiles` 的 `spotless:apply`。检查绑定 Maven `validate` 阶段，因此 `test`、`package`、`verify` 和根目录打包脚本都会先检查格式，失败即停止且不改写源码。检查范围只包含 Java 源码，不含生成目录 `target/`。

本次接入与回归证据见 [Java 格式检查记录](../../docs/testing/02-checks/2026-10-21-Java格式检查.md)。

## 验证

`./mvnw verify` 运行不依赖外部服务的测试，跳过未启用的集成检查。准备已迁移的隔离测试库和独立 Redis 命名空间，在权限受限的 properties 文件中配置连接，运行完整检查：

```sh
SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=1 JAVA_TOOL_OPTIONS=-Dspring.test.context.cache.maxSize=5 \
  LOOKMATE_INTEGRATION=true SPRING_CONFIG_IMPORT=file:/绝对路径/测试配置.properties ./mvnw clean verify
```

以上两个连接池和上下文参数仅用于限制测试进程保留的数据库连接。测试不自动执行迁移。当前证据见 [开发验证](../../docs/testing/02-checks/2026-10-20-登录注册.md)。中间件版本统一为开发环境的 MySQL 8.0.45／Redis 7.4.11；生产 Compose 与 HTTPS 代理仍待部署阶段验证。

设计记录接口与事务规则见 [设计记录需求](../../docs/02-需求文档/2026-10-20-设计记录/01-需求说明.md)，验证覆盖真实数据库并发和回滚。

## 我的衣橱与私有文件

已实现衣橱分类、单品 CRUD、多图排序、逐图人工特征及版本冲突、识别任务和重试。接口见 [衣橱契约](../../docs/02-需求文档/2026-10-20-我的衣橱/01-需求说明.md)，验证见 [开发记录](../../docs/testing/02-checks/2026-10-20-我的衣橱.md)。隔离测试使用 `ops/db/studio` 中的单份空库基线。

已有开发配置缺项时，可从 [接入配置示例](integrations.example.properties) 按缺失项补充到 `.env.dev` 或 `LOOKMATE_DEV_CONFIG` 指定的 properties 文件，保留原有值；示例文件本身不会自动加载，不提交密钥。七牛需配置私有 bucket、上传 URL 和私有下载域名及密钥；识别需配置密钥、核实所选模型的视觉能力。默认供应商为硅基流动、模型为 `deepseek-ai/DeepSeek-V4.1-Flash`。未配置时上传返回明确的 503，保存已有可用图片的单品仍成功，识别记录为 FAILED，可人工补齐。

文件核验和衣物识别使用独立有界执行器，任务状态写 MySQL；Redis 仍只保存会话。后台调度随应用启动；隔离测试通过 MockitoBean 替换调度器；`lookmate.assets.maintenance` 是本进程操作开关，不代表完整的持久化维护协议。示例容量、超时和并发值是开发初始值，尚未经过真实供应商验证。当前支持单个 server 进程。

真实七牛与模型服务尚未完成联调；隔离测试使用存储与模型替身，不能替代供应商验收。规划与识别现已接入共享额度与公平调度，见下方设计生成说明。

尺寸历史、照片和偏好以人物为单位读写。新账号自动创建默认人物，照片使用前单独授权。

当前数据结构见[数据库设计](../../docs/01-项目总览/04-数据库设计.md#多人工作室目标库)。

## 设计生成

工作室使用 [ops 空库基线](../../ops/README.md)。服务端不执行迁移，也不检查旧迁移版本。当前只允许在本机隔离库验证。`lookmate.generation.max-shots` 默认 6，服务端按上限返回 1、2、4、6 中可用的选项。`pending-shot-limit` 默认 100，提交、补图和恢复分别检查待生成图片总数。

生成默认运行。接入真实供应商前，核实规划图片协议与生图多图编辑协议，设置模型、端点、密钥、生成参数，实测图片张数、总字节及文字预算。参数模板见 `integrations.example.properties`；未配置时接口返回 `GENERATION_UNAVAILABLE`。预览签名密钥至少 32 字符，使用项目外受控配置。

任务保留非敏感模型配置快照。旧模型凭据可通过 `plan-credentials` / `image-credentials` 的 Map 提供，键为原始 `endpoint|model`；YAML 使用方括号包裹完整键以保留标点。当前端点和模型同时一致时才使用当前密钥，避免同名模型跨端点误配。

`staging-directory` 必须挂载持久目录，独立于发布版本；返回图片先可靠落盘，再恢复上传和入库。保存失败只恢复保存，不重新生图。没有可靠暂存且无法确认的外部调用进入 `UNKNOWN`，停止自动重发；当前配置渠道未提供结果查询协议，因此不能自动找回该类远端结果。规划确认失败可选 `FULL`。`FAILED_SHOTS` 只复制选中的失败分镜和已验证的单张计划。迟到的有效规划进入 `AWAITING_RESUME`，待用户确认后重取名额。`UNKNOWN` 不允许重试。保存连续失败达到 `lookmate.generation.save-retry-limit`（默认 10）后，分镜保留 `SAVING` 和 `SAVE_REVIEW_REQUIRED`。先核对存储权限、可用容量、暂存清单与原对象摘要，再由维护人员针对该分镜清除 `outcome` 和 `next_check_at`，沿用原键恢复保存。

本地暂存清理默认每 60 秒查看最多 64 个目录条目。文件超过 24 小时、对应任务已成功、失败或删除时，清理器才会回收生成留下的成品或临时文件。在途任务、等待保存的任务和 `UNKNOWN` 均保留。上述调度间隔、每批条目数和宽限期可分别通过 `lookmate.generation.staging-cleanup-ms`、`staging-cleanup-batch-size` 和 `staging-cleanup-grace-seconds` 设置，三项使用同一配置前缀。

开发初值包括活动生成并发 2、保存独立并发 1、候选目标 24、近期窗口 10、衣橱扫描容量 500；均需按真实规模验证。规划与衣物识别共享供应商限额，规划优先并保留识别执行机会。真实供应商与七牛链路尚待联调；可控供应商测试不等同于真实质量验证。

## 模型供应商配置（2026-10-30）

识别配置前缀为 `lookmate.recognition`，设置 `provider`、`protocol`、`endpoint`、`model`、`api-key`。规划与生图配置前缀为 `lookmate.generation`，分别设置 `plan-provider/protocol/endpoint/model/api-key` 和 `image-provider/protocol/endpoint/model/api-key`。`provider` 用于调用记录，`protocol` 决定请求格式。代码默认的识别和规划使用硅基流动 `deepseek-ai/DeepSeek-V4.1-Flash`，生图使用 OpenAI `gpt-image-2`，需要另行配置凭据。修改外部配置后重启服务。

2026-11-19 本地开发通过 `.env.dev` 切换到 `https://yundu.lol/v1`。衣物识别与设计规划使用 `gpt-6.2-sol`，端点为 `/v1/chat/completions`。生图使用 `gpt-image-2`，端点为 `/v1/images/edits`。Spring `dev` 配置绑定和 21 项专项测试通过，本地后端重启后健康检查为 `UP`。渠道的 `/v1/models` 列出了两个模型。实际推理和多图编辑待验证。

支持的协议：识别、规划使用 `openai-chat`；生图使用 `siliconflow-images`（JSON，响应 `images`）或 `openai-edits`（multipart，响应 `data`）。切换生图协议时同步替换 `image-parameters`，不要沿用另一个协议的参数。未知协议、空密钥或无效端点拒绝调用。端点须为 HTTPS；仅本机可控测试允许 HTTP 回环地址。

生图使用 GPT Image 2，不使用或自动回退到 Kolors。多图请求必须保留本人及选中衣物图，不能为满足单图协议删图；配置错误或供应商失败明确报错。应用侧图片预算不代表渠道实际容量，多图、尺寸、价格与效果需单独联调。

工作室使用 `schemaVersion=4` 的输入快照和 `schemaVersion=3` 的规划结果。多张共用逐人造型，分镜按位置独立保留生图指令。

生成任务快照保存协议、供应商、模型、端点和预算，不保存密钥。已接受任务继续使用自身配置，凭据按保存的 endpoint|model 查找，不会向不同端点复用密钥；更换配置不自动修改已接受任务。识别沿用单配置策略：配置快照不匹配的排队任务明确失败，用户可在新配置下重试。

协议适配的隔离测试见 [模型供应商配置](../../docs/02-需求文档/2026-10-22-模型供应商配置/01-需求说明.md)。

### 衣物识别日志

服务端以 INFO 输出识别任务开始、模型调用、HTTP 响应及处理完成日志，记录 recognitionId、dressId、callId、模型、图片数量和耗时；失败以 WARN 输出状态、错误码或异常类型，执行层异常使用 ERROR。旧任务或图片版本已变化时记录跳过调用或跳过当前图片写入，不输出空轮询日志。日志不记录密钥、图片地址、输入快照或模型原始输出；异常只记录类型，避免异常消息泄露签名地址。重启后端加载新代码后，在启动终端搜索“衣物识别”即可查看。

生成默认限制：规划最多 10 张图片、生图最多 10 张图片、输入图片总计 20 MiB、规划文本 20000 个 Unicode 码点。这些是应用侧开发初值，不代表供应商已验证容量，接入后按实测调整。

## 形象设计日志（2026-10-27）

`GenerationLog` 以 `groupId` 关联调度和网关调用，日志不含请求正文。

按设计组和分镜查看状态、执行令牌与 `model_call`。同一组的规划和每次分镜生图分别记录调用，识别按 `recognition_id` 关联。

网关记录模型、协议、图片数、请求及响应字节数、HTTP 状态与耗时。`http_response` 表示已收到 HTTP 响应，仍需后续解析和校验通过；失败记录稳定错误码、异常类型及结果是否不确定，传输异常另记录根异常类型。日志不包含密钥、完整请求或响应、提示词、私人图片 URL、图片内容及异常原文。

查询单组网关日志时，可用 `rg 'generation groupId=123 ' <日志文件>`。以组和分镜状态核实保存结果。

本机可控 HTTP 供应商的模拟结果见[实施与验证](../../docs/02-需求文档/2026-12-15-多人资料管理与场景动作设计/07-分阶段实施与验证.md)。

## 微信小程序认证（2026-10-30）

微信登录、账号绑定、小程序会话、扫码和独立头像均使用当前空库基线。真实微信链路待 F2 核验。

服务端配置 `LOOKMATE_WECHAT_APP_ID`、`LOOKMATE_WECHAT_APP_SECRET`，环境版本默认 `develop`、扫码页面默认 `pages/scan/index`；配置缺失返回 `WECHAT_UNAVAILABLE`，没有假登录回退。生产/体验版本按实际微信权限配置。密钥不得放入小程序或 Web；短期凭据不得写入日志。

本地 `dev` profile 为微信 `develop` 版生成扫码登录码时跳过微信的页面路径校验，仍使用 `pages/scan/index`。其他 profile 默认开启校验，`trial` 和 `release` 不允许关闭。如需在本地恢复路径校验，可在 `.env.dev` 设置 `lookmate.wechat.check-path=true`，然后重启后端。

小程序使用 `X-Miniapp-Token`；已有 Web 保留 Cookie 与 CSRF。原生小程序的 PATCH 通过 POST + `X-HTTP-Method-Override: PATCH` 适配，只在小程序凭证验证通过后生效。接口、扫码状态及数据影响见[实施契约](../../docs/02-需求文档/2026-10-30-微信小程序/04-接口与数据设计.md)。本次不调整现有 Web/Vite、云端 Nginx 或 frp。

## 平台图库七牛同步

五类图库的显示图片使用现有七牛私有空间。发型与穿搭的原始资源继续供模型输入及历史快照核验。v2 场景使用取景描述和实景照片，v3 动作使用姿态说明和已登记的示范图。v1 场景、动作和模板的示例图仅用于浏览。下列命令在项目根目录用 Node.js 24 执行，其中第二条会同步**所有图库和保留版本**。脚本默认读取根目录 properties 格式的 `.env.dev`，也支持 `--config /绝对路径/config.properties`。

```sh
node tools/sync-catalog-assets.mjs --dry-run
node tools/sync-catalog-assets.mjs
node --test tools/sync-catalog-assets.test.mjs
```

上传地址使用空间真实区域的七牛上传端点。需要在本次同步单独指定地址时，使用 `--upload-url`，例如华东z0空间可使用 `--upload-url https://upload.qiniup.com`。脚本优先使用显式参数，日常运行读取 `lookmate.assets.upload-url`。

对象键为 `platform-catalog/{hairstyles|outfit-inspirations|studio-catalog}/{version}/{sha256}/{filename}`。只同步 v2 场景时，从 `catalogueAssets()` 返回值中筛选 `active && studio?.kind === 'SCENE' && studio.version === 'v2'`，逐项调用 `syncAsset`。脚本先核对七牛对象大小和 ETag，已存在且相同的对象直接跳过，缺失对象使用 insertOnly 上传，已有内容不一致时报告失败。上传后可再次查询对象确认大小和 ETag。素材验收另行登记。

客户端通过对应图库的 `assets/{version}/{filename}/access` 登录接口申请地址。`THUMBNAIL` 最大480×640、WebP质量80，`DISPLAY` 最大1280×1280、WebP质量85，处理参数参与私有URL签名。小程序downloadFile合法域名需包含实际七牛下载域名。
