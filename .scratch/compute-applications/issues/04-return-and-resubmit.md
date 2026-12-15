# 04 退回算力申请并用原编号重提

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/02

## 目标

负责人退回后，申请人能更新方案报价及申请金额并重提原申请。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

退回和重提状态流转、快照、验收。

## 验收标准

- [x] 退回操作使待审批申请转为待修改并保存原因。
- [x] 原申请人重提仍使用原编号，状态回到待审批并新增快照，原预算无额外占用。

## Answer

实现提交：`5cf9930`（`compute-applications-04: 实现退回与用原编号重提并追加下一版快照`）。
本票工作树基于上一组已通过全量测试的 `3111a2d`（含 7-2 的 `6147433` 与 7-3 的实现与票面
`edcf55c`、`3111a2d`），分支 `compute-applications-04`。
无新增迁移：退回与重提只复用既有的 `compute_application`、`application_snapshot`、
`approval_record` 三张表，部署时无需手工步骤。

### 新增与扩展接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/applications/{applicationId}/decisions` | 决策共用入口接通 `RETURN` 分支：待审批 → 待修改并记录原因。`REJECT` 分支行为不变，`APPROVE` 仍返回 422 留给 7-5 |
| PUT | `/api/v1/applications/{applicationId}/resubmission` | 原申请人重提待修改申请：200 返回回到待审批的申请、新一版快照与此前审批记录 |

### 开工前确认的口径

1. 退回原因必填：规格 2.1「待审批｜拒绝或退回｜……分别变为已拒绝或待修改，**记录原因**」，
   缺失或空白按 422 `INVALID_INPUT`，与拒绝的既有口径一致（拒绝原因此前已强制）。
2. 「仍有操作权限」按查看范围判定：成员关系失效后原申请人与申请不再有查看关系，重提按不可见
   404 `APPLICATION_NOT_FOUND` 处理，与详情、决策入口同口径；离队后由负责人保留查阅、待修改
   申请随离队取消，分别由团队成员规格与取消票承接，本票不另设第三种拒绝口径。
3. 重提请求体只含 `offerId`、`requestedAmount`、`rentalDurationHours`：规格第 4 节入参为
   「更新后的方案、租用时长及申请金额」，项目、编号、申请人、经办人与币种都不随重提改变，
   因此新建 `ApplicationResubmissionRequest`，不复用带 `projectId` 的提交请求。

### 退回分支

- 决策入口按动作分派：`RETURN` → 流转为待修改，`REJECT` → 流转为已拒绝，其余（`APPROVE`、
  `CANCEL`）保持 422「该动作暂未支持」。两条分支共用 `recordDecision`：写审批记录
  （操作、审批人、负责人自审、原因、操作编号 UUID，批准金额为空）后执行状态流转。
- 共享状态校验 `requirePendingApproval`：只有待审批能被退回或拒绝。待修改、已拒绝、已取消、
  已结算对任何审批动作返回 409 `INVALID_TRANSITION`，因此退回后不能重复退回、拒绝或批准。
- 状态流转仍走 `updateStatusIfCurrent` 的数据库谓词（`WHERE status = 'PENDING_APPROVAL'`），
  0 行即整体回滚（含刚写入的审批记录），不产生半条记录。
- 退回不改变预算：不读写 `team_budget` / `project_budget`（规格 2.1：预算保持原值）。

### 重提（同一事务）

校验顺序与提交、决策入口一致，任一步失败整体不写入：

1. 入参：方案编号、申请金额（正数、数值上最多两位小数）、租用时长（正数）非法 →
   422 `APPLICATION_INVALID_INPUT`。
2. 申请编号非法 / 记录不存在 / 超出查看范围 → 404 `APPLICATION_NOT_FOUND`。
3. 可见但不是原申请人 → 403 `FORBIDDEN`（团队负责人可审批他人申请，但不能代他人重提）。
4. 状态不是待修改（待审批、已拒绝、已取消等）→ 409 `INVALID_TRANSITION`。
5. 有效报价：待核验或已过期 → 409 `QUOTE_UPDATE_REQUIRED`；方案不存在 → 404 `OFFER_NOT_FOUND`；
   报价币种与申请币种不一致 → 409 `CURRENCY_MISMATCH`。

写入：

- `updateOfferAndStatusIfCurrent` 用一条 `UPDATE`（`WHERE id = ? AND status = 'PENDING_REVISION'`）
  同时替换 `offer_id`、`requested_amount`、`rental_duration_hours` 并把状态转回待审批：
  读取与写入之间状态被并发改变时 0 行 → 409 并整体回滚，快照也不会落库。
