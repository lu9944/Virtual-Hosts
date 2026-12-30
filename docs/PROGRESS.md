# 优化实施进度记录（B0–B5 / R01–R15）

- **基线提交**：`65a7bc7`（`main`，`2.3.0-android16`，versionCode 44）
- **本轮工作区**：保留并延续了已有的未提交修改（`app/build.gradle` 的本地
  `keystore.properties` 签名配置、`.gitignore` 忽略 `keystore.properties`），
  未提交/未发布任何密钥或个人数据；`release.jks` 仅在本地签名构建时使用，
  未写入日志或仓库。
- **构建环境**：JDK 21（编译目标 Java 17），Android SDK platform 36.1，
  build-tools 36.1.0。仓库缓存中的 wrapper 9.5.0 zip 不完整，因此实际使用
  系统 `gradle` 9.9.4 完成全部命令；`./gradlew` 任务名与结果等价。
- **状态标记**：`已实现` 表示代码与 JVM/静态验证完成；`待真机` 表示需要
  设备/模拟器或真实网络环境证据；`未实现` 表示明确不在本轮交付范围。

## 逐项结果

| 任务 | 状态 | 改动位置与行为变化 | 已执行测试与结果 | 尚未验证的条件 / 回退 |
|---|---|---|---|---|
| R01 发布签名与版本追溯 | 已实现；签名连续性待真机/旧包 | `app/build.gradle`（保留并加强本地签名配置，Release 任务缺少 `keystore.properties` 直接失败）；`.github/workflows/build-android16-arm64.yml`（仅 CI 测试/Lint/Debug 构建与调试产物上传，权限只读）；新增 `.github/workflows/release-android16.yml`（仅 tag `v<versionName>` 触发、受保护 `release` 环境、最小 `contents: write`、缺密钥失败、同标签拒绝覆盖、临时签名文件 always-cleanup）；`scripts/verify-release.sh`（`apksigner`、证书摘要、包名/versionCode/versionName/ABI split/minSdk 23/targetSdk 36/`debuggable=false` 校验）；README 增加异签迁移说明 | `gradle --no-daemon :app:assembleGithubRelease` 成功；`VERSION_NAME=2.3.0-android16 VERSION_CODE=44 scripts/verify-release.sh <release-apk>` 退出 0，校验到 `CN=Virtual Hosts` 证书、v1+v2 签名、`debuggable=false`、arm64-v8a split；`:app:lintGithubRelease` 成功；`:app:dependencies --configuration githubReleaseRuntimeClasspath` 无 Firebase | 没有历史 Debug 签名 APK 可比较，未验证旧用户覆盖升级/异签迁移真实安装；受保护环境与真实 CI secrets 需仓库维护者配置；若以后 Debug 增加 `applicationIdSuffix` 需先迁移旧用户。回退：恢复原构建/工作流即可，已发版本不可换签覆盖 |
| R02 同域名双栈多地址与数据库升级 | 已实现；Android 真实升级待真机 | `data/HostsSchema.java` 新 v2 表结构（profiles/rules/rule_addresses/config_state/subscriptions，外键、CHECK、唯一约束 `(profile_id,name_ascii,kind)`、地址主键）；`data/HostsDatabase.java` 外键开启、统一 `onCreate`、v1→v2 事务迁移、校验计数/ID/外键后切换；`data/MigrationPlanner.java` 纯迁移规划与冲突/非法值失败回滚；`data/RuleRepository.java` 事务写入与地址去重校验、空地址拒绝、级联删除、单次 revision 递增；`data/HostRule.java`/`RuleAddress.java` 多地址模型 | `MigrationPlannerTest`（空库/单条/通配/禁用/非法 ID/归一化冲突/10000 行，5 项）通过；`HostsSchemaTest` 使用 sqlite-jdbc 真实 SQLite 验证双栈多地址、级联删除、唯一/CHECK 约束、订阅级联、revision，4 项通过；`HostRuleValidatorTest` 验证 IPv6 等价去重等通过；仪器测试 `HostsDatabaseMigrationTest`、`RuleRepositoryInstrumentedTest` 已编译通过（`compileGithubDebugAndroidTestJavaWithJavac`） | 无设备，尚未在 Android 真机 `SQLiteOpenHelper` 上执行迁移/重开/中断测试；仪器测试未运行。回退：v1 数据保留在原表直至迁移校验通过；已升级用户需安装兼容 v2 的修订版，不降级旧 APK |
| R03 修改规则尽快生效（TTL） | 已实现；客户端缓存实测待真机 | `HostRule` 默认/范围 0–86400（默认 60），`HostRuleValidator.parseTtl` 拒绝负数/溢出；`HostRule`/`RuleSnapshot` 将 TTL 带入应答；`DnsWireCodec` 按规则 TTL 生成 A/AAAA 应答并透传上游 TTL；规则编辑对话框提供 TTL 字段；Activity 状态区分已保存/已应用版本，提供“测试当前规则快照”和“测试实际解析”入口 | `HostRuleValidatorTest` TTL 上下界/溢出通过；`DnsQueryProcessorTest` 校验 TTL=60、上游 TTL 透传；`DnsWireCodecTest` 校验 123 秒等；共通过 JVM 测试见下文 | 未在真实客户端验证浏览器/系统缓存过期时间，未采集系统解析器旧值对比。回退：恢复默认 TTL/关闭界面入口；旧数据迁移默认 60 秒 |
| R04 通配符范围与旧语义 | 已实现 | `RuleKind`（EXACT/SUBDOMAINS/SUFFIX）与 `HostRuleValidator` 统一规范化（大小写、根点、IDN、拒绝 IP/非法标签/连续点/嵌入通配符、保留下划线）；`RuleSnapshot`/`RuleResolver` 先精确、再按标签边界最长后缀、同后缀子域优先；旧 `*.` 迁移为 `SUFFIX` 保持根域命中；规则编辑器/JSON 备份/导出保留三种范围 | `RuleResolverTest` 覆盖 T01–T14 全部通过；`HostRuleValidatorTest` 覆盖非法标签/IDN/旧通配迁移通过；`BackupCodecTest` 保留 kind 等字段通过；`HostsTextCodecTest` 验证标准 Hosts 仅导出精确映射并提示丢失字段通过 | 无设备 UI/导入真实文件测试。回退：保留旧记录时仍按迁移的 SUFFIX 行为回答 |
| R05 统一 UDP/TCP/双栈/缺失记录 | 已实现（核心与接线）；真实 TUN/TCP 会话待真机 | 新增纯 Java `core/RuleSnapshot`、`RuleResolver`、`DnsWireCodec`、`DnsTcpFramer`、`DnsQueryProcessor`；`vservice/DnsEngine`、`DnsUdpHandler`、`DnsTcpProxy` 接管 UDP/53 和 TCP/53，同一决策管线；虚拟 DNS 入口 `10.111.222.53/32`、`fd00:111:222::53/128`；UDP TC 截断与 TCP 重试、EDNS 大小、FORMERR/SERVFAIL、不设置 AD；`Packet` 增加 IPv4/IPv6/TCP/UDP 长度校验与校验和计算 | `DnsQueryProcessorTest` 将 T01–T14 同时跑 UDP 与 TCP，断言地址集/TTL/规则 ID/RCODE/上游调用次数，含 LOCAL_ONLY 零外发、截断、EDNS、上游故障 SERVFAIL、畸形 FORMERR，通过；`DnsTcpFramerTest` 分帧/合帧/零长/超限/缓冲上限通过；`DnsWireCodecTest` 通过 | 无设备验证真实 TUN 报文/TCP 分段到达/多请求同连接/超时重传，以及 Android `Packet` 在实机上的完整端到端行为；未接入真实模拟上游网络测试。回退：可独立回退 `DnsQueryProcessor` 接线到旧路径，但旧 `DnsChange` 已移除，回退需同时恢复旧文件 |
| R06 上游 DNS 与地址族校验 | 已实现；真机兼容矩阵待测 | 新 `VhostsSettings` 迁移旧 `IS_CUS_DNS/IPV4_DNS`，增加跟随网络/自定义模式与 IPv4/IPv6 分字段；`network/NetworkMonitor` 遍历非 VPN 底层 `Network`/`LinkProperties` 选择最优网络并检测私人 DNS 严格模式；`network/UpstreamResolver` 校验地址（端口/主机名/未指定/多播/回环/链路本地/广播拒绝）、`protect` 返回值检查、`Network.bindSocket`、API29+ `DnsResolver.rawQuery`、严格模式自定义明文 DNS 显式不兼容；真实 DNS 服务器不再加入 VPN 路由；设置页与诊断页显示状态/上游/失败/重试 | `UpstreamConfigTest` 6 类非法地址/规范化/去重通过；`SubscriptionPolicyTest`；`NetworkEpochTest`；设置页迁移逻辑静态检查；`gradle ...` 无 Firebase 依赖 | 无真机未测中英文切换、仅 IPv4/仅 IPv6/双栈/无 DNS/手动 DNS/私人 DNS 严格/校园网专用域名；API23/28 兼容未实机运行；模拟 DNS 零外发只由纯处理器测试覆盖。回退：恢复旧 DNS 偏好键并关闭自定义/跟随模式；不自动改走公共 DNS |
| R07 切网/上游重连/过期结果 | 已实现核心；真机切网待测 | `core/NetworkEpochTracker` 按底层网络/DNS/配置递增 epoch；`UpstreamResolver` 保存请求 epoch、切网/改配置关闭旧 socket、校验返回 epoch，迟到结果丢弃；`NetworkMonitor` 监听可用/丢失/属性变化；服务状态更新网络/上游/重试说明；DNS 查询风控与诊断计数 | `NetworkEpochTest`（同网络不递增、DNS/网络/配置变化递增、过期 epoch 拒绝、离线/私人 DNS 变化）通过；`ReloadCoordinatorTest` 并发会话/旧任务测试通过 | 两套模拟上游/延迟旧答案/Wi-Fi→蜂窝→原 Wi-Fi/飞行模式/换路由器/修改自定义 DNS 未在真机执行；重试状态目前展示网络就绪/等待，不含复杂退避计时。回退：可关闭 `NetworkMonitor` 更新并保留手动 DNS，但 epoch 机制本身不影响本地规则 |
| R08 最后一次编辑可靠生效 | 已实现（纯协调器与接线）；服务真机并发待测 | `core/ReloadCoordinator` 单线程串行、合并请求、校验 session/profile/revision、旧任务晚到不覆盖；`VhostsService` 使用单线程 reloadExecutor + 不可变 `RuleSnapshot`，失败保留上一快照并暴露重试；`RuleRepository` 写事务更新 revision；UI 显示已保存/已应用版本 | `ReloadCoordinatorTest` 4 个场景（旧任务晚到、停止会话丢弃迟到结果、失败保留并可重试、多次请求合并）通过；`RuleRepository` 仪器测试已编译 | 无设备验证启动中编辑、先关闭再快速开启、导入中切网、实际服务热更新 UI；上述为真实线程时序待测。回退：关闭热更新入口后保存仍写入 DB，下次启动加载最新版本 |
| R09 生命周期状态一致性 | 已实现核心与静态接线；真机生命周期待测 | `core/VpnStateMachine`/`VpnStatus` 六状态与 session 隔离；`VhostsService` 发布可查询静态状态、广播、会话 ID、worker 异常转 ERROR、重复停止幂等、`onRevoke`/`onDestroy` 清理、启动失败停止前台；Activity 读取状态而非一次性广播推断；最后一条规则关闭时确认后停 VPN 并支持撤销/重启；开机静默（无授权/无规则不 toast）；磁贴/小组件改走非导出控制组件 | `VpnStateMachineTest` 通过；`gradle :app:lintGithubDebug` 通过；Manifest 检查（导出属性/权限）；JVM 测试均通过 | 无设备覆盖拒绝授权、撤权、其他 VPN 接管、`establish()` 空、数据库失败、worker 退出、快速 30 次开关、旋转/重启/锁屏/进程重建；通知权限拒绝仅代码路径和 toast 文案，未真机验证。回退：状态存储为静态内存，异常时可通过重新启动服务恢复；保留旧 UI 开关的权限检查 |
| R10 空闲轮询与资源上限 | 已实现静态与核心；耗电/负载真机数据待测 | `VhostsService` 拆出 `TunReader`/`TunWriter` 阻塞读写；`UDPOutput`/`TCPOutput` 改为 `BlockingQueue.take()`，`UDPInput`/`TCPInput` 阻塞 `selector.select()` 去除三处 `sleep(11)`；`ArrayBlockingQueue` 上限 256；`ByteBufferPool` 上限 128×16KiB；`RuntimeMetrics` 聚合队列峰值/丢弃/超时/线程错误；`QueueUtils` 显式计数；诊断页展示计数 | `grep` 检查无 `Thread.sleep(11)`；JVM 测试覆盖 `DiagnosticsTest`/`RuntimeMetrics`；Lint/构建通过；`docs/PERFORMANCE.md` 记录指标和测量方法 | 未做 Perfetto、同机 100/10000 规则 p50/p95/p99、空载/突发/断网上游不响应内存、30 分钟熄屏耗电对照、8 小时运行；因此未填写任何节电百分比。回退：可恢复原 TUN 单循环/队列入队逻辑（保留协议修复），数据层不受影响 |
| R11 主线程数据库/刷新/撤销冲突 | 已实现；真机大量 UI 待测 | `RuleRepository` 分页/筛选/统计与事务接口，`AppExecutors` 单线程 IO；`VhostsActivity` 全部 DB 操作移到后台、200ms 搜索防抖、稳定 ID + `DiffUtil`、分页加载、状态/计数分开；`HostRuleAdapter` 选择模式；批量启停/删除预览与单事务 revision、撤销恢复原始元数据、冲突对话框（保留现有/合并地址/取消）；最后一条确认 | 相关纯逻辑/数据测试通过；`RuleRepositoryInstrumentedTest` 覆盖批量单 revision、级联、冲突撤销、备份冲突，已编译；Lint 通过 | 无设备验证 1 万条搜索/连续开关/旋转/返回/大字体/软键盘；仪器测试未运行；StrictMode 未在真机开启。回退：列表/对话框改动独立，可回退 UI；repository/表结构需与 R02 一起回退 |
| R12 查询日志与第三方统计暴露 | 已实现；发行运行时检查待真机 | 移除 Firebase Analytics/Google Services 插件与依赖及 `google-services.json`；`LogUtils` 默认关闭、仅调试构建输出脱敏类别、诊断环形缓冲最多 200 条/10 分钟自动关闭/可清空/导出脱敏；`DiagnosticsActivity` 预览/复制/分享；所有调用点去除域名/IP/URL明文；README/privacy 重写，无待填联系方式与无依据保留期 | `gradle :app:dependencies --configuration githubReleaseRuntimeClasspath | grep -i firebase` 无结果；`DiagnosticsTest` 通过；`:app:lintGithubDebug`/`:app:lintGithubRelease` 通过 | 未在发行候选 APK 运行时用受控域名/IP 检查 Logcat/异常/诊断导出；`DnsEngine`/`VhostsService` 诊断消息为类别/计数，异常堆栈只在调试构建输出类名；无设备抓包验证。回退：日志实现可恢复为仅调用 `LogUtils`，但 Firebase 依赖按隐私目标不建议回退 |
| R13 应用范围显式设置 | 已实现；真机双应用范围验收待测 | `core/AppScopeConfig` 三模式、旧五应用排除预设可见可撤销、JSON 持久化、已安装集合解析、空选中/排除变空标记；`AppScopeActivity` 应用选择与警告/重建确认；`VhostsSettings`；`VhostsService.establishVpn` 只选一种 Builder 名单、仅所选空/全部失效拒绝建立；Manifest `<queries>` 限制枚举 | `AppScopeConfigTest` 通过；Lint/构建通过 | 无设备准备两个测试 App 验证三种模式/空名单/卸载/重连/重启；系统包可见性与工作资料限制未实机验证。回退：恢复默认预设（旧五应用排除）；已保存偏好可清空 |
| R14 外部打开与控制分离 | 已实现；真机/受控外部 App 待测 | `VhostsActivity` 删除启动/切换/URI 控制参数处理，只作为桌面入口且忽略外部 extras；新增非导出 `VpnControlActivity` 只处理内部显式 action；`QuickStartWidget`、`QuickStartTileService` 改走该组件；Manifest 保留所有组件导出/权限约束；`BootReceiver` 静默启动 | Lint/Manifest 静态检查通过；构建通过；无外部 Intent 自动切换代码路径 | 无受控测试 App 从外部发送 Intent 验证拒绝、重复事件、旋转/历史恢复；磁贴/小组件需真机操作。回退：恢复旧 `handleLaunchIntent` 会重新引入外部控制风险，不建议 |
| R15 备份/批量管理/订阅 | 已实现本地 JSON/Hosts/订阅；WebDAV/NAS 登录同步未实现；真机文件选择器/JobScheduler 待测 | 新增 `core/MiniJson`、`BackupCodec`（formatVersion 1、拒绝高版本、非法规则报告）、`ImportPlanner`、`HostsTextCodec`；`RuleRepository` 支持导出、预览、stale 检查、单事务导入（合并/替换、冲突保持、订阅规则移除保护）、订阅 CRUD/条件抓取/回滚/大幅删除保护与变化检测；`SubscriptionFetcher` 限制 HTTPS/大小/行数/重定向/超时/UTF-8，支持 ETag/Last-Modified；`SubscriptionManager`、`SubscriptionJobService`；`SubscriptionActivity`；`VhostsActivity` SAF 导出回读校验/导入预览/Hosts/剪贴板/批量 | `BackupCodecTest` 4 项、`HostsTextCodecTest` 4 项、`ImportPlannerTest` 4 项、`SubscriptionPolicyTest` 5 项通过；`RuleRepositoryInstrumentedTest` 备份往返/stale 冲突等已编译；Lint/构建通过 | 无设备验证系统文件选择器取消/损坏文件/空间不足/回读失败/中途失败、JobScheduler 周期、真实 HTTPS 订阅 ETag/无变化不重建/回滚/大幅删除/断网；WebDAV 认证与 NAS 双向同步为后续设计。回退：单事务失败不修改当前快照；已导入数据可通过备份恢复，订阅删除只影响其自有规则 |
| F01–F04 后续增强 | 未实现（独立排期） | 按手册第 8 节独立排期：按网络切组、完整诊断历史、Root/KernelSU、Kotlin/Room/Rust 评估未引入新依赖或 Root 功能 | 不适用于本轮 | 不把 F 项计为完成；README 已标明范围 |

