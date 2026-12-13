# 07 取消待审批或待修改的申请

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/04

## 目标

允许申请人在未批准状态下取消本人的算力申请。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

未批准申请取消、状态及审计、验收。

## 验收标准

- [x] 待审批或待修改申请经本人取消后，查询显示已取消并保留记录。
- [x] 取消不会产生活动占用或释放流水，重复试图取消被拒绝。

## Answer

实现提交：`a284df6`（`compute-applications-07: 实现取消待审批或待修改申请并写入取消记录`）。
工作树基于上一组已通过全量测试的 `main`=`ad6ea11`（含 7-4 退回重提、7-5 批准占用与
foundation/06 种子），分支 `compute-applications-07`。无新增迁移：取消复用 V15 的
`approval_record` 与既有的 `compute_application`，部署时无手工步骤。

### 新增接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/applications/{applicationId}/cancellation` | 原申请人取消本人待审批或待修改的申请。200 返回已取消的申请、本次取消记录与释放金额 |

响应为 `ApplicationCancellationResponse`：`application`（沿用详情装配，附该申请全部审批记录）、
`cancellationRecord`（`action=CANCEL`、原因、办理人、操作编号）、`releasedAmount`
（本分支恒为 `0.00`）。详情接口无需改动：取消记录随既有 `approvalRecords` 按记录时间与编号
升序返回，取消原因因此可在详情回查。

### 开工前确认的口径与依据

1. **取消原因必填**（缺失或空白 422 `INVALID_INPUT`）：经需求方确认。依据规格第 4 节把
   `原因` 列为 `/cancellation` 入参，以及本票验收「查库核对取消原因可回查」；规格 2.1 只对
   退回、拒绝写明「记录原因」，故此前存在两种读法，确认后按与拒绝/退回一致的强制口径实现。
2. **释放金额单独成字段**：规格第 4 节要求「200，已取消申请及释放金额」。不复用决策响应的
   `approvedAmount`——取消不产生批准额度，只说明释放了多少占用；未批准申请原先没有占用，
   故本分支为 `0.00`，7-8 在同一字段返回实际释放的批准金额。
3. **已批准在本票返回 409 `INVALID_TRANSITION`**：票面「获批后的取消留给 7-8」。获批取消须在
   同一事务内释放两级占用并写预算流水（ADR 0017、0020），先取消后补释放会留下额度未释放的
   中间状态，因此本票不实现该分支，也不释放任何占用。
4. **取消记录复用 V15 审批记录**：V15 注释与规格第 3 节都把取消列入审批记录的追踪范围
   （操作 + 原因 + 操作编号），故不新建表。
5. **办理人与自审标记**：`approval_record.approver_account_id` 记录本次动作的账号，取消时是
   原申请人；`owner_self_review` 记 `false`，因词汇表把「负责人自审」限定为负责人以审批身份
   处理本人申请，申请人取消不属于自审。

### 权限与状态

| 结果 | 条件 |
| --- | --- |
| 404 `APPLICATION_NOT_FOUND` | 申请不存在、编号非法、超出查看范围（他人申请、其他团队、无团队身份、离队后成员关系失效），与详情/重提/决策同口径 |
| 403 `FORBIDDEN` | 可见但不是原申请人，含所属团队负责人（负责人不能代他人取消未批准申请） |
| 409 `INVALID_TRANSITION` | 状态不是待审批或待修改：已批准、已拒绝、已取消、待费用确认、已结算；重复取消 |
| 422 `INVALID_INPUT` | 原因缺失、空白或请求体为空 |

校验顺序沿用既有入口：入参 → 404 → 403 → 409 → 状态流转 → 写取消记录，任一步失败整体不写入。

### 事务与并发

- `ApplicationCancellationService#cancel` 为单一事务：先以数据库谓词
  `UPDATE ... WHERE id = ? AND status = ?`（期望值取读取时的状态）流转为已取消，再写一条取消
  记录。读取与写入之间被并发改变时影响 0 行，按 409 整体回滚（含取消记录），不产生第二条记录，
  重复请求与并发请求因此都只可能成功一次。
- 取消不改写申请的编号、方案、金额、租用时长、申请人、经办人、记录时间与全部快照。
- 不读写 `team_budget`、`project_budget` 与 `budget_transaction`；释放金额为常量 `0.00`
  （规格 2.1「原先没有占用的申请不释放额度」）。

### 复用

`ApplicationViewScope`（查看范围）、`ApplicationRequestParser`（编号按不可见 404）、
`ApplicationApprovalRecordRepository`（V15 记录读写）、
`ComputeApplicationRepository#updateStatusIfCurrent`（状态谓词）、`ApplicationDetail.from`
（详情装配）、`ApplicationApprovalRecordView`（记录视图）。

### 范围与已知边界

- 获批取消（含「确认未租借」入参、两级占用释放与释放流水）留给 7-8。本票对 `APPROVED` 返回
  409，`repeatedCancellationAndTerminalOrApprovedStatusAreRefusedWithoutNewRecord` 固化了该边界，
  7-8 接线时需同步替换该断言。
- 成员离队触发的取消留给团队成员处理票；本票对已失效成员关系的原申请人按不可见 404，
  与 7-4 的重提口径一致。
- 申请变更（`/changes`）的取消、负责人核实未租借的确认字段均不在本票。
- **术语**：`GLOSSARY.md` 未新增「取消记录」「释放金额」词条。主仓存在一批 107 行未提交的
  词汇扩充（`GLOSSARY.md` 处于 modified），本分支在同一张表追加会与之集成冲突；处理方式与
  7-4、7-5 一致，建议随该批一并补入。
