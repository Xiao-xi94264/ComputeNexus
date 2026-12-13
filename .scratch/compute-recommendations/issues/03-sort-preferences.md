# 03 按用户偏好排列匹配结果

Type: task
Status: resolved
Blocked by: foundation/06, compute-recommendations/02

## 目标

在满足必须条件的候选中，按用户的排序偏好稳定返回结果。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

推荐排序、结果展示、验收。

## 验收标准

- [x] 带优先型号和费用偏好发起请求，HTTP 响应的匹配结果遵循偏好顺序。
- [x] 费用偏好只在同币种内排序，同序号条件下重复请求仍可核对稳定顺序。

## Answer

实现提交：`f14917a`（实现排序偏好：解析校验与逐项比较排序）。票文件提交见本提交哈希。

部署步骤：本票分支 `compute-recommendations-03`（基于 `53f2d95` = 当前已集成且通过全量测试的 main）。合并后按既有 Spring Boot 方式部署；本票无新增迁移（`sort_basis` 列自 V18 起已预留），无手工步骤。

实现说明：

- 偏好结构沿用 01 票夹具：JSON 数组按用户给出的优先顺序逐项比较，支持 `GPU_MODEL`（优先型号）与 `LOWEST_TOTAL_COST`（较低预计总费用）。两项语义口径经用户确认：未知偏好类型整单 400 `INVALID_INPUT`（例 `[{"type":"HIGHEST_BENCHMARK"}]`），不静默忽略——忽略一条偏好等同于无视用户确认的优先顺序；GPU_MODEL 与方案型号名按去首尾空白后的精确相等匹配，「RTX 4090 D」不因前缀相同归入「RTX 4090」优先组。
- 拒绝口径与 02 票必须条件一致并扩及结构：偏好不是数组、项不是对象、未知字段（如 `direction`）、type 缺失或空白、GPU_MODEL 无非空白型号名、LOWEST_TOTAL_COST 携带 value 一律 400，零写入。显式 null 与未提供等价（沿用 02 票「显式 null 与未提供等价」口径）：`value:null` 视为未提供，`type:null` 按 type 缺失报错。
- 排序组件 `RecommendationSortPreferences`：`parse` + `comparator()` + `sortBasisFor`。费用偏好只比较同币种候选（异币种不做汇率换算、不做金额直接比价，交由后续偏好或稳定顺序）；全部偏好并列的同序位按方案编号升序（规格第 2 节与复核清单「总费用相同按方案编号排列」）。候选资格与用户条件完全不变：筛选仍按 02 票口径，排序只调整进入结果候选的顺序。
- 复用约定：发起选型与 04 票回答追问后的重新筛选共用同一比较器（组件无状态，候选以 `Candidate(型号名, 预计总费用, 币种, 方案编号)` 传入）。04 票尚未开工（main 上无回答接口），「追问补答后仍按原偏好排序」的 HTTP 验收随 04 票落地；本票已把排序收敛到单一组件作为结构性保证。
- 结果展示：每行结果筛选时写入排序依据（词汇表「排序依据」），详情按行返回——每条用户偏好一项（GPU_MODEL 含本行 `matched` 匹配结果，LOWEST_TOTAL_COST 含本行 `totalCost`/`currency` 比较键），末项 `STABLE_ORDER` 记录方案编号稳定顺序；该 JSON 形状为本票自定（展示性字段，不参与任何筛选或排序判定）。
- 回查同序：结果按偏好顺序落库，详情读取按结果编号升序返回，GET 与 POST 响应顺序一致；无偏好时保持原方案编号升序（02 票行为不变）。
- code-review（基准 `53f2d95`）：Standards 轴无硬违规；按判断项修正——`validQuote()` 更名为 `verifiedTwoHoursAgo()`（消除「返回布尔」的误读）、空白 type 改用专门错误信息、不可达的 switch 默认分支统一为抛错、删除与「调用方保证费用完整」矛盾的死防御分支、删除测试中的纯转发方法。Spec 轴补充 `RecommendationSortPreferencesTest` 3 条组件级测试，直接驱动比较器覆盖 HTTP 层无法构造的异币种并列场景（预算资格已强制全部候选同币种）。未改并说明：偏好类型保持字符串常量（与 `RecommendationConditions` 的既有风格一致）；测试 post/get 助手形状沿用 02 票夹具；票头 `Blocked by` 限定写法与本组其他票一致。

## TDD 证据

1. 首轮红灯：先写 `SortPreferenceOrderTest` 6 条验收并运行 `mvn -B -o test -Dtest=SortPreferenceOrderTest`，`Tests run: 6, Failures: 3`——偏好顺序未生效（`[7, 9, 8]` 非期望序列）、结果行无排序依据、未知偏好类型返回 201 非 400；确认偏好语义完全未解释（02 票遗留的原样保存行为）。
2. 绿灯：实现 `RecommendationSortPreferences` 解析与比较器并接入筛选流程后，同一命令 6/6 通过。
3. code-review 后按发现补组件级测试 3 条（异币种不做金额直接比价、同币种费用升序与编号并列、精确型号分组），本票 9/9：
   `mvn -B -o test -Dtest=SortPreferenceOrderTest` → 6/6；`mvn -B -o test -Dtest=RecommendationSortPreferencesTest` → 3/3。
4. 全量回归：`mvn -B -o clean verify` → `Tests run: 340, Failures: 0, Errors: 0, Skipped: 0`、`BUILD SUCCESS`（基线 331 + 本票 9）。
5. 验收覆盖（真实内嵌容器 + H2 + Flyway，真实注册登录与 HTTP，方案与报价直接写入迁移后的表）：
   - 两条偏好顺序产生预期差异：同三条候选，`[GPU_MODEL, LOWEST_TOTAL_COST]` 得 `[220, 230, 200]`（优先组在前、组内费用升序），`[LOWEST_TOTAL_COST, GPU_MODEL]` 得 `[200, 220, 230]`（费用主导）；两请求候选集合同为三条，资格不变。
   - 同币种费用排序正确：人民币候选按预计总费用升序；异币种（4.00 USD 名义更低）不进入预算内结果、不与人民币候选同列被直接比价（资格排除，非排序排除），组件级测试另证异币种并列时费用偏好不区分、退回方案编号稳定顺序。
   - 精确相等：偏好「RTX 4090」时「RTX 4090 D」不归入优先组，即使费用更低也按非优先组费用升序殿后；全部候选保留。
   - 同序位稳定：费用并列的两条候选按方案编号升序，重复请求两次与详情回查顺序一致。
   - 详情回查：GET `/api/v1/recommendation-requests/{编号}` 与 POST 响应按完全相同的偏好顺序返回结果。
   - 排序依据：每行结果携带逐项偏好匹配结果与稳定顺序的 JSON 数组；优先组行 `matched:true`、非优先组行 `matched:false` 且保留偏好原文。
   - 非法偏好与零写入：未知类型、非数组、项非对象、未知字段、type 缺失或空白、GPU_MODEL 无型号名或空白型号名、LOWEST_TOTAL_COST 带 value 共 10 类均 400 `INVALID_INPUT`，选型需求表零写入。
