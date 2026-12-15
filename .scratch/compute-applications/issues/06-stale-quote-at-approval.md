# 06 审批时识别报价已变化或到期

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/04, compute-applications/05

## 目标

对已过期或新预计总费用超出申请金额的方案提示先更新。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

审批时效校验、失败路径、验收。

## 验收标准

- [x] 负责人尝试批准上述申请时返回 QUOTE_UPDATE_REQUIRED，申请保持待审批且未新增占用。
- [x] 可通过普通退回与重提流程提交新快照，并重新进行额度校验。

## Answer

实现提交：`b1ed23d`（`compute-applications-06: 实现批准前核对原报价到期与最新预计总费用`）。
工作树基于上一组已集成并通过全量测试的 main `ad6ea11`（含 foundation/06、compute-applications/04
与 05），分支 `compute-applications-06`。未新增迁移：到期时间与预计总费用都从既有
`reference_quote`、`application_snapshot` 读取，部署时无需手工步骤。

### 改动

| 文件 | 改动 |
| --- | --- |
| `ApplicationQuoteRecheckService`（新增） | 批准前的报价核对：定位适用快照与原报价、按保存的到期时间判定有效、按最新报价估算并与申请金额比较 |
| `ApplicationDecisionService` | 批准分支首句调用核对，先于任何预算读取与写入；类注释与 `@throws` 同步 |
| `ApplicationQuoteRecheckTest`（新增） | 9 条 HTTP 级验收用例 |

无新增接口、无新增错误码：复用 decisions 入口与既有 `409 QUOTE_UPDATE_REQUIRED`。

### 开工前确认的口径与依据

1. **到期判定用原报价保存的到期时间**：按适用快照（修订序号最大的一版）的 `offer_id` 与
   `verified_at` 回到 `reference_quote` 取出当时那笔报价，复用 `OfferQueryService#quoteStatus`
   的有效／历史口径与 `ClockProvider` 的当前时间。不按平台当前的 `quote_validity_hours`
   从核验时间重算：规格复核清单写明「平台有效期调整只用于随后登记的报价」，08 票也已确认
   到期时间在登记时一次算定、不回改。`#approvalKeepsStoredQuoteExpiry...` 把平台有效期改成
   1 小时而保留报价原到期时间（7 日后），批准仍成功，证明未重算。
2. **最新预计总费用复用 3-1、3-2 的估算**：取该方案最新报价，按快照保存的租用时长估算；
   按卡计费时用量取快照保存的卡数（方案卡数在提交后可被管理员改写，报价比较必须针对申请人
   当时的配置，规格第 3 节快照「卡数」、ADR 0018），按整机计费仍按 1 台。只有完整估算出的
   `estimatedTotalCost` 才与申请金额比较；费用数据不全（缺必收项或计费方式）不阻止批准，
   审批以申请金额和两项额度为准（规格 2.1 末句）。
3. **币种变化按报价已变化处理**：最新报价币种与申请币种不一致时金额不可比，不做换算，
   直接返回 `QUOTE_UPDATE_REQUIRED`。
4. **拒绝码**：三类失败统一 `409 QUOTE_UPDATE_REQUIRED`（规格第 4 节 decisions 行）；原因文案
   分别指出「原报价已到期」「币种不一致」「最新预计总费用已超过申请金额」，便于区分拦截点。
5. **顺序**：核对是批准分支的第一句，先于团队预算锁定、项目预算锁定、状态流转、占用与流水
   写入。拒绝时申请仍待审批，审批记录、两级 `occupied_budget` 与 `budget_transaction` 零新增。
6. **无快照的申请**：没有可核对的有效报价，按 `QUOTE_UPDATE_REQUIRED` 拒绝，依据规格复核清单
   「审批采用可核验的有效报价」。经提交、重提产生的申请一定有快照；此分支只影响 02 票之前
   直接写入库内的历史行。

### 边界解读（复核时优先看这一条）

「快照原报价已到期，但该方案已有新有效报价且未涨价」**仍返回 `QUOTE_UPDATE_REQUIRED`**。
依据：规格 2.1「办理批准时，报价已到期……返回更新报价和申请金额的提示」；ADR 0018 规定申请
以提交时的方案和报价快照为据；验收标准 2 已给出更新路径——普通退回后由原申请人重提，生成
新快照并重新校验额度。新报价不会自动替换原申请的批准依据，静默改换依据会让审批记录与快照
指向不同报价。若产品希望「已有新有效报价且未涨价即可直接批准」，需另开票明确该口径。

### 范围与已知边界

- 方案变更与追加预算（7-9、7-10）、负责人自审专项（7-11）、并发竞争专项（6-5）不在本票。
- 未改 `GLOSSARY.md`：本票统一用「报价核对」，未引入新术语；沿用 04、09 票的做法，避免与
  主仓待提交的批量词汇表冲突。
- 原报价按「方案 + 核验时间」等值定位，依赖 `reference_quote` 的 `(offer_id, verified_at)`
  唯一约束与报价只增不改的写入方式；查不到时按「原报价不存在」拒绝，属防御脏数据的自定分支。

### 验收证据

`ApplicationQuoteRecheckTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；待审批申请由
02 票真实提交入口产生，退回与重提走 04 票真实入口）：

1. 报价到期（`#expiredSnapshotQuoteRefusesApprovalAndKeepsApplicationPending`）
   - 提交 1894.00 后把报价 `expires_at` 改到 1 小时前 → `POST /decisions`（APPROVE）→
     409 `QUOTE_UPDATE_REQUIRED`；申请仍 `PENDING_APPROVAL`、`approved_amount` 为空、
     `approval_record`／`budget_transaction` 0 行、两级占用 0。
   - 详情仍待审批、`snapshot.revision=1`、`approvalRecords` 为空。
