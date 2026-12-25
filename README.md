# Wayline Fleet

物流车辆进出站事件服务。先用带定位误差的轨迹区分路过、在站内停靠和离站。

`Fence.observe` 只依赖上次状态、站点规则和当前测量，可重放相同轨迹。进入时要求整个精度圆落在围栏内，离开时要求整个精度圆越过额外缓冲带。还要同时满足停留时间和连续点数。缺测超时或精度不足会打断计时，旧时间戳不能倒退状态。

使用 JDK 17+ 和 Maven 3.9 运行 `mvn test`。规则测试包含沿路通过、边界抖动、失联、低精度、时间乱序与跨日期变更线测距。

设计起点见 [Traccar 的进出站延迟需求](https://github.com/traccar/traccar/issues/6019)。本仓库采用独立实现，测试轨迹为合成数据。

## 本机运行

运行 `mvn spring-boot:run`，默认使用本机 8111 端口，H2 数据保存在 `var/`。服务也支持 PostgreSQL 16，配置 `DATABASE_URL`（JDBC URL）、`DB_USER`、`DB_PASSWORD`。Flyway 负责建表与迁移。非本地监听必须配置至少 24 字符的 `API_KEY`。写请求需带 `X-API-Key`，本机无密钥模式可填 `local`。

用 `POST /api/vehicles` 登记车辆，用 `POST /api/sites` 定义站点，然后通过 `POST /api/fixes` 按车辆上传最多 500 个点。见 [字段约束](src/main/java/io/github/wwt1733/wayline/Protocol.java)。时间一律为 Unix 毫秒。按请求顺序接收，迟到点只进轨迹，低精度点不更新位置。同一车辆下相同消息号重发会去重，内容冲突返回 409 并回滚整批。使用 `GET /api/events?after=0` 从上次游标继续读取。

集成测试默认使用内存库。外部测试仅限专用空库 `wayline_test`，配置 `TEST_DATABASE_URL`、`TEST_DB_USER`、`TEST_DB_PASSWORD` 后运行 `mvn test`，测试会清空该库的业务表。

## 长连接

配置 `TCP_PORT` 和独立的 `FEED_KEY` 可开启 Netty 接入。每行是一帧 JSON，字段为 key 和 batch，后者结构同 HTTP 接口。帧上限 128 KiB，同一连接按顺序回执，数据库操作使用有界线程池。设备网关应保留未确认的消息，收到 busy 或断连后退避并原号重发。只在可信网络中运行，跨网络需 TLS 网关。设备密钥只有写入权限。

在 `/stream` 建立 WebSocket，8 秒内发送含 key 与 after 的 JSON，after 填最后已处理的事件编号。服务按游标发送数组。断线后从应用保存的游标续读，按事件编号去重。

运行 `mvn package`，安装 Python 3.12 和 `websockets>=15` 后运行 `python checks/stream.py`。该测试用临时文件库启动两个先后运行的 JVM，在连续定位中途停止第一个进程，检查恢复后的点数、进站事件和 WebSocket 补发。H2 文件库启用同步写入以缩短意外退出时的丢失窗口。

## 空间查询与下游投递

`GET /api/nearby?lat=22.5&lon=114&radiusM=3000` 先从 Redis GEO 选出候选车辆，再按数据库最新坐标计算球面距离。配置 `REDIS_URL` 后，事务提交事件异步更新索引，Lua 比较定位时间避免旧写覆盖，每分钟从数据库重建。索引可能短暂漏掉刚进入的车辆，故障时回退到 SQL。需要严格查询时使用 `strict=true`。不同部署请设置不同的 `GEO_NAMESPACE`。

站点事件表同时充当发件箱。配置 `KAFKA_BOOTSTRAP` 后按车辆编号向 `KAFKA_TOPIC`（默认 wayline.visits.v1）发布；应预先创建主题。短事务抢占发布租约，收到 broker 确认后才标记完成。进程在确认和回写之间退出时消息会重投，下游以事件编号去重。独立集成环境可设置 `TEST_REDIS`、`TEST_KAFKA` 测试 GEO 索引和实际的消息收发，测试 Kafka 需要支持自动创建临时主题。
