# Java 后端每日一问：QQ 官方 C2C + Webhook

每天通过 QQ 官方机器人，向已登记的单聊用户推送模型实时生成的 Java 后端面试题。每位用户在发送前独立生成一题，Redis 保存生成题目、参考答案和发送记录，不再从本地固定题库抽题。模型不可用或输出无效时明确失败，不使用旧题补发。

项目使用 Java 17、Spring Boot 3.2.12、Redis 和 Lombok 1.18.36，不再依赖 MySQL、JDBC 或 MyBatis-Plus，也不依赖 QQ SDK、AI 框架或额外的调度平台。面试题仍可以涉及 MySQL，它只是题目分类，不是应用运行依赖。

首次启动默认监听 `127.0.0.1:8080`，使用 mock 模式，定时任务、LLM 和调试接口均关闭。真实主动推送需要账号具备相应权限、双方已建立好友关系，且用户允许接收主动消息。用户登记成功只说明机器人见过该用户。

## 1. 环境准备与构建

本地需要 JDK 17（含 SunEC）、Maven 3.6.3+ 和独立部署的 Redis 6/7。应用不需要创建数据库、执行 SQL 或配置 DB_URL/DB_USER/DB_PWD。Redis Cluster 不在本版范围内。

在项目根目录执行：

```powershell
java -version
mvn -version
mvn clean test
mvn package
```

先确认 `mvn -version` 显示的也是 Java 17。构建生成 `target/java-interview-agent-1.0.0.jar`。默认测试会模拟外部依赖，不需要 QQ/LLM 凭证，也不会访问真实 QQ。