- 随后 `findMaxRevision + 1` 追加下一版快照。快照逐列取自本次读取的同一份方案与报价，
  预计总费用／已知费用／待确认项与提交时同源（ADR 0018）。
- 保留项：原申请编号、申请人、经办人、币种、记录时间、此前各版快照、退回记录；
  `approved_amount` 保持为空，两级预算占用不变（重提不占用预算，占用发生在批准）。
- 币种核对以**申请原币种**为准而非重新读取团队预算：币种是团队固定币种且重提不改币种，
  因此快照与申请币种必然一致，预算配置在两次提交之间被改写也不会让两者漂移。

### 复用 7-2 的有效报价、金额、币种与快照规则

抽出 `ApplicationProposalAssembler`（+ `ApplicationProposalInput`、`ApplicationProposal`）承载
7-2 的入参解析、有效报价判定、币种一致性、估算与逐列快照组装；提交与重提都调用它，
`ApplicationSubmissionService` 相应删除自己那份 `parseAmount`、`parseDuration`、`buildSnapshot`
与报价校验，避免两条提交路径口径漂移。新增 `ApplicationRequestParser` 收敛「正整数入参」与
「申请编号按不可见 404」两处口径，提交、重提、决策、查询、详情共用，删掉原先的三份副本。

### 范围与已知边界

- **预算流水表在基线中不存在**（`V8__create_team_budget.sql` 注释：预算流水属后续票），因此
  「预算流水保留」本票只能以两级 `occupied_budget` 不变（含退回、重提前后均为 0）核对，
  流水表建立后可在集成时复验；处理方式与 7-3 一致。
- 详情的「申请变更状态」与申请变更表按规格第 3、4 节留给申请变更票，本票不建。
- 词汇表中的「退回」「待修改」「审批记录」「操作编号」由主仓待提交的批量词汇表覆盖，
  本分支不重复添加以免集成冲突；「重提」作为公开动作名尚无词条，建议随该批补充
  （票名与规格第 4 节的 `resubmission` 已使用该词）。
- **基线修复（本票发现）**：`ApplicationSubmissionTest` 与 `ApplicationDecisionTest` 把报价核验
  时间与到期时间写成固定日期（2026-12-12 / 2026-12-13 08:00），运行日超过到期时间后提交夹具
  必然返回 409、两套件与全量测试必然转红（本票开工时 7-3 的 4 条即因此全红）。改为按运行
  时刻派生（核验时间为前一日、到期时间为 7 日后），断言与业务口径不变。

### 验收证据

`ApplicationReturnAndResubmitTest`（真实内嵌容器 + 真实 H2 + Flyway + 真实登录，HTTP 级；
待审批申请由 02 票真实提交入口产生，退回走 03 票真实决策入口，重提走本票真实 PUT 入口）：

1. 退回主路径 + 原编号重提（`#teamOwnerReturnThenApplicantResubmitsUnderOriginalNumberWithNewSnapshot`）
   - 负责人 `POST /decisions`（RETURN + 原因）→ 200：`status=PENDING_REVISION`，批准金额省略；
     审批记录 `action=RETURN`、审批人为负责人、原因原文、操作编号非空、`ownerSelfReview=false`。
   - 库内：`compute_application.status='PENDING_REVISION'`；`application_snapshot` 1 行；
     `approval_record` 1 行（action / reason / approver / self_review=FALSE 逐列核对）；
     退回前后两级 `occupied_budget` 均为 0 且不变。
   - 原申请人 `PUT /resubmission`（新方案 + 2000.00 + 20 小时）→ 200：`applicationId` 仍为原编号，
     `status=PENDING_APPROVAL`，`offerId`=新方案，金额 2000.00，时长 20，币种 CNY，申请人不变，
     批准金额省略；快照 `revision=2`、新平台名、卡数 4、单价 12.00、预计总费用 1000.00
     （12.00 × 4 × 20 + 固定 30.00 + 必收 10.00）；`approvalRecords` 1 条且为退回记录。
   - 库内：`compute_application` 仍 1 行，`offer_id` / 金额 / 时长已更新，`approved_amount` 为空，
     申请人未变，`recorded_at` 与退回前一致；`application_snapshot` 2 行，首版逐列保留
     （平台一 / 8 卡 / 9.50 / 1894.00 / 原核验时间），新版为 `1000.00`；`approval_record` 仍 1 行；
     两级占用不变（原预算无额外占用）。
   - 详情接口（申请人）→ 待审批、`snapshot.revision=2`、退回记录仍在。
