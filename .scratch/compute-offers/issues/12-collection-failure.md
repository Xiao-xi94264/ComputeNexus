# 12 采集失败时保留原报价

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/11

## 目标

确保一次采集失败不会刷新旧报价或延后到期。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

采集异常处理、报价读回、验收。

## 验收标准

- [x] 让已登记有效报价的下一次采集失败，一次公开详情请求仍返回原报价及核验时间。
- [x] 没有已有报价时，失败后仍显示待核验报价。有旧报价已到期时，失败后仍显示历史报价。

## Answer

前置确认：集成基线 `739e3d8` 尚未包含 2-11（`90e5626` 不是其祖先，迁移止于 V12）。经确认，本票基于 `compute-offers-11` 的 tip `baafd00`（= `739e3d8` + 2-11 实现与票面两个提交）开工，2-11 的 `QuoteCollectionService`、`ThirdPlatformCollector` 与 V13 `collection_run` 迁移为直接基线，无需新增迁移。

### 失败分类（经确认）

仅适配器读取官方来源失败（`collector.collect` 抛出运行时异常）算一次采集失败，落失败采集记录；采集登记被拒（2-7 的 `INVALID_SOURCE`/`INVALID_QUOTE` 等）与采集结果关联方案不一致（`INVALID_INPUT`）维持 11 票口径：沿错误码抛出、不写报价、不留任何采集记录。

### 实现

- **失败状态**：`CollectionRunStatus` 新增 `FAILED`。失败记录沿用 V13 `collection_run` 表（`reason` 列、可空 `offer_id` 均为 11 票预留），记录时间取时钟当前值，`offer_id` 指向目标方案（本接口按方案采集，方案在采集前已加载）。
- **失败落库**：`QuoteCollectionService.collect` 在适配器调用点捕获异常，经 `REQUIRES_NEW` 事务模板保存 `FAILED` 记录后原样重抛——失败记录不随外层采集事务回滚；记录落库自身的异常挂为 suppressed，不掩盖采集失败原因。失败原因取异常说明，缺失时退回异常类型名，超长截断到 `reason` 列宽 500 字符。
- **报价不动**：失败尝试不新增参考报价、不刷新核验时间或到期时间；读取时沿用 2-8 的状态判断（当前时间与原到期时刻比较），仍有效沿用有效报价、已到期展示历史报价、无原报价保持待核验报价。
- **查询不变**：管理员 `GET /api/v1/admin/collection-runs` 沿 11 票真实读取，失败记录带 `status=FAILED` 与 `reason` 返回；成功采集、报价去重与参数错误行为不变。

实现提交：`79a2636`。

### 验收口径

本票以本地失败测试替身验收三种场景（有效、历史、待核验），不接真实平台；库内报价与采集记录用独立 SQL 回查，公开详情与管理员采集记录用真实 HTTP 请求核对，三者互不推断。

## TDD 证据

测试类 `QuoteCollectionFailureTest`（`src/test/java/com/computenexus/offers/QuoteCollectionFailureTest.java`），失败替身 `FailingCollector` 抛出 `IllegalStateException`，可控时钟经 `@MockBean ClockProvider` 固定，身份来自 foundation/06 真实种子与真实登录：

1. **红灯**：先写三个场景用例运行定向测试，3 项全部报错——`WHERE status = 'FAILED'` 查无记录（`EmptyResultDataAccessException`），服务尚未落失败记录。
2. **绿灯**：实现 `FAILED` 状态与 REQUIRES_NEW 失败落库后，定向测试 3 项通过；回归 `QuoteCollectionTest`（5 项）、`AdminCollectionRunAccessTest`、`PublicOfferViewsTest` 全部通过。用例覆盖：
   - 场景一（有效）：成功采集登记报价（核验 04:00Z、默认 24 小时到期）后 10:00Z 采集失败。公开 `GET /offers/{编号}` 的 `latestQuote` 仍为 `VALID` 且单价、来源、核验时间、到期时间均为原值；独立 SQL 核对 `reference_quote` 恰 1 行且各字段未变；管理员 HTTP 查询返回 2 条记录，最新为 `FAILED`（`reason` 落库、`offerId` 与 `platformName` 指向目标），早前 `SUCCESS` 记录无 `reason`。
   - 场景二（历史）：核验 +25 小时后采集失败。公开详情仍为 `HISTORICAL` 且原值可查；库内报价未刷新；`FAILED` 记录及原因可查。
   - 场景三（待核验）：无原报价方案采集失败后，公开详情仍为 `PENDING_VERIFICATION`（价格、核验时间、来源链接均缺失）；`reference_quote` 0 行；`FAILED` 记录及原因可查。
   - 异常契约：适配器异常原样重抛（`hasMessage` 断言），调用方能感知采集失败原因。
3. **code-review 双轴审查**：Standards 轴无硬违规；采纳修复两项——①测试内「记录时间取真实时钟」注释与断言矛盾，修正口径；②`recordFailedRun` 落库自身异常会掩盖适配器原始异常，与「原样重抛」承诺冲突，改为挂 suppressed 后仍重抛。另补 1 条 500 字符超长原因截断用例。判断题未采纳并记录理由：测试辅助方法跨类重复（各测试类自带清理是仓库既有模式，11 票审查同款结论）、`FAILED` 补 GLOSSARY 词条（枚举值非新领域术语，`SUCCESS` 同样未入表）、测试 SQL 用状态字符串字面量（沿袭兄弟测试惯例）。
4. **全量验证**：修复前 `mvn clean verify` 通过（203 项，0 失败 0 错误）；修复后复测再次通过（204 项，0 失败 0 错误 0 跳过），Flyway 13 个迁移全部应用。
