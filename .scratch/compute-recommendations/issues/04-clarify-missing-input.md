# 04 追问影响选型的关键信息

Type: task
Status: resolved
Blocked by: foundation/06, compute-recommendations/02

## 目标

在关键需求缺失时保存追问，接受本人的回答后重新判断。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

追问、回答接口、选型需求状态、验收。

## 验收标准

- [x] 缺少确定总费用所需的时长时，HTTP 返回待补充与时长追问。返回小时价时不得先判断符合预算。
- [x] 提交对该追问的有效回答后，响应按补充后的条件返回后续追问或推荐。

## Answer

提交需求时保存缺失的时长或预算追问。本人回答后在同一事务保存回答并重新筛选，仍有缺项时继续追问。待补充阶段没有预算内推荐结果。追问表使用 Flyway V23。

## 验收证据

原工作树从干净构建运行 ClarifyMissingInputTest、HardConditionMatchTest、RecommendationRequestAccessTest，19 项通过。

并发验收通过真实 HTTP 同时回答时长和预算。原实现丢失其中一项，导致需求卡在待补充。更改为先锁定本人需求行再读取并补足输入，两项都保存且只生成一组推荐。追问与排序回归共 13 项通过。
