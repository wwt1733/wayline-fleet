# Wayline Fleet

物流车辆进出站事件服务。先用带定位误差的轨迹区分路过、在站内停靠和离站。

`Fence.observe` 只依赖上次状态、站点规则和当前测量，可重放相同轨迹。进入时要求整个精度圆落在围栏内，离开时要求整个精度圆越过额外缓冲带。还要同时满足停留时间和连续点数。缺测超时或精度不足会打断计时，旧时间戳不能倒退状态。

使用 JDK 17+ 和 Maven 3.9 运行 `mvn test`。规则测试包含沿路通过、边界抖动、失联、低精度、时间乱序与跨日期变更线测距。

设计起点见 [Traccar 的进出站延迟需求](https://github.com/traccar/traccar/issues/6019)。本仓库采用独立实现，测试轨迹为合成数据。

## 本机运行

运行 `mvn spring-boot:run`，默认使用本机 8111 端口，H2 数据保存在 `var/`。服务也支持 PostgreSQL 16，配置 `DATABASE_URL`（JDBC URL）、`DB_USER`、`DB_PASSWORD`。Flyway 负责建表与迁移。非本地监听必须配置至少 24 字符的 `API_KEY`。写请求需带 `X-API-Key`，本机无密钥模式可填 `local`。

用 `POST /api/vehicles` 登记车辆，用 `POST /api/sites` 定义站点，然后通过 `POST /api/fixes` 按车辆上传最多 500 个点。见 [字段约束](src/main/java/io/github/wwt1733/wayline/Protocol.java)。时间一律为 Unix 毫秒。按请求顺序接收，迟到点只进轨迹，低精度点不更新位置。同一车辆下相同消息号重发会去重，内容冲突返回 409 并回滚整批。使用 `GET /api/events?after=0` 从上次游标继续读取。

集成测试默认使用内存库。外部测试仅限专用空库 `wayline_test`，配置 `TEST_DATABASE_URL`、`TEST_DB_USER`、`TEST_DB_PASSWORD` 后运行 `mvn test`，测试会清空该库的业务表。
