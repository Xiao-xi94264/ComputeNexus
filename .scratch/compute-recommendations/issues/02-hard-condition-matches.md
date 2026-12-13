# 02 按必须满足的条件筛选

Type: task
Status: resolved
Blocked by: foundation/06, compute-recommendations/01, compute-comparison/05, compute-offers/13

## 目标

发起选型需求并给出满足配置和预算等必须条件的候选。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

选型请求、硬条件筛选、结果展示、验收。

## 验收标准

- [x] 明确提交最低配置和预算后，响应里的匹配候选全部符合已确认的必须条件。
- [x] 报价已过期或入口未确认可用的方案不会出现在预算内推荐中。

## Answer

实现提交：`f4e41a2`（实现按必须条件与预算筛选推荐结果）、`01fa719`（code-review 修复：补录词汇、复用预算口径、收紧条件与迁移）。票文件提交见本提交哈希。

部署步骤：本票分支 `compute-recommendations-02`（基于 `ad6ea11` = 集成基线，即上一组已通过全量测试的 main）。合并后按既有 Spring Boot 方式部署；Flyway 执行 `V18__create_recommendation_result.sql` 建推荐结果表（V17 留给并行的 8-2，本票不占用），无手工步骤。

实现说明：

- 入口 `POST /api/v1/recommendation-requests`，201 返回选型需求编号、状态、已保存条件与本次筛选结果。身份只取服务端会话：未登录、会话无效或会话指向已删除账号返回 401 + `AUTH_REQUIRED`，不读取、不写入任何需求。创建后立即按 4-1 的本人查询路径读回，POST 与 `GET /api/v1/recommendation-requests/{编号}` 返回同一结构（新增 `recommendationResults`），本人范围、他人与管理员一律 404 的规则沿用 01 票。
- 筛选口径（全部同时满足才进入预算内推荐）：有效报价（`QuoteStatus.VALID`，历史报价与待核验报价不参与）；完整预计总费用（`estimatedTotalCost` 非空，缺费方案不参与）；官方租赁入口已确认可用（尚未确认可用与已确认失效不参与）；同币种且预计总费用不超过预算；必须条件已确认满足。
- 复用：费用估算沿用 `CostEstimateService`（按卡默认取方案卡数，时长与用量校验沿用 01、02 票）；预算判断从 `OfferComparisonService` 提取为 `BudgetEligibility`，方案对比与 AI 推荐共用同一「同币种 + 完整费用 + 小于等于预算」口径，对比接口响应与行为不变；入口地址可见性复用 `OfferQueryService.publicRentalEntryUrl` 的重载。
- 必须条件结构沿用 01 票夹具：`gpuCount`（指定卡数，按词汇表「指定卡数」取精确相等）、`maxTotalCost`（不超过预算币种下的预计总费用）、`minGpuMemoryGb` / `minCpu` / `minMemory` / `minStorage`（自由文本条件，无法核实）。显存接受数值或「24GB」写法；未列出的条件字段一律 400 `INVALID_INPUT`，不静默忽略——忽略一条用户提出的必须条件等同于自动放宽。
- 无法核实的必须条件（3-3 已确认：自由文本配套配置的 CPU、内存、存储要求为 UNDETERMINED；显存同样只有 `gpu_model.parameters` 自由文本，没有结构化字段）：按用户确认口径保留原条件，返回 201 + `NO_MATCH`、结果为空，不把无法核实当作达标证据，也不自动放宽。同一请求同时缺时长或预算时，按规格第 2 节先进入 `PENDING_INPUT`（输入完整性优先），04 票补答后重新判断。
- 缺租用时长或预算金额与币种时无法判断预计总费用与预算：保存为 `PENDING_INPUT`，不产生结果；追问记录与回答接口留给 04 票。排序偏好按提交结构原样保存、不解释；结果按方案编号升序稳定排列，偏好排序留给 03 票。无匹配原因、未满足项与备选差距留给 05 票，结果行的未满足项等列已按规格第 3 节预留、本票留空。
- 存储：`recommendation_result` 保存本次使用的方案、报价、预计总费用、币种与状态；同一需求、同一方案、同一报价组合唯一，重复调用不会写入重复候选；记录时间不设默认值，漏写直接失败。回查展示的是当次筛选快照，并附带读取时的入口状态；入口后来失效时不再给出可跳转地址。
- 自定口径：时长按 `DECIMAL(10, 2)` 限制至多两位小数与八位整数，预算金额限制十位整数，超出返回 400，避免库内静默四舍五入；条件与偏好超列宽同样 400，不截断用户原文。金额与币种成对、金额大于 0、币种非空白沿用 05 票已确认口径。
- code-review（基准 `ad6ea11`）：Standards 轴 1 项硬违规（推荐结果等术语未补录词汇表）已补；另修预算口径重复、条件字段清单双处维护、不可达的空请求判空、V18 冗余索引与唯一约束注释矛盾；Spec 轴「显存只收 JSON 数字」已改为同时接受文本写法。未改并说明：读写仓储分开（保留 01 票「没有越权读取入口」的性质，本票不把写入并回只读接口）；`unreadableBody` 与既有入口同形（沿用 01 票「留待全局异常处理器票统一」）；结果表预留列与单值状态枚举（规格第 3 节要求，05 票补备选状态）；卡数精确相等（词汇表用词为「指定卡数」，最低显存才是「最低」语义）。

