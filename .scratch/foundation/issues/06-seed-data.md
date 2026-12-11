# 06 写入可重复加载的基础种子数据

Type: task
Status: resolved
Blocked by: foundation/05

## 目标

为 HTTP 验收提供真实持久化的账号、团队、负责人身份、项目和演示团队标记。

依据本轮确认的地基范围。

## 涉及文件范围

正式种子加载入口、基础种子数据、初始化和回读验收。

## 验收标准

- [x] 以项目的种子入口加载后，数据库查询可找到可登录账号、团队负责人关联和所属项目。
- [x] 用加载后的账号实际登录并通过所属团队权限验证，验收依赖库内真实记录。
- [x] 重复加载后，查询不会出现同一用户名或同一团队负责人关系的重复数据。

## Answer

实现提交：`6193871`（foundation-06: 加载可重复执行的基础种子数据）。

### 启用方式

- 正式入口：`FoundationSeedService.load(String demoPassword)`，整批加载在一个事务内完成。
- 启动方式（演示环境）：显式启用 demo profile 并给出外部密码，启动即加载，不需要额外脚本或接口：

  ```powershell
  $env:DEMO_SEED_PASSWORD = "<演示口令>"
  mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
  ```

  打包后等价于 `java -jar computenexus.jar --spring.profiles.active=demo`。
- 默认启动（不启用 demo profile）不注册 `DemoSeedRunner`，不写入任何演示账号。
- 配置项：`computenexus.seed.demo-password`，在 `application.yml` 中读环境变量 `DEMO_SEED_PASSWORD`，仓库内不保存明文。未配置或为空白时，入口在写库前失败（`IllegalStateException`，提示只指出配置项名，不回显凭据），不会留下半套数据。

### 种子数据范围

| 记录 | 内容 |
| --- | --- |
| 账号 | `demo-owner`（团队负责人）、`demo-member`（普通成员）、`demo-unjoined`（已注册未入队，个人用户）、`demo-admin`（平台管理员，`is_admin = TRUE`） |
| 团队 | `演示团队`，`owner_account_id` 指向 `demo-owner`，`simulated_business_data = TRUE` |
| 成员关系 | `demo-member` 在 `演示团队` 内一条 `ACTIVE` 记录；负责人不额外建成员关系，沿用 05 的「负责人身份独立于成员关系」 |
| 项目 | `选型比价演示项目`、`预算结算演示项目`，均归属 `演示团队` |

平台管理员与团队负责人是两个独立身份：`demo-admin` 不是 `演示团队` 的负责人，管理员标记也不参与负责人判定。密码一律由现有 `PasswordHasher`（PBKDF2）转哈希后落库，代码、SQL、日志中都没有明文凭据。

### 幂等与回滚

- 账号按用户名（不区分大小写）复用；团队按「名称 + 负责人」复用；项目按「名称 + 团队」复用；成员关系按「团队 + 账号」复用。重复加载只补齐缺失记录，四类记录的数量与编号不变。
- 同名账号已存在时保留其密码哈希与管理员标记，演示密码只用于本次新建的账号；重新加载不会重算既有账号的哈希。
- 为满足「不为去重给团队名称加唯一约束」，团队去重完全依赖入口内的复用查询（`ORDER BY id LIMIT 1` 取既有记录）；同名团队可以并存，本入口只认「同名 + 同负责人」这一条。
- 复用既有演示团队时只把 `simulated_business_data` 补成 TRUE；已存在的成员关系保持原状态，不把已退出或已移除的成员重新激活。
- 整批 `@Transactional`：账号、团队、成员关系、项目任一步失败，本批写入全部回滚。

### 迁移与 V1 兼容

- 新增 `V5__add_project_team_ownership.sql`：`project` 增加可空 `team_id` 与指向 `team(id)` 的外键。V1–V4 未改动。
- `team_id` 允许为空，因此 V1 写入的历史项目、以及只写项目名称的 `BackendSkeletonTest` 仍然可用；新种子项目一律带团队归属。
- 新增 `Project` 领域对象与 `ProjectRepository`（放在 `mapper`），未引入 Lombok 或新依赖。

### 已知边界

- 只写地基种子数据：不含真实平台报价、业务演示流水，也不提供成员添加接口，分别留给后续票。
- 并发同时加载不在防护范围：同一 JVM 内由启动器串行执行；多实例同时首次加载时，团队去重依赖复用查询而非数据库唯一约束，可能各自建出一个同名团队。

## TDD 证据

1. 首轮红灯（编译）：先写 6 个测试文件（含共享夹具）再运行 `mvn -B test -Dtest=FoundationSeedTest`，编译失败，`FoundationSeedService`、`DemoSeedRunner`、`TeamRepository.findFirstByNameAndOwnerAccountId` 找不到符号，共 22 处。
2. 次轮红灯（行为）：补 V5 迁移、`Project` 与 `ProjectRepository`、空的 `load()` 骨架和仅在 demo profile 注册的启动器后，Flyway 日志 `Successfully applied 5 migrations ... now at version v5`，`Tests run: 8, Failures: 4, Errors: 3`。失败点为：联查不到负责人账号（`Expected size: 1 but was: 0`）、团队编号查不到（`Incorrect result size: expected 1, actual 0`）、同名账号复用后账号数 `expected: 4L but was: 1L`、回滚用例与空密码用例 `Expecting code to raise a throwable`；唯一通过的是 `defaultStartupDoesNotWriteDemoSeedData`（默认启动本就不该有数据）。
3. 绿灯：实现可重复加载的账号/团队/成员关系/项目写入后，种子 6 个测试类 10/10 通过。
4. code-review 双轴审查后修复五处：① 不再新造「候选」术语，未入队账号改用票面用语 `demo-unjoined` 并注明属词汇表「个人用户」；② `reuseOrCreateMemberships` 更名 `reuseOrCreateMembership`，`reuseOrCreateProject` 改为 void（返回值原本无人使用）；③ 测试密码改为运行时 `UUID` 生成，仓库中不再出现可复用的固定口令，demo profile 用例改用 `@DynamicPropertySource` 注入；④ 三份重复的 `tableCount` 收敛为 `SeedFixtures.count`；⑤ 补两处证据：项目阶段失败的回滚用例（账号/团队/成员关系一并回滚）、既有演示团队标记为 FALSE 时复用同一条记录并补成 TRUE（含 `created_at` 不变）。
5. 修复后复跑：种子测试 10/10 通过；全量 `mvn clean verify` 41 测试通过、0 失败、0 错误（原 31：注册 4、登录 4、探活 4、公共组件 5、账号服务 1、团队初始化 6、权限 7；新增 10）。
6. 审查未采纳的建议：未为 V5 与 demo profile 补 ADR——两者都由本票票面直接指定（票面写明「新增 V5 迁移」「使用显式启用的 demo profile」），且 V2–V5 的同类结构迁移均无 ADR 先例；审查提出的并发重复加载风险已在「已知边界」记录。
