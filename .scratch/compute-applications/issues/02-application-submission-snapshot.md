# 02 提交算力申请并保存方案和报价快照

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/01, team-budget/03, compute-comparison/02

## 目标

成员提交所属团队项目的申请，并保留独立于后续报价的快照。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

算力申请提交、方案和报价快照、验收。

## 验收标准

- [x] 本人提交有效方案和申请金额后，HTTP 响应为待审批并带方案和报价快照。
- [x] 参考报价更新后，查询原申请仍可核对原配置、核验时间、计费明细和申请金额。

## Answer

实现提交：`203a166`（`compute-applications-02: 实现提交算力申请并保存方案和报价快照`）。
本票工作树基于上一组集成并通过全量测试的 main `739e3d8`。

### 新增接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/teams/{teamId}/applications` | 请求体给出项目、方案、租用时长与申请金额；申请人取当前登录账号。201 返回待审批申请与首版方案和报价快照 |

详情 `GET /api/v1/applications/{applicationId}` 扩展 `snapshot` 字段（修订序号最大的一版），
无快照的历史记录省略该字段。

### 校验链（任一步失败整体不写入，无部分写入）

1. 未登录 `401 AUTH_REQUIRED`；团队不存在 `404 TEAM_NOT_FOUND`。
2. 提交权限：所属团队负责人或有效成员（规格第 1 节：普通成员或团队负责人可发起本人申请）；
   无团队身份 `403 FORBIDDEN`。
3. 项目不存在或不属于路径上的团队 `404 PROJECT_NOT_FOUND`（沿用项目预算口径，不区分两种情形）。
4. 团队未配置预算 `404 BUDGET_NOT_FOUND`（开工前与需求方确认：申请金额币种的唯一来源是
   团队预算固定币种，无预算即拒绝，沿用团队预算已有错误码）。
5. 方案不存在 `404 OFFER_NOT_FOUND`；报价无记录（待核验）或已过期 `409 QUOTE_UPDATE_REQUIRED`；
   报价币种与团队固定币种不一致 `409 CURRENCY_MISMATCH`（需求方确认口径：申请金额批准后
   直接占用该币种预算，跨币种金额不可比，拒绝提交）。
6. 编号、申请金额（正数、数值上最多两位小数）与租用时长（正数）非法
   `422 INVALID_INPUT`（规格第 4 节对提交接口声明 422；请求体缺失或非法 JSON 也归入）。

### 估算与快照同源

提交时一次读取方案与最新报价，先判定报价有效性，再把同一份 `Offer` 交给
`CostEstimateService` 新增的 `estimate(Offer, CostEstimateRequest)` 重载（公开路径
`estimate(String, …)` 委托它，行为不变），避免二次读取之间报价更新导致快照计费明细与
估算结果取自不同版本。估算完整时快照保存预计总费用；费用不全时保存已知费用与待确认项
（复用 3-1 已进入基线的 knownCost / pendingItems 口径，规格 2.1「费用数据不全时，快照保存
已知费用与待确认项，审批以申请金额和两项额度为准」）。

### 数据

部署时由 Flyway 执行 `V14__create_application_snapshot.sql`，建立方案和报价快照表 `application_snapshot`：
按提交当时的值保存第三方平台、GPU 型号、卡数、配套配置、租用时长、计费明细各列
（列宽与 V6 对齐）、报价来源链接、核验时间、申请金额、预计总费用/已知费用/待确认项与
修订序号；同一算力申请与修订序号组合唯一（规格第 3 节）。修订序号首版为 1，
申请变更关联列与审批记录分表随 04 票加列/建表。本票开发时使用 V13，集成时 V13 保留给采集记录，申请快照顺延至 V14。

提交本身不占用预算（占用发生在批准，规格 2.1）；预算占用提交前后不变已有断言。

### 范围

预算占用、审批、拒绝与退回按票面留待后续票。

### 验收证据

`ApplicationSubmissionTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级）：

1. 普通成员提交（`#memberSubmitsApplicationWithSnapshotAndDetailKeepsSnapshotAfterQuoteUpdate`）
   - `POST /api/v1/teams/{A}/applications` → 201，`status=PENDING_APPROVAL`，申请人/经办人
     为本人，币种取团队固定币种 CNY；响应同时带快照：平台/型号/卡数 8/配套配置/租用时长
     24.00/计费明细（PER_GPU_HOUR、9.50、固定 50.00、用量 8、必收 20.00）/来源链接/
     核验时间/申请金额 1894.00/修订序号 1/预计总费用 1894.00（9.50 × 8 × 24 + 50 + 20）。
   - 数据库 `compute_application` 与 `application_snapshot` 各 1 行；提交前后
     `team_budget.occupied_budget` 均为 0。
   - 追加一条新报价并 `UPDATE offer` 改配置与卡数后，`GET /applications/{id}`（本人与负责人）
     仍返回提交时的配置、核验时间、计费明细、申请金额与预计总费用（验收项 2）。
2. 拒绝路径无部分写入（`#rejectsOutsideIdentityCrossTeamProjectAndMissingBudgetWithoutPartialWrite`、
   `#rejectsInvalidQuoteWithoutPartialWrite`、`#rejectsInvalidAmountAndDurationWithoutPartialWrite`）
   - 未登录 401；无团队身份、其他团队负责人 403；跨团队项目 404 `PROJECT_NOT_FOUND`；
     删除预算后 404 `BUDGET_NOT_FOUND`；团队不存在 404 `TEAM_NOT_FOUND`；方案不存在
     404 `OFFER_NOT_FOUND`；无报价与过期报价 409 `QUOTE_UPDATE_REQUIRED`；USD 报价对 CNY
     预算 409 `CURRENCY_MISMATCH`；负金额、三位小数、缺金额、零/非数字时长、缺项目、
     路径编号非数字、空请求体 422 `INVALID_INPUT`。以上每种情形 `compute_application` 与
     `application_snapshot` 计数保持 0。
3. 负责人自提（`#teamOwnerCanSubmitOwnApplication`）：负责人提交 → 201 待审批，申请人与经办人
   为负责人本人（规格第 1 节：负责人可发起本人申请）。
4. 费用不全（`#storesKnownCostAndPendingItemsWhenCostsIncomplete`）：缺必收项报价 → 201，
   快照无预计总费用、已知费用 1874.00（9.50 × 8 × 24 + 50）、待确认项含「必收项」，
   申请金额照常保存；未知计费方式 → 201，待确认项含「计费方式」。

## TDD 证据

1. 红灯（切片 1）：先写主验收测试（提交 201 + 快照 + 报价更新后详情不变 + 预算不变）。
   运行失败：`BadSqlGrammar [DELETE FROM application_snapshot]`（表不存在，V13 未建），
   POST 端点缺失；随后实现 V13 迁移、快照领域与仓储、提交服务、POST 端点与详情读取，
   转绿（1 个测试通过）。
2. 红灯（切片 2）：补拒绝路径与费用不全测试。运行失败/编译错误暴露两处：
   夹具重复来源链接（`UK_PLATFORM_SOURCE_URL` 唯一约束，夹具改为序号后缀）；
   修复后 6 个测试中 2 个用例失败（空请求体 400 ≠ 422）。实现权限链、报价/币种/预算校验、
   422 输入校验后，5 个通过、1 个失败（空请求体）。
3. code-review 修复：两服务间重复的详情/快照装配收敛为 `ApplicationDetail.from` /
   `ApplicationSnapshotView.from`；待确认项编解码收敛到 `ApplicationSnapshot`；
   `CostEstimateService` 增加接受已读 `Offer` 的重载消除二次读取竞态；金额两位小数改为
   按数值判断（`stripTrailingZeros`）；空请求体改由 `@ExceptionHandler` 返回 422。
   修复后 `mvn clean verify` 全量 **201 个测试，0 失败，BUILD SUCCESS**。
