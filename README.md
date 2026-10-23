# Java 后端每日一问：QQ 官方 C2C + Webhook

每天通过 QQ 官方机器人，向已登记的单聊用户推送 Java 后端面试题。支持题库预览、用户登记和可选的 LLM 润色；润色失败时使用原题。

项目使用 Java 17、Spring Boot 3.2.12、MyBatis-Plus 3.5.7、MySQL Connector/J 8.3.0 和 Lombok 1.18.36，不依赖 QQ SDK、AI 框架或额外的调度平台。

首次启动默认监听 `127.0.0.1:8080`，使用 mock 模式，定时任务、LLM 和调试接口均关闭。真实主动推送需要账号具备相应权限、双方已建立好友关系，且用户允许接收主动消息。用户登记成功只说明机器人见过该用户。

## 1. 环境准备与构建

本地需要 JDK 17（含 SunEC）、Maven 3.6.3+、MySQL 8.0.16+ 和 Redis 6/7。MySQL 版本要求来自表中的 CHECK 约束。

在项目根目录执行：

```powershell
java -version
mvn -version
mvn clean test
mvn package
```

先确认 `mvn -version` 显示的也是 Java 17。构建生成 `target/java-interview-agent-1.0.0.jar`。默认测试会模拟外部依赖，不需要 QQ/LLM 凭证，也不会访问真实 QQ。

## 2. 创建数据库

用有建库权限的账号登录 MySQL，按提示输入密码：

```text
mysql -h 127.0.0.1 -P 3306 -u root -p
```

在启动应用前执行以下 SQL，并替换示例密码：

```sql
CREATE DATABASE IF NOT EXISTS interview_agent
  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER IF NOT EXISTS 'interview_agent'@'localhost'
  IDENTIFIED BY 'replace-with-local-password';
GRANT SELECT, INSERT, UPDATE, CREATE ON interview_agent.*
  TO 'interview_agent'@'localhost';
```

如果账号已经存在，`CREATE USER IF NOT EXISTS` 会保留原密码。远程连接时，按实际来源主机创建账号并授权，数据库端口不要直接开放到公网。

应用启动时，Spring Boot 依次执行 `schema.sql` 和 `data.sql`。`IF NOT EXISTS` 会保留已有表；种子 ID 已存在时，脚本只将 ID 赋回原值，保留题干和答案。推送记录也会保留。脚本不负责升级旧表结构，结构变更需要另做迁移。

首次启动后执行下面的查询，再正常停止、重启应用，比较两次结果：

```sql
USE interview_agent;
SELECT COUNT(*) AS question_count FROM question;
SELECT category, COUNT(*) AS total FROM question GROUP BY category;
SELECT COUNT(*) AS record_count FROM push_record;
SHOW INDEX FROM push_record;
```

如果没有自行增加题目，两次查询都应得到 30 条：JVM、集合、并发、Spring、MySQL、Redis 各 4 条，网络和算法各 3 条。重启前的业务记录应仍然存在。

## 3. Redis 与 AOF

让 Redis 只监听本机或受控内网，并启用 AOF：

```conf
appendonly yes
appendfsync everysec
maxmemory-policy noeviction
```

使用容器时可参考下面的命令。验证记录中未执行这组命令。

```text
docker run -d --name interview-redis -p 127.0.0.1:6379:6379 -v interview-redis-data:/data redis:7.4.2 redis-server --appendonly yes --appendfsync everysec --maxmemory-policy noeviction
docker exec interview-redis redis-cli PING
```

AOF everysec 在故障时仍可能丢失最近的写入，需要配合持久卷和备份。登记用户的 Set 虽然没有 TTL，仍可能因误删、淘汰或未持久化重启而丢失。应用不会从推送记录中自动恢复登记名单。

| Redis key | 内容与过期方式 |
| --- | --- |
| `qq:known_users:{appId}` | 机器人见过的用户 Set，无 TTL |
| `pushed:question:{appId}:{userOpenid}` | 题目 ID → 成功确认 Unix 毫秒的 ZSET；8 天空闲 TTL |
| `qq:access_token:{appId}` | AccessToken，TTL 为 expires_in − 60 秒 |
| `qq:processed_event:{appId}:{eventIdentity}` | 回调处理标记，默认 24 小时 |

