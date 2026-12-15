# 06 验证算力选型至结算回查的主验收链路

Type: task
Status: ready-for-human
Blocked by: foundation/06, team-rental-history/05, compute-recommendations/03, compute-comparison/04, compute-offers/10, compute-offers/11, compute-offers/14

## 目标

沿用既定主验收口径，串起真实报价与直接添加成员后的团队申请及预算流程。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

现有功能的联调、地基种子数据使用和端到端验收。

## 验收标准

- [ ] 用两家面向中国大陆提供服务、以人民币计价的国内平台的同型号同卡数方案核对比价，至少一家实际自动采集可回查。恢复验收后先确定并接入平台。
- [ ] 使用已注册的种子账号直接添加成员，随后选型、申请、批准 100、打开官方入口并用模拟业务数据登记并确认 75。
- [ ] 一次团队租借记录详情可查批准 100、确认 75、释放 25 及预算流水关联。

## 验收前置

依据 [ADR 0027](../../../docs/adr/0027-首版采用中国大陆平台和人民币.md)，真实平台收尾暂缓，待用户确认恢复后按国内平台和人民币场景重新核对。费用待确认项由用户在第三方官方入口核对。以下 Runpod 和 Lambda 记录保留为此前的阶段验收证据。

## 阶段验收记录

基线 `e63e975` 的集成全量测试 414 项通过。票头所列依赖均已合入且为 `resolved`，9-3 至 9-5 的实现提交均为该基线的祖先。独立验收分支为 `codex/team-rental-history-06`，实现与验收提交为 `f0b4bb1`，审查补测提交为 `ace88fe`。

### 真实公开报价

两条方案均为单卡 NVIDIA H100 SXM 80 GB、USD 按需价。2026-12-14 18:48:44（UTC+08:00）从验收机器对两家官方定价页分别发起 HTTP GET，均返回 200。已核对的来源和时间保存为 [CSV 报价备份](../../../src/test/resources/team-rental-history-06/verified-quotes.csv)。备份使用本次独立 H2 的平台和型号编号，导入其他数据库前需要映射编号。

| 平台 | 公开算力单价 | 配套配置 | 来源 |
| --- | --- | --- | --- |
| Runpod Secure Cloud | USD 4.39/卡时 | 20 vCPU、125 GB RAM，容器盘另计 | [官方报价](https://www.runpod.io/pricing) |
| Lambda 按需实例 1x | USD 4.89/卡时 | 26 vCPU、225 GiB RAM、2.75 TiB SSD，适用税费另计 | [官方报价](https://lambda.com/pricing) |

- 管理员 `POST /api/v1/admin/offer-imports` 返回 200，两行均为 `REGISTERED`。Runpod 与 Lambda 的方案编号分别为 `1` 和 `2`。
- `RunpodH100Collector` 从官方定价页的 JSON-LD 读取 H100 SXM Secure Cloud 美元单价，经 `QuoteCollectionService` 登记。管理员 `GET /api/v1/admin/collection-runs` 返回 200，可查编号 `1`、平台 `Runpod`、结果 `SUCCESS`、方案编号 `1`。`GET /api/v1/offers/1/quotes` 返回 200，回查最新报价编号 `3`、[官方报价来源](https://www.runpod.io/pricing)及真实核验时间 `2026-12-14T11:02:05Z`。
- `POST /api/v1/offer-comparisons` 返回 200，两家同型号同卡数有效报价并排展示，10 小时已知算力费用分别为 USD 43.90 和 USD 48.90，两条均返回待确认项「必收项」，默认价格排名为空。Runpod 公示容器盘 USD 0.10/GB/月，按运行秒数计费，Lambda 另计适用税费，本次公开资料不足以核实演示租用条件下的完整费用。[Runpod Pods 计费说明](https://docs.runpod.io/pods/pricing) [Lambda 官方报价](https://lambda.com/pricing)
- `GET /api/v1/offers/1/rental-entry` 返回 302，`Location` 与 Runpod 定价页的 [H100 SXM 部署地址](https://console.runpod.io/deploy?gpu=H100+SXM) 一致。验收机器访问该地址返回 200。访问 Lambda 官方报价页的注册入口返回 403。

### 本地 H2 主流程

| 验收接口 | HTTP 与结果 |
| --- | --- |
| `POST /api/v1/teams/{teamId}/members` | 201，种子负责人直接加入已注册的 `demo-unjoined`，成员关系为 `ACTIVE` |
| `POST /api/v1/recommendation-requests` | 201，执行单卡选型并按费用排序，本地双方案对比预计总费用 USD 40 和 USD 50 |
| `POST /api/v1/teams/{teamId}/applications`、`POST /api/v1/applications/{applicationId}/decisions` | 201 提交，负责人审批返回 200、`APPROVED` 和批准额 100 |
| `GET /api/v1/offers/{offerId}/rental-entry` | 302，指向本地验收数据中登记的第三方地址 |
| `POST /api/v1/applications/{applicationId}/expense`、`POST /api/v1/expenses/{expenseId}/confirmation` | 201 登记模拟费用及凭证，`simulatedBusinessData=true`。负责人确认返回 200、确认额 75、释放额 25 |
| `GET /api/v1/teams/{teamId}/rental-history/{applicationId}` | 负责人一次请求取得批准 100、原确认 75、当前 75、释放 25、模拟标记、凭证、原报价来源和核验时间。结算后登记了更新的报价，原快照仍可回查。批准和结算的团队及项目流水共四条，通过操作编号、申请编号及结算费用编号核对 |
| 同一团队的租借记录列表和详情 | 负责人可查两条，成员列表只有本人记录，本人详情 200 并省略 `budgetTransactions`，访问其他成员详情为 404 `RENTAL_RECORD_NOT_FOUND` |

### 测试证据与剩余验收

- `mvn -B "-Dtest=DemoRentalWorkflowTest" "-Dcomputenexus.demo.live=true" test` 通过 3 项，含实际外网采集、隔离 H2 主流程及无需外网的真实报价 CSV 导入回查。离线回查确认两家单价、来源和原核验时间。
- `mvn -B clean verify` 返回 `BUILD SUCCESS`，共计 417 项，416 项通过，0 失败、0 错误。默认跳过 1 项需显式启用的实网验收，该项已在定向运行通过。H2 的 Flyway 迁移至 V25。
- 当时仍缺完整必收项，真实报价的费用排名和选型至结算回查未完成。本阶段将票标为 `ready-for-agent`，现行状态及恢复条件见票头与验收前置。