- `approval_record.approver_account_id` 在取消场景存放原申请人，列名沿用 V15 不改；已在实体
  注释写明「操作人」语义，避免改列名带来的迁移冲突。
- 未新增并发测试：并发与重复由状态谓词保证，重复取消已用 HTTP 覆盖；两请求真正并发的专项
  验收沿用 6-5 的口径。

### 验收证据

`ApplicationCancellationTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；待审批申请由
02 票真实提交入口产生，待修改由 03 票真实退回入口产生，取消走本票真实 POST 入口）：

1. 待审批取消（`#applicantCancelsPendingApprovalApplicationWithRecordAndZeroRelease`）
   - 申请人 `POST /cancellation`（原因）→ 200：`application.applicationId` 为原编号、
     `status=CANCELLED`、批准金额省略、`releasedAmount=0.00`；`cancellationRecord`
     `action=CANCEL`、原因原文、办理人为原申请人、`ownerSelfReview=false`、操作编号非空。
   - 库内：`compute_application` 仍 1 行且状态 `CANCELLED`，`approved_amount` 为空，
     方案、申请金额 1894.00、时长 24、申请人、`recorded_at` 均未被改写；
     `approval_record` 1 行（action/reason/approver/self_review/approved_amount 逐列核对）；
     `application_snapshot` 1 行；两级 `occupied_budget` 仍为 0；`budget_transaction` 0 行。
   - 详情接口（申请人）→ 已取消、快照仍为第 1 版、`approvalRecords` 1 条且原因可回查。
2. 待修改取消（`#applicantCancelsPendingRevisionApplicationAndKeepsReturnRecord`）
   - 先由负责人 `RETURN` 转为待修改，再由本人取消 → 200 `CANCELLED`、`releasedAmount=0.00`。
   - 库内：审批记录 2 行，`RETURN` 与 `CANCEL` 各自原因分别核对；快照仍 1 行；
     两级占用 0、流水 0；详情按升序返回 `RETURN`、`CANCEL` 两条。
3. 越权、缺失原因与非法编号（`#cancellationRejectsOtherAccountsMissingReasonAndUnknownIds`）
   - 未登录 401；负责人（可见非申请人）403；同团队其他成员、其他团队负责人、无团队身份
     账号、不存在编号与 `abc` 全部 404；原因缺失/空白/空请求体 422。
   - 以上全部失败后：仍待审批，审批记录 0 行，流水 0 行，两级占用 0（无部分写入）。
4. 重复取消与不可取消状态（`#repeatedCancellationAndTerminalOrApprovedStatusAreRefusedWithoutNewRecord`）
   - 首次 200 后重复取消 → 409 `INVALID_TRANSITION`；状态仍 `CANCELLED`，审批记录仍 1 行，
     原因为首次值。
   - 已拒绝申请取消 → 409，状态仍 `REJECTED`；已批准申请取消 → 409，状态仍 `APPROVED`，
     两级占用与批准后的值一致（未释放），流水仍为批准写入的 2 行。
   - 三笔申请共 3 条动作记录（CANCEL/REJECT/APPROVE），流水仍 2 行。
5. 成员关系失效（`#applicantWithoutActiveMembershipCannotCancel`）：成员关系置为 `REMOVED`
   后取消 404 `APPLICATION_NOT_FOUND`，仍待审批、无审批记录、两级占用 0。

## TDD 证据

1. **红灯**：先写 `ApplicationCancellationTest` 的 5 条用例，运行
   `mvn -o -Dtest=ApplicationCancellationTest test` → `Tests run: 5, Failures: 5`，五条全红且
   报错形态一致：两个允许状态的主路径为 `[待审批申请由本人取消应返回 200] expected: 200 but was: 404`、
   `[待修改申请由本人取消应返回 200] expected: 200 but was: 404`，守卫用例读到 `code` 为空
   （容器默认 404，不是业务错误码），说明缺失的是 `/cancellation` 映射本身而不是断言写错。
   同一轮 02 提交夹具（201）与 03 退回夹具（200）均成功，排除夹具与基线问题。
2. **绿灯**：接线 `ApplicationCancellationRequest`、`ApplicationCancellationResponse`、
   `ApplicationCancellationService` 与控制器映射后 5 条全绿（`Tests run: 5, Failures: 0`）。
3. **code-review（Standards 与 Spec 两轴并行）**：Spec 轴结论为无缺失、无越界、无错误实现，
   并确认仅以状态谓词写入、同一事务写取消记录、预算与流水未触碰、原编号与快照保留、
   错误码与原因必填符合规格 2.1/4 与已确认口径。Standards 轴 1 条硬性 + 8 条判断项：
   - 已修：`NO_RELEASE`（读似布尔，实为金额）改名 `ZERO_RELEASED_AMOUNT`；
     测试辅助 `recordColumnOfFirstAction`（查询无排序却称 first）改名 `recordColumnOfAction`。
   - 保留并记录理由：审批记录组装、原因归一化、可见性 404 三处与既有服务同形，均在 3-8 行级别，
     抽取需改动 7-2/7-4 已验收的服务，集成风险高于收益；`CANCEL` 动作分派横跨决策与取消两个
     服务，是两个入口权限不同的直接结果（决策入口的 CANCEL 仍按 422 保留）；控制器
     「门禁 + try/catch」与测试夹具 helper 为全仓既有形态，逐文件自带夹具是本仓库测试约定。
   - 术语表硬性项按 Answer「范围与已知边界」处理：不与非本票的 107 行词汇扩充争同一张表。
4. **复测**：修复后 `ApplicationCancellationTest` 5 条全绿；`mvn clean verify` 全量
   **264 个测试（含本票新增 5 条），0 失败，0 错误，BUILD SUCCESS**。