每次取题前，应用删除 `score <= now − 168h` 的成员，再排除窗口内已经成功发送的题目。数据库中的最近成功记录也会参与检查，并补回 Redis 漏写的历史。Redis 不可用时，本轮推送停止。

## 4. 本地运行（mock）

下面使用 PowerShell。使用 Bash 时，将环境变量写法改为 `export NAME=value`，`curl.exe` 改为 `curl`。

```powershell
$env:DB_URL = 'jdbc:mysql://localhost:3306/interview_agent?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=UTF-8'
$env:DB_USER = 'interview_agent'
$env:DB_PWD = 'replace-with-local-password'
$env:REDIS_HOST = 'localhost'
$env:REDIS_PORT = '6379'
$env:REDIS_PASSWORD = ''
$env:SERVER_ADDRESS = '127.0.0.1'
$env:QQ_MODE = 'mock'
$env:QQ_APP_ID = 'local-mock'
$env:PUSH_ENABLED = 'false'
$env:DEBUG_API_ENABLED = 'true'
$env:LLM_ENABLED = 'false'
java -jar target/java-interview-agent-1.0.0.jar
```

启动前替换示例密码。应用不会自动读取 `.env` 文件，可以通过环境变量、命令行参数或 Spring 外置配置传入参数。真实凭证不要提交到仓库。

另开终端，用 Redis CLI 登记一个模拟用户：

```text
redis-cli -h 127.0.0.1 -p 6379 SADD qq:known_users:local-mock mock-user-001
```

如果 Redis 运行在上述容器中：

```text
docker exec interview-redis redis-cli SADD qq:known_users:local-mock mock-user-001
```

Redis 需要密码时，通过 Redis CLI 的 `REDISCLI_AUTH` 环境变量传入，避免将密码写进命令参数。

然后调用本机调试接口：

```powershell
curl.exe -i http://127.0.0.1:8080/api/question/random
curl.exe -i http://127.0.0.1:8080/api/qq/users
curl.exe -i -X POST http://127.0.0.1:8080/api/push/once
```

预览接口只返回题目，不包含答案，也不修改推送历史。模拟发送返回 `SIMULATED`，控制台会显示模拟标记和内容，数据库记录为 `success=0`。模拟过程不访问 QQ，也不写入成功历史或占用当天成功次数，因此同一天可以反复调试。

要检查润色降级，先正常停止应用，保留 mock 配置，再启用 LLM 并留空 API Key：

```powershell
$env:LLM_ENABLED = 'true'
$env:LLM_API_KEY = ''
java -jar target/java-interview-agent-1.0.0.jar
```

再次手动推送时，日志应出现 `LLM_KEY_MISSING`，发送内容为完整原题，程序不会请求 LLM。启用 LLM 后，应用会在启动时检查模板，即使 API Key 为空也一样。模板缺失或内容为空会导致启动失败。

## 5. 接入 LLM（可选）

```powershell
$env:LLM_ENABLED = 'true'
$env:LLM_BASE_URL = 'https://api.deepseek.com/v1'
$env:LLM_API_KEY = 'replace-with-llm-key'
$env:LLM_MODEL = 'deepseek-chat'
```

`base-url` 需要包含版本前缀。代码去掉末尾斜杠后，直接追加 `/chat/completions`，不会再添加 `/v1`。

QQ 和 LLM 使用各自的 RestTemplate：QQ 的连接、读取超时默认都是 5 秒；LLM 的连接超时为 3 秒，读取超时为 10 秒。

请求模型时只发送分类和题干，答案、openid、凭证和用户私聊都不会发送。模板通过 Resource 输入流读取，打包成 JAR 后也能使用。需要外置模板时，可指定文件路径：

```text
java -jar target/java-interview-agent-1.0.0.jar --llm.prompt-location=file:./question_polish.txt
```

