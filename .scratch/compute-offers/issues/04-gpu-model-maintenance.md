# 04 维护 GPU 型号与官方规格

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/02

## 目标

管理员从厂商官方来源逐条维护 GPU 型号参数。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

GPU 型号维护、控制台、验收。

## 验收标准

- [x] 通过 GPU 型号管理接口新建或更新参数，数据库保留型号及厂商官方来源链接。
- [x] 来源不合规时 HTTP 返回 INVALID_SOURCE，原型号记录未被覆盖。

## Answer

实现提交：`0051427`（compute-offers-04: 实现 GPU 型号与官方来源维护）。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/admin/gpu-models` | `name`、`parameters`、`sourceUrl` | 201，`Result` 包 `{gpuModelId, name, parameters, sourceUrl}` | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |
| PUT | `/api/v1/admin/gpu-models/{gpuModelId}` | 同上，原位覆盖 | 200，同上结构 | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、404 `GPU_MODEL_NOT_FOUND`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |

### 来源判定口径（开工前已确认）

规格第 4 节只规定 `422 INVALID_SOURCE`，未定义判定规则；ADR 0009、词汇表与全仓代码均无域名清单或 URL 校验先例，因此本票按确认的口径只做结构校验，实现集中在 `common/SourceLinkValidator`：

- 必须非空，长度不超过 1024（与 V6 `source_url VARCHAR(1024)` 一致）；
- 不含任何空白（含首尾空白，不做 trim，避免把粘贴残留写进来源字段）；
- 能解析为绝对 URI，scheme 限于 `http` 或 `https`，必须有主机名，不含用户信息；
- 不判断域名归属，**未引入厂商域名白名单**；来源是否确为厂商官方页面由管理员核验。

名称最多 255、参数最多 2048，与 V6 列宽一致，超出按 `400 INVALID_INPUT` 拒绝，不交给数据库报 500。必填缺失时名称、参数返回 `400 INVALID_INPUT`，来源缺失返回 `422 INVALID_SOURCE`（来源有独立错误码，按来源问题归类）。

### 复用的既有件与边界

- 门禁复用 `AdminAccessGuard.requireAdmin(HttpServletRequest)`，在请求体校验与写入之前调用；未登录 401 `AUTH_REQUIRED`、普通成员与仅有负责人身份 403 `FORBIDDEN`，均不写入。
- 表结构直接复用 V6 的 `gpu_model`，未新增迁移，V1–V7 未改动；唯一约束仍由 `uk_gpu_model_source_url` 保证。
- 分层沿用 controller → service → mapper → domain/dto：`AdminGpuModelController`、`GpuModelMaintenanceService`、`GpuModelRepository`、`GpuModel`、`GpuModelRequest`、`GpuModelResponse`。未引入 Lombok 或新依赖。
- 判重不在应用内先查后写：插入/更新撞唯一索引时由 `NamedParameterJdbcTemplate` 把冲突翻译成 `DuplicateKeyException`，服务层转为 `DUPLICATE_RECORD`。仓储因此用显式 SQL 而非派生 `save`——派生仓储会把唯一冲突包成 `DbActionExecutionException`，只能得到 500（本次红灯实测）。
- 更新以受影响行数为 0 判断 404，不额外查询；校验先于写入，被拒时原记录不会被 UPDATE 碰到。
- 只做本票两个写入接口：未做 GPU 型号列表/查询、删除，也未涉及专业评测（留给 2-5）、方案配置（2-6）与报价登记。

### 共享错误码与并行票

`ErrorCode` 新增三个常量：`INVALID_SOURCE`（422）、`DUPLICATE_RECORD`（409）、`GPU_MODEL_NOT_FOUND`（404）；既有的数字通用码、`ADMIN_*`、`DEMAND_*` 均保持原样。

与 2-3 的合并核对（按分支实查，非推测）：

- `compute-offers-03` 分支（`6c56123`）已在 `OFFER_NOT_FOUND` 之后自行声明 `INVALID_SOURCE("INVALID_SOURCE", 422)`，与本票声明的 code 与 httpStatus 完全一致，但插入位置不同。两处插入互不重叠，`git merge` 可能不报冲突却留下**重复枚举常量**，合并后必须只保留一个，并合并两侧注释（2-3 写明平台/型号/方案/报价/入口共用，本票写明判定由 `SourceLinkValidator` 提供）。
- `DUPLICATE_RECORD` 为 2-3 未使用（其平台判重用 `PLATFORM_EXISTS`），无冲突。
- 来源校验实现也不一致：2-3 在 `PlatformRegistrationService.requireCompliantSourceUrl` 内先 `trimToNull` 再校验（接受首尾空白），本票 `SourceLinkValidator` 拒绝任何空白。合并时应收敛到同一处实现（`SourceLinkValidator` 已按可复用写法提供），并统一空白口径；本票选择严格拒绝，理由见上文。

### 审查处置

- 已修：`INVALID_SOURCE` 注释原把适用范围写成「算力租赁方案」，改为注明 GPU 型号与平台登记共用、判定由 `SourceLinkValidator` 提供；`DUPLICATE_RECORD` 注释「唯一组合」改为「唯一约束（来源链接）」。
- 已修：来源校验原先 trim 后校验，与「无空白」口径冲突；改为严格拒绝任何空白，并补首尾空白、纯空白三个用例。
- 未采纳：编号解析与 `OfferQueryService` 同形（第 3 份副本）——02 已记录抽取会新增比重复更大的共享面，本票沿用；畸形 JSON 落容器默认错误体——全局异常处理器不属本票（02 同样记录留待该票）。
- 未改：工作树 HEAD 的 `GLOSSARY.md` 尚无「GPU 型号/GPU 参数/来源链接/编号/名称」独立条目（这些条目只存在于主工作区未提交的改动中）。本票未改该文件，术语用法与规格正文一致；若主工作区那次改动未落库，需要单独补表。

### 已知边界

- 更新时「编号不存在」与「来源不合规」同时出现返回 422：校验先于存在性判断，不为 404 增加一次读查询。
- 404 依赖数据库返回的受影响行数；项目当前只用 H2（`MODE=MySQL`，未开启 `useAffectedRows`），同值更新仍返回受影响行数 1。换用其它驱动前需复核该判定。
- 新建不返回 Location 头，未做并发同名不同来源的额外约束（规格只要求来源链接唯一）。

## TDD 证据

1. 基线：开工前在工作树跑 `mvn -B clean verify`，62 个测试通过、0 失败、0 错误（Flyway 已到 v7）。
2. 首轮红灯（行为）：先写 `GpuModelMaintenanceTest`（真实内嵌容器 + 真实 H2 + Flyway，`RANDOM_PORT`；用 foundation/06 的 `FoundationSeedService.load` 写入演示账号，密码运行时随机生成，经 `POST /api/v1/auth/login` 取真实会话 Cookie），运行 `mvn -B test -Dtest=GpuModelMaintenanceTest`：`Tests run: 11, Failures: 11`，断言全为 `expected: 201/401/403/422 but was: 404`——入口未建立，红灯落在验收行为上，不是编译失败。
3. 部分绿灯后暴露真实缺陷：补 `ErrorCode` 三码、`SourceLinkValidator`、`GpuModel`、`GpuModelRepository`（派生 `save`）、`GpuModelMaintenanceService`、`AdminGpuModelController` 后，11 个用例中 9 个通过，两个重复来源用例得到 `expected: 409 but was: 500`；日志显示 `DbActionExecutionException` 包裹 `JdbcSQLIntegrityConstraintViolationException`。改为显式 SQL 仓储（`NamedParameterJdbcTemplate`）后冲突被翻译为 `DuplicateKeyException`，11/11 通过。
4. 绿灯：`mvn -B test -Dtest=GpuModelMaintenanceTest` → `Tests run: 11, Failures: 0, Errors: 0`。
5. code-review 双轴审查本票 9 个文件：Standards 轴 2 处措辞/口径问题（`ErrorCode` 两处注释）已改；1 处坏味判断题（编号解析第 3 份副本）按 02 先例保留；Spec 轴 4 处偏差中，「来源校验先 trim」改为严格拒绝空白并补 3 个用例（含纯空白），长度与编号校验属防 500 的必要补充，畸形 JSON 与 404/422 优先级按上文边界记录。术语表缺项属本票未改文件，按上文记录。
6. 修复后复跑：`mvn -B clean verify` **73 个测试通过、0 失败、0 错误**（原 62 + 新增 11），注册、登录、权限、种子、公开方案、采集记录门禁与迁移测试全部保持通过。
