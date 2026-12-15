# 09 审批已批准且未租借的方案变更

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/06, team-budget/05

## 目标

处理已批准但尚未租借时的第三方平台、型号或卡数变更。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

方案变更、审批、快照和额度占用、验收。

## 验收标准

- [x] 提交变更后，查询仍可见原方案快照与原占用，只有变更获批后才切换适用快照。
- [x] 增加额度时校验两级余额。报价降低时，原占用保留至后续取消或结算。

## Answer

实现提交：`b5f9f97`（实现主体）与 `c8994eb`（补遗：详情查询改用适用快照判定）。
分支 `compute-applications-09`，工作树 `D:\Code\ComputeNexus-wt\compute-applications-09`，
基线 main `53f2d95`。无新增迁移：变更快照复用 `application_snapshot`（V14）的修订序号机制与
`application_change.snapshot_id` 关联列（V19 注释已为本票预留），部署无需手工步骤。

### 接口与行为

1. **提交**：`POST /applications/{id}/changes`，`changeType=OFFER_CHANGE`、`offerId`（变更后的
   方案编号）、`reason`（必填，≤500 字符）。仅已批准且尚未租借（`APPROVED`）可提交；提交时
   即写入变更后方案的快照（修订序号接续递增）并经 `application_change.snapshot_id` 关联本次
   变更，原快照与原占用不动用。待审批名额沿用 V19 的 `pending_application_id` 唯一约束，
   并发提交的第二项由库层拒绝转 409 `CHANGE_PENDING`。
2. **适用快照**：`ApplicationSnapshotRepository#findApplicableByApplicationId` 取最新一版
   「未被任何变更引用、或其变更已批准」的快照；详情、批准前报价重核与变更决策响应共用。
   批准变更在同一事务翻转变更状态即完成切换（待审批/已拒绝/已取消的变更不顶掉现行快照），
   `compute_application.offer_id` 经 `updateOfferIfApproved` 谓词同步切换。
3. **批准**：`changes/{changeId}/decisions` `APPROVE`。差额 = 变更快照预计总费用 − 现行批准
   金额（含已批追加）。差额 > 0 时按团队先于项目的顺序锁定并校验最新两级余额，只对差额增加
   批准金额与两级占用，写审批记录（`approved_amount` 记本次差额）与同一操作编号的两级
   `OCCUPY` 流水；差额 ≤ 0 或预计总费用为空时不做任何预算读写，原批准额度与原占用保留至
   取消或结算。
4. **拒绝与取消**：沿用既有决策分支，原快照、原批准额度、原占用、流水与申请状态保持原值，
   待审批名额释放。

### 开工前确认的口径（需求方逐项确认）

1. **快照时机**：提交变更时即写快照，按变更状态判定适用快照；否决了「批准时才写快照」
   （违背 ADR 0018 提交时保留原始依据，且审批人无依据可回查）。
2. **报价口径**：变更提交复用初次提交的提案装配——新方案必须有有效报价
   （409 `QUOTE_UPDATE_REQUIRED`）、币种与团队固定币种一致（409 `CURRENCY_MISMATCH`）、
   方案不存在（404 `OFFER_NOT_FOUND`）；批准不重核报价。规格第 4 节 changes 行未列这三个
   错误码，按清单疏漏处理，与「审批采用可核验的有效报价」（规格复核清单）一致。
3. **费用不全**：变更后方案报价预计总费用为空（缺必收项或计费方式）可提交可批准，无差额
   可占，保留原占用；类推规格 2.1 末句「审批以申请金额和两项额度为准」。
4. **变更快照的申请金额列**：记提交变更时的现行批准金额，使「预计总费用 − 批准金额」在
   单行快照内可复核增额差额。

### 自定项与已知边界

- 两类变更互斥：方案变更携带 `supplementalAmount`、追加预算携带 `offerId` 均按 422
  `INVALID_INPUT` 拒绝（规格第 4 节入参「变更后的方案或追加金额」的互斥解读，自定待复核）。
- 批准变更同时把 `compute_application.offer_id` 切换为变更后方案，使详情的方案编号与新
  适用快照一致；申请金额、批准金额（除差额增额）、币种与记录时间不变（自定待复核）。
- 差额按批准时点的现行批准金额现算：提交与批准之间批准金额不可能变动——唯一待审批变更
  名额挡住并行追加，费用结算会改变状态并阻断方案变更批准，因此不存在两时点偏差。
- 增额分支与追加预算批准的锁定/流水结构同形但未抽取共用组件：避免改动 7-5、7-10 已验收
  路径（沿用 7-8 票的既有处理）。
- 未改 `GLOSSARY.md`：本票全部使用既有词汇（方案变更、方案和报价快照为词汇表词条，
  「适用快照」沿用规格 2.2 原词），沿用 04、06、08 票不动词汇表的处理。
- 7-10 的追加预算入口未改动，其 11 条测试在全量 `verify` 中通过。

### 验收证据

`ApplicationOfferChangeTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；申请由 02 票
真实提交入口产生、批准走 05 票决策入口，费用登记走 expense-reporting/02 真实入口）：

1. 提交保留原快照与原占用（`#submittedOfferChangeKeepsOriginalSnapshotAndOccupation`）：
   201 后详情 `snapshot.revision=1`、原平台/型号/8 卡、`approvedAmount=1894.00`；库内两版
   快照、变更行关联 `snapshot_id`、待审批名额占用、两级占用 1894.00、流水 2 条、审批记录
   1 条。
