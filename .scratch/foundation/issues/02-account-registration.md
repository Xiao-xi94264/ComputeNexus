# 02 注册使用唯一用户名的账号

Type: task
Status: resolved
Blocked by: foundation/01

## 目标

允许通过账号注册创建之后登录和团队添加所使用的账号。

依据本轮确认的地基范围。

## 涉及文件范围

账号注册入口、账号持久化、用户名唯一约束、验收。

## 验收标准

- [x] 通过注册 HTTP 调用创建账号，数据库按用户名查询只有一条持久化记录。
- [x] 再次使用相同用户名注册时 HTTP 返回拒绝，查询仍只有原账号。

## Answer

实现提交：`e7f25bd`（foundation-02: 实现唯一用户名账号注册）。

- 接口：`POST /api/v1/auth/register`，请求字段 `username`、`password`；成功返回 HTTP 201 + `Result(code="0")`，响应 data 仅含账号编号 `id` 与 `username`，不含密码、盐或哈希。
- 持久化：新增 `V2__create_account.sql`，建 `account` 表，`username_normalized` 生成列（`UPPER(username)`）+ 唯一约束 `uk_account_username_normalized` 兜底判重（不区分大小写），保留 V1 迁移不动。
- 密码：`PasswordHasher`（common 包）用 JDK PBKDF2WithHmacSHA256，盐 16 字节、迭代 600000、密钥 256 位，存储格式 `pbkdf2sha256:<iterations>:<salt>:<hash>`，`verify` 供 foundation/03 复用校验；`MessageDigest.isEqual` 常数时间比较。
- 判重：service 先按用户名（不区分大小写）查库判重，数据库唯一约束捕获 `DuplicateKeyException` 兜底转 409；命中唯一约束返回 HTTP 409 + `Result(code="409")`。
- 输入校验：空用户名/空密码（含去首尾空格后为空）与超长（>255 字符）返回 HTTP 400；响应和日志均不含密码、盐、哈希。
- 分层：controller / service / mapper（Spring Data JDBC Repository）/ domain / dto / common，复用 `Result`/`ErrorCode`/`BizException`，无 Lombok。

## TDD 证据

1. 红灯：先写 `AccountRegistrationTest`（3 个集成用例，注册成功、大小写变体重复 409、空用户名/空密码 400），尚无 V2 迁移与实现，`mvn test -Dtest=AccountRegistrationTest` 报 `Table "ACCOUNT" not found`（BadSqlGrammarException，H2 错误码 42102），Tests run: 3, Errors: 3。
2. 绿灯：新增 V2 迁移 + domain/dto/mapper/service/controller 全套最小实现，全量 `mvn clean verify` 12 测试通过。
3. code-review 审查后修复两处：① 消除重复错误消息字符串并补用户名/密码长度上限（>255 返回 400 而非 DB 500）；② 补数据库唯一约束兜底路径覆盖——集成测试 `databaseUniqueConstraintBackstopRejectsCaseInsensitiveDuplicate`（直接 INSERT 大小写变体验证唯一约束生效）+ 单元测试 `AccountServiceTest`（Mockito 确定性覆盖 `DuplicateKeyException → 409` 分支）。
4. 全量 `mvn clean verify`：14 测试通过（AccountRegistrationTest 4 + BackendSkeletonTest 4 + CommonComponentsTest 5 + AccountServiceTest 1），零失败。
