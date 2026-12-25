# 值班与故障复现

## 检查顺序

1. 先查 `GET /actuator/health` 和 PostgreSQL 连接。确认角色密钥正确，TCP 仅给上游设备网关使用。
2. 对照 `GET /api/vehicles/{id}/track?limit=100` 的 disposition、时间和最后确认事件。迟到点留作审计，同一时间戳的多个不同消息仅第一条可能推进状态。
3. 用 `GET /api/nearby?lat=22.57&lon=113.88&strict=true` 获取基于 SQL 的结果。Redis 故障时检查 `/actuator/metrics/wayline.geo.failures` 与内存上限。每个部署使用独立 GEO_NAMESPACE，避免交叉覆盖。
4. 通过以下只读查询检查下游投递。Kafka 未启用时事件仍保存在数据库。启用后按历史顺序补发，容量规划要计入积压。不要在未核对消费端前批量修改 published。

```sql
select count(*), min(confirmed_ms) from fleet_event where not published;
select * from publisher_lease;
select disposition, count(*) from telemetry group by disposition;
```

## 复现停留与偏航

在独立演示库中写入示例车队，选择 WL-101。绿色为实测输入轨迹，蓝灰色为规划走廊。车到北仓后向南绕路，再进入原规划线。过滤“仅异常”检查 OFF_ROUTE，切回“当前车辆”检查 BACK_ON_ROUTE。WL-106 经过西区站点的边缘时可比较命中次数与持续时间。需要复现无停留路过时直接执行 `mvn -Dtest=FenceTest test` 的 driveByIsNotADelivery。

用 `PUT /api/vehicles/{id}/route` 更新路线。首次 expectedRevision 为 0。之后带 GET 返回的 revision，版本过期返回 409。每段长 1 米至 100 公里，最多 128 个点。widthM 是允许离中心线的单侧距离。偏离需越过额外 20 米、持续 20 秒，返回需持续 10 秒，均至少 3 个合格定位，间隔不得超过 30 秒。

```json
{"expectedRevision":0,"widthM":120,"path":[{"lat":22.57,"lon":113.88},{"lat":22.58,"lon":113.91}]}
```

## 部署边界

本地 Compose 联调曾遇到 Kafka 容器无法写入新挂载的临时目录。API 当时仍能接收入站点并查询附近车辆。将持久卷挂到镜像自带的 /var/lib/kafka/data 目录后，在原 API 进程保持运行的情况下只重新创建 broker。数据库中故障期间的一条事件和恢复后的一条事件最终都回写为 published=true。若手动复现，请在隔离环境操作，不删除 PostgreSQL 数据卷。

- 本地 Compose 使用单个 PostgreSQL、单节点 Kafka 和明文内网。外部接入需受控网络、TLS、限流、请求体大小限制与独立的设备身份认证。示例控制台的写入按钮只应在隔离演示库中使用。
- 全部站点规则在一辆车的一批上报内加载一次。开销随点数和站点数的乘积增长。上千围栏应先建立空间分区并保留上一状态关联的候选站点。
- 游标表为全局事件顺序串行化，批量上报不产生状态转换时不锁游标。事件密集时可按车队拆流。Redis 只提供候选索引。Kafka 是至少一次投递，进程重启、确认超时或租约丢失均可能重投。
- 控制台只取前 300 台车和最近 100 条事件，适合调试。车辆 API 支持 after、limit 翻页。轨迹和事件不自动清理，长期运行前需配置分区、归档和保留期。删除轨迹会缩短消息去重期限。正式数据应定期备份 PostgreSQL 并做恢复演练。