如果 Maven 显示 Java 25 等其他版本，先切换当前终端的 JDK。POM 中的 `release=17` 只设置目标版本，不会切换 Maven 使用的编译器。在 PowerShell 中执行下面的命令，将路径换成本机 JDK 17 安装目录：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -version
mvn clean test
```

这只影响当前终端。使用 IDE 构建时，还要将 Maven Runner 的 JRE 设为 JDK 17。

## 2. Redis 存储与旧版升级

本版移除了 MySQL 和 MyBatis-Plus 的依赖、Mapper、数据源配置和 SQL 初始化脚本。所有新生成的题目和发送记录都保存到 Redis，同一 AppID 下使用 Redis 序列分配 Long ID。序列、记录和索引必须一起备份恢复，不能只恢复其中一部分。

题目、推送记录、当天阻断标记和序列不设 TTL，应用不会在重启时清空。成功索引会在读取时删掉超过 168 小时的成员，原始推送记录仍保留。归档会持续占用内存，需要根据使用量备份、监控并规划保留策略；本版没有自动归档清理工具。

旧 MySQL 中的记录不会被删除，也不会自动迁入 Redis。如果旧版已经真实发送过消息，先停止旧实例，备份 MySQL 和 Redis，核对当天 ACCEPTED/SENDING/UNKNOWN 及近 7 天成功历史，再完成数据迁移后启用真实发送。不能通过清空历史来让新版继续运行。尤其是只保存在旧 MySQL 中的 UNKNOWN/SENDING，新版无法自行识别，直接切换可能重复发送。

旧 Redis 的窗口若仍引用 MySQL 中的题目，而 Redis 没有对应题目归档，新版会返回历史读取失败并停止本轮。测试环境从未真实发送时，可换用一个全新的 mock AppID 并重新登记模拟用户，不要对真实 AppID 套用这种方式。

升级后使用 `mvn clean package`，以移除旧 target 中残留的 SQL 和依赖。外置配置中的 spring.datasource、spring.sql.init、mybatis-plus 以及 DB_* 环境变量可以删除。应用不会读取它们。

## 3. Redis 与 AOF

让 Redis 只监听本机或受控内网，并启用 AOF：

```conf
appendonly yes
appendfsync always
maxmemory-policy noeviction
```

使用容器时可参考下面的命令。验证记录中未执行这组命令。

```text
docker run -d --name interview-redis -p 127.0.0.1:6379:6379 -v interview-redis-data:/data redis:7.4.2 redis-server --appendonly yes --appendfsync always --maxmemory-policy noeviction
docker exec interview-redis redis-cli PING
```

Redis 现在是业务记录的唯一存储，建议使用 AOF always、持久卷、备份和 noeviction，并监控磁盘及内存。always 会增加写延迟；改用 everysec 时故障可能丢失最近约一秒的记录，其中可能包含 SENDING 或当天成功标记，进而增加重复发送风险。AOF 不是 exactly-once 保证，误删、数据损坏或不完整恢复也会破坏去重依据。

登记 Set 不设 TTL，但仍可能因误删或未持久化重启而丢失。应用不会从推送记录自动恢复名单。Redis 故障时停止推送；Redis 数据整体丢失时，没有第二个数据库可用于恢复成功事实，应先停用真实发送并从可靠备份和平台证据核对。

| Redis key | 内容与过期方式 |
| --- | --- |
| `qq:known_users:{appId}` | 机器人见过的用户 Set，无 TTL |
| `pushed:question:{appId}:{userOpenid}` | 题目 ID → 成功确认 Unix 毫秒的 ZSET；8 天空闲 TTL |
| `qq:access_token:{appId}` | AccessToken，TTL 为 expires_in − 60 秒 |
| `qq:processed_event:{appId}:{eventIdentity}` | 回调处理标记，默认 24 小时 |
| `agent:sequence:{appId}:question` / `:push` | 题目与记录 ID 序列，无 TTL |
| `agent:question:{appId}:{id}` | 生成题目 JSON，含参考答案，无 TTL |
| `agent:push_record:{appId}:{id}` | 完整发送记录 JSON，无 TTL |
| `agent:push_daily:{appId}:{userOpenid}:{yyyy-MM-dd}` | 当天 SENDING/ACCEPTED/UNKNOWN 的记录 ID，无 TTL |
| `agent:accepted_records:{appId}:{userOpenid}` | 记录 ID → 成功确认毫秒的索引 ZSET，按 168 小时清理成员 |

每次生成前，应用删除 `score <= now − 168h` 的成员，并读取 Redis 最近成功归档，补回滚动窗口漏写的历史。随后按这些 ID 读取历史题干，作为模型的避重输入。模型返回后，程序统一全半角、英文大小写并去掉空白和标点，检查题干是否与该用户近期成功题目相同。重复时跳过，不归档、不请求第二次，也不清历史。

不同用户的成功历史相互独立。语义相同但措辞不同的题目只能通过 Prompt 尽量避免，代码不保证语义去重。Redis 或历史题目读取不可用时，本轮停止，不能跳过去重继续发送。

## 4. 本地运行（mock）

下面使用 PowerShell。使用 Bash 时，将环境变量写法改为 `export NAME=value`，`curl.exe` 改为 `curl`。

```powershell
$env:REDIS_HOST = 'localhost'
$env:REDIS_PORT = '6379'
$env:REDIS_PASSWORD = ''
$env:SERVER_ADDRESS = '127.0.0.1'
$env:QQ_MODE = 'mock'
$env:QQ_APP_ID = 'local-mock'
$env:PUSH_ENABLED = 'false'
$env:DEBUG_API_ENABLED = 'true'
$env:LLM_ENABLED = 'true'
$env:LLM_BASE_URL = 'https://api.deepseek.com/v1'
$env:LLM_API_KEY = 'replace-with-llm-key'
$env:LLM_MODEL = 'deepseek-chat'
java -jar target/java-interview-agent-1.0.0.jar
```

启动前替换模型 API Key，Redis 设置密码时也需填写。mock 只模拟 QQ 发送，出题仍调用你配置的模型，可能产生模型费用。没有模型 Key 时可以启动、查看用户和检查错误处理，但不能生成有效题目。应用不会自动读取 `.env` 文件，可以通过环境变量、命令行参数或 Spring 外置配置传入参数。真实凭证不要提交到仓库。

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
curl.exe -i -X POST http://127.0.0.1:8080/api/question/generate
curl.exe -i http://127.0.0.1:8080/api/qq/users
curl.exe -i -X POST http://127.0.0.1:8080/api/push/once
```

生成预览接口每次请求模型，只返回分类、难度、题干和空的 id，不包含答案，不写 Redis 归档，也不修改推送历史。模拟发送返回 `SIMULATED`，控制台会显示模拟标记和内容，Redis 推送记录为 `success=0`。模拟过程不访问 QQ，也不写入成功历史或占用当天成功次数，因此同一天可以反复调试。

