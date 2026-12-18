# Lookmate 推荐服务

独立的 Java 21 后台程序，与用户服务共用 MySQL。推荐服务发布目录、计算每个人物的精选顺序、清理过期记录，不监听 HTTP 端口。用户服务直接读表。推荐服务停机时，上一批结果仍可使用。

## 首次运行

在 `apps/recommend` 执行。使用仓库内的 Maven Wrapper 和 Java 21。连接目标须已通过 [ops](../../ops/README.md) 执行 V1、[V2 增量迁移](../../ops/db/studio/V2__material_recommendation.sql)。程序启动不会建表或改表。

由运行环境提供 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME` 和 `SPRING_DATASOURCE_PASSWORD`。配置 MySQL JDBC 连接，按 UTC 处理时间。推荐服务与用户服务需指定相同数据库和相同的 `LOOKMATE_RECOMMEND_RELEASE`，默认发布键为 `lm1`。

```sh
../server/mvnw -o verify
export LOOKMATE_RECOMMEND_RELEASE=lm1
java -jar target/recommend-0.1.0-SNAPSHOT.jar --lookmate.recommend.mode=publish
java -jar target/recommend-0.1.0-SNAPSHOT.jar --lookmate.recommend.mode=once
java -jar target/recommend-0.1.0-SNAPSHOT.jar
```

首次构建如本机尚无依赖缓存，去掉 Maven 的 `-o`。三条 Java 命令分别用于发布、单次检查和常驻运行，常规运行只需最后一条。首次发布应在用户服务使用该发布键之前完成。

| 模式 | 行为 |
| --- | --- |
| `publish` | 读取五份清单及内置频道映射，校验后在同一个事务里写入新发布。相同键和相同查询数据可重复执行。重用原键更改数据会失败 |
| `once` | 运行一次过期清理、旧发布补算和到期检查后退出。不会提前处理未到期的行为记录 |
| `daemon`（默认） | 单实例串行轮询，按人物分批处理。程序启动时从数据库读取当前发布，不需要原始照片或素材文件 |

### 目录和频道

`publish` 默认从 `../server/src/main/resources` 读取清单。独立部署时用 `--lookmate.recommend.root=/绝对路径` 指定同样的目录结构。只需以下五个文件，所有路径均相对该根目录。

- `studio-catalog/v2/catalog.json` 与 `studio-catalog/v3/catalog.json`，分别为场景和动作。按 [Channel](src/main/java/cc/riskswap/lookmate/recommend/service/Channel.java) 中的类别及景点键分配频道，动作采用场景标记和类别，额外要求会影响匹配等级。
- `studio-catalog/v1/catalog.json` 中的 TEMPLATE、`hairstyles/v2/catalog.json` 和 `outfit-inspirations/v1/catalog.json`。这三类按[频道清单](src/main/resources/channels.properties)中的素材键归类。发型和穿搭的 showcase 顺序用于分散首次打开时的发长和造型。

每次发布包含五类素材的筛选数据及默认精选顺序。调整素材或映射后重新构建，选择新发布键并运行 publish。检查成功后再让用户服务和推荐进程切换到同一新键，停止旧推荐进程。未重算的人物可先看新目录的默认精选。需要回退时让两边使用相同旧键及对应的素材版本。旧目录可能仍被选用历史、排序批次或回退操作引用，程序不自动删除旧目录。

### 精选规则与运行参数

未关注且没有近期选用时，各频道轮换展示，每类最多取 12 项。关注后以关注频道为主，每 6 项中优先留 1 个位置给相邻频道。主兴趣不足时补足首组，有足够候选时最多精选 24 项。已选用的素材在同频道中优先级降低。动作按人数分别选出再交替编号。三个写真模板均保留，关注决定跨人数顺序，明确人数时仍由用户服务筛选。具体场景匹配和详细筛选详见[实施计划](../../docs/02-需求文档/2026-12-18-兴趣频道与个性化推荐/03-实施计划.md)。

参数前缀为 `lookmate.recommend.`。关注及选用变更由用户服务登记到期时间。排序发布前锁定账号并检查人物状态、输入修订号和批次。若计算期间有新输入，丢弃本次结果，按最新状态再算。新序号、旧批次过期时间和当前批次指针同时提交。失败时保留原批次。

| 配置项 | 默认值 | 含义 |
| --- | ---: | --- |
| `poll-ms` | 5000 | 上次处理结束至下次检查的间隔，单位毫秒 |
| `page-size` | 20 | 每轮处理到期人物上限，范围 1 至 100 |
| `retry-seconds` | 60 | 发布失败后的重试间隔，单位秒 |
| `history-days` | 30 | 选用记录保留天数 |
| `batch-minutes` | 30 | 旧批次切换后供翻页使用的分钟数 |

常驻进程启动时检查过期批次和历史，之后每分钟检查。若清理达到单轮上限则下次轮询继续。旧历史删除后会重新安排相应人物的排序。

## 验证

默认 Maven verify 检查格式、编译、真实清单导入和精选规则。额外的 MySQL 集成测试仅适合空的隔离库，库名必须以 `rank_rec_` 开头。请单独准备迁移后的测试库，并将上述连接环境变量指向该库。测试需要创建临时触发器的权限，注入一次发布失败以验证回滚，日志中会有一次预期的 SQL 异常提示。

```sh
LOOKMATE_RECOMMEND_MYSQL_TEST=true ../server/mvnw -o verify
```
