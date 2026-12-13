# 10 批准超额部分的追加预算

Type: task
Status: resolved
Blocked by: foundation/06, team-budget/05

## 目标

在算力申请已批准或待费用确认时办理追加预算审批。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

追加预算审批、变更状态、两级占用、验收。

## 验收标准

- [x] 批准追加金额时，仅增占用对应差额，同步增加团队和项目占用。
- [x] 拒绝或取消追加时保留原批准额度，同一申请已有待审批变更时拒绝第二项。

## Answer

实现提交：`d797621`（分支 `compute-applications-10`，基线 `74fb338`）。

1. **提交追加预算**：`POST /applications/{id}/changes`，入参 `changeType=SUPPLEMENTAL_BUDGET`、
   `additionalAmount`、`reason`（必填，≤500 字符）。仅 `APPROVED` / `PENDING_EXPENSE_CONFIRMATION`
   可追加（规格 2.2），提交人限申请人本人或接手的经办人（`ApplicationChangeAccessService`，
   按需求方确认口径）；非可追加状态 409 `INVALID_TRANSITION`，越权 403 `FORBIDDEN`，
   不可见 404 `APPLICATION_NOT_FOUND`，`OFFER_CHANGE` 类型与非法金额 422 `INVALID_INPUT`。
2. **单项待审批约束**：提交与审批在同一事务先锁申请行再查未决变更，同一申请已有
   `PENDING_CHANGE` 记录时返回 409 `CHANGE_PENDING`；并发提交经行级锁只有一方成功建立变更，
   另一方收敛为 `CHANGE_PENDING`。
3. **批准**：`changes/{changeId}/decisions`，`APPROVE`/`REJECT` 复用 01 票审批门禁
   （`ApplicationApprovalAccessService`：非所属团队负责人 403，不可见 404）。批准在最新两级额度
   上校验追加差额（任一不足 409 `INSUFFICIENT_BUDGET` 且全量回滚），同一事务内只对差额增加
   `approved_amount` 与团队、项目占用，并写审批记录与同操作编号的两级预算流水
   （`TEAM` 与 `PROJECT` 各一条）。批准后 `PENDING_EXPENSE_CONFIRMATION` 申请仍保持该状态。
4. **拒绝与取消**：保留原批准额度、原占用与原申请状态；REJECT/CANCEL 必填原因，
   取消限提交人发起（未接手的负责人代取消返回 403）。重复决策 409 `INVALID_TRANSITION`，
   不产生重复占用。
5. **复用入口**：申请变更记录（`application_change`，V19）与动作入口按票要求建立，
   供 7-9 方案变更复用；详情接口新增 `changes` 列表按创建时间升序展开。

需求方确认项：提交权限取「申请人或当前经办人」；审批记录 `approved_amount` 记本次追加差额；
追加提交与批准不重核报价（报价核对留 7-9）。

## TDD 证据

1. 红灯：在基线 `74fb338` 的工作树先运行新增验收测试 `ApplicationSupplementalBudgetTest`
   （11 条），全部在 `@BeforeEach` 报 `BadSqlGrammarException ... \"application_change\"`，
   `application_change` 表不存在（V19 未建），与「表不存在即红」形态一致。
2. 绿灯：实现 V19 迁移、`ApplicationChange`/`ApplicationChangeType`/`ApplicationChangeStatus`、
   `ApplicationChangeRepository`、提交与决策服务（行级锁 + 同操作编号两级流水）及控制器
   接线后，11 条全绿。
3. code-review（Standards 与 Spec 两轴）：对照 `AGENTS.md`、`docs/agents/domain.md`、
   `GLOSSARY.md`、算力申请规格 2.2/3/4/5、团队预算规格与 ADR 0016–0019 审查。修订项：
   抽出 `ApplicationChangeAccessService` 收敛提交人判定与可追加判定（消除重复），批准/拒绝
   改为复用 01 票 `ApplicationApprovalAccessService` 门禁，补 `GLOSSARY.md`「申请变更」词条，
   决策原因补 500 字符列宽校验；测试相应补充超长原因（提交与拒绝）与负责人代取消 403 用例。
4. 复测：`mvn clean verify` 全量 **317 个测试，0 失败，0 错误，BUILD SUCCESS**
   （基线 306 + 本票 11）。
