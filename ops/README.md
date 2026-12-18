# 空库初始化与增量迁移

## 本次增量 V2（2026-12-18）

[五类素材推荐](db/studio/V2__material_recommendation.sql)扩展 `person_preference` 并新增三表。新版 server 在人物资料与归档等路径也需要这些字段。当前仅在隔离库验证，开发库和生产库均未执行本次迁移。

先用 info 检查目标与历史。空库依次执行 V1、V2，已有当前 V1 且校验一致的库只执行 V2。发现旧迁移链、失败记录或校验不一致应先核实，勿清库、重放基线或手工改历史。迁移后用 validate 核验，再按[推荐服务说明](../apps/recommend/README.md)发布目录，并让 server 和单实例推荐进程使用相同发布键。需要回退排序时切回匹配的发布键与素材清单，保留已写入的表和字段。

## 基线

[新基线](db/studio/V1__studio_schema.sql)面向 MySQL 8.0.45。V1 建立 28 张业务表并写入 7 个衣橱分类。人物、设计组、分镜、同套穿搭系列和两级作品收藏使用新结构，搭配独立保留来源成图。旧任务与结果表、账号级照片库、日历及安排快照已移除。Flyway 独立维护历史表。

**2026-12-16** 只读核对确认开发库已有当前基线，不要重复初始化。生产仍按维护记录处理。多人档案、设计组和分镜等[目标表结构](../docs/01-项目总览/04-数据库设计.md#多人工作室目标库)已在隔离环境初始化。应用切换与正式初始化见[分阶段实施计划](../docs/02-需求文档/2026-12-15-多人资料管理与场景动作设计/05-实施计划.md)。

开发入口和交付入口都只读取 `db/studio/`。旧升级链已移除，脚本不处理旧数据，不清空或创建数据库。服务端启动不执行迁移，也不再校验旧迁移版本。请先核对数据库和版本，再显式执行初始化及校验。

## 隔离验证

在项目根目录运行。将 `LOOKMATE_DEV_CONFIG` 指向隔离库的 Java properties 文件，配置 `spring.datasource.url`、`spring.datasource.username` 和 `spring.datasource.password`。未指定路径时，脚本使用项目根目录的 `.env.dev`，可能连接远程开发库。

```sh
export LOOKMATE_DEV_CONFIG=/绝对路径/隔离库.properties
bash ops/migrate.sh info
# 核对目标与待执行版本后执行
bash ops/migrate.sh migrate
bash ops/migrate.sh validate
```

脚本使用 Java 21、Maven Wrapper、Flyway 12.4.0 和 MySQL Connector/J 9.7.0。凭据通过子进程环境传入。仅允许 `info`、`migrate` 和 `validate`。重复执行时，Flyway 应报告已是最新版本，固定分类不会重复写入。

MySQL 的多条建表语句不能整体回滚。初始化中断时先检查实际表结构与 Flyway 历史，勿自动清空、修复或重试。交付包使用[独立 Compose 入口](deploy/README.md)。
