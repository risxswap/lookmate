# 测试报告 RUN-20261217-001

## 执行结论

| 项目 | 内容 |
| --- | --- |
| 批次结论 | Passed |
| 结论策略 | testing-workflow-v1 |
| RunId | RUN-20261217-001 |
| PlanId | PLAN-20261217-001 |
| 应用版本 | ae77277 + 工作区，server 以本机存储替身运行 |
| 环境 | 127.0.0.1:36773，独立 MySQL 8.0.46、Redis、微信及存储替身 |
| 开始时间 | 2026-12-17T13:56:21+08:00 |
| 结束时间 | 2026-12-17T13:57:34+08:00 |

## 执行摘要

| 指标 | 数量或比率 |
| --- | ---: |
| 总用例数 | 4 |
| Passed | 4 / 4 (100.0%) |
| Failed | 0 / 4 (0.0%) |
| Blocked | 0 / 4 (0.0%) |
| Skipped | 0 / 4 (0.0%) |
| NotExecuted | 0 / 4 (0.0%) |
| 通过率（Passed / (Passed + Failed)） | 100.0% |
| 执行完成率（非 NotExecuted / 总数） | 100.0% |
| 需求覆盖率 | N/A |
| 接口覆盖率 | 100.0% |

### P0/P1 风险

| 用例 ID | 优先级 | 当前状态 | 风险原因 | BUG |
| --- | --- | --- | --- | --- |
| - | - | - | 无 | - |

## 测试范围

- 模块：["人物管理", "会话恢复", "照片授权", "登录注册"]
- 测试类型：["接口测试"]
- 执行器：["http"]
- 排除项：["仅覆盖接入冒烟。原生页面、并发、归档和组图另验。"]
- 探索任务：-

## 按模块统计

| 模块 | 总数 | Passed | Failed | Blocked | Skipped | NotExecuted | 通过率 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 人物管理 | 1 | 1 | 0 | 0 | 0 | 0 | 100.0% |
| 会话恢复 | 1 | 1 | 0 | 0 | 0 | 0 | 100.0% |
| 照片授权 | 1 | 1 | 0 | 0 | 0 | 0 | 100.0% |
| 登录注册 | 1 | 1 | 0 | 0 | 0 | 0 | 100.0% |

## 用例结果

| 用例 ID | 状态 | 执行器 | 类型 | 模块 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| <a id="case-api-device-001-98a18070"></a>API-DEVICE-001 | Passed | http | 接口测试 | 登录注册 | P0 |
| <a id="case-api-device-002-a32299df"></a>API-DEVICE-002 | Passed | http | 接口测试 | 人物管理 | P0 |
| <a id="case-api-device-003-5fe24cfa"></a>API-DEVICE-003 | Passed | http | 接口测试 | 会话恢复 | P0 |
| <a id="case-api-device-004-d2204f2e"></a>API-DEVICE-004 | Passed | http | 接口测试 | 照片授权 | P0 |

## 失败用例

无当前失败用例。

## 阻塞和跳过

| 用例 ID | 执行器 | 状态 | 原因 | 解除条件 |
| --- | --- | --- | --- | --- |
| - | - | - | - | - |

## 需求覆盖

| 需求 ID | 关联用例 | 状态 | 已执行覆盖 |
| --- | --- | --- | --- |
| - | - | - | - |

## 接口覆盖

| operationId | 关联用例 | 状态 | 已执行覆盖 |
| --- | --- | --- | --- |
| <a id="operation-wechatregister-4142f6de"></a>wechatRegister | [API-DEVICE-001](#case-api-device-001-98a18070) | ["Passed"] | 是 |
| <a id="operation-createperson-b0777892"></a>createPerson | [API-DEVICE-002](#case-api-device-002-a32299df) | ["Passed"] | 是 |
| <a id="operation-wechatlogin-a5ea519d"></a>wechatLogin | [API-DEVICE-003](#case-api-device-003-5fe24cfa) | ["Passed"] | 是 |
| <a id="operation-authorizeupload-7479813a"></a>authorizeUpload | [API-DEVICE-004](#case-api-device-004-d2204f2e) | ["Passed"] | 是 |

## 探索测试记录

本批次不包含探索测试。

## 未验证内容与残余风险

- 未验证内容：["需真机扫码及授权，真实模型需费用上限。"]
- 残余风险：["本机身份和存储替身不能说明真实微信、七牛或外网可用。"]

## 执行信息

- 用例修订：141ca64ae9523794b75a32b431603d35b9b1943dfdeb0d149441294d878011f9
- OpenAPI 指纹：ffb787c45b5d62b50e2104fc3eea3d81c03a2bea20cb9c67d461c4d68f529cfe
- 运行编排器版本：Python 3 / 本机接入检查 1
- 结果文件：results.jsonl

### 全部尝试

| 用例 ID | Attempt | 执行器 | 执行器版本 | 状态 | 来源 | 失败分类 | 原因/步骤 | 预期 | 实际 | 后续动作 | 证据 |
| --- | ---: | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| [API-DEVICE-001](#case-api-device-001-98a18070) | 1 | http | curl 8.7.1 | Passed | docs/testing/01-cases/01-api/01-真机测试接入.md:13 | - | - | - | - | - | [API-DEVICE-001-1.tsv](../../04-runs/RUN-20261217-001/API-DEVICE-001-1.tsv) |
| [API-DEVICE-002](#case-api-device-002-a32299df) | 1 | http | curl 8.7.1 | Passed | docs/testing/01-cases/01-api/01-真机测试接入.md:43 | - | - | - | - | - | [API-DEVICE-002-1.tsv](../../04-runs/RUN-20261217-001/API-DEVICE-002-1.tsv) |
| [API-DEVICE-003](#case-api-device-003-5fe24cfa) | 1 | http | curl 8.7.1 | Passed | docs/testing/01-cases/01-api/01-真机测试接入.md:73 | - | - | - | - | - | [API-DEVICE-003-1.tsv](../../04-runs/RUN-20261217-001/API-DEVICE-003-1.tsv) |
| [API-DEVICE-004](#case-api-device-004-d2204f2e) | 1 | http | curl 8.7.1 | Passed | docs/testing/01-cases/01-api/01-真机测试接入.md:103 | - | - | - | - | - | [API-DEVICE-004-1.tsv](../../04-runs/RUN-20261217-001/API-DEVICE-004-1.tsv) |