2. 新报价涨价（`#higherLatestQuoteTotalRefusesApprovalAndWritesNothing`）
   - 追加单价 12.00 的有效报价（预计总费用 2374.00 > 1894.00）→ 409 `QUOTE_UPDATE_REQUIRED`，
     原因含「预计总费用」，状态、占用与流水零变化。
3. 最新报价换币种（`#latestQuoteCurrencyChangeRefusesApproval`）
   - 追加 HKD 报价（数值 192.00 低于 1894.00）→ 仍 409，原因含「币种」，不按数值比较。
4. 方案卡数被改写（`#approvalUsesSnapshottedCardCountWhenOfferConfigurationChanges`）
   - 提交后把 `offer.gpu_count` 改为 4 并登记单价 16.00 → 按快照 8 卡估算 3142.00 → 409；
     按改动后的 4 卡只有 1606.00，会漏判涨价。
5. 正常批准且不按当前平台有效期重算（`#approvalKeepsStoredQuoteExpiryInsteadOfRecomputingPlatformWindow`）
   - 平台有效期改为 1 小时、报价保存到期时间仍为 7 日后 → 200，`approvedAmount=1894.00`，
     `status=APPROVED`，审批记录 1 行、流水 2 行、两级占用各 1894.00。
6. 退回后用原编号重提生成新快照（`#expiredQuoteIsFixedByReturnAndResubmissionWithNewSnapshot`）
   - 到期 → 409；负责人 RETURN（含原因）→ 200 `PENDING_REVISION`，审批记录 1 行、流水 0 行。
   - 登记单价 12.00 的新有效报价后，原申请人 `PUT /resubmission`（2500.00、24 小时）→ 200：
     原编号、待审批、申请金额 2500.00、`snapshot.revision=2`、卡数 8、预计总费用 2374.00；
     `application_snapshot` 2 行，流水与占用仍为 0。
7. 重提后重新校验额度（`#resubmittedApplicationRechecksBudgetBeforeApproval`）
   - 团队总预算 2400.00 < 2500.00 → 409 `INSUFFICIENT_BUDGET`，原因含「团队」，仍待审批、
     审批记录仍 1 行（退回）、流水 0 行、占用 0。
   - 团队总预算 2600.00 → 200，`approvedAmount=2500.00`，审批记录 2 行、流水 2 行、
     两级占用各 2500.00。
8. 无快照申请（`#applicationWithoutSnapshotCannotBeApproved`）
   - 直接写入待审批申请且不建快照 → 409 `QUOTE_UPDATE_REQUIRED`，原因含「快照」，零写入。
9. 费用数据不全（`#incompleteLatestQuoteLeavesApprovalOnRequestedAmount`）
   - 最新报价缺必收项 → 200 正常批准，按申请金额占用，符合规格 2.1 末句。

## TDD 证据

1. **红灯（切片 1）**：先写 `ApplicationQuoteRecheckTest` 的到期、涨价与「退回—重提—额度复核」
   三条主路径，运行 `mvn -o -Dtest=ApplicationQuoteRecheckTest test` →
   `Tests run: 5, Failures: 3`，三条均在 `assertError` 处 `expected: 409 but was: 200`：
   批准入口此时完全不核对报价，申请被直接批准。同一轮中「平台有效期不参与重算」与
   「费用不全不阻止批准」两条在基线上已通过，作为回归护栏保留。
2. **绿灯（切片 1）**：新增 `ApplicationQuoteRecheckService`（定位适用快照与原报价、按保存的
   到期时间判定、按最新报价估算比较）并在批准分支首句调用后，5 条全绿。
3. **code-review（两轴）**：Standards 轴指出 6 处（到期判定与 `OfferQueryService#quoteStatus`
   重复、估算缺少币种核对、`@Transactional(readOnly)` 在读写事务中误导、方法名不达意、
   ADR 引用与内容不符、长用例混四个阶段）；Spec 轴指出 3 处（无快照直接放行与「审批采用
   可核验的有效报价」冲突、估算用量取当前卡数而非快照卡数、等值定位的防御分支）。
   修复：复用 `quoteStatus` 判定到期；增加币种一致性与快照卡数口径；无快照改为
   `QUOTE_UPDATE_REQUIRED`；方法改名 `requireQuoteUpToDate`；去掉 `readOnly` 注解；
   注释引用改为规格 2.1、ADR 0010／0018／0019；把「退回—重提—额度」拆成两条用例；
   采用「报价核对」表述而不新增词汇表词条（沿用 04、09 票的既有处理）。
4. **审查新增用例的鉴别力**：把币种守卫临时改回只判空 → `latestQuoteCurrencyChange...` 转红
   （`expected: 409 but was: 200`）；把按卡用量临时短路 → `approvalUsesSnapshottedCardCount...`
   转红（`expected: 409 but was: 200`）；随后恢复，两条回到绿灯，无临时代码残留。
5. **全量复测**：审查前 `mvn clean verify` 264 项通过；修复后 `mvn clean verify`
   **268 个测试，0 失败，0 错误，0 跳过，BUILD SUCCESS**（基线 259 + 本票 9）。