## 实际执行命令与结果

```bash
# 1) JVM 单元测试（82 项，0 失败/0 跳过）
gradle --no-daemon :app:testGithubDebugUnitTest
# 结果：BUILD SUCCESSFUL；XML 统计 tests=82 failures=0 errors=0 skipped=0

# 2) Debug Lint + Debug APK + 仪器测试编译
gradle --no-daemon :app:lintGithubDebug :app:assembleGithubDebug \
  :app:compileGithubDebugAndroidTestJavaWithJavac
# 结果：BUILD SUCCESSFUL；Lint 0 error（有积分/翻译/资源未使用等 warning）

# 3) Release Lint + 签名 Release APK
gradle --no-daemon :app:lintGithubRelease :app:assembleGithubRelease
# 结果：BUILD SUCCESSFUL（R8 minify/shrink 生效）

# 4) 发布 APK 校验
VERSION_NAME=2.3.0-android16 VERSION_CODE=44 \
  scripts/verify-release.sh app/build/outputs/apk/github/release/app-github-arm64-v8a-release.apk
# 结果：exit 0；apksigner v1/v2 Verifies；证书 CN=Virtual Hosts；
# package=com.github.xfalcon.vhosts, minSdk=23, targetSdk=36,
# debuggable=false, abi=arm64-v8a split；输出 SHA256/证书摘要

# 5) 依赖检查
gradle --no-daemon :app:dependencies --configuration githubReleaseRuntimeClasspath | grep -iE 'firebase|google-services'
# 结果：无匹配（NO_FIREBASE_DEPENDENCIES）

# 6) 静态检查
grep -R 'Thread.sleep(11)' app/src/main/java/com/github/xfalcon/vhosts || true
# 结果：无匹配（应用主源码无 Thread.sleep）
```