模型返回空白内容、超过 80 个 Unicode 码点或包含代码围栏时，应用会记录原因码，改用完整原题。JSON 解析失败、HTTP 错误或网络异常也按同样方式处理，不截断内容，也不再次请求模型。

80 字限制只针对润色结果。原题会完整保留，题干仍需简洁，并遵守 QQ 的内容和长度规则。模板要求模型保留技术含义且不输出答案，但程序无法验证所有语义要求，联调时仍需检查实际输出。

## 6. 配置真实 QQ 发送

登录 [QQ 开放平台](https://q.qq.com/)，选择当前机器人应用，在开发配置、凭证和权限页面查找以下信息。具体入口和可用能力以该账号的控制台为准。

| 配置 | 来源与用途 |
| --- | --- |
| `QQ_APP_ID` → `push.qq.app-id` | 当前机器人 AppID；real 禁止 local-mock |
| `QQ_CLIENT_SECRET` → `push.qq.client-secret` | 获取 AccessToken 的 ClientSecret |
| `QQ_BOT_SECRET` → `push.qq.bot-secret` | Webhook Ed25519 的 BotSecret |

ClientSecret 用于获取 Token，BotSecret 用于回调签名，按平台说明分别填写。如果平台明确提供的是同一个值，也要分别赋给两个配置项。real 模式缺少任一必填项时会启动失败。

```powershell
$env:QQ_MODE = 'real'
$env:QQ_APP_ID = 'replace-with-current-app-id'
$env:QQ_CLIENT_SECRET = 'replace-with-client-secret'
$env:QQ_BOT_SECRET = 'replace-with-bot-secret'
$env:PUSH_ENABLED = 'false'
$env:DEBUG_API_ENABLED = 'false'
java -jar target/java-interview-agent-1.0.0.jar
```

真实联调时，让用户添加当前机器人为好友并主动发一条消息，应用会从 `C2C_MESSAGE_CREATE` 中登记 `user_openid`。这个标识仅适用于当前机器人，不能用 QQ 号、其他 AppID 的用户标识或群、频道标识代替。

能否主动发送，还要检查账号获批能力、发布或测试范围、好友关系、接收方开关和平台限额。是否有适用于该账号的沙箱或测试成员机制，需要在控制台核实；公开协议无法确认。控制台不一定有固定名称的"沙箱开关"，加入测试名单也不代表已获得每日主动推送权限。

## 7. 配置 Webhook 与内网穿透

2026-10-23 核对的官方 Webhook 文档要求 HTTPS，允许的端口为 80、443、8080、8443。建议使用公网 443 和受信任证书，最终以平台校验结果为准。

在当前机器人的控制台填写 `https://bot.example.com/api/qq/webhook`，并订阅包含 `C2C_MESSAGE_CREATE` 的单聊事件。对应的协议名称为 `GROUP_AND_C2C_EVENT`，位为 `1 << 25`。应用只处理其中的 C2C 登记，不实现群聊。

应用会检查回调中的 `X-Bot-Appid`。op=13 按握手协议处理，无需普通事件的签名头；普通事件则对 `UTF8(timestamp) || rawBody` 验签，默认允许 300 秒时钟偏差。

代理需要原样转发请求字节和签名头，不能重写 JSON。服务器也需要同步系统时间，否则合法回调可能因时间偏差被拒绝。

内网穿透时，让隧道连接本机 Nginx 的 `127.0.0.1:18080`，由 Nginx 只转发 Webhook 路径。将下面的片段放入 Nginx 的 http 配置：

```nginx
server {
    listen 127.0.0.1:18080;
    server_name _;

    location = /api/qq/webhook {
        limit_except POST { deny all; }
        client_max_body_size 1m;
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
    }

    location / { return 404; }
}
```

如果已经安装 ngrok 并配置好账号，可以运行：

```text
ngrok http http://127.0.0.1:18080
```

将 ngrok 分配的 HTTPS 域名加上 `/api/qq/webhook`，填回平台控制台。ngrok 只是一种部署方式，项目本身不依赖它。

隧道应连接 Nginx 的 18080 端口，不要直接连接应用的 8080 端口。推送和用户列表接口没有登录保护，需要留在本机。部署时关闭调试接口；本机手动联调可以临时开启，公网仍只转发 Webhook。

握手通过后，让当前 AppID 下的用户发消息，检查登记 Set 是否增加了该用户。回调只负责登记和 ACK，不调用 LLM，也不执行推送。

处理重复事件时，应用先查处理标记，完成 SADD 后才写入标记。Redis 故障会返回 503，让平台有机会重投。通过校验的未知事件直接返回 `{"op":12}`，不套通用响应。

## 8. 推送与结果说明

| 接口 | 开关与响应 |
| --- | --- |
| `POST /api/push/once` | debug 开启；执行统一流程，返回 Result 和逐用户统计 |
| `GET /api/question/random` | debug 开启；只预览、不返回 answer |
| `GET /api/qq/users` | debug 开启；当前 AppID 的登记名单 |
| `POST /api/qq/webhook` | 仅 real 注册；QQ 原始协议响应，不套 Result |

`push.enabled` 只控制定时任务。确认已获得真实主动发送权限后，设置 `PUSH_ENABLED=true` 并重启，默认 Cron 为 `0 0 9 * * ?`，时区为 `Asia/Shanghai`。应用停机时错过的任务不会补跑。

每条推送记录的业务日期取自创建发送尝试时的北京时间。批次的 bizDate 则是批次开始日期，跨午夜时需要结合逐条记录判断。

| 结果 | 含义与处理 |
| --- | --- |
| ACCEPTED | QQ 明确接受并返回消息 ID，不代表用户已读；当天跳过，记录成功历史 |
| FAILED | 已知未接受，如权限不足、用户拒收、429；本轮不重试，后续人工触发可再尝试 |
| UNKNOWN | 超时、响应异常、特殊成功状态或无法确认提交；当天禁止自动和手动重发 |
| SENDING | 发送前已落库；崩溃遗留也按待人工核对处理，当天禁止重发 |
| SIMULATED | mock，仅模拟，不占真实成功次数与窗口 |
| SKIPPED_NO_QUESTION | 完整候选集合为空；不清历史、不发送重复题 |
| NO_USERS | 空列表，提示先给机器人发消息，不是异常 |
| SKIPPED_BUSY | 同一实例已有批次，HTTP 409 |

某个用户被明确拒收时，批次会保留失败结果并继续处理其他用户。如果运行依赖整体故障，应用会返回 503，停止后续发送；QQ 发送已有结果、存储却未完全确认时，则返回部分失败（HTTP 500）。

`partialFailureCount` 可以与发送结果计数重叠。例如，QQ 已接受但 Redis 写入失败时，acceptedCount 和 partialFailureCount 都会增加。

同一个 Bot 的所有真实消息尝试共用串行节流器，包括一次鉴权重试。默认间隔至少 2100ms，配置只允许增加间隔。

官方文档列出的未认证 Bot 限额为 5/qps + 30/qpm，认证 Bot 为 10/qps；接收方另有 20/qpm 和每日上限。这里的 20/qpm 指接收方，不是认证 Bot 的发送方限额。频繁手动重试拒收用户同样受限，必要时将间隔增加到至少 3100ms：

```text
java -jar target/java-interview-agent-1.0.0.jar --push.qq.min-message-interval=3100ms
```

账号的实际限额可能更严格，发送速率应遵守平台授予的权限。只有遇到明确的 `401 + 11243` 时，应用才清理 Token、重新获取并重试一次。超时、429、5xx 和业务拒收都不会触发自动重发。

## 9. 排查故障

- 启动失败时，先检查配置绑定、数据库是否存在、账号权限、端口、SQL 初始化和模板路径。duration 必须是至少 1ms 的整数毫秒，并能用 long 纳秒表示；HTTP 超时不能超过 2147483647ms。
- MySQL 提示 Public Key Retrieval is not allowed 时，优先配置数据库 TLS。受信任的本机调试可以在 DB_URL 中追加 `&allowPublicKeyRetrieval=true`，公网数据库不要直接照搬。
- Token 获取失败时，检查 app-id/client-secret、Token URL、Redis、业务 code，以及 expires_in 是否大于 60。日志保留原因码和 TraceID，不打印凭证。
- 遇到权限不足或用户拒收，先查逐用户结果中的 platformCode、HTTP 状态和 TraceID，再核对平台权限与客户端开关。登记名单只能证明用户曾与机器人联系。
- 回调返回 401 时，检查 AppID、BotSecret、原始请求字节、签名头和系统时间。400 表示 JSON 或必要字段不合法，503 表示登记依赖故障。
- 记录为 UNKNOWN/SENDING 时，先停止重发，再结合 recordId、qq_message_id、trace_id、脱敏用户日志和平台侧证据核对。应用没有自动状态查询或人工确认接口。
- QQ 已接受但存储失败时，批次和日志会保留核对信息，批次中包含 SendResult、recordId、消息 ID 和 TraceID。再次发送可能造成重复。如果 DB 已记录 ACCEPTED、Redis 却漏写了历史，下次取题会从 DB 补回。

可以先用只读 SQL 查看最近的记录：

```sql
SELECT id, app_id, user_openid, question_id, biz_date, push_time,
       delivery_status, success, qq_message_id, trace_id, error_msg, updated_at
FROM push_record
WHERE app_id = 'replace-with-app-id'
ORDER BY id DESC LIMIT 50;
```

运维修正记录前，需要取得可靠证据。确认 QQ 已接受时，将状态和成功标记同步设为 ACCEPTED/success=1，并保留真实确认时间；只有确认未接受，才能设为 FAILED/success=0。无法确认就保留 UNKNOWN。

已接受记录的 updated_at 用于恢复成功历史，不要随意修改。自动阻断只覆盖该业务日期，跨日期的未知记录仍需要人工核对，后续日期也可能出现重复内容。

## 10. 运行限制与协议依据

手动和定时入口共用 PushService 的非阻塞运行锁，运行结束后在 finally 中释放。每日幂等检查以 MySQL 记录为准，不依赖进程内的成功集合。应用先写入 SENDING，再请求 QQ；写入失败就停止发送。数据库事务不会跨越 LLM 或 QQ 网络请求。

项目按单实例设计，不提供多实例调度互斥，也无法保证 MySQL、Redis、QQ 之间原子提交或 exactly-once。一个 AppID 应只运行一个实例，并统一通过同一个入口发送消息。其他未共享节流器的发送器会超出这里的并发和频控保证。

以下官方文档已于 2026-10-23 联网核对，分别对应代码中的协议处理：

- [Token](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/access-token.html)：使用 `https://api.bot.qq.com/app/getAppAccessToken`，字段 appId/clientSecret。
- [鉴权与错误码](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/api-call-guide.html)：QQBot 鉴权、TraceID 头优先、明确鉴权拒绝的有限处理。
- [单聊发送](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_messages.post.html)与[消息规则](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html)：主动消息不带历史 msg_id/event_id，不启用 is_wakeup。成功体可以没有 err_code。
- [Webhook](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/webhook.html)：X-Bot-Appid、独立握手、HTTPS 与端口。
- [Ed25519](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/interface-framework/sign.html)：UTF-8 字节重复取前 32 字节作为 seed；固定向量已在 Java 17 SunEC 验证。
- [C2C](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/c2c_message_create.html)与[opcode](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/payload.html)：使用 author.user_openid 登记和 op=12 ACK。

官方单聊文档对被动回复有效期有两种表述：页面开头为 60 分钟，msg_id 字段说明为 5 分钟。应用不实现被动回复，这两个时长都不能作为每日主动推送的依据，联调时需要重新核实。

官方普通事件示例中的 865ad13a… 签名与其展示的精确正文不匹配。测试使用项目协议资料中经 Python cryptography 和 Java 独立核验的 2eb9983e… 复现向量，原样保留正文空格和官方 seed 规则。

## 11. 对抗式审查与验证记录

对抗式审查重点检查了成功误判、重复发送和故障遗漏。默认 JSON 解析可能接受重复字段或尾随正文，让后一个零错误码覆盖前面的拒绝码。QQ、Token 和 LLM 响应现在都使用严格解析：遇到这类异常，QQ 结果记为 UNKNOWN，Token 不写入缓存，LLM 则回退原题。

发送器也会识别负数非零业务错误码。配置中的 duration 如果会发生精度截断或纳秒溢出，应用会在启动时拒绝该配置。

测试覆盖异常 JSON、错误码冲突、阻止无效 Token 入缓存、非法配置，以及跨北京时间零点后重新检查当天状态的场景。固定密码学向量、原始正文、无普通签名头的握手、重复回调、7 天精确边界、DB 历史修复、发送超时、入口并发、SENDING 残留和发送后存储失败也有对应测试。

本次验证未使用真实 QQ 账号，也没有取得有效的 MySQL/Redis 连接。真实主动发送、平台回调和数据库重启幂等性仍需在可用环境中验收。

源码、配置和产物的核对范围：

- 核对固定依赖版本、Java 17 API、构造器注入，以及两个客户端的 Qualifier。
- 检查配置属性绑定、默认开关、real 凭证校验和调试路由条件，并用测试验证。
- 核对 SQL 字段、实体、Mapper、枚举及 DTO，静态检查 30 条题目和分类分布。
- 检查 JAR 中的 application.yml、schema.sql、data.sql、Prompt 和全部主类。

本地 mock 流程和 QQ 真实接受需要分开验收。SIMULATED 和 UNKNOWN 都不能记为发送成功。

2026-10-23 实际验证记录：

| 检查 | 实际结果 |
| --- | --- |
| Java | 在 Zulu OpenJDK 17.0.20.1 上运行，使用 SunEC，未用较新 JDK 代替验证 |
| `mvn clean test` | BUILD SUCCESS；161 项，失败 0、错误 0、跳过 0 |
| `mvn package` | BUILD SUCCESS；生成可执行 Spring Boot JAR，同样运行全部测试 |
| 文件与产物静态检查 | 45 个主 Java 文件、16 个测试文件、4 个资源文件；JAR 包含全部主类、资源和固定依赖，主类 class major=61；未发现禁止的依赖 |
| 题库静态检查 | 恰好 30 条、ID 1～30 唯一、分类分布正确、每题题干/答案/难度齐全 |
| JAR 启动检查 | Java 17 下启动成功；启用 LLM、留空 Key，确认能读取 JAR 内的 Prompt；mock 模式且 debug 关闭时，四个业务路径均返回 404 |
| 启动检查的范围 | 传入 `--spring.sql.init.mode=never`，使用无效但未访问的数据库地址，只检查装配、资源和路由；未验证数据库就绪或完整 mock 流程 |
| MySQL/Redis | root 空密码连接被拒（1045），Redis PING 探测超时；未执行表初始化、重启幂等或真实 Redis 状态验收 |
| QQ/LLM 真实网络业务 | 未配置真实账号和 Key，未发送真实主动消息或调用模型；联网读取官方文档不计入业务联调 |

验证环境的 Maven 全局缓存目录受限，因此构建时指定了本地仓库：

```powershell
$env:JAVA_HOME = 'D:\WorkSpace\my-robot\toolchains\zulu17.68.203-ca-jdk17.0.20.1-win_x64'
mvn '-Dmaven.repo.local=D:\WorkSpace\my-robot\maven-cache' -B clean test
mvn '-Dmaven.repo.local=D:\WorkSpace\my-robot\maven-cache' -B package
```

上面的绝对路径仅记录本次验证环境，运行项目时按本机目录设置即可。SQL、JAR 内容和 class 版本还通过 Python 标准库做了断言检查。toolchains、Maven 缓存及验证日志均放在项目目录外，不属于源码。
