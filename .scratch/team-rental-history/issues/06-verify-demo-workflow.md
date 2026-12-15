# 06 验证算力选型至结算回查的主验收链路

Type: task
Status: resolved
Blocked by: foundation/06, team-rental-history/05, compute-recommendations/03, compute-comparison/04, compute-offers/10, compute-offers/11, compute-offers/14

## 目标

沿用既定主验收口径，串起真实报价与直接添加成员后的团队申请及预算流程。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

现有功能的联调、地基种子数据使用和端到端验收。

## 验收标准

- [x] 用 AutoDL 与恒源云两家国内平台、同型号同卡数（单卡 RTX 3090 24GB）的人民币方案核对比价，至少一家实际自动采集可回查。
- [x] 使用已注册的种子账号直接添加成员，随后选型、申请、批准 100、打开官方入口并用模拟业务数据登记并确认 75。
- [x] 一次团队租借记录详情可查批准 100、确认 75、释放 25 及预算流水关联。

## 验收前置

依据 [ADR 0027](../../../docs/adr/0027-首版采用中国大陆平台和人民币.md) 与 [ADR 0028](../../../docs/adr/0028-首版外部平台采用AutoDL与恒源云.md)，首版外部平台为 AutoDL 与恒源云，两者均面向中国大陆、按小时以人民币计价。境外平台的采集适配器和非人民币记录已移除；此前的阶段验收提交仍可在版本历史中回查。

## 国内平台公开报价

两家方案均为单卡 NVIDIA RTX 3090 24GB、按量计费、人民币。2026-12-15 11:25（UTC+08:00）从验收机器对两家官方页面发起 HTTP GET，均返回 200。

| 平台 | 公开单价 | 规格与计费 | 来源 |
| --- | --- | --- | --- |
| AutoDL | 1.32 元/卡时（会员 95 折另计） | 24GB 显存；按小时计价，系统盘默认 30GB 另计 0.10 元/日 | [官网挂牌价](https://www.autodl.com/)、[计费说明](https://www.autodl.com/docs/price/) |
| 恒源云 | 1.71 元/卡时（青铜会员 9.5 折），价格上限 4.5 元/卡时 | 24GB 显存；按量计费精确到秒，实例自带 20GB 空间不另计 | [官方价格列表](https://gpushare.com/docs/getting-started/car/) |

- 必收项口径（ADR 0008）：10 小时租用按 1 个自然日计。AutoDL 记为必收项 0.10 元（系统盘），恒源云记为 0.00 元（自带 20GB 空间），两家报价因此都完整、都进入价格排名。
- 10 小时完整费用：AutoDL 13.30 元，恒源云 17.10 元，排名第一名是 AutoDL。
- 自动采集：`GpushareCollector` 读取恒源云用户文档价格表（服务端渲染、单价明文），经 `QuoteCollectionService` 登记为人民币报价并留下成功采集记录；AutoDL 官网价格由前端渲染、原始 HTML 无挂牌价，按 ADR 0011 以管理员登记维护。
- 官方租赁入口：AutoDL 算力市场页需登录后才可浏览实例（未登录返回登录页），公开验收只核对 302 跳转地址；恒源云云市场公开可访问。
- 两家卡价随活动浮动，登记时须同时记录核验时间与价格上限，按 ADR 0010 的报价有效期回查。

## 实网验收结果（2026-12-15）

- 采集：`GpushareCollector` 对 `https://gpushare.com/docs/getting-started/car/` 实网 GET 成功，解析出 RTX 3090 24GB 青铜档 1.71 元/时，登记为 CNY 报价，`GET /admin/collection-runs` 回查为 SUCCESS、平台恒源云，`GET /offers/{id}/quotes` 回查单价与来源地址一致。
- 比价：两家单卡 RTX 3090 24GB 人民币方案以 10 小时完整费用排名，AutoDL 13.30 元在前、恒源云 17.10 元在后，无待确认项。
- 主链路：种子账号直接添加成员 → 选型申请 100 → 批准 100 → 官方入口 302 → 模拟业务数据登记 75 → 确认 75 释放 25 → 详情回查批准 100、确认 75、释放 25 与 4 条预算流水。

## 测试证据

- `mvn -B test` 返回 `BUILD SUCCESS`，共 422 项，0 失败、0 错误、1 跳过（跳过的正是默认关闭的实网用例）。
- 实网用例 `DemoRentalWorkflowTest#verifiesDomesticPlatformsLive` 在 `-Dcomputenexus.live=true` 下通过（1 项，0 失败）。
- 解析单测 `GpushareCollectorTest` 4 项：读取青铜档单价、无该卡型行时失败、显存不符时失败、空页面失败。

## TDD 证据

- 红：`GpushareCollectorTest` 先于实现编写，覆盖「页面缺少该卡型行不得用别的卡型价格顶替」的边界；实网用例首跑因 AutoDL 首页为前端渲染、原始 HTML 无挂牌价而失败（`AutoDL 官网价格页缺少 RTX 3090 24GB 每小时人民币单价`），据此把自动采集改到服务端渲染的恒源云价格表。
- 绿：`GpushareCollectorTest` 4 项通过；`DemoRentalWorkflowTest#verifiesDomesticPlatformsLive` 实网通过；全量 422 项通过。
- 覆盖：采集成功路径、采集记录回查、两家人民币完整报价排名、批准 100 与 302 跳转、确认 75 释放 25、详情与预算流水回查。

## Answer

验收链路已按国内平台与人民币口径跑通：恒源云由 `GpushareCollector` 实网采集到 1.71 元/卡时并留痕可回查，AutoDL 以 1.32 元/卡时登记并由管理员补齐系统盘 0.10 元/日，两家 10 小时完整费用为 13.30 元与 17.10 元，AutoDL 排名第一。种子账号直接添加成员后，申请 100、批准 100、302 跳官方入口、登记并确认 75、释放 25，租借记录详情一次可查批准、确认、释放金额与 4 条预算流水。实网用例受网络影响，默认由 `-Dcomputenexus.live=true` 显式开启。