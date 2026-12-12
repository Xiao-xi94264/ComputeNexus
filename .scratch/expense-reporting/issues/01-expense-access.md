# 01 校验费用登记的本人和负责人权限

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/01

## 目标

限制费用登记的读取与处理权限，保护其他成员的费用及凭证。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

费用读取范围、操作权限、验收。

## 验收标准

- [x] 申请人及所属团队负责人可查询有权查看的费用登记。
- [x] 别的普通成员不能查询凭证或确认费用，HTTP 按规格拒绝。

## Answer

实现提交：`bc50d1e`（`expense-reporting-01: 实现费用登记读取边界与负责人校验`）。

### 基线说明

- 本票工作树基于 main `0cc8c1b`（上一组集成后通过全量测试的同一提交），分支 `expense-reporting-01`。
- `Blocked by` 的 foundation/06（提交 `6193871`）与 compute-applications/01（提交 `f23b205`）均已在该基线内
  （`merge-base --is-ancestor` 均为真），迁移止于 V11，因此本票新增迁移使用 `V12__create_expense.sql`。

### 新增接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| GET | `/api/v1/applications/{applicationId}/expense` | 申请人本人（仍为有效成员）与所属团队负责人读取该申请的费用登记、凭证与模拟业务数据标记 |

错误契约：未登录 `401 AUTH_REQUIRED`；申请不存在、申请超出查看范围、或该申请尚无费用登记，一律
`404 EXPENSE_NOT_FOUND`（三者不区分，避免探测他人申请或登记是否存在）；普通成员尝试确认费用被负责人校验拒绝，
对应 `403 FORBIDDEN`（`EXPENSE_FORBIDDEN`）。

### 可复用负责人校验

`ExpenseAccessGuard.requireOwner(expenseId, accountId)`：先按 `ApplicationViewScope` 的归属口径判定可见性
（费用登记不存在与不可见返回同一 404），再要求调用者是所属团队负责人（可见但非负责人返回 403），
通过时返回费用登记供确认入口继续使用。04「确认费用」、03「退回」、07「更正」的 decisions 入口可直接复用，
无需重复判定负责人身份。本票不改变任何数据，确认路由与预算结算留给后续票。

### 读取范围口径

费用登记沿用算力申请的归属判定（`ApplicationViewScope` 抽出按 `(teamId, applicantAccountId)` 判定的重载）：
负责人按 `team.owner_account_id`；成员只认本人申请且成员关系仍为 `ACTIVE`。费用登记的所属团队与申请人
由算力申请联表取得，不在费用表重复保存，避免两处归属漂移。

### 数据

`V12__create_expense.sql` 建立最小读取结构：`expense`（编号唯一、算力申请唯一）与 `expense_evidence`
（同一费用登记与凭证链接组合唯一）。本票只读，不建确认人/操作编号/退回原因/费用明细/更正记录等列与表，
分别留给 02、03、04、07 票。

## TDD 证据

1. 首轮红灯（编译）：先写 `ExpenseAccessTest`（4 个测试类方法，含真实登录、数据库准备的申请/费用登记/凭证夹具），
   再跑 `mvn -B test -Dtest=ExpenseAccessTest`，编译失败，`Expense`、`ExpenseStatus`、`ExpenseAccessGuard`、
   `ExpenseEvidence` 等符号找不到（`ExpenseAccessTest.java` 共 8 处「找不到符号」）。
2. 次轮红灯（行为）：补 V12 迁移、领域对象与仓储、抽出 `ApplicationViewScope` 归属判定重载、`ErrorCode` 三码与
   `ExpenseAccessGuard` 后，`Tests run: 4, Failures: 3`——三处失败点均为「期望 200/EXPENSE_NOT_FOUND/AUTH_REQUIRED
   但实得 404（缺路由）」，即 `GET /api/v1/applications/{id}/expense` 尚未接入。
3. 绿灯：实现 `ExpenseQueryService`、`ExpenseController`、`ExpenseDetail`/`ExpenseEvidenceView` 后，本票 4/4 通过；
   Flyway 日志 `Successfully applied 12 migrations ... now at version v12`。
4. code-review 双轴审查后修复：
   - Spec 轴 0 项缺失/越界/不符；
   - Standards 轴：① `Expense` 注释「提交人」改为「申请人」对齐术语表；② `SELECT_WITH_SCOPE_COLUMNS` 更名
     `SELECT_WITH_SCOPE_AND_DISPLAY_COLUMNS`、`findEvidences` 更名 `findEvidencesByExpenseId`；
     `ExpenseQueryService.parseApplicationId` 把空值判断移出 try，消除对 `NumberFormatException` 的歧义；
     删除误入仓库的 `verify1.log`。
   - 审查未采纳项（有据）：`ExpenseAccessGuard` 与 `ApplicationApprovalAccessService` 的结构相似属两个领域根各自的
     门禁，各自带不同 404 码，抽出泛型会引入不必要抽象；「费用登记不存在」消息串在查询服务与门禁各一份，与
     现有「算力申请不存在」在 `ComputeApplicationQueryService` 与 `ApplicationApprovalAccessService` 各一份的先例一致；
     各服务自持编号解析（`parseId`/`parseOfferId`/`parseApplicationId`）是既有约定，本票沿用且把非法编号按不可见处理
     是规格要求。
5. 修复后复测：本票 4/4 通过；全量 `mvn clean verify` 153 测试通过、0 失败、0 错误（基线 149 + 本票 4）。
