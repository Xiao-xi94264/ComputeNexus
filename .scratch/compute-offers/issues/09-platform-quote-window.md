# 09 按平台设置报价有效期

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/08

## 目标

让管理员配置第三方平台后续核验登记所使用的报价有效期。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

平台有效期配置、到期计算、验收。

## 验收标准

- [x] 更新某平台有效期后，下一次登记的参考报价按新配置计算到期时间。
- [x] 查询更新前已登记的报价，仍保留其原核验时间和原到期时间。

## Answer

实现 `PUT /api/v1/admin/platforms/{编号}/quote-window`。沿用 02 票的管理员门禁：未登录返回
`401 AUTH_REQUIRED`，已登录无管理员权限返回 `403 FORBIDDEN`，门禁先于请求体校验与写入。
成功返回 200，响应体带更新后的 `quoteValidityHours` 与生效范围 `appliesTo = SUBSEQUENT_QUOTES`
（规格第 2.2 节：有效期调整只用于随后登记的报价）。入参非法（请求体缺失、有效期缺失或非正整数
小时、路径编号非法）返回 `400 INVALID_INPUT`，平台不存在返回 `404 PLATFORM_NOT_FOUND`。

口径说明：登记接口的报价有效期标注「可选」，本更新接口在规格第 4 节未标注可选，因此有效期
缺失按 `INVALID_INPUT` 拒绝、不回落默认 24 小时；正整数小时口径沿用 03 票登记实现。
到期计算复用 07/08 票的既有路径：`ReferenceQuoteRegistrationService` 在每次登记时按所属平台
当时的有效期从核验时间一次算定 `expires_at`，本票只更新 `platform.quote_validity_hours`，
不回改任何 `reference_quote` 行，无需新增迁移。

基线 `e389e40` 已包含 `foundation/06` 与 `compute-offers/08`（后者的实现与验收记录在其分支上，
尚未合入 main，本票按仓库惯例基于该分支开工）。部署沿用现有 Flyway 迁移。

实现提交：`82408ea`。审查修复提交：`f105eb2`。

双轴审查结论：Standards 轴无硬性违规，`parsePlatformId` 与 07 票 `parseOfferId` 形状重复属
既有先例的判断题，按仓库一致性保留；Spec 轴无功能缺失，非法 JSON 请求体的统一错误结构缺全局
处理器属仓库级存量行为，超出本票范围。GLOSSARY 缺「报价有效期」词条为 03 票以来的存量缺口，
本票未扩散修改共享术语表，待单独处理。

## TDD 证据

- 红灯：新增 `PlatformQuoteWindowTest`（4 个用例）后运行定向测试。4 个用例全部失败，
  均因 `PUT /quote-window` 未实现返回 HTTP 404：验收主场景预期 200 实际 404，门禁用例预期
  `401 AUTH_REQUIRED` 实际 404，非法输入用例预期 400 `INVALID_INPUT` 实际 404，未知平台用例
  预期 `404 PLATFORM_NOT_FOUND` 实际 404。
- 绿灯：实现 DTO、`PlatformQuoteWindowService` 与控制器入口后，同一批用例全部通过（4 项，
  失败 0）。验收主场景经 HTTP 建立旧报价（核验时间 2026-12-12T04:00:00Z，平台旧有效期 24
  小时）→ 更新平台有效期为 48 小时（响应含新有效期与 `SUBSEQUENT_QUOTES`）→ 登记核验时间晚
  1 小时的新报价（到期 = 新核验时间 + 48 小时）→ 经 08 票的
  `GET /api/v1/offers/{编号}/quotes` 核对：新报价按新有效期从核验时间起算，旧报价的核验时间
  与到期时间（04:00Z + 24 小时）保持原值，独立 SQL 回查与接口响应一致。
- 补充验收：门禁用例核对成员、团队负责人均被 `403 FORBIDDEN` 拒绝且平台行未被改动；非法输入
  用例覆盖空请求体、缺失有效期、0、负数与路径编号非法（`abc`、`0`、`-1`），均返回
  `400 INVALID_INPUT` 且库内有效期保持原值；未知平台返回 `404 PLATFORM_NOT_FOUND`。
- Windows、Java 17 下，审查前和修复后两次 `mvn clean verify` 均通过。每次执行 167 项测试，
  失败、错误、跳过均为 0。
