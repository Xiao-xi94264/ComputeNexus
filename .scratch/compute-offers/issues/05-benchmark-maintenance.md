# 05 维护专业评测

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/04

## 目标

录入可回查条件和结果的专业评测，并关联到已有 GPU 型号。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

专业评测维护、控制台、验收。

## 验收标准

- [x] 管理员录入专业评测后，查询可核对 GPU 型号、来源链接、测试任务、测试条件及评测结果。
- [x] 提交相同的评测唯一组合时，HTTP 返回 DUPLICATE_RECORD。

## Answer

实现提交：`6caaf0b`（compute-offers-05: 实现专业评测维护）。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/admin/benchmarks` | `gpuModelId`、`sourceUrl`、`testTask`、`testCondition`、`testResult` | 201，`Result` 包 `{benchmarkId, gpuModelId, sourceUrl, testTask, testCondition, testResult}` | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、404 `GPU_MODEL_NOT_FOUND`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |
| PUT | `/api/v1/admin/benchmarks/{benchmarkId}` | 同上，原位覆盖 | 200，同上结构 | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、404 `GPU_MODEL_NOT_FOUND` 或 `BENCHMARK_NOT_FOUND`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |

### 唯一组合与判重口径

- 组合为「来源链接 + GPU 型号 + 测试任务 + 测试条件」，对应 V8 的
  `uk_benchmark_source_model_task_condition`；编号由主键唯一保证。
- 应用内不先查后写：并发提交同一组合时，先查后写仍会让两条请求同时通过检查，
  判重交给唯一约束，冲突经 `DuplicateKeyException` 转 `409 DUPLICATE_RECORD`。
- 只改评测结果、不改组合，视为同一评测的重复提交，拒绝写入并保留原记录。
- 换 GPU 型号或换来源链接即属不同组合，可另行登记：同一测试任务与条件允许多份独立评测，
  用例也分别固定了「GPU 型号在组合内」与「来源链接在组合内」。

### 校验顺序与错误码

1. 门禁 `AdminAccessGuard`：未登录 401 `AUTH_REQUIRED`，无管理员权限 403 `FORBIDDEN`，先于入参校验。
2. 评测编号格式：400 `INVALID_INPUT`（更新入口）。
3. 文本字段（测试任务、测试条件、评测结果）与 GPU 型号编号：400 `INVALID_INPUT`。
4. 来源链接：422 `INVALID_SOURCE`，复用 04 的 `SourceLinkValidator`，不重复定义判定口径。
5. 引用的 GPU 型号是否存在：404 `GPU_MODEL_NOT_FOUND`。
6. 写入：唯一冲突 409 `DUPLICATE_RECORD`；更新时受影响行数为 0 → 404 `BENCHMARK_NOT_FOUND`。

### 验收证据（以数据库回查为准）

- 验收 1：`adminCreatesBenchmarkAndDatabaseKeepsAllFields` 录入后按编号回查
  `SELECT gpu_model_id, source_url, test_task, test_condition, test_result FROM benchmark WHERE id = ?`，
  五项与请求一致；`benchmarkIsLinkedToExistingGpuModel` 用 `benchmark JOIN gpu_model`
  取到关联型号名称 `NVIDIA H100`，证明外键指向本次登记的型号。
- 验收 2：`duplicateCombinationOnCreateIsRejected` 与
  `duplicateCombinationOnUpdateIsRejectedAndOtherRecordKept` 均得到 409 `DUPLICATE_RECORD`，
  且回查确认原记录未被覆盖、记录数不变。
- 更新验收：`adminUpdatesBenchmarkInPlace` 得到 200，编号不变、记录数仍为 1，旧测试条件在库中不再存在。

### 复用的既有件与边界

- 权限复用 `AdminAccessGuard.requireAdmin(HttpServletRequest)`；返回体复用 `Result`、`BizException`、`ErrorCode`。
- 表结构新增 `V8__create_benchmark.sql`，`V1`–`V7` 未改动；`benchmark.gpu_model_id` 外键指向 V6 的 `gpu_model`。
- `GpuModelRepository` 补 `findById`：04 的 Javadoc 已预留「按编号读取留给需要引用 GPU 型号的入口（5、6 票）」。
- 分层沿用 controller → service → mapper → domain/dto；mapper 命名为仓储类；未引入 Lombok 或新依赖。
- 只做本票两个写入口：未做专业评测列表与查询、删除，也未涉及平台登记、方案配置与报价。

### 已知边界

- 控制台与列表查询：规格第 4 节未给 `/admin/benchmarks` 的 GET 路径，本票按「维护」范围只落两个写入口，
  查询验收以数据库完成为准（与 04 的处理一致）。
- 术语表：工作树 HEAD 的 `GLOSSARY.md` 尚无「专业评测／测试任务／测试条件／评测结果」独立条目；
  这些条目目前只存在于主工作区未提交的改动中。为免与该未落库改动冲突，本票未改该文件；
  若那次改动最终未落库，需要单独补表。
- 判重按字面量比较：来源链接大小写或尾斜杠不同即视为不同组合。规格未规定 URL 归一化，
  本票不自行引入（归一化会合并可能确实不同的页面）。
- 404 优先级：更新先校验请求体与型号，再按受影响行数判断评测是否存在；
  未知评测 + 未知型号返回 `GPU_MODEL_NOT_FOUND`。规格第 4 节未规定优先级。
- 404 判定依赖受影响行数：当前只用 H2（`MODE=MySQL`），同值更新仍返回 1（承接 04 记录的边界）。
- 型号在存在性校验与写入之间被删除时，外键异常会落到 500；当前没有删除 GPU 型号的入口，
  不为不存在的路径另设错误码。
- 列宽 255／1024／2048 与 V8 一致，超长在服务层按 400 拒绝，不交给数据库报 500；规格未规定长度，
  按复核清单「SQL 与索引由实现阶段确定」自定。
- 畸形 JSON 仍走容器默认错误页；全局异常处理器不属本票范围。

## TDD 证据

1. 基线：在 `3db9b08` 的工作树跑 `mvn -B clean verify` → **73 个测试通过、0 失败、0 错误**，`BUILD SUCCESS`。
2. 红灯一（结构未建）：先写 `BenchmarkMaintenanceTest`（真实内嵌容器 + 真实 H2 + Flyway + `RANDOM_PORT`；
   用 foundation/06 的 `FoundationSeedService.load` 写入演示账号，经 `POST /api/v1/auth/login` 取真实会话 Cookie；
   演示密码运行时随机生成），运行 `mvn -B test -Dtest=BenchmarkMaintenanceTest` →
   `Tests run: 13, Errors: 13`，全部为 `Table "BENCHMARK" not found`：`@BeforeEach` 清理阶段即缺表，
   红灯落在本票要建的表上，不是编译失败。
3. 红灯二（入口未建）：只补 V8 迁移、不写应用代码，再跑同一命令 →
   `Tests run: 13, Failures: 13`，断言为 `expected: 201/400/403/404/409/422`、`but was: 404`（入口未建立），
   说明用例验的是接口行为而非编译产物。
4. 绿灯：补 `ErrorCode.BENCHMARK_NOT_FOUND`、`Benchmark`、`BenchmarkRepository`、`GpuModelRepository.findById`、
   `BenchmarkRequest/Response`、`BenchmarkMaintenanceService`、`AdminBenchmarkController` 后 →
   `Tests run: 13, Failures: 0, Errors: 0`。
5. code-review 双轴审查本票 10 个文件（相对 `3db9b08`）：
   - Standards：2 项硬性（`GLOSSARY.md` 未登记新术语；票缺 Answer/TDD）与若干判断项（服务私有校验助手、
     控制器形状、测试夹具与 04 同形重复；`findById` 返回整实体；编号按字符串传输）。
     已修：`findById` 的参数构造由 `Map.of` 改为 `MapSqlParameterSource`，与同类写法一致；
     并去掉文件末尾换行改动造成的纯噪声 diff。未采纳：术语表按上文边界处理；
     两处私有助手与控制器形状在只有两个入口时提取共享件属过早抽象；测试夹具抽公共基类需改 04 已通过的用例，
     超出本票路径范围；`findById` 返回实体是为 6 票方案配置引用型号名称预留。
   - Spec：验收要求均已覆盖，无遗漏；范围外新增为 400 `INVALID_INPUT` 与列宽上限
     （依据复核清单的共用约定与「SQL 与索引由实现阶段确定」），已在接口表与边界中明示；
     可疑项为 URL 字面量判重、404 优先级、型号并发删除的外键异常，均记入已知边界。
6. 修复后复测：`mvn -B clean verify` → **86 个测试通过、0 失败、0 错误**，`BUILD SUCCESS`（基线 73 + 新增 13）。