要检查模型配置失败，先正常停止应用，保留 mock 配置，将模型 API Key 留空：

```powershell
$env:LLM_ENABLED = 'true'
$env:LLM_API_KEY = ''
java -jar target/java-interview-agent-1.0.0.jar
```

再次生成预览应返回 HTTP 503 和 `LLM_KEY_MISSING`；手动推送会返回依赖故障及逐用户原因。程序不会调用模型或 QQ，也不会创建发送记录。`LLM_ENABLED=false` 对应 `LLM_DISABLED`。启用 LLM 后，应用会在启动时检查生成模板，即使 API Key 为空也一样，模板缺失或为空会启动失败。

## 5. 配置模型出题（必需）

```powershell
$env:LLM_ENABLED = 'true'
$env:LLM_BASE_URL = 'https://api.deepseek.com/v1'
$env:LLM_API_KEY = 'replace-with-llm-key'
$env:LLM_MODEL = 'deepseek-chat'
```

`base-url` 需要包含版本前缀。代码去掉末尾斜杠后，直接追加 `/chat/completions`，不会再添加 `/v1`。

QQ 和 LLM 使用各自的 RestTemplate：QQ 的连接、读取超时默认都是 5 秒；LLM 的连接超时为 3 秒，读取超时为 10 秒。

模型通过 OpenAI 兼容 Chat Completions 接口生成题目。请求只包含生成规则和该用户近 168 小时成功题干，不发送 openid、历史答案或私聊内容。API Key 只放在鉴权头中。每人每轮最多请求一次，不再额外调用润色接口。

模板为 `src/main/resources/prompts/question_generate.txt`，通过 Resource 输入流读取，打包成 JAR 后也能使用。需要外置模板时，可设置 `LLM_PROMPT_LOCATION`，或指定参数：

```text
java -jar target/java-interview-agent-1.0.0.jar --llm.prompt-location=file:./question_generate.txt
```

模型的 `choices[0].message.content` 必须是恰好包含四个字段的 JSON 对象：

```json
{"category":"JVM","difficulty":2,"content":"Java 17 中，什么是 GC Roots？","answer":"GC Roots 是可达性分析的起点，例如活动线程栈中引用的对象、静态字段引用的对象和 JNI 引用等。"}
```

这只是返回格式示例，不是运行时的备用题。分类限制为 JVM、集合、并发、Spring、MySQL、Redis、网络、算法；difficulty 必须为整数 1、2、3；content 为不超过 80 个 Unicode 码点的问题；answer 为不超过 4000 个码点的非空参考答案。答案留档在 Redis 的 agent:question 键中，不放进 QQ 消息或公开预览响应。模型答案未经人工核验，不能保证全部技术结论正确。

外层响应和内层 JSON 都拒绝重复字段、尾随内容和非法格式；空题干、无答案、超长题干或不合法分类也会失败。网络异常、HTTP 错误和超时不自动重试。失败只记录安全的内部原因码，不输出模型响应全文或凭证。

生成规则、模型地址、模型名称、Key 和超时都可配置；`base-url` 已包含版本前缀，例如 `/v1`。默认读取超时为 10 秒，实际模型较慢时可以通过 Spring 外置配置或 `--llm.read-timeout=30s` 调整。关闭模型不代表切换到本地题库，只会使生成请求失败。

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
| `POST /api/question/generate` | debug 开启；调用模型生成预览，不写归档、不返回 answer |
| `GET /api/question/random` | 兼容旧调用，行为同生成预览，也会请求模型并产生费用 |
| `GET /api/qq/users` | debug 开启；当前 AppID 的登记名单 |
| `POST /api/qq/webhook` | 仅 real 注册；QQ 原始协议响应，不套 Result |

`push.enabled` 只控制定时任务。确认已获得真实主动发送权限后，设置 `PUSH_ENABLED=true` 并重启，默认 Cron 为 `0 0 9 * * ?`，时区为 `Asia/Shanghai`。应用停机时错过的任务不会补跑。

每条推送记录的业务日期取自创建发送尝试时的北京时间。批次的 bizDate 则是批次开始日期，跨午夜时需要结合逐条记录判断。

