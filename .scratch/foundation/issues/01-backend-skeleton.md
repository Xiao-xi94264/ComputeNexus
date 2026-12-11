# 01 建立可运行的后端工程骨架

Type: task
Status: resolved
Blocked by: none

## 目标

提供后端启动、数据库连接和迁移入口，作为之后所有 API 验收的真实运行基础。

依据本轮确认的地基范围。

## 涉及文件范围

后端工程入口、运行配置、数据库连接与迁移入口、启动验收。

## 验收标准

- [x] 启动后端后，一次 HTTP 探活请求返回成功。
- [x] 执行基础迁移后，通过数据库查询能确认迁移记录，并通过既有连接读取项目数据。

## Answer

实现提交：`16ae8bd`（foundation-01: 建立可运行的后端工程骨架）。

- 技术栈：Java 17 + Spring Boot 3.2.5 + H2 + Flyway + Spring Data JDBC + JUnit 5。
- 探活：`GET /actuator/health` 与自定义 `GET /api/v1/health` 均返回成功。
- 迁移：Flyway `V1__init.sql` 建立 `project` 骨架表，`flyway_schema_history` 可查。
- 读项目数据：`JdbcTemplate` 通过既有数据源连接读写 `project`。
- 公共组件：`Result` / `ErrorCode` / `BizException` / `ClockProvider`（`common` 包）。
- 分层：`controller / service / mapper / domain / dto / common` 六层目录已建立（`.gitkeep` 占位，`controller`/`common` 已有代码）。
- `mvn clean verify` 零失败，共 9 个测试通过。

## TDD 证据

1. 公共组件（`CommonComponentsTest`）：先写 5 个失败测试，编译红灯（类不存在）；实现 `Result`/`ErrorCode`/`BizException`/`ClockProvider` 后转绿，5/5 通过。
2. 集成验收（`BackendSkeletonTest`）：先写 3 个失败测试。红灯阶段暴露真实细节——H2 `MODE=MySQL` 下 Flyway 表名为小写 `flyway_schema_history`，修正 SQL 表名引用后转绿；后补充 `/api/v1/health` 用例，最终 4/4 通过。
3. 全量 `mvn clean verify`：9/9 通过，零失败。
