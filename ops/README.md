# 空库初始化

[新基线](db/studio/V1__studio_schema.sql)面向 MySQL 8.0.45。它为当前服务端建立 28 张业务表并写入 7 个衣橱分类。人物、设计组、分镜、同套穿搭系列和两级作品收藏使用新结构，搭配独立保留来源成图。旧任务与结果表、账号级照片库、日历及安排快照已移除。Flyway 独立维护历史表。

**2026-12-16** 只读核对确认开发库已有当前基线，不要重复初始化。生产仍按维护记录处理。多人档案、设计组和分镜等[目标表结构](../docs/01-项目总览/04-数据库设计.md#多人工作室目标库)已在隔离环境初始化。应用切换与正式初始化见[分阶段实施计划](../docs/02-需求文档/2026-12-15-多人资料管理与场景动作设计/05-实施计划.md)。

开发入口和交付入口都只读取 `db/studio/`。旧升级链已移除，脚本不处理旧数据，不清空或创建数据库。服务端启动不执行迁移，也不再校验旧迁移版本。请先核对数据库和版本，再显式执行初始化及校验。

## 隔离验证

在项目根目录运行。将 `LOOKMATE_DEV_CONFIG` 指向隔离库的 Java properties 文件，配置 `spring.datasource.url`、`spring.datasource.username` 和 `spring.datasource.password`。未指定路径时，脚本使用项目根目录的 `.env.dev`，可能连接远程开发库。

```sh
export LOOKMATE_DEV_CONFIG=/绝对路径/隔离库.properties
bash ops/migrate.sh info
# 核对目标为空库且只列出新基线后执行
bash ops/migrate.sh migrate
bash ops/migrate.sh validate
```

脚本使用 Java 21、Maven Wrapper、Flyway 12.4.0 和 MySQL Connector/J 9.7.0。凭据通过子进程环境传入。仅允许 `info`、`migrate` 和 `validate`。重复执行时，Flyway 应报告已是最新版本，固定分类不会重复写入。

MySQL 的多条建表语句不能整体回滚。初始化中断时先检查实际表结构与 Flyway 历史，勿自动清空、修复或重试。交付包使用[独立 Compose 入口](deploy/README.md)。