| 结果 | 含义与处理 |
| --- | --- |
| ACCEPTED | QQ 明确接受并返回消息 ID，不代表用户已读；当天跳过，记录成功历史 |
| FAILED | 已知未接受，如权限不足、用户拒收、429；本轮不重试，后续人工触发可再尝试 |
| UNKNOWN | 超时、响应异常、特殊成功状态或无法确认提交；当天禁止自动和手动重发 |
| SENDING | 发送前已写入 Redis；崩溃遗留也按待人工核对处理，当天禁止重发 |
| SIMULATED | mock，仅模拟，不占真实成功次数与窗口 |
| SKIPPED_NO_QUESTION | 模型生成了规范化后相同的近期题目；reasonCode=LLM_DUPLICATE_QUESTION，本轮跳过 |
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

- 生成失败时，先查看 `LLM_DISABLED`、`LLM_KEY_MISSING`、`LLM_TIMEOUT`、`LLM_HTTP_ERROR` 或 `LLM_QUESTION_INVALID` 等原因码，检查模型配置及其 JSON 输出能力。不会切回固定题库。
- 启动失败时，先检查配置绑定、账号权限、端口、Redis 连接和模板路径。duration 必须是至少 1ms 的整数毫秒，并能用 long 纳秒表示；HTTP 超时不能超过 2147483647ms。
- 编译时大量提示找不到 getter、setter 或 `log`，先检查 `mvn -version`。本机曾在 Maven 使用 Java 25 时复现此问题，这些成员由 Lombok 生成；先按构建步骤切换到 JDK 17。
- Token 获取失败时，检查 app-id/client-secret、Token URL、Redis、业务 code，以及 expires_in 是否大于 60。日志保留原因码和 TraceID，不打印凭证。
- 遇到权限不足或用户拒收，先查逐用户结果中的 platformCode、HTTP 状态和 TraceID，再核对平台权限与客户端开关。登记名单只能证明用户曾与机器人联系。
- 回调返回 401 时，检查 AppID、BotSecret、原始请求字节、签名头和系统时间。400 表示 JSON 或必要字段不合法，503 表示登记依赖故障。
- 记录为 UNKNOWN/SENDING 时，先停止重发，再结合 recordId、qq_message_id、trace_id、脱敏用户日志和平台侧证据核对。应用没有自动状态查询或人工确认接口。
- QQ 已接受但存储失败时，批次和日志会保留核对信息，批次中包含 SendResult、recordId、消息 ID 和 TraceID。再次发送可能造成重复。如果 Redis 推送归档已记录 ACCEPTED、滚动窗口却漏写，下次取题会通过成功索引补回；Redis 整体丢失则无法这样恢复。

可以通过 recordId 查看完整的推送记录，下面命令只读。openid 出现在 Redis key 和记录中，查看结果不要直接贴到公开日志：

```text
redis-cli GET agent:push_record:replace-with-app-id:replace-with-record-id
redis-cli GET agent:push_daily:replace-with-app-id:replace-with-user-openid:2026-10-23
redis-cli ZRANGE agent:accepted_records:replace-with-app-id:replace-with-user-openid 0 -1 WITHSCORES
redis-cli --scan --pattern 'agent:push_record:replace-with-app-id:*'
```

不要直接删除当天标记或修改 JSON 来强行重发。推送记录、当天标记和成功索引需要保持一致；发现缺失或矛盾时，应用会停止本轮发送。取得可靠平台证据后再由运维修复，应用没有人工确认接口或自动迁移工具。无法确认的记录保留 UNKNOWN/SENDING。

自动阻断只覆盖该业务日期，跨日期的未知记录仍需人工核对。成功记录的 updatedAt 用于恢复成功窗口，不要随意修改。

## 10. 运行限制与协议依据

手动和定时入口共用 PushService 的非阻塞运行锁，运行结束后在 finally 中释放。每日幂等检查以 Redis 当天标记和持久化记录为准，不依赖进程内的成功集合。应用先生成并保存题目，再写入 SENDING，最后请求 QQ；任何发送前写入失败都停止发送。LLM 或 QQ 网络请求期间不持有 Redis 事务。创建 SENDING 时，Lua 一起写入记录和当天阻断标记；完成发送时，Lua 更新记录，ACCEPTED 同时加入成功索引，FAILED/SIMULATED 才移除当天标记。成功窗口另写，漏写可通过索引恢复。

