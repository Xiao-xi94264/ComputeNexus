# 08 负责人处理离队成员的费用登记

Type: task
Status: resolved
Blocked by: foundation/06, expense-reporting/03, team-membership/03

## 目标

成员被移除后，接手的负责人可代办该申请已经或即将发生的费用。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

离队后费用权限、代登记与历史、验收。

## 验收标准

- [x] 移除成员后，团队负责人可代登记，或处理已退回的原费用登记。
- [x] 原成员的写操作被拒绝，查询仍能追溯原申请人与后续登记人。

## Answer

实现提交 `02d5234`，审查修复 `133f6a4`。独立分支 `codex/expense-reporting-08` 源自 main `53f2d95`，前置 8-3 经 `37e68a6` 合入该分支。

复用 5-3 的申请交接和 8-2、8-3 的费用入口。申请详情通过 `applicantAccountId` 和 `handlerAccountId` 回查原申请人与经办人。费用详情的 `registrarAccountId` 记录最近一次提交或重提的登录账号，`originalRegistrarAccountId` 记录首次登记账号。重提沿用原登记编号、登记时间与退回原因，费用明细和凭证按 8-3 替换。超额确认由 8-5 处理。

启动时由 Flyway 应用 V22。升级前从未退回的登记以现有登记人回填。已退回的历史记录可能重提过，无法确认首次登记人时省略 `originalRegistrarAccountId`，现存登记人仍可查询。

### 真实 HTTP 验收

- 已批准且尚无费用登记。负责人移除成员返回 200，申请仍为已批准，经办人变为负责人，原申请人未变。负责人代登记返回 201，登记人与原登记人均为负责人账号。团队和项目各保留 1894.00 CNY 占用，预算流水与审批后一致。
- 已有登记被退回。负责人在接手前重提返回 403。移除后用原编号重提返回 200，费用回到待费用确认，原登记人和原申请人均为原成员，最新登记人和经办人均为负责人。原登记时间与退回原因可回查，更新后的金额为 70.00 CNY，凭证已替换。团队和项目各保留 100.00 CNY 占用，预算流水与审批后一致。
- 移除完成后，离队成员和其他团队负责人提交、重提及读取均返回 404。按确认口径沿用 8-2、8-3 对移除前已通过权限校验的在途请求的处理。

### code-review

- Standards 轴补录「原登记人」。两条 HTTP 用例分别沿用登记与重提测试各自的夹具。
- Spec 轴修复旧记录把最近登记人误标为首次登记人的问题。并发权限边界已确认按接手完成后的请求验收。

## TDD 证据

1. `ExpenseSubmissionTest#ownerRegistersAfterTakingOverDepartedMembersApplication` 改走真实移除 HTTP，首次运行即通过。现有 5-3、8-2 已支持首登交接。
2. `ExpenseReturnAndResubmissionTest#handlerOwnerResubmitsDepartedMembersReturnedExpense` 先因缺少 `originalRegistrarAccountId` 失败。补原登记人持久化与详情字段后，登记和重提两组 14 项通过。
3. 审查前 `mvn -B clean verify` 通过 338 项。双轴审查后新增 `ExpenseOriginalRegistrarMigrationTest`，先在可确认旧登记人未回填处失败。修复迁移和新登记写入后，费用与迁移回归 28 项全部通过。
4. 审查修复后的 `mvn -B clean verify` 通过 339 项，失败、错误、跳过均为 0，`BUILD SUCCESS`。