## TDD 证据

1. 首轮红灯（存储缺失）：先写 `HardConditionMatchTest` 5 条验收并运行 `mvn -B -q -o test -Dtest=HardConditionMatchTest`，`Tests run: 5, Failures: 0, Errors: 5`，根因 `JdbcSQLSyntaxErrorException: Table "RECOMMENDATION_RESULT" not found`（测试夹具清理阶段即失败），确认推荐结果表与写入路径缺失。
2. 加 V18 迁移后复跑，转成行为红灯：`Tests run: 5, Failures: 5, Errors: 0`，4 例 POST 返回容器默认 404（`path":"/api/v1/recommendation-requests"`，期望 201），1 例匿名请求未按 401 拒绝，确认接口尚未实现。
3. 绿灯：补提交服务、条件解析、写入与读取仓储、控制器后，同一命令 5/5 通过；`mvn -B -o clean verify` 264 测试通过（基线 259 + 本票 5）。
4. code-review 后按发现补测 3 条（总费用上限边界、缺时长与无法核实条件的优先级、入口失效后的快照与地址隐藏），本票 8/8、全量 267/267 通过：
   `mvn -B -o test -Dtest=HardConditionMatchTest` → `Tests run: 8, Failures: 0, Errors: 0`
   `mvn -B -o clean verify` → `Tests run: 267, Failures: 0, Errors: 0, Skipped: 0`、`BUILD SUCCESS`
5. 验收覆盖（真实内嵌容器 + H2 + Flyway，真实注册登录与 HTTP，数据直接写入迁移后的表）：
   - 同一预算与卡数下并列 8 条方案：唯一同时具备有效报价 210.00 CNY、完整费用、已确认入口且满足卡数的方案进入结果；超预算、卡数不符、入口未确认、入口失效、历史报价、异币种、必收项缺失、待核验报价 8 类全部排除；响应含费用的每次筛选依据与当前入口状态。
   - 必须条件 `maxTotalCost`：上限 200.00 对 210.00 判无匹配，上限 210.00 边界含等于进入结果。
   - 无法核实条件：`minGpuMemoryGb`（数字 24 与文本「24GB」）、`minCpu`/`minMemory` 均返回 201 + `NO_MATCH`、结果为空，`mustSatisfyConditions` 原样回查，推荐结果表零写入。
   - 缺时长、缺预算、两者都缺：均为 201 + `PENDING_INPUT`、结果为空、零写入；缺时长且含显存要求时仍先按待补充（输入完整性优先）。
   - 非法入参与匿名：空白内容、预算金额与币种不成对、金额 0、币种空白、时长 0、卡数 0 与非整数、总费用上限为负、条件不是对象、请求体非法 JSON 均 400 `INVALID_INPUT`；匿名 401 `AUTH_REQUIRED`；全部零写入。
   - 归属与回查：需求 `account_id` 为当前账号，结果行保存方案、报价与 210.00；本人 GET 返回同一条结果；他人与管理员 GET 同一编号均 404 `DEMAND_NOT_FOUND`。
   - 稳定顺序：无排序偏好时两条候选按方案编号升序，重复提交顺序一致。
   - 入口失效后回查：仍返回当次筛选结果（状态 `MATCHED`），入口状态显示 `CONFIRMED_INVALID` 且响应不含 `rentalEntryUrl`。
