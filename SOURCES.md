# 设计来源与实现范围

- [Traccar](https://github.com/traccar/traccar) 的 [延迟触发讨论](https://github.com/traccar/traccar/issues/6019) 描述了车从站点附近经过造成误报的问题。[检查点讨论](https://github.com/traccar/traccar/issues/6023) 提供了到访场景。
- 这里以独立的 Spring Boot 工程实现状态转移、协议、存储、空间索引、事件分发和控制台。没有复制 Traccar 的代码、商标、地图或设备协议，也没有声称兼容其设备。
- 初版代码、自动化验证与合成场景由 AI 辅助生成。测试对本仓库实现负责。仓库中的结果来自本地测试，没有真实车辆位置或客户资料。
- 第三方运行依赖版本来自 [Maven 配置](pom.xml) 和 [Compose](compose.yaml)。浏览器测试依赖列在 [checks/requirements.txt](checks/requirements.txt)。
