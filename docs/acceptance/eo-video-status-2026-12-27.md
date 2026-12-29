# 光电协议 C 只读状态接入与隔离联调

2026-12-27 ｜ 本机源码已改，未部署。未连接现场、操作设备、启停服务、改网络或权限、取流或播放视频。现有 ADS-B 修复、两路视频配置和备份保持原样。

## 1. 已定位的问题

- 既有现场记录显示光电按视频登记，未看到这台设备的状态绑定和心跳。原平台只给控制型光电登记订阅，视频登记本身不会触发订阅。新代码允许在同一条视频台账上增加独立、只接收状态的绑定，默认无绑定。
- 业务页按大写 EO 查询，视频登记写入小写 eo，原精确匹配漏掉该行。用真实查询和内存库复现了预期一台、返回零台。修复后光电大小写和既有 OE 缩写统一，列表、数量、状态与镜头查询均保留原单位与可见范围限制。
- 旧版实时来源会把首条过期心跳当成上线，成功码但缺镜头对象的消息会累计状态并覆盖快照。已加时效与内容判断，镜头回报不能续心跳。保留既有负角归一化修复，未标定、角度无效或过期均不推断朝向。
- 两端原先对消息断开但还有历史心跳的显示不一致。现都显示等待订阅并撤下实时视场。设备在线、设备健康、视频可看、支持跟踪分别判断。只接收状态的设备不创建跟踪身份，不产生设备控制、目标入库或自动跟踪任务。

## 2. 本机验证

| 范围 | 结果与证据 |
| --- | --- |
| Java 17 后端 | 732 个主源码文件编译通过。9 个测试类共 62 项通过，含登记权限、版本、冲突、幂等、回滚、设备列表、心跳、镜头和既有双路视频鉴权测试 |
| 消息链路 | 83 项离线检查通过。采用内存 MQTT 客户端替身、真实协议解析与入库代码、H2 内存库。覆盖拒绝订阅、降级、空回执、同边端共享订阅、错误身份、跨单位、旧包、重复包、无效镜头、超时、恢复、解绑及迟到消息 |
| 后端到两端页面 | 由登记接口、真实设备查询和镜头查询生成合成场景的序列化结果，两端实际显示函数逐项比对。首次 8/9，修正断线显示后 9/9。涵盖未绑定、待订阅、待心跳、在线且已标定、未标定、超时、恢复、失去租约、解绑。未启动 HTTP 服务 |
| 管理端 | 70 个测试文件共 660 项通过，静态检查与构建通过。离线浏览器验证绑定与解除。排除会启动代理的 previewApiProxy.test.js，离线保护拦截其他测试中的外部请求 |
| 业务前台 | 115 项相关测试和构建通过。离线浏览器验证 7 种状态与原始、AI 通道切换，使用模拟播放器。既有飞行通知页扫描待办未改 |
| 验证边界 | 内存库执行新增迁移和真实 SQL，不等于真实 PostgreSQL 全量迁移、真实消息服务鉴权与订阅、实机心跳或现场视频验证。未改现网，未证实实机已经上报 |

## 3. 现场仍缺什么

1. 12 月 27 日历史记录里，一次 TCP 建连等待超时，测试未进入 MQTT 认证、订阅与收报阶段。另一处拒绝连接来自旧管理网页。没有证据表明它们使用同一服务，无法据此判断账号错误、光电停机或设备没有发送。
2. 需要设备方在已运行的发布端核对直发或网关、实际生效配置、消息服务归属、边端编号和设备上报编号。与平台已有真实消息服务的单位、区域、身份、订阅许可逐项比对。只回传是否一致，凭据、源地址、原始报文留在现场。模板、视频通道和旧网页不能替代当前配置。
3. 需要核实心跳周期、时钟和镜头数据约定。现场是否提供真北、度、已标定及水平角、俯仰角、水平和垂直视场角尚未确认。画地图还需可靠安装坐标、坐标系及覆盖参数，状态报文不能替代测量。

## 4. 后续最小验证与回滚