2. 批准切换快照并占用差额（`#approvedOfferChangeSwitchesSnapshotAndOccupiesDifference`）：
   12.00 单价方案估算 2374.00、差额 480.00；响应 `approvedAmount=480.00`、
   `application.approvedAmount=2374.00`；详情 `snapshot.revision=2` 新平台/型号、方案编号
   切换；库内批准金额 2374.00、两级占用 2374.00、流水 4 条（差额流水 `amount_before=1894`、
   `amount_after=2374`，TEAM 与 PROJECT 同操作编号）；预算查询团队可用 7626.00、项目剩余
   2626.00。
3. 降价保留占用（`#lowerCostChangeKeepsOriginalOccupationUntilCancellationOrSettlement`）：
   6.00 单价方案估算 1222.00；批准 200 且无增额，详情快照切到 revision 2 但
   `approvedAmount=1894.00`，两级占用 1894.00，流水仍 2 条。
4. 团队额度不足（`#insufficientTeamBudgetBlocksApprovalAndKeepsEverything`）：团队总额
   2000.00 批准后剩 106.00 容不下 480.00 → 409 `INSUFFICIENT_BUDGET` 原因含「团队」；变更
   仍待审批，批准额度、两级占用、流水与审批记录全部原值。
5. 项目上限不足（`#insufficientProjectLimitBlocksApprovalAndKeepsEverything`）：项目上限
   2000.00 剩 106.00 → 409 原因含「项目」，拦截点在项目层。
6. 待审批名额跨类型互斥（`#pendingChangeOfAnyTypeBlocksASecondChange`）：追加挂起时提
   方案变更 409 `CHANGE_PENDING`；追加被拒后名额释放可提方案变更，此时再提追加 409。
7. 拒绝回退（`#rejectedOfferChangeKeepsOriginalSnapshotOccupationAndReleasesPendingSlot`）：
   拒绝后详情 `snapshot.revision=1`、`offer_id` 原方案、占用不变、名额释放可再次提出。
8. 取消回退（`#cancelledOfferChangeKeepsOriginalSnapshotAndOccupation`）：提交人本人取消后
   同上断言，流水与审批记录不增。
9. 状态/报价/入参校验（`#offerChangeSubmissionValidatesStatusQuoteAndInput`）：待审批申请
   409、待费用确认（费用已登记即已租借）409、方案不存在 404 `OFFER_NOT_FOUND`、过期报价
   409 `QUOTE_UPDATE_REQUIRED`、HKD 报价 409 `CURRENCY_MISMATCH`、缺 `offerId` 与空原因
   422；全部失败后零变更记录、两级占用不变。
10. 权限复用（`#offerChangeEndpointsReuseApplicationAccessGuards`）：未登录 401；同队其他
    成员、其他团队负责人、无团队身份 404；所属团队负责人提交 403（非提交人）；申请人本人
    审批 403（非负责人）；未知变更编号 404 `CHANGE_NOT_FOUND`；负责人代取消 403。

## TDD 证据

1. **红灯**：先写 `ApplicationOfferChangeTest` 全部 10 条用例，在基线 `53f2d95` 运行
   `mvn -o -Dtest=ApplicationOfferChangeTest test` → `Tests run: 10, Failures: 10, Errors: 0`。
   失败形态一致：所有提交 `OFFER_CHANGE` 的用例均 422「该变动类型暂未支持」
   （`expected: 201 but was: 422`），证明缺口在实现侧而非断言写错。
2. **绿灯**：实现 `ApplicationChangeRequest.offerId`、`ApplicationChangeAccessService
   #requireOfferChangeable`、`ApplicationChangeService` 的 OFFER_CHANGE 提交分支（提交时写
   快照）、`ApplicationSnapshotRepository#findApplicableByApplicationId` 与 `#findById`、
   `ComputeApplicationRepository#updateOfferIfApproved`、`ApplicationChangeDecisionService`
   批准分支按变更类型分派后，10/10 通过。期间三次只修测试自身缺陷（报价校验夹具改用独立
   已批准申请以匹配「状态准入先于方案读取」的既有顺序、夹具来源链接唯一键冲突、双夹具
   申请的占用合计口径），生产代码未因测试失败回改。
3. **code-review（Standards 与 Spec 两轴并行）**：Standards 轴 1 项硬违规 + 4 项判断题；
   Spec 轴无缺失，2 项自定建议登记、2 项留意。采纳修复：注释中的新造词「变更依据快照」
   改回既有词汇「方案变更的方案和报价快照」（遵循 04/06/08 票不动 `GLOSSARY.md` 的既有
   处理）；`increaseApprovedAmount` javadoc 更新为追加与方案变更两分支共用口径，方案变更
   分支的 0 行保护注释改指先行执行的 `updateOfferIfApproved` 谓词（原注释与实现不符）。
   保留并记录：增额分支与追加批准的结构同形不抽取（沿用 7-8 先例）；类型分派与镜像校验
   保持显式；测试「保持原值」断言块各断言不同常量不抽 helper。Spec 轴两项自定（互斥入参
   422、`offer_id` 同步切换）已写入 Answer 登记备复核。
4. **复测**：审查修复后 `mvn -o clean verify` 全量 **341 个测试，0 失败，0 错误，0 跳过，
   BUILD SUCCESS**（基线 331 + 本票 10）。
