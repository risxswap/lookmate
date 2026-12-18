# 交付包数据库初始化

**2026-12-16 开发库已初始化，生产初始化待正式切换。** 首次使用时只针对已创建的空库。请勿用旧版交付包初始化，也不要在保留旧版表或 Flyway 历史的库上执行本基线。

`server` 和 `all` 交付包携带配套的 `ops` 目录。Compose 使用 `redgate/flyway:12.4.0`，只读挂载 `db/studio/` 和 `drivers/mysql-connector-j-9.7.0.jar`。仅交付 SQL 或替换旧目录中的同版本文件会导致配置或校验不一致。服务器不需要 Java、Maven 和源码。

2026-12-18 新版 server 依赖 V2。空库依次执行 V1、V2，已有相同工作室 V1 的库经校验后只执行 V2。推荐目录由独立推荐程序发布，迁移不包含素材导入。本次尚未在共享库执行。

## 使用方法

1. 准备外部 Docker 网络和已就绪的 MySQL。默认网络为 `lookmate`，默认实例为 `lookmate-mysql:3306`。隔离验证时指定独立的网络和目标空库。
2. 在交付包的 `ops` 目录，从 `deploy/.env.example` 创建权限为 600 的 `.env`。已有配置应保留。填写 `FLYWAY_URL`、`FLYWAY_USER`、`FLYWAY_PASSWORD`，使用已有的非 root 迁移账号。也可用 `LOOKMATE_OPS_ENV` 指定配置文件绝对路径。
3. 检查配置、目标库和待执行版本。

```sh
docker compose --env-file "${LOOKMATE_OPS_ENV:-.env}" config --quiet
docker compose --env-file "${LOOKMATE_OPS_ENV:-.env}" pull flyway
bash migrate-compose.sh info
```

4. 确认目标正确且待执行版本符合预期后，显式执行并校验。

```sh
bash migrate-compose.sh migrate
bash migrate-compose.sh validate
```

入口只接受 `info`、`migrate` 和 `validate`，默认执行 `info`。禁用 clean、自动 baseline 和自动建库。服务端不再检查旧版 Flyway 历史，初始化或校验失败时应停止启动，检查实际表结构和迁移记录。多条 MySQL 建表语句无法整体回滚。