1. 先由现场只读核对上述身份、运行配置和既有消息服务的监听与连接日志。对照上次超时时段，看连接是否到达、是否接受。来源不明就停止，不猜地址或试密码。
2. 部署前在独立 PostgreSQL 副本通过项目的 MigrationLineage 和 Flyway 验证新增迁移、原有迁移历史、旧版本回退兼容与相关集成测试。单独保留当前版本、数据库一致性备份和现场修复清单。不得执行 repair 或改写既有迁移。
3. 现场变更另行授权后再部署。平台后台有设备操作权限的人员，在设备管理的设备详情中选“绑定只读状态”，只用已核对的三项编号。不会自动创建或启用消息服务。先确认真实连接、租约和订阅 QoS 1 授权，再观察至少两个心跳周期。核对心跳时间递增、健康状态独立、朝向标定和时效，地图缺测量依据时保留未知。只记录结果和计数，不发设备命令，不拉视频。
4. 发现身份不符、误报或影响其他设备时先解除本次状态绑定。核对当前心跳与朝向已清空，迟到消息无效，专用主题已取消或共享主题仍供其他设备使用。消息服务不可达时，取消订阅的确认需等会话恢复。保留审计、历史事件、视频绑定和 ADS-B 修复。
5. 如需回退程序，先确认解绑、退订和数据备份，再切回已在副本验证的兼容版本。新增表、列、视图和迁移记录保留。若旧版本无法校验新历史，暂停回退，按预演过的备份与增量数据恢复方案办理。禁止直接删表、清历史或覆盖现场新增数据。

## 5. 代码变更说明

| 文件/类 | 方法/函数 | 方法作用 | 本次修改的代码作用 |
| --- | --- | --- | --- |
| VideoStatusBindingController、VideoStatusBindingService | change、Input.fromJson、requireBroker | 解析并授权登记 | 平台后台按版本新增或解除绑定，限制真实来源、单位与区域，保留幂等、审计及冲突保护 |
| V202612280001__eo_video_status_binding.sql | 无具体方法 | 新增接收状态表、边端标记及有效绑定视图 | 独立保存身份和最少镜头字段，不改视频登记及旧迁移 |
| VideoStatusRepository | change、lock、topics、inactiveTopics、syncGranted、disconnected、released、suspend、record、camera | 维护只读身份、订阅确认与收报状态 | 防止重复登记、控制身份冲突和过期报文复用，停用或解绑清空实时依据 |
| MqttSessionSupervisor、EoEdgeRepository | reconcile、refreshSubscriptions、ensureEdge、subscribed、expire | 刷新订阅与处理超时 | 校验完整授权，保护同主题其他设备，心跳过期转离线 |
| EoEdgeIngressService | receive、receiveStatus、passiveCamera、cameraStatus、cameraJson | 识别和处理消息 | 新通道只接收心跳与镜头状态，过滤旧包、空镜头与伪造任务字段 |
| DeviceRepository、DeviceService | where、readParameters、summary、setEnabled、delete、eoAvailability | 查询台账、汇总和状态 | 修复光电类型漏查，返回绑定和订阅标记，失效状态不计在线 |
| EoSituationService、ProtocolStatusService、TargetVideoService | evidence、item、get、noTaskReason | 业务实况与监控解释 | 统一心跳和镜头时效，区分仅可查看与可跟踪 |
| devices.js、EoStatusBinding.vue、DevicesView.vue | bindLiveVideoStatus、open、submit、refreshBinding | 管理端提交与回读 | 仅平台操作人员可按已确认编号绑定或解除 |
| deviceCatalog.js、DeviceCatalogPreview.vue、MonitorView.vue | catalogConnectionText、catalogChannelText、eoSubscriptionText、selectedStatus 及展示模板 | 列表与监控文案 | 区分未接入、待订阅、待心跳、在线、超时与健康状态 |
| situationData.js、eoCameraState.js、eoCoverage.js | toDevices、withReadOnlyEoStatus、deviceGroupState、attachEoCameraStates、eoCameraState、eoCoverageView、eoCoveragePresentation | 业务页设备与视场计算 | 使用同设备的最新状态，失效时撤下实时扇形 |
| SituationPage.vue、DeviceVideoWorkspace.vue | eoWorkspaceDevice、deviceReportText 及展示模板 | 设备状态与视频工作区 | 同步状态，缺少位置时保留设备列表，原始和 AI 通道独立 |
| VideoStatusBindingServiceTest、VideoStatusFlowTest、video-status-fixture.sql | 登记测试、exercise、send、view，SQL 无具体方法 | 接口和内存库回归 | 验证权限、事务、列表、实况与解绑 |
| deviceAccess.test.js、monitorInformation.test.js、eoStatusApi.test.js、eoCoverage.test.mjs | 组件与接口测试 | 两端回归 | 验证前后台状态、权限、通道及超时显示 |
