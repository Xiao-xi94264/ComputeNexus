# 06 重复确认返回原结算结果

Type: task
Status: resolved
Blocked by: foundation/06, expense-reporting/04

## 目标

把费用确认幂等作为独立验收，复用原确认结果与流水关联。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

重复确认返回、持久化结果、预算流水验收。

## 验收标准

- [x] 重复发起确认请求，HTTP 返回相同的原确认金额及预算流水关联。
- [x] 查询费用登记、团队与项目流水，确认支出只计入一次，未重复释放。

## Answer

验收实现提交 `adb3b7e`，审查复测提交 `e866ece`。独立工作树基线 `0adffda` 已集成 8-5、8-8，并有 363 项测试通过记录。沿用现有数据库结构和部署流程。

每次调用 `POST /api/v1/expenses/{id}/confirmation` 都校验所属团队负责人权限。若等待团队预算锁期间另一请求已完成同一费用登记的结算，取得锁后从已保存的费用登记和预算流水返回首次确认金额、释放差额及两级流水。同一登记换操作编号或另一登记复用已使用的编号均返回 409 `INVALID_TRANSITION`。首次确认继续执行 8-5 的超额校验。

真实 HTTP 首次结算及同编号重试均为 200，业务响应完全一致。批准 100.00，确认 75.00，释放 25.00。H2 查库显示团队和项目占用各从 100.00 降为 0.00，支出各从 0.00 增为 75.00，重试后两个预算对象的余额均与首次结算后相同。该申请流水共四条，原有两条占用流水加团队、项目各一条结算流水。重试前后流水内容和编号一致，HTTP 返回的两个流水编号与数据库一致。未登录、申请人和其他团队负责人重试分别返回 401、403、404。

并发验收通过 H2 行锁让两个 HTTP 请求同时进入结算。两次返回 200，响应完全一致，最终两级占用各为 0.00、支出各为 75.00，流水总数仍为四条。

## TDD 证据

1. 扩充 `ExpenseConfirmationTest#repeatedConfirmationDoesNotSettleTwice`，串行验收在原实现上首次即通过。
2. 新增 `ExpenseConfirmationTest#concurrentConfirmationWithSameOperationReturnsOneSettlement`，原实现红灯，一个并发请求返回 409 `INVALID_TRANSITION`。增加获锁后的已结算回放分支后转绿，费用确认集成测试 15 项通过。
3. `mvn clean verify` 通过 364 项，0 失败、0 错误、0 跳过。
4. code-review 规格轴无发现，规范轴指出并发测试标签暗示执行顺序。改用请求 A、B 后，`mvn -Dtest=ExpenseConfirmationTest test` 复测通过 15 项，0 失败、0 错误、0 跳过。
