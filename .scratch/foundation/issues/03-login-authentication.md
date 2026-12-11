# 03 登录并识别已注册账号

Type: task
Status: resolved
Blocked by: foundation/02

## 目标

让后续功能能在 HTTP 请求中识别当前用户并检查其登录状态。

依据本轮确认的地基范围。

## 涉及文件范围

登录入口、鉴权和身份读取、登录失败验收。

## 验收标准

- [x] 凭已注册账号完成登录，携带取得的凭据调用受保护入口能识别到对应账号。
- [x] 无凭据、凭据无效或凭错误信息登录时，HTTP 返回认证失败，无法访问受保护数据。

## Answer

实现提交：`a4e8565`（foundation-03: 实现账号登录与当前身份读取）。

- 接口：`POST /api/v1/auth/login` 接收 `username`、`password`，成功返回 HTTP 200 + `Result(code="0")`，data 仅含 `id`、`username`；`GET /api/v1/auth/me` 从服务端会话识别身份，成功返回同样的两个字段，失败返回 HTTP 401 + `Result(code="401")`。
- 凭据校验：`AccountService.authenticate` 复用 `AccountRepository.findByUsernameIgnoreCase` 与 `PasswordHasher.verify`；用户名与密码沿用 02 的 `trim` 规则；哈希格式与 V2 迁移未改动。账号不存在与密码错误统一返回 401 且提示完全一致；账号不存在时也执行一次同等开销的哈希，避免用响应时间判断账号是否存在。
- 会话：采用 Servlet `HttpSession` 与容器生成的 `JSESSIONID` Cookie。仅在密码校验通过后建立登录态；无会话时新建，已有会话时调用 `changeSessionId()` 更换会话 ID。会话只保存账号编号 `computenexus.accountId`，`/me` 再按编号回查账号，不接受请求参数或请求头自带身份。
- Cookie：`application.yml` 显式设置 `server.servlet.session.cookie.http-only=true`；`secure` 由 `SESSION_COOKIE_SECURE` 控制，默认 `false`，HTTPS 部署设为 `true`。
- 错误处理：沿用 `Result` 与 `ErrorCode.UNAUTHORIZED`。登录失败、缺失请求体、无 Cookie、无效 Cookie、失效会话均返回 401；响应与日志不含密码、哈希、盐或会话凭据。
- 范围：只做登录、凭据校验和当前账号读取；团队初始化、负责人身份与角色授权未涉及。

## TDD 证据

1. 红灯：先写 `LoginAuthenticationTest`（4 个真实 HTTP 集成用例：登录后 `/me`、失败统一 401、无/无效/失效会话、会话 ID 更新），尚有 `POST /login` 与 `GET /me`。`mvn test -Dtest=LoginAuthenticationTest` 得到 Tests run: 4, Failures: 4, Errors: 0；三个用例在断言处实际收到 HTTP 404（路由不存在），第四个因登录 404 未下发 `Set-Cookie` 导致会话 ID 为 null。最初测试客户端 `TestRestTemplate` 在流式 POST 收到 401 时抛 `cannot retry due to server authentication, in streaming mode`，改用 JDK `HttpClient` 后测得上述真实 404 红灯。
2. 绿灯：实现 `LoginRequest`、`AccountResponse`、`AccountService.authenticate/findById`、`AuthController.login/me` 与会话建立逻辑后，`LoginAuthenticationTest` 4/4 通过；使用真实 H2/Flyway 与 RANDOM_PORT 内嵌容器，覆盖用户名大小写变体、与注册一致的首尾空格处理、统一 401、无/无效/失效会话及 `changeSessionId()`。
3. code-review 后修复三处：① 账号不存在时补一次等效哈希，消除时间旁路；② 登录请求体改为 `required = false`，缺失请求体也走统一 401 返回体；③ 删除与 `AccountResponse` 同形的 `RegisterResponse`，注册与登录共用账号公开字段 DTO。
4. 全量 `mvn clean verify`：18 测试通过（LoginAuthenticationTest 4 + AccountRegistrationTest 4 + BackendSkeletonTest 4 + CommonComponentsTest 5 + AccountServiceTest 1），0 失败、0 错误；修复后复跑仍为 18 通过。