Lua 脚本能避免正常执行时其他客户端观察到中间状态，但脚本运行错误不提供事务回滚。写入顺序优先保留阻断依据，发现归档或索引不一致就停止，不能将其解释为未发送。

项目按单实例设计，不提供多实例调度互斥，也无法保证 Redis、QQ 之间原子提交或 exactly-once。一个 AppID 应只运行一个实例，并统一通过同一个入口发送消息。其他未共享节流器的发送器会超出这里的并发和频控保证。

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

本版保留对 QQ 协议的严格处理：拒绝重复字段和尾随 JSON，不让后一个零错误码覆盖拒绝码；无法确认的消息记为 UNKNOWN，Token 失败不缓存。模型外层响应和内层题目分别解析，模型失败不会读取本地旧题补发。

存储改造的检查重点是：发送前 SENDING 写入失败时不调用 QQ；只有 FAILED/SIMULATED 可以解除当天标记；重建 Repository 后仍识别当天 ACCEPTED/SENDING/UNKNOWN；成功窗口漏写可以从同一 Redis 中的成功归档修复；归档缺失或身份矛盾时停止发送。题目、答案和记录的 JSON 需要支持 Java 时间类型，答案不进入预览或 QQ 内容。

默认单元测试模拟 QQ/LLM HTTP 和 Redis，不访问真实 QQ。实际 Redis Lua 脚本的可选集成测试见下面步骤，需要先准备独立 Redis；使用唯一测试 AppID，不执行 FLUSHDB/FLUSHALL。

```powershell
$env:REDIS_INTEGRATION_TEST = 'true'
$env:TEST_REDIS_HOST = '127.0.0.1'
$env:TEST_REDIS_PORT = '6379'
$env:TEST_REDIS_PASSWORD = ''
mvn '-Dtest=RedisStorageIntegrationTest' test
Remove-Item Env:REDIS_INTEGRATION_TEST
```

2026-10-23 Redis 存储版实际验证结果：

| 检查 | 实际结果 |
| --- | --- |
| 运行环境 | Zulu OpenJDK 17.0.20.1，使用 SunEC |
| `mvn clean test` | BUILD SUCCESS；201 项单元测试通过，失败 0、错误 0；5 个可选 Redis 集成测试入口默认跳过 |
| `mvn package` | BUILD SUCCESS；再次运行相同测试，生成可执行 JAR |
| JAR 内容 | 不含 MySQL、MyBatis、HikariCP、Spring JDBC、Mapper 类或 SQL 脚本；包含生成 Prompt 与两个 Lua 脚本，主类 class major=61 |
| JAR 启动 | 未配置数据源、未添加 SQL 初始化覆盖参数，Java 17 下启动成功 |
| 故障响应 | 缺少模型 Key 时生成接口返回 503 + LLM_KEY_MISSING；Redis 不可用时手动推送返回 503 + KNOWN_USERS_UNAVAILABLE |
| 真实 Redis 集成 | 本机 127.0.0.1:6379 探测超时；本次未运行 Lua 集成测试，也未验证 AOF 故障恢复 |

JAR 故障检查使用 mock、仅监听本机、关闭定时，显式指向不可用 Redis 地址，仅验证装配与失败响应。未配置真实模型 Key 或 QQ 账号，不声称已完成真实出题、官方回调或主动发送。准备好 Redis 后，应按上面的集成测试命令检查 Lua 和存储行为，再按 mock 步骤联调。

本地验证使用的 JDK 和 Maven 缓存路径如下，只适用于本次工作目录：

```powershell
$env:JAVA_HOME = 'D:\WorkSpace\my-robot\toolchains\zulu17.68.203-ca-jdk17.0.20.1-win_x64'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn '-Dmaven.repo.local=D:\WorkSpace\my-robot\maven-cache' -B clean test
mvn '-Dmaven.repo.local=D:\WorkSpace\my-robot\maven-cache' -B package
```

工具链、Maven 缓存和验证日志位于项目目录外，不属于源码。SIMULATED 和 UNKNOWN 都不能记为发送成功。