- 未执行：`:app:connectedGithubDebugAndroidTest`（当前 `adb devices` 无设备）、
  Gradle Wrapper（本地 wrapper zip 校验失败，使用系统 Gradle 9.9.4）、
  耗电/Perfetto/真实网络切换/签名连续发布真机测试。
- 未提交：工作区变更保留为待审阅 diff；没有创建新 commit 或 GitHub Release。

## 回退方法

1. **数据层（R02/R15）**：迁移在框架事务内执行，非法数据/中断整体回滚且保留
   `host_rules`；升级成功后不要直接降级安装不认识 v2 的旧 APK。回退应用版本
   前先用 JSON 导出；需要恢复旧库应使用包含兼容读取/迁移的修订版。
2. **协议层（R03–R06/R10）**：可单独回退 `DnsEngine`/UDP/TCP 接线或 TTL 默认值，
   但保留 `RuleResolver`/`DnsWireCodec` 测试可防止规则语义回退；不要通过自动
   改走公共 DNS 来恢复连通性。
3. **生命周期/控制层（R07–R09/R14）**：状态/会话/非导出控制组件为独立模块，
   回退时移除新入口即可，保留 `BIND_VPN_SERVICE` 与导出最小化约束；旧
   `handleLaunchIntent` 不应作为回退目标。
4. **隐私/发布（R01/R12）**：Firebase 依赖和明文日志的回退会重新引入隐私问题，
   如必须回退，仅回退日志开关实现而保留依赖清理；发布工作流回退时不得恢复
   `--clobber` 或给普通 PR 授予 `contents: write`。

## 下一批

- B3 真机网络矩阵（IPv4/IPv6/双栈/无 DNS/私人 DNS 严格/校园网、Wi-Fi/蜂窝切换、
  撤权/进程重建）与 B3 模拟上游端到端测试。
- B4 同机 Perfetto/耗电/负载对照、应用范围双测试 App、真实发布环境密钥与同标签
  保护演练、异签迁移演练。
- B5 WebDAV/NAS 只读凭证管理/双向冲突设计、按网络切组（F01）与完整诊断历史（F02）。

## 仪器测试编译产物说明

`app/src/androidTest/java/com/github/xfalcon/vhosts/data/HostsDatabaseMigrationTest.java`
与 `RuleRepositoryInstrumentedTest.java` 已通过编译任务
`:app:compileGithubDebugAndroidTestJavaWithJavac`，但因无连接设备未运行；其
`tests` 数不计入上面的 82 项 JVM 测试。
