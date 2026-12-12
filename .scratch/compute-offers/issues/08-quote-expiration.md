# 08 处理报价到期与历史查询

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/07

## 目标

按报价的原到期时间判定有效报价和历史报价。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

报价状态、历史报价查询、验收。

## 验收标准

- [x] 对使用默认报价有效期的记录，在核验时间加 24 小时之前查询显示有效报价。
- [x] 到达原到期时刻后，一次公开查询显示历史报价并保留原金额、来源链接和核验时间。

## Answer

实现 `GET /api/v1/offers/{id}/quotes`。匿名可查，按核验时间倒序分页，页码从 1 开始，每页默认 20 条、最多 100 条。报价历史保留来源链接、币种、计费明细、核验时间和到期时间。列表、详情与历史统一按每条报价已保存的 `expires_at` 判定，到期当刻起显示历史报价。无报价方案在列表与详情显示待核验，报价历史返回空页。

基线 `05d976f` 已包含 `foundation/06` 的 `6193871` 和 `compute-offers/07` 的 `c7bec63`。部署沿用现有 Flyway 迁移。

实现提交：`3a1fe1a`。审查修复提交：`a8892c0`。

规范审查提出两处维护性改动，已将方案存在性检查改为主键查询，并让边界测试从同一核验时刻推导预期时间。规格审查无发现。

## TDD 证据

- 红灯：新增 `VerifiedQuoteRegistrationTest#registeredQuoteExpiresAtItsStoredBoundaryAcrossPublicViews` 后运行定向测试。管理员真实登记成功，匿名查询报价历史预期 HTTP 200，实际 HTTP 404，1 项失败。
- 绿灯：实现后，同一用例通过。默认报价在核验后满 24 小时前 1 纳秒为 `VALID`，到期当刻和到期后 1 秒均为 `HISTORICAL`。三次查询的报价字段保持原值，公开列表、详情和报价历史的状态一致。
- 补充验收：以登记接口建立两条使用 48 小时有效期的报价，分别在两页读取同一请求时刻下的有效及历史记录。无报价方案保持 `PENDING_VERIFICATION`，历史返回空页。非法编号和分页参数返回 `400 INVALID_INPUT`，未知方案返回 `404 OFFER_NOT_FOUND`。
- Windows PowerShell、Java 17 下，审查前和修复后两次 `mvn clean verify` 均通过。每次执行 163 项测试，失败、错误、跳过均为 0。
