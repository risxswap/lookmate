# Lookmate

面向微信小程序的个人形象与多人设计工作室。Web 暂停迭代。

**2026-12-18 五类素材精选**　新版 server 需要 [V2 增量迁移](ops/README.md)。启用精选时由[独立推荐程序](apps/recommend/README.md)发布目录并定时重算。当前仅完成[本机隔离验证](docs/testing/02-checks/2026-12-18-五类素材个性化精选.md)，共享库尚未应用 V2。

**2026-12-17 真机测试**　在 VS Code 选择「微信小程序真机测试」打开独立预览工程。常规工程的手机预览仍连接生产。见[使用说明](apps/miniapp/README.md#真机测试)。

**2026-12-16 开发调试**　开发库已初始化。开发者工具通过开发域名和 frp 访问本机服务。生产仍按维护记录处理。做隔离测试时按[空库初始化](ops/README.md)准备独立 MySQL 和 Redis。见[登录排查](docs/03-BUG修复/2026-12-16-开发者工具登录请求生产接口返回503/01-问题说明.md)。

## 本地开发

后端需要已迁移的 MySQL 数据库与 Redis，配置与迁移步骤见服务端和 ops 说明。准备 Java 21 和 Node.js 24（版本见 `apps/web/.nvmrc`）。后端使用项目内 Maven Wrapper，前端使用 npm 锁文件。

```sh
cd apps/server
./mvnw verify
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

在另一个终端从项目根目录启动前端：

```sh
cd apps/web
npm ci
npm run dev
```

前端地址为 http://127.0.0.1:5173 ，后端健康检查为 http://127.0.0.1:8080/actuator/health 。如本机默认 Java 不是 21，先设置 JAVA_HOME。

## 打包交付

从项目根目录执行以下命令，构建并生成交付目录。

```sh
./package.sh all --version 2026.11.12
./package.sh server --version 2026.11.12 --output /自定义/输出目录
./package.sh web --version 2026.11.12
./package.sh infra --version 2026.11.12
```

根入口转发到 `tools/package.sh`，原 `./tools/package.sh all` 仍可使用，未指定版本时使用 UTC 时间。默认在 `output/` 下平铺 `server/`、`web/`、`mysql/`、`redis/`、`frp/` 和 `ops/`，按目标生成对应组件，根目录附 `README.md`、`BUILD-INFO.properties` 和 `SHA256SUMS`。参数与工具链检查通过后，脚本在构建前自动清理输出中的六个组件目录、根交付文件及旧格式打包产物，再生成本次目标，其他素材和验证文件保留。`--output` 指定的目录采用相同行为。后端执行 Maven clean verify，清除旧 target 产物后构建，Web 执行 npm ci 与生产构建。构建机需要 Java 21、Node.js >=24.22.0 <25 和 npm。macOS 默认 Java 不匹配时会选择已安装的 Java 21，Node 需先切换到项目要求的版本。

`all` 包含两端产物、MySQL/Redis 生产配置、frp 调试配置及配套 SQL/迁移驱动，`server` 携带后端与 ops，`web` 交付前端，`infra` 归集 MySQL、Redis 和 frp 配置且不依赖 Java/Node。各组件独立 Compose，使用已有镜像挂载程序产物运行，web 仅映射宿主机回环端口并接入已有 HTTPS Nginx。部署机器无需业务源码或构建工具。

腾讯云首次部署、版本更新和回退按 [生产部署与更新](docs/01-项目总览/06-生产部署与更新.md)执行。

脚本按白名单归集产物与模板，交付 README 提供校验、稳定安装目录、首次部署及更新步骤。源模板见 [交付说明](tools/package/README.md)。

## VS Code 启动与调试

用 VS Code 打开项目根目录，安装 Extension Pack for Java，并为项目配置 Java 21。终端需能使用 Java 21 和 Node.js 24；首次启动前在 `apps/web` 执行 `npm ci`，按服务端说明准备项目根目录的 `.env.dev` 和已迁移的数据库。

在“运行和调试”中选择 [launch.json](.vscode/launch.json) 的配置：

- `启动后端`：使用 dev 配置启动 Java 服务，支持断点调试。
- `启动前端`：运行 Vite，访问 http://127.0.0.1:5173 。
- `数据迁移`：读取共享开发配置中的数据库连接，执行 Flyway 待应用脚本。

后端与数据迁移共用 `.env.dev`，也都支持 `LOOKMATE_DEV_CONFIG` 指定其他绝对路径，无需另建迁移配置。迁移账号需具备执行 SQL 的权限，详见 [迁移说明](ops/README.md)。

- [服务端说明](apps/server/README.md)：启动、安全默认行为和接入边界。
- [Web 说明](apps/web/README.md)：环境、开发代理和构建。
- [框架搭建记录](docs/02-需求文档/2026-10-20-项目框架搭建/01-需求说明.md)：本轮范围与验证证据。
- [文档导航](docs/README.md)：总览、需求与技术决策入口。
- [功能总览](docs/01-项目总览/01-功能总览.md)：实际实现与验证状态。
- [首版需求](docs/02-需求文档/2026-10-20-首版个人形象设计/01-需求说明.md)：业务范围与验收条件。
- [项目协作约定](AGENTS.md)：开发流程与已确认边界。

我的衣橱已实现前后端业务与文件／识别适配；真实七牛和 DeepSeek 尚待配置联调。范围与证据见 [衣橱需求](docs/02-需求文档/2026-10-20-我的衣橱/01-需求说明.md) 和 [开发验证](docs/testing/02-checks/2026-10-20-我的衣橱.md)。

个人资料已实现显示名称、27 项尺寸历史、照片库与默认照片管理，并完成开发验证；真实七牛链路仍待配置联调。见 [个人资料需求](docs/02-需求文档/2026-10-21-个人资料/01-需求说明.md) 和 [验证记录](docs/testing/02-checks/2026-10-21-个人资料.md)。


个人属性扩展已实现：性别、生日、兴趣偏好和人体图上尺寸填写。启用该版本需先执行 `bash ops/migrate.sh migrate` 应用V2，再启动配套后端与前端；本轮已在隔离环境验证，未迁移共享开发库。详见 [开发验证](docs/testing/02-checks/2026-10-21-个人属性与尺寸交互.md)。