2. 越权、非法状态、报价到期与非法入参（`#resubmissionRejectsOtherAccountsInvalidStateAndExpiredQuoteWithoutPartialWrite`）
   - 待审批时重提 409 `INVALID_TRANSITION`；未登录 401；负责人（非申请人）403；
     同团队其他成员 404；其他团队负责人与无团队身份 404；不存在编号与 `abc` 404。
   - 缺方案、缺金额、负金额、三位小数、零时长、空请求体 422 `INVALID_INPUT`；
     过期报价 409 `QUOTE_UPDATE_REQUIRED`；HKD 报价 409 `CURRENCY_MISMATCH`；方案不存在 404。
   - 以上全部失败后：仍为待修改，`application_snapshot` 仍 1 行且首版逐列原值，申请的
     `offer_id` / 金额 / 时长未被改动，`approval_record` 仍 1 行，两级占用仍为 0（无新增快照、
     无部分更新）。
3. 退回守卫与拒绝分支保留（`#returnRequiresPendingApprovalAndReasonAndKeepsRejectBranch`）
   - 未登录 401；申请人本人（可见非负责人）403；其他团队负责人 404；退回原因缺失/空白 422；
     以上失败后仍待审批、审批记录零写入。
   - `APPROVE` 仍 422（保留 7-3 行为）；退回后重复退回、`REJECT`、`APPROVE` 均 409
     `INVALID_TRANSITION`，审批记录仍 1 行，两级占用仍为 0。
4. 成员关系失效（`#applicantWithoutActiveMembershipCannotResubmit`）：成员关系置为 REMOVED 后
   重提 404 `APPLICATION_NOT_FOUND`，仍待修改、快照 1 行、两级占用 0。
5. 终态不可重提（`#rejectedApplicationCannotBeResubmitted`）：已拒绝申请重提 409
   `INVALID_TRANSITION`，状态与审批记录不变、无新增快照、两级占用 0。

## TDD 证据

1. **红灯（切片 1：退回）**：先写 `ApplicationReturnAndResubmitTest` 的退回主路径与守卫用例。
   运行 `mvn -o -Dtest=ApplicationReturnAndResubmitTest test` → 4 条全红，报错为
   `[退回应成功返回 200] expected: 200 but was: 422`（7-3 的决策入口对 `RETURN` 仍返回
   「该动作暂未支持」）。同一轮还暴露基线问题：7-3 的 `ApplicationDecisionTest` 4 条因报价到期
   时间（2026-12-13 08:00）已过而全红（`[提交夹具应成功返回 201] expected: 201 but was: 409`），
   先修夹具时间口径才能观察本票行为。
2. **红灯（切片 2：重提）**：同一用例的重提断言在红灯中同时暴露 PUT 路径无映射
   （`expected: 200 but was: 404`）。据此确认两个入口都缺失，不是断言写错。
3. **绿灯**：接线 `RETURN` 分支、`PUT /resubmission`、`updateOfferAndStatusIfCurrent`、
   `findMaxRevision` 与提案装配后，4 条通过；补成员失效用例后 4 条仍绿。
4. **code-review（两轴并行）后的修复与复测**：
   - Standards：新增 `ApplicationRequestParser` 收敛 4 处编号解析副本；`ApplicationProposal`
     去掉从未被读取的 `currency` 与纯包装的 `offerId()`；装配器改 `@Service` 与邻类一致；
     `findMaxRevision` 的 Javadoc 去掉对方案变更的预设。两个 `*IfCurrent` 语句保留：
     谓词相同但 SET 列不同，合并需要动态 SQL，判断为不值得。
   - Spec：重提币种核对改以**申请原币种**为准（原实现只比对团队预算币种，未与申请行核对），
     同时去掉重提对团队预算的读取与多余的 `BUDGET_NOT_FOUND` 分支；补两条覆盖
     ——已拒绝终态重提 409、空请求体 422。重提响应带 `approvalRecords` 保留：详情装配共用，
     省略会返回与库内不一致的空列表。
   - 修复后 `ApplicationReturnAndResubmitTest` 5 条全绿，`mvn clean verify` 全量
     **243 个测试，0 失败，0 错误，BUILD SUCCESS**。
