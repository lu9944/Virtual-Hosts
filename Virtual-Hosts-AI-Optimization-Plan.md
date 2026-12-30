# Virtual Hosts 优化与验收手册

**适用仓库**　[lu9944/Virtual-Hosts](https://github.com/lu9944/Virtual-Hosts/)　·　**基线版本**　[2.3.0-android16，versionCode 44](https://github.com/lu9944/Virtual-Hosts/releases/tag/v2.3.0-android16)　·　**编制日期**　2026-12-30

**评审基线**　[`65a7bc7`](https://github.com/lu9944/Virtual-Hosts/commit/65a7bc7a6dea3544c8124761411865b295f821ac)　·　**上游对照**　[`x-falcon/b5079d4`](https://github.com/x-falcon/Virtual-Hosts/commit/b5079d46f5e4a11a588d6e09ce93920f55332320)　·　[分支提交历史](https://github.com/lu9944/Virtual-Hosts/commits/main/)

> 建议第一批先把旧规则安全导出，随后验证修改后实际生效的规则版本，并确保手机从 Wi-Fi 切到蜂窝网络后仍能解释查询去向。文末提供开发 AI 提示词。本文不代表代码已经修改或通过真机验收。

**快速定位**　[任务总表](#1-使用方式与任务总表)　·　[数据保护](#3-分发升级与旧数据保护)　·　[分批实施](#9-建议实施顺序与回退方法)　·　[验收样例](#10-回归测试与验收清单)　·　[复制开发提示词](#11-交给开发-ai-的执行提示词)

## 1. 使用方式与任务总表

先读第 2 节确认当前行为，再按下表和第 9 节的顺序分批实施。表中编号可直接用于提交说明、测试名称和进度记录。P0 表示建议在面向日常使用的下一次正式分发前优先解决，P1 影响稳定性、可维护性或隐私，P2 对应批量管理与扩展。优先级属于工程安排，不代表漏洞评级。

**证据范围**　“已确认”指基线代码或发布页能直接证明的行为。“推演”指存在对应执行路径，出现频率和设备影响仍要实测。“提案”指本文建议的新行为、数值或设计。评审覆盖上游对比、分支的 5 次新增提交和主要运行路径，未执行完整 Android 构建、持续耗电测试或多机网络测试。

| 编号 | 优先级 | 问题或缺口 | 本项完成的判断标准 |
|---|---|---|---|
| [R01](#r01-发布签名和版本追溯) | P0 | Releases 发布 Debug 包，同版本资产可被替换 | 正式签名可连续覆盖升级，旧包有数据迁出方案，版本可追溯 |
| [R02](#r02-同域名双栈多地址与数据库升级) | P0 | 单域名唯一约束阻止双栈，旧数据缺少迁移实现 | 同一条规则可保存 A、AAAA 和多地址，升级失败能回滚 |
| [R03](#r03-让修改后的规则尽快生效) | P0 | 本地应答 TTL 固定 86,400 秒 | 新查询按规则返回正确 TTL，界面区分缓存与规则版本 |
| [R04](#r04-把通配符范围写清楚并保留原规则语义) | P1 | 通配符提示与根域匹配行为有歧义 | 旧规则保持原行为，新规则明确是否包含根域 |
| [R05](#r05-统一-udptcp双栈与缺失记录处理) | P0 | 只改写 UDP 53 的 A、AAAA，其他路径可能返回不同结果 | UDP、TCP 共用匹配器，缺失地址族有明确策略 |
| [R06](#r06-上游-dns-与地址族校验) | P0 | 上游 DNS 随语言变化，IPv6 写死，自定义地址族校验不完整 | 默认跟随底层网络，手选服务器按地址族使用，故障不静默改走公网 |
| [R07](#r07-切网上游重连与过期结果) | P1 | 切网后套接字、缓存与查询归属可能错乱 | 切网后只接受当前网络的结果，旧连接可回收 |
| [R08](#r08-让最后一次编辑可靠生效) | P1 | 每次热更新另起线程，旧快照可能覆盖新快照 | 连续编辑后最终生效版本严格等于数据库最新版本 |
| [R09](#r09-消除显示运行但没有解析的状态差异) | P1 | 服务启动、停止、失败与界面状态可能不同步 | 失败可见，撤权能停止，最后一条规则关闭后的行为一致 |
| [R10](#r10-减少空闲轮询并约束资源使用) | P1 | 三处 11 ms 轮询，队列没有容量上限 | 空闲无固定轮询，过载时资源有上限，提供优化前后数据 |
| [R11](#r11-主线程数据库操作列表刷新和撤销冲突) | P1 | 主线程读写 SQLite、全量刷新、撤销可能冲突 | 数据库工作移出 UI 线程，批量规则可操作，冲突不崩溃 |
| [R12](#r12-减少查询日志与第三方统计的数据暴露) | P1 | 原始域名与 IP 写日志，统计依赖和隐私说明需核对 | 默认不记录明文查询，明确统计开关、数据范围及发布变体 |
| [R13](#r13-应用范围改成显式设置) | P1 | 固定排除 5 个应用，作用范围不可见 | 可配置应用范围，空名单或应用卸载时不会意外扩大范围 |
| [R14](#r14-将外部打开应用与控制服务分开) | P1 | 导出的主界面同时处理 VPN 控制意图 | 桌面、磁贴、小组件正常，未授权外部输入不能直接切换 VPN |
| [R15](#7-r15-备份批量管理订阅与恢复) | P2 | 旧版文件、网络 Hosts 管理入口缺失 | 本地备份与还原优先完成，批量导入、订阅具备预览和回退能力 |

**范围约束**　保留现有免 Root 本地 VPN、Java 17、AndroidX、Material 3、SQLite 和 minSdk 23。默认继续只为 DNS 相关目标设置路由。优先复用可测试的现有实现。未经明确决定，不提高最低系统版本、不改包名、不强制更换开发语言、不改成接管全部流量的 VPN。后续新增功能见第 8 节。

## 2. 现有实现与应保留的改进

| 上游至分支的变化 | 代码或提交依据 | 后续要保留的能力 |
|---|---|---|
| 构建适配 | [534c33f](https://github.com/lu9944/Virtual-Hosts/commit/534c33f21784bfef1576507a106aaffb57741a2f)、[851713b](https://github.com/lu9944/Virtual-Hosts/commit/851713bba3b3d055bc929d8677f0e28c10fbb6f1) | Java 17、AndroidX、compileSdk 36.1、targetSdk 36、arm64-v8a 构建、Lint 与测试任务。上游本来已面向 API 36 |
| 界面与构建维护 | [c6982f6](https://github.com/lu9944/Virtual-Hosts/commit/c6982f657d01548eddbdff424bd9a0dcf5cec1f5)、[b5b8da0](https://github.com/lu9944/Virtual-Hosts/commit/b5b8da061c73585aa3496fb7ec793777ea0ea1ed) | 简中、繁中、越南语等已有文案和持续构建产物 |
| 规则管理与发布 | [65a7bc7](https://github.com/lu9944/Virtual-Hosts/commit/65a7bc7a6dea3544c8124761411865b295f821ac) | SQLite、逐条增删改查、启停、搜索、撤销、深色配色、运行中重载、移除付费依赖、生成校验文件 |
| 免 Root 解析 | [上游解析器](https://github.com/x-falcon/Virtual-Hosts/blob/b5079d46f5e4a11a588d6e09ce93920f55332320/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java)、[现有解析器](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java) | 继续支持精确域名、旧版点前缀、IPv4 和 IPv6。通配和按地址族识别是上游已有能力 |

**当前请求路径**

1. [VhostsActivity](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L385-L498) 校验规则并写入 [HostsDatabase](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/data/HostsDatabase.java)，触发刷新。
2. [VhostsService](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L169-L203) 读取启用记录，[DnsChange](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L121-L148) 构建 IPv4、IPv6 两张表，最后整体替换引用。这避免了逐个 DNS 请求访问 SQLite，必须保留。
3. [VPN 配置](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L209-L253) 把指定 DNS 服务器地址加入路由。系统路由按 IP 前缀选择，无法仅凭 `addRoute` 精确到端口。发往这些地址的其他流量也可能进入 TUN。
4. [UDPOutput](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/UDPOutput.java#L72-L112) 检查目的端口 53。命中时直接回包，未命中走转发。[TCPOutput](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/TCPOutput.java) 当前没有同等的本地 DNS 匹配路径。

**快速复核**　开发 AI 先记录实际 HEAD、分支、工作区差异与基线的关系。若后续提交已修复某项，给出对应代码和测试证据并跳过重复修改。以下命令用于已有的本地仓库，缺少历史对象时保留说明即可。

```bash
git status --short --branch
git rev-parse HEAD
git log -8 --oneline
git diff --stat 65a7bc7a6dea3544c8124761411865b295f821ac HEAD
./gradlew --version
./gradlew :app:tasks --all
```

## 3. 分发、升级与旧数据保护

### R01 发布签名和版本追溯

**依据**　[发布页](https://github.com/lu9944/Virtual-Hosts/releases/tag/v2.3.0-android16) 明确标注 `githubDebug`，包名为 `com.github.xfalcon.vhosts`。[工作流](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/.github/workflows/build-android16-arm64.yml#L44-L102) 构建 Debug，允许对同一标签使用 `--clobber`，并从 Gradle 文件读取版本。[构建脚本](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/build.gradle) 给 Debug 版本名增加后缀。发布标题、标签与 APK 内实际版本可能不完全一致。没有比对两次实际 APK 的证书，不能断言历史安装包一定无法覆盖。

**实施顺序**

1. 先给现有安装用户准备 R15 的本地导出与恢复能力。对已安装旧包和候选新包分别执行 `apksigner verify --verbose --print-certs`，比较包名、签名证书 SHA-256 和 `versionCode`。只保存公开证书摘要。现有 Debug 构建能否继续签同一证书要实查。
2. 旧签名可用时，可先提供同签名、较高版本号的迁移构建供用户导出。旧签名不可用且旧包没有导出功能时，先保留原安装，提供从旧界面逐条抄录或根据原文件重建的路径，明确哪些字段无法恢复。可评估独立包名并行安装的迁移版，另一包无法自动读取原应用私有数据库。不要在备份与恢复都未验证时卸载旧应用。
3. 普通提交只跑构建、单测、Lint 和测试产物上传。正式标签触发独立的受保护发布任务，使用持久的专用签名密钥构建 `githubRelease`。密钥和密码走受保护的 CI 凭据，临时签名文件在结束后清理，日志和制品中不包含凭据。仅发布任务授予 `contents: write`，不让外部 PR 读取密钥。
4. 从最终 APK/构建输出元数据核验包名、版本名、递增版本号、签名、ABI 和 `debuggable=false`。每个正式版本使用唯一标签并绑定实际提交。相同标签若已有不同资产则失败，禁止静默覆盖。保留 APK、SHA256SUMS、提交 SHA、签名证书摘要和变更说明。文件哈希不能替代签名校验。
5. 若以后为调试包增加 `applicationIdSuffix`，先处理现有用户。正式版本的包名与签名组合固定下来，后续覆盖升级都沿用该组合。

**验收**　两次连续候选 Release 用同一证书、递增版本号，实机覆盖升级后原规则和启用状态保留。异签场景给出可操作的迁移说明。普通 PR 不发布也不接触签名密钥。同一标签重跑不会替换资产。参考 [Android 应用签名](https://developer.android.com/studio/publish/app-signing) 和 [apksigner](https://developer.android.com/tools/apksigner)。

### R02 同域名双栈、多地址与数据库升级

**依据**　[表结构](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/data/HostsDatabase.java#L16-L34) 将域名设为 `UNIQUE COLLATE NOCASE`，[编辑器](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L419-L451) 也会按域名拒绝重复。即使只删除唯一约束，[内存表](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L121-L148) 的单值 `put` 仍会覆盖同类型地址。原表同域名先写 A 再写 AAAA 的唯一约束冲突已经用 SQLite 复现。

**数据模型提案**　保留 `SQLiteOpenHelper`，将规则与地址拆开。每条规则拥有一个开关、一个匹配范围和一组地址。IPv4/IPv6 各自去重，顺序稳定。以下 DDL 是可验证的迁移起点。表名为建议值，已有同等结构时按项目实际调整。

```sql
CREATE TABLE profiles (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE
);
INSERT INTO profiles(id, name) VALUES (1, 'Default');

CREATE TABLE rules (
  id INTEGER PRIMARY KEY,
  profile_id INTEGER NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  name_ascii TEXT NOT NULL COLLATE NOCASE,
  kind TEXT NOT NULL CHECK (kind IN ('EXACT', 'SUBDOMAINS', 'SUFFIX')),
  enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
  ttl_sec INTEGER NOT NULL DEFAULT 60 CHECK (ttl_sec BETWEEN 0 AND 86400),
  missing_policy TEXT NOT NULL DEFAULT 'FORWARD'
    CHECK (missing_policy IN ('FORWARD', 'LOCAL_ONLY')),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  UNIQUE (profile_id, name_ascii, kind)
);
CREATE TABLE rule_addresses (
  rule_id INTEGER NOT NULL REFERENCES rules(id) ON DELETE CASCADE,
  rrtype TEXT NOT NULL CHECK (rrtype IN ('A', 'AAAA')),
  address TEXT NOT NULL,
  sort_order INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (rule_id, rrtype, address)
);
CREATE INDEX ix_rules_active ON rules(profile_id, enabled);
CREATE TABLE config_state (
  singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
  revision INTEGER NOT NULL
);
INSERT INTO config_state(singleton, revision) VALUES (1, 0);
```

**迁移步骤**

1. 先核实当前数据库名、`DB_VERSION` 和所有已发布 schema。基线为 `virtual_hosts.db`、版本 1、表 `host_rules`。在 `onConfigure` 开启外键。新装 `onCreate` 和 `onUpgrade` 复用同一建表函数，旧版本按实际版本逐级升级。`onUpgrade` 已由框架包在事务中，异常抛出让框架整体回滚。
2. 逐行读取 `_id/domain/ip/enabled/created_at/updated_at`。保留原 ID、时间和开关，放入默认组。普通域名转 `EXACT`，原有 `*.` 或 `.` 记录转 `SUFFIX` 保留旧行为。存储规范化域名时去掉匹配前缀和末尾根点。IP 只用数字地址解析器分类并规范化，不触发外网查询。
3. 原规则缺失地址族的策略保留 `FORWARD`，TTL 按 R03 的变更说明转为 60 秒。每条旧记录迁入一条地址。迁移期间发现非法数据或归一化冲突时给出具体记录 ID 和原因，停止并回滚。不得使用 `INSERT OR REPLACE` 静默吞掉旧记录。
4. 核对总数、启用数、地址数、ID 集合和外键检查，再完成切换。写入操作在单个事务内修改规则、地址和 `revision`。启用的映射至少有一条合法地址，表单与仓储同时校验。别把空地址列表解释成“屏蔽域名”。
5. 回退使用升级前导出或兼容读取新 schema 的修复版本。旧表若暂时保留，只能用于迁移核验，不能在用户已继续编辑后直接恢复旧表。避免无条件删库、降级安装或双写两个互不一致的来源。

**验收**　覆盖空库、1 条、1 万条、禁用、通配、无效值、迁移中断和重新打开。新增同一规则下 2 个 IPv4 与 1 个 IPv6 后，A 返回两个地址，AAAA 返回一个地址。重复等价 IPv6 文本合并，删除规则后无孤立地址。参考 [SQLiteOpenHelper](https://developer.android.com/reference/android/database/sqlite/SQLiteOpenHelper) 与 [SQLiteDatabase](https://developer.android.com/reference/android/database/sqlite/SQLiteDatabase)。

## 4. 规则匹配与 DNS 解析

### R03 让修改后的规则尽快生效

**依据**　[DnsChange.java 95–97 行](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L92-L108) 为本地 A 和 AAAA 应答写死 `86400`。24 小时是返回的 TTL，客户端实际缓存时长各异。内存热更新不影响已经返回的应答、现存连接或浏览器的连接池。

**改法**

- 新建规则默认 TTL 建议 60 秒，可选调试 0 秒、家庭 30 秒、一般 60 秒、稳定环境 300 秒。第一版可将范围设为 0–86,400 秒，界面标明单位，拒绝负值和溢出。已有规则变更默认值应写进更新说明。每个应答的同一记录集使用一致的 TTL。
- 从生效快照读取 TTL，A、AAAA、UDP、TCP 走同一应答生成逻辑。透传上游答案时保留原始 TTL。第一阶段不新增上游缓存。如后续加入缓存，键至少区分网络、配置版本、域名、类型、类别和上游，按剩余寿命返回，容量有界。
- “已保存”表示数据库提交成功，“已应用”表示运行中的解析器已经切到相同版本。提供“测试当前规则”和“测试实际解析”两个入口。提示关闭旧连接或等待客户端缓存到期，不宣称能清空其他 App 的缓存。

**验收**　将 `nas.example.test` 从 `192.0.2.10` 改到 `192.0.2.20`，等待“已应用”，发起独立的原始查询。检查下一次应答地址和 TTL，再单独记录系统解析器和浏览器是否仍用旧值。测试 0、60、86400、负数、超大数值。参考 [RFC 1035 第 4.1.3 节](https://www.rfc-editor.org/rfc/rfc1035.html#section-4.1.3)。

### R04 把通配符范围写清楚并保留原规则语义

**依据**　[校验器](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/data/HostRuleValidator.java) 把 `.example.test` 归一为 `*.example.test`，[HostRule.getMatchKey](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/data/HostRule.java#L52-L70) 转成 `.example.test.`。[查询循环](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L70-L91) 精确匹配失败后先在完整域名前补一个点，因此根域 `example.test` 也会命中。[中文界面](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/res/values-zh/strings.xml) 只提示匹配所有子域名。旧版存储已丢失最初输入形式，不能根据星号推断用户原意。

**建议的匹配规则**

| 类型 | 建议录入方式 | 匹配根域 | 匹配一级与多级子域 |
|---|---|---|---|
| `EXACT` | `example.test` | 是 | 否 |
| `SUBDOMAINS` | 新建 `*.example.test`，显示“仅子域” | 否 | 是 |
| `SUFFIX` | `.example.test` 或勾选“含根域” | 是 | 是 |

1. 校验、存储、导入、试算、线上解析共用规范化函数。域名去空格，按 `Locale.ROOT` 转小写，允许一个 DNS 根点，拒绝空标签、连续点、嵌入通配符、非法长度和作为域名填写的 IP。旧版允许的下划线标签保持兼容。若增加中文域名，使用明确的 IDN 转换规则和长度测试，展示原文及 ASCII 结果。IP 规范化禁止触发 DNS 查询。
2. 同时只启用一个配置组。组内先匹配已启用的精确项，再取**按标签边界匹配的最长后缀**。同后缀两种范围都可命中时，子域优先取 `SUBDOMAINS`，根域只取 `SUFFIX`。禁用项不参加匹配，可能露出更宽规则，界面预演要显示这一点。
3. **先选域名规则，再选地址族**。一旦选定具体规则，另一个地址族的处理由该规则决定，不能再回到父级通配项找地址。显示最终规则 ID、范围和所属组。不要用不检查标签边界的普通字符串 `endsWith`。

**验收**　使用第 10 节样例覆盖根域、多层子域、相似后缀、大小写、尾点、禁用和精确优先。导入一条旧通配记录后，升级前后根域结果保持一致。导出后重新导入时三种范围可无损还原。

### R05 统一 UDP、TCP、双栈与缺失记录处理

**依据**　[UDP 转发入口](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/UDPOutput.java#L72-L96) 仅在 UDP 目的端口为 53 时调用规则引擎。[解析器](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L51-L114) 只处理 A 和 AAAA，查无规则、类型不支持和异常都会返回 `null`。[TCP 转发](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/TCPOutput.java#L61-L139) 没有同等匹配逻辑。只配置内网 A 时，AAAA 可能从上游得到另一地址。真实连接最终选用哪个地址取决于客户端与网络。

**第一步，抽取无 Android 依赖的匹配核心。** 让 `RuleResolver` 的输入为已规范化的 DNS 问题和不可变规则快照，输出明确的决策类型。每个查询只读一次快照。把报文编解码、规则选择、上游请求、TUN 读写分开测试。

| 输入情况 | 建议决策 | 上游行为 |
|---|---|---|
| 有匹配规则且有目标类型的地址 | `ANSWER`，返回该类型的全部有效地址 | 不转发 |
| 匹配域名，缺少 A 或 AAAA，策略为 `FORWARD` | 原请求交给指定上游 | 仅按当前上游策略转发 |
| 匹配域名，缺少 A 或 AAAA，策略为 `LOCAL_ONLY` | `NOERROR`，答案为空，即 NODATA | 不转发，不能用 NXDOMAIN 否定整个域名 |
| 命中 `LOCAL_ONLY` 的同名 HTTPS、SVCB 或其他未配置类型 | 本地策略明确要求整名不外发时，按空答案处理并提示功能取舍 | 不向上游发送该名称 |
| 没有匹配规则 | `FORWARD` | 使用 R06 选定的网络和服务器 |
| 报文格式无效、规则引擎异常、上游不可用 | 可安全回应时分别考虑 FORMERR 或 SERVFAIL，不能安全回应时丢弃并计数 | 解析异常不能被当成普通未命中重新发送 |

“仅 IPv4”可以表示只录入 A 并选择 `LOCAL_ONLY`，IPv6 同理。新建时清楚展示“缺失类型交给上游”和“仅本地回答”的差异。针对私有命名空间可另设整段禁止外发的域名列表，避免仅配置个别名称后误以为整个域都受到保护。上述承诺只覆盖进入本应用的查询。

**第二步，让两种传输使用相同决策。**

- UDP 和 TCP 都校验目的地址、端口和 DNS 结构。TCP/53 需处理两字节大端长度、分段到达、多个请求合并、同连接多问、超时和序列化回写。沿用现有会话机制或采用成熟实现，在 TCP 字节流重组之后处理 DNS 帧。不能把单个 TCP 包直接喂给 UDP 解析函数。
- 保留查询 ID、原问题和正确的请求标志语义。合成响应需明确 QR、RCODE 和答案数量，保留适用的 RD 等标志，不能给本地合成记录标记未经验证的 AD。正确处理 EDNS 的响应大小和 UDP 截断标志 TC，客户端改用 TCP 时仍命中同一规则。验证 IPv4、IPv6 报文长度和校验和。
- 上游传输与客户端传输分开。UDP 上游应答被截断时，按选定策略通过 TCP 重试或正确返回 TC。核对请求来源、ID 与问题，限制未完成请求数、单连接缓冲和超时时间。异常路径按原始未修改报文处理或结束，绝不转发已经改写了一半的缓冲区。
- 只处理应用实际接收到的 DNS。应用内置 DoH、DoT、DoQ、直接访问 IP、已有连接以及未路由进 VPN 的请求可能不经过该流程。诊断页列出这些边界，不自动更改系统私人 DNS、不解密第三方加密流量。HTTPS/SVCB 的地址提示也可能影响客户端选择。

**验收**　同一问题经 UDP/53、TCP/53 和 UDP 截断后 TCP 重试，返回相同规则 ID、地址集和 TTL。使用模拟上游统计调用量，命中 `LOCAL_ONLY` 的 A、AAAA、HTTPS、SVCB 均为零次外发。无效帧、断流和超时不会令服务退出。参考 [RFC 7766](https://www.rfc-editor.org/rfc/rfc7766.html)、[RFC 2308](https://www.rfc-editor.org/rfc/rfc2308.html) 和 [RFC 9460 第 7.3 节](https://www.rfc-editor.org/rfc/rfc9460.html#section-7.3)。

### R06 上游 DNS 与地址族校验

**依据**　[默认资源](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/res/values/strings.xml) 为 `8.8.8.8`，[简中资源](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/res/values-zh/strings.xml) 为 `114.114.114.114`，[偏好设置](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/res/xml/preferences.xml) 的自定义输入默认值又是 `8.8.8.8`。[服务](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L209-L235) 固定添加 `2001:4860:4860::8888`。[SettingsFragment](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/SettingsFragment.java#L24-L46) 只检查能否解析成数字地址，服务对自定义字段总是传前缀 32。把 IPv6 填入该字段时可能导致建立路由失败或路由范围不符合意图。

**实施方案**

1. 提供“跟随当前网络”“指定 DNS”“按域名配置上游”三种选择。第一版完成前两种，分域解析可随分组上线。新装默认跟随当前网络，升级保留有效的用户自定义配置。将地址从多语言资源移出，修改语言不改变解析路线。
2. 优先选出当前使用的非 VPN 底层 `Network`。结合 `NetworkCapabilities`、`LinkProperties` 及其变更回调跟踪网络，区分 Wi-Fi、蜂窝与离线状态。不要简单取系统列表第一项，也不要把 VPN 自己配置的 DNS 当作上游。没有公网验证的校内网络仍可能提供可用的内网 DNS。
3. 配置和运行时两处都做同一套校验。使用规范化后的纯数字地址，拒绝端口混填、空值、歧义、未指定地址和多播地址。自定义 IPv4、IPv6 可以分别管理，若把服务器地址直接加入 VPN 路由，只使用 IPv4 `/32`、IPv6 `/128`，不再额外注入固定公共服务器。
4. 推荐把 **VPN 内部的 DNS 接收地址** 与 **真实上游地址** 分离。选择与当前网络、路由、用户目标均不冲突的虚拟地址，仅路由到这些虚拟地址，避免连同真实 DNS IP 上的其他服务一起接管。保留已有双栈连通性，避免扩大到默认路由。若第一轮仍使用真实上游 IP 作为 VPN 目标，保留其非 DNS 转发路径，变更服务器时重建 TUN。
5. 跟随系统时，API 29 及以上可评估 `DnsResolver.rawQuery` 配合明确的底层 `Network`，验证私人 DNS、应答 ID、取消及平台缓存行为。仅适用于系统选择上游的路径。自定义普通 DNS 或低版本兼容路径采用受保护并绑定到底层网络的上游套接字。使用 `protect` 时必须检查返回值，失败则关闭并记录原因，避免回环。使用 `Network.bindSocket` 时在连接前绑定，显式绑定后按需同步 `setUnderlyingNetworks`。
6. API 28 及以上检查底层网络的私人 DNS 状态。严格模式下保持加密与服务器身份校验。不能遵守时明确报告“不兼容”并阻止静默降级，禁止把加密 DNS 主机当作普通 53 端口服务器使用。对未显式配置备用服务器的请求，超时后返回可解释的失败。内网专用后缀不回退到公网。

**验收**　中英文切换结果一致。仅 IPv4、仅 IPv6、双栈、无 DNS、手动 DNS、私人 DNS 严格模式、校园网专用域名各测一次。手动 IPv6 绝不创建 `/32`，校园专用上游不可用时公共模拟 DNS 收包为零。测试访问真实 DNS 地址上的非 DNS 服务是否仍正常。

### R07 切网、上游重连与过期结果

**依据**　[服务建链](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L209-L253) 在建立 VPN 时读取设置，[UDPOutput](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/UDPOutput.java#L55-L112) 缓存连接，通道键中没有网络代次。基线没有看到完整的切网失效与重建流程。能否稳定复现“切网后不解析”需要真机验证。

**改法**

- 统一管理 `networkEpoch`。选中的底层网络、DNS 列表、用户指定上游或规则所属网络改变时递增代次。对于短时间重复通知合并处理，明确断网时立即停止向失效网络发送。
- 每个上游请求记录发起时的网络代次、会话和规则版本。连接池按网络隔离，切网时取消旧请求、清理旧通道和旧缓存，迟到包不能写入新会话。重新派发前再次检查当前组、域名外发策略与重试预算。
- 虚拟 DNS 入口不变时只替换上游。路由或按应用范围变化时由单一控制器协调重建。重连使用有限重试与退避，网络恢复可以提前唤醒。用户停止或系统撤权后取消重试，停止时注销回调。API 23 与后续版本的可用回调不同，应保留兼容分支。
- 设置页显示“当前底层网络、实际使用的 DNS、最近失败原因、重试状态”。避免默认展示完整 SSID、内网主机名和历史查询。选择不确定时提供手动模式。

**验收**　两套模拟上游对同名查询给不同地址。先让旧网络响应延迟，再切换新网络，确保旧答案不会污染新状态。真机执行 Wi-Fi → 蜂窝 → 原 Wi-Fi、飞行模式恢复、由一台路由器切换到另一台、修改自定义 DNS。记录网络可用到第一次正确回答的耗时及是否需要手动重启。

**平台依据**　[网络状态与回调](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) · [VpnService](https://developer.android.com/reference/android/net/VpnService) · [Builder 路由](https://developer.android.com/reference/android/net/VpnService.Builder) · [LinkProperties 私人 DNS](https://developer.android.com/reference/android/net/LinkProperties) · [Network.bindSocket](https://developer.android.com/reference/android/net/Network) · [DnsResolver](https://developer.android.com/reference/android/net/DnsResolver)

## 5. 热更新、VPN 生命周期与性能

### R08 让最后一次编辑可靠生效

**依据**　[重载入口](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L189-L203) 每次创建一个线程。[数据库读取](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/data/HostsDatabase.java) 与 [内存表替换](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L121-L148) 分别同步，缺少跨步骤的版本校验。假设线程 A 读取旧数据后暂停，线程 B 先写入新快照，随后 A 恢复，旧快照仍有机会覆盖新快照。启动时 `isRunning=false` 也会跳过更新。以上属于并发时序推演。

**改法**

1. 引入应用级 `RuleRepository` 和单一 `ReloadCoordinator`。用同一事务完成规则写入与 `revision + 1`，提交成功后发送最新版本号。使用单线程执行器或单一消费者，连续变化可合并到最新一次。批量导入只发一次刷新。
2. 在同一读事务取得规则、选中组和版本号。后台生成只读索引并预解析地址，发布前校验服务会话、选中组、最新请求版本和已应用版本。最终比较与替换放在同一串行控制路径。旧任务即使晚完成，也不能写回新会话。
3. 按 `sessionId / profileId / revision` 记录运行状态。启动和重新连接时从数据库补读最新版本，避免启动期间错过通知。网络切换与规则切换共用一套有序的发布逻辑。
4. 失败保留**同一会话、同一网络策略下**的上一份有效快照并显示失败及重试。组或信任边界已改变时不能沿用上一网络的私有规则。保存失败时不改生效版本，界面恢复对应旧值。
5. 仅规则内容、TTL 或启用开关变更时热替换，无需重启 VPN。路由、应用列表等配置变更交给 R09 处理。界面分别显示持久化版本和运行版本，前台服务未运行时显示“已保存，下次启动生效”。

**验收**　用测试屏障控制旧任务晚于新任务完成，断言最终版本没有倒退。连续启停同一条规则 100 次，数据库、UI、查询结果一致。再覆盖启动中编辑、重载异常、暂停后恢复、先关闭再快速开启、导入期间切网。测试使用可控调度器，避免依靠随机等待判断通过。

### R09 消除“显示运行但没有解析”的状态差异

**依据**　[界面启动入口](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L347-L374) 会根据启动请求结果更新开关，[服务启动](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L121-L165) 还要异步读库、建立接口并启动工作线程。启动时无规则直接退出，运行中重载为零条却只输出计数。[TUN 读写循环](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L396-L456) 退出时也需要通知控制层。

**建议状态与动作**

| 状态 | 进入条件 | 显示与处理 |
|---|---|---|
| `STOPPED` | 用户停止且清理完成 | 显示已停止，保留规则 |
| `PREPARING` | 等待用户授权 | 显示授权中，取消后还原开关 |
| `STARTING` | 已请求服务，正在准备规则与接口 | 显示启动中，此时允许取消，重复请求合并 |
| `RUNNING` | 当前会话的 TUN、规则和工作任务均就绪 | 显示启用条数、已应用版本和上游状态 |
| `STOPPING` | 用户停止、系统撤权或需重建 | 取消后台任务，等待资源清理，新的启动请求排队 |
| `ERROR` | 建链失败、工作线程异常、配置不可恢复 | 显示原因与恢复入口，不能保持绿色运行状态 |

- 由服务统一发布可查询的当前状态，主页面、通知、快捷磁贴和桌面小组件只订阅状态。页面重建时先读取当前状态，不能只依赖一次性广播。区分“读库异常”“零规则”“VPN 未授权”“网络未就绪”和“建立接口失败”。
- 每次启动生成新会话。停止、`onDestroy`、`onRevoke`、异常和重复停止执行幂等清理。取消任务、唤醒阻塞循环、关闭通道与 TUN、注销网络监听并收回通知。用会话编号隔离旧线程的 `finally`，防止清掉下一次启动的资源。
- 建议普通手动模式关闭最后一条时提示并停止 VPN，若用户撤销删除则恢复规则并提示可重新启动。若支持始终开启或系统锁定 VPN，先单独验证无规则、断网、未匹配流量，不可沿用自动停止策略造成断网。尚不支持时清晰标示并按平台文档显式声明支持范围。
- 核对 [Manifest](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/AndroidManifest.xml)、[BootReceiver](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/BootReceiver.java)、[磁贴](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/QuickStartTileService.java) 与 [桌面组件](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/QuickStartWidget.java)。保留系统的 `BIND_VPN_SERVICE` 保护。检查当前 `specialUse` 声明、目标 API、实际启动来源与平台允许的前台服务类型，不能仅按名称更改类型。开机时未授权或无规则应安静退出，通知权限被拒时给出状态说明，不能把通知授权等同于 VPN 授权。

**验收**　覆盖拒绝授权、授权撤回、其他 VPN 接管、`establish()` 返回空、数据库打开失败、工作线程退出、快速连按 30 次、旋转屏幕、重启、未解锁状态和进程重建。切换期间允许准备新接口，每个请求只能归属一个有效会话。停止后线程、通道和回调数量回到空闲基线。

### R10 减少空闲轮询并约束资源使用

**依据**　[VhostsService](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L412-L448)、[UDPOutput](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/UDPOutput.java#L68-L78)、[TCPOutput](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/TCPOutput.java#L61-L70) 都有 `Thread.sleep(11)`。服务创建三条无界 `ConcurrentLinkedQueue`。11 ms 仅表示代码请求的休眠时长，不能据此换算耗电量或硬件唤醒数。当前三处轮询是否主导耗电必须对照测量。

**改法**

1. 先记录 TUN 空读数、队列深度与峰值、任务等待时间、超时、丢弃、缓冲池持有量和线程退出原因。按计数聚合，默认不采集具体域名。
2. 网络输出消费者用有界阻塞队列或事件驱动方式等待。建议先以每队列 256 项做试验，同时限制总字节量，记录峰值后调整。队列满时使用有界等待、显式失败和统计，释放缓冲区。TCP 不能无声丢掉流中间的一段数据，必须由会话层处理背压或关闭。
3. TUN 推荐拆成独立读任务和写任务，或使用可被停止事件唤醒的文件描述符轮询。读端阻塞期间，写端必须能把网络返回包及时送回设备。不要在当前单线程读写循环里仅开启 `setBlocking(true)`。设计可中断的停机方案，实测跨线程关闭文件描述符和唤醒操作能否令读任务按时退出。
4. 让每个缓冲区拥有明确的使用方和释放点。检查网络异常、队列满、取消、未知报文等分支。Selector 使用注册与唤醒措施，非阻塞写返回零时等待可写事件，避免忙等。正常运行中监控工作线程异常并回报 R09。
5. 把数字 IP 到二进制地址的转换移到加载阶段。匹配先用不可变映射和标签后缀查找，减少重复字符串和日志创建。基准证明存在实际瓶颈后再考虑后缀树、缓存或原生引擎。

**验收**　用单次查询后停止发送的场景确认，最后一条答案无需下一个请求触发即可回写。断网、突发查询、上游不响应时内存与队列有界。空载不再固定每 11 ms 执行检查。按第 10 节做同机对照，只有测得实际差异后才写节电比例。

## 6. 管理界面、隐私与控制入口

### R11 主线程数据库操作、列表刷新和撤销冲突

**依据**　[列表加载及搜索](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L260-L319) 同步读全表、遍历筛选，[保存、开关、删除与撤销](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L425-L498) 直接读写数据库并重新加载全部记录。删除后撤销采用新插入，如果期间出现同名记录，可能触发唯一约束。现有撤销也无法保留全部原始元数据。

**改法**

- 把首次建库、迁移、查重、写入、计数和查询统一移到仓储执行器。主线程只接受与当前页面、最新搜索词相符的结果。可先使用 Java `ExecutorService` 加主线程回调，不要求先重写为 Kotlin。
- 列表用稳定 ID 和 `DiffUtil` 提交不可变结果，避免切换一个开关就全量重绑。大列表分批加载，搜索建议从 200 ms 防抖起测，域名、IP、组和开关均可筛选。使用绑定参数，明确 `%`、`_` 是按字面搜索还是当通配符。统计总数、启用数和过滤命中数分开。
- 唯一约束以数据库为最终裁决。写入失败恢复旧 UI，提供可读原因。撤销保存原始规则、地址集、时间与所属组，使用事务恢复。若 ID 或规则名已被占用，显示保留现有、合并地址或取消，默认不覆盖。
- 增加批量启停、选中删除预览、冲突报告和恢复入口。保留现有深色模式及翻译。手机、平板横屏、软键盘弹出、字体放大后仍能完成编辑。

**验收**　用 1 万条规则快速搜索、连续切换、旋转和返回。启用调试用 StrictMode 检查主线程磁盘访问。删除某条后新建同名再撤销，应用不崩溃且两次操作结果明确。批量修改只发起一次有效快照重建。

### R12 减少查询日志与第三方统计的数据暴露

**依据**　[DnsChange](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/DnsChange.java#L70-L112) 拼接查询名、命中地址，[LogUtils](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/util/LogUtils.java#L9-L33) 写入 Logcat。评审时 `sendLogData` 方法体为空。[Gradle](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/build.gradle) 仍依赖 Firebase Analytics，[隐私文件](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/privacy.md) 含待填的联系信息。以上事实不足以证明 DNS 查询已被上传。实际打包和运行时行为要另行验证。

**改法**

1. 默认关闭逐条日志。发行版删除原始问题、命中 IP、SSID、订阅 URL 和异常消息中的敏感片段。保留聚合计数与错误类别。开启诊断时放入进程内环形缓冲，建议上限 200 条、10 分钟自动关闭，用户可随时清空。手动导出默认脱敏并显示预览。
2. GitHub 变体优先移除非必要统计。检查 Google Services 插件、传递依赖、合并后的 Manifest、初始化组件和 R8 规则。其他发行渠道若保留统计，应说明用途和选择方式，不发送域名、IP、规则内容或网络标识。
3. 更新 README、隐私说明和设置页。明确本地未命中查询交给谁、配置备份包含什么、订阅何时联网、诊断数据存放多久。联系渠道使用真实可用的仓库入口，删除无依据的保留期限或承诺。

**验收**　用受控的虚拟域名和地址运行发行候选包，在自身应用日志、诊断导出和异常路径中检查明文。核对 `githubReleaseRuntimeClasspath` 与最终 APK。将用户主动配置的上游 DNS 访问同统计访问分开记录。参考 [Android 日志信息泄露防护](https://developer.android.com/privacy-and-security/risks/log-info-disclosure)。

### R13 应用范围改成显式设置

**依据**　[固定排除数组](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L231-L242) 包含 Play 商店、Google Drive、Google 相册、Gmail、Google 翻译。用户不能在管理页面调整。切换应用范围会改变 VPN 建立参数。

**改法**　提供“全部应用”“仅所选应用”“排除所选应用”三种互斥模式。升级用户将现有例外写成可见可撤销的兼容预设，首次安装明确显示默认值。保存包名与显示名，处理应用卸载、同名应用、系统包可见性和工作资料限制。仅枚举能操作的应用，避免为方便直接扩大包可见性。

- `addAllowedApplication` 与 `addDisallowedApplication` 只选一种。仅所选模式未选应用，或选项全部失效时拒绝建立并提示重新选择，不能意外变成全局。排除名单变空时提示用户范围变化。
- 修改范围时显示将重建 VPN，成功后再更新“已应用”。失败时显示当前真实范围和恢复入口。说明此功能控制哪些应用进入整个 VPN，按应用分别维护不同的域名规则仍需独立设计。

**验收**　准备两个独立测试 App，经相同的系统解析路径查询同一名称。分别验证三种模式、名单为空、应用卸载、重连和重启。对照 [VpnService.Builder](https://developer.android.com/reference/android/net/VpnService.Builder)。

### R14 将外部打开应用与控制服务分开

**依据**　[Manifest](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/AndroidManifest.xml#L28-L46) 的启动 Activity 对外可见。[handleLaunchIntent](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L233-L258) 读取启动、切换参数和开关数据。源码中可以确认存在控制入口，实际外部调用结果受系统版本、权限和当前授权状态影响。

**改法**　保留桌面入口。内部快捷操作使用指向非导出组件的显式 Intent 或不可变 PendingIntent，按平台要求保留系统调用磁贴、小组件和 VPN 所需的权限。外部来源默认只打开应用，不能凭传入参数自动改变服务状态。若需继续兼容 Tasker，单独提供用户明确启用的授权入口或二次确认，文档说明迁移。控制消息防重复消费，旋转屏幕和历史任务恢复不重放切换动作。

**验收**　正常从桌面打开不会自动切换。内部磁贴和小组件每次只切换一次。使用受控测试应用确认普通外部请求无法未经同意改变运行状态。验证拒绝授权、重复事件、已运行与未运行场景。参考 [导出组件说明](https://developer.android.com/privacy-and-security/risks/android-exported)、[Android VPN 指南](https://developer.android.com/develop/connectivity/vpn) 与 [前台服务类型](https://developer.android.com/develop/background-work/services/fgs/service-types)。

## 7. R15 备份、批量管理、订阅与恢复

**依据**　上游通过 [文件选择](https://github.com/x-falcon/Virtual-Hosts/blob/b5079d46f5e4a11a588d6e09ce93920f55332320/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java#L145-L198) 和 [文件加载](https://github.com/x-falcon/Virtual-Hosts/blob/b5079d46f5e4a11a588d6e09ce93920f55332320/app/src/main/java/com/github/xfalcon/vhosts/vservice/VhostsService.java#L135-L166) 读取 Hosts。基线 [主界面](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/java/com/github/xfalcon/vhosts/VhostsActivity.java) 已切到数据库，[设置页](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/res/xml/preferences.xml) 主要包含 DNS 与重启选项。未见对应的批量迁入、导出或订阅维护入口。[应用清单](https://github.com/lu9944/Virtual-Hosts/blob/65a7bc7a6dea3544c8124761411865b295f821ac/app/src/main/AndroidManifest.xml) 声明 `allowBackup=false`，不能把系统自动备份当作既定恢复路径。

### 7.1 先做无损本地备份，作为 R01、R02 的前置工作

- 用 Android 系统文件选择器实现导入、导出，不要求存储全盘权限。首个备份版本应能读取现有 v1 schema 并生成带 `formatVersion` 的 UTF-8 JSON。恢复端同时接受旧版及新版备份，拒绝不认识的高版本。**不直接复制正在使用的 SQLite 主文件。**
- 备份包含组、规范化域名、匹配范围、启用状态、地址数组、TTL、缺失策略、创建及修改时间。旧表未记录的字段在导出时写明采用的迁移默认值。导出界面标出隐私风险，默认不含查询历史、Wi-Fi 标识、账号、订阅凭据、签名私钥和设备标识。
- 导出前取一致快照。先在应用内部校验序列化内容，再写用户选择的目标。展示规则数、成功写入状态和恢复预览入口。恢复时预览新增、合并、冲突、无效和移除数量。用户取消不写库，失败不覆盖当前快照。
- 下例是建议的最小备份契约。时间为 Unix 毫秒，配置版本与数据库版本相互独立。来源设备的记录 ID 只作引用，合并时按目标组、规范化名称和匹配类型重建关系。

```json
{
  "formatVersion": 1,
  "profiles": [
    {
      "name": "Default",
      "rules": [
        {
          "name": "nas.example.test",
          "kind": "EXACT",
          "enabled": true,
          "addresses": [
            {"rrtype": "A", "address": "192.0.2.10"},
            {"rrtype": "AAAA", "address": "2001:db8::10"}
          ],
          "ttlSec": 60,
          "missingPolicy": "LOCAL_ONLY",
          "createdAt": 1700000000000,
          "updatedAt": 1700000000000
        }
      ]
    }
  ]
}
```

**验收**　旧表导出 → 新库导入 → 再导出，规范化后逐条比较全部语义字段。另测禁用项、旧通配、同名多地址、取消、损坏文件、未知版本、空间不足和中途失败。回读失败不能提示备份可用。参考 [Android 系统文件选择器](https://developer.android.com/training/data-storage/shared/documents-files)。

### 7.2 再做 Hosts 文本、剪贴板和远程订阅

| 场景 | 实现要求 | 验收重点 |
|---|---|---|
| 文本与剪贴板 | 支持 UTF-8 BOM、CRLF、空白行、制表符、尾随注释、一行多域名、IPv6。仅用户点选时读剪贴板 | 错误精确到行，预览与实际导入一致 |
| 通配与导出 | 标准 Hosts 文件只导出可表达的精确映射。含禁用状态、通配、组和 TTL 的场景优先用 JSON。扩展格式明确标记 | 导出前展示会丢失的字段和条数，不误称原生 Hosts 支持通配 |
| 合并冲突 | 同一规则合并不同地址，重复地址去重。手动编辑优先，批量覆盖必须先确认 | 导入两次不翻倍，不意外启用原来禁用的规则 |
| 订阅 | 默认 HTTPS，验证服务器身份。限制响应大小、行数、重定向和超时。支持 ETag、Last-Modified、手动刷新、定期更新、退避 | 无变化不重建。超时、空文件、格式错误、异常大幅删除时保留上次有效版本 |
| 多来源 | 记录订阅 ID、更新时间和最近成功版本。订阅与手工规则分开维护，增删只作用于自己的来源 | 删除订阅不影响手动规则。更新失败可回到上个版本 |
| NAS / WebDAV | 首期建议只读拉取，用户选择目标组。若做双向同步，使用版本条件与冲突副本。凭据独立保管 | 两台设备同时编辑不会发生静默覆盖。导出备份不包含凭据 |

**批量操作事务**　流式读取 → 临时解析与校验 → 对当前版本做差异预览 → 校验预览版本仍有效 → 单事务提交 → 一次快照刷新。若预览期间用户另做编辑，重新计算差异。超大导入可分批写临时表，最后统一切换。自动任务建议采用 [WorkManager 周期任务](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest)，遵守网络与电量约束，不承诺精确到分钟。新增订阅前再设计下一次数据库迁移，R02 的初始表没有保存完整订阅来源。

## 8. 后续增强功能与技术取舍

以下功能独立排期。优先完成稳定、可解释的免 Root 解析，保留现有 Java 实现作为性能对照。

### F01 按网络切换家庭、校园与移动配置

建议先支持手动切组，再增加自动匹配。示例使用测试域名和文档保留地址，不能当作真实网络配置。

| 场景 | `nas.example.test` | `git.example.test` | 其他名称 |
|---|---|---|---|
| 家庭 Wi-Fi | 本地 `192.0.2.10` | 跟随网络 | 家庭 DNS |
| 校园 Wi-Fi | 跟随网络 | 本地 `192.0.2.20` | 校园 DNS，指定校内后缀只发校内服务器 |
| 移动网络或未知 Wi-Fi | 关闭家庭覆盖 | 关闭校园覆盖 | 跟随当前网络，保留全局禁止外发名单 |

- 手动临时覆盖优先于已确认的网络配置，最后使用默认组。自动切换只改变当前组，不批量改写各条开关。显示当前组、命中理由和切回入口。切组与 R07 的网络代次同步，避免在外网误用旧内网地址。
- SSID 只作匹配提示，同名 Wi-Fi 不能作为可信身份凭据。按系统版本和功能最小化申请权限。拿不到网络名、用户拒绝权限或存在多条候选时使用默认组或手动选择，绝不匹配“未知 SSID”。参考 [WifiInfo](https://developer.android.com/reference/android/net/wifi/WifiInfo)。
- 验收覆盖回家、到校、离开校园、同名 Wi-Fi、权限撤回、热点和通勤中反复切换。域名映射只改变解析结果，不能替代访问内网所需的路由、认证和网络连通性。

### F02 诊断页与本地查询记录

将问题拆成三个独立动作。第一个只做规则试算，可离线使用。第二个通过受控测试入口验证实际 DNS 应答。第三个可选测试用户指定的单个目标和端口，结果单独展示。不能用应用内试算代替系统实际请求，也不能用端口不通判定域名解析错误。

建议字段包含当前组、脱敏查询名、查询类型、传输、规则 ID、快照版本、决策、DNS 上游来源、结果状态和耗时。仅在用户开启诊断时按 R12 记录有限历史，允许过滤、清空和由选中记录新建规则。未观察到查询时列出缓存、应用排除、私人 DNS、自带加密解析等可能原因，不能直接声称某个应用使用了 DoH。私有域名的诊断不自动向公共 DNS 做对照查询。

**验收**　能区分“未进入 VPN”“已命中但客户端仍复用旧连接”“选择了错误的组”“转发失败”“收到地址但目标不可达”。个人开发和运维排查时，无需分享完整域名历史。

### F03 可选 Root / KernelSU 模式

单独做可行性验证。先从规则库导出精确映射，通过受支持、可撤销的 Systemless 机制评估系统 Hosts 模式。普通安装默认不请求 Root。原生 Hosts 不能直接表达通配、TTL、按应用范围或任意 DNS 记录，切换前列出不兼容项并由用户确认。保留系统原有必需映射，提供变更预览、恢复和禁用路径。

同一用户或工作资料只有一个活跃 VPN 服务。系统 Hosts 模式有机会释放 VPN 名额，但其他 VPN 或应用的自定义解析器仍可能不使用系统 Hosts。验证时分别记录系统解析、目标应用和其他 VPN 共存结果。不得承诺所有设备均生效。参考 [Android VPN 生命周期](https://developer.android.com/develop/connectivity/vpn)。

### F04 何时考虑 Kotlin、Room 或 Rust

- Java 17 + AndroidX + SQLite 足以完成 R01–R15。后续若界面状态维护明显复杂，可局部引入 Kotlin，若迁移与查询维护负担明显上升，再评估 Room。简单偏好可继续沿用当前实现，切换 DataStore 前先制定旧偏好迁移测试。
- R10 完成后，用同一批查询与相同网络条件分析时间花在调度、编解码、地址查找还是网络等待。仅当性能瓶颈集中于可替换的底层实现时，再做 Rust 小型原型。可评估 Hickory DNS、Tokio 和 JNI / UniFFI 的兼容性与成本，不预先锁定依赖版本。
- 候选内核必须跑相同规则样例与协议用例，报告本地解析 p95、空载 CPU、内存、APK 大小、ABI 构建复杂度、崩溃诊断和维护成本。没有可重复收益则保留原方案。保留 Java 回退开关，先替换纯解析模块，避免同时重写界面和 VPN。

## 9. 建议实施顺序与回退方法

以下批次按依赖排列，版本号仅为规划。一个批次可以拆成多个小提交。记录“已实现”“已自动验证”“待真机”“阻塞”四种状态，缺少真实运行证据的部分单独列出。没有签名密钥或设备时，继续完成本地能做的单测、静态检查和文档。

| 批次 | 建议范围 | 交付与放行条件 | 出现回归时 |
|---|---|---|---|
| B0　建立基线 | R01、R02、R04、R05、R10 | 确认实际 HEAD 与发布包，记录构建结果、现有规则语义和资源对照。给旧行为写特征测试 | 仅增加测试与记录，保留原实现 |
| B1　保住旧规则 | R15 本地备份、R01 发布隔离、R12 默认日志、R14 控制入口 | 在旧 schema 下导出与恢复，通过签名前检查，普通推送不再发布 Debug。单独列出需要旧签名验证的路径 | 原安装保留，移除新入口不改旧表 |
| B2　规则与热更新 | R02、R03、R04、R08、R11 | 迁移、双栈、通配语义、TTL、串行刷新、异步 UI 全部有测试。旧版预期变更有说明。可作为 2.3.1 内部测试节点 | 事务失败回滚。已升级后用兼容新表的修订版恢复，不装回不认新表的 APK |
| B3　网络与服务 | R05、R06、R07、R09 | 统一 UDP/TCP，明确上游和私人 DNS 边界，切网、撤权和重启可恢复 | 关闭未通过验收的网络新功能。不能通过自动改用公共 DNS 来恢复连通 |
| B4　性能与发布 | R10、R12、R13、R01 最终验收 | 空闲和压力对照、应用范围、发布变体隐私检查、同签覆盖升级通过。建议到此评估 2.4 稳定版 | 独立回退 I/O 实现，保留数据和协议修复 |
| B5　批量与多设备 | R15 文本和订阅、F01 | 先批量管理，再做订阅与自动切组。建议 2.5–2.6 | 暂停自动更新，恢复最后有效版本并切回手动 |
| B6　诊断与实验 | F02、F03、F04 | 诊断可按 2.7 规划。Root 和原生内核独立评估，再决定是否进入 3.0 | 新能力可单独关闭，免 Root 模式可单独工作 |

**第一批的范围**　B1 只要求完整支持当前 v1 表能表达的数据。若导入的新版备份含同域多地址、非默认组或当前无法表达的策略，应拒绝有损恢复并说明需要升级。B2 完成迁移后再开放完整的新版导入能力。

**代码拆分建议**　下表是职责建议，类名允许按当前项目命名。复用已有模块时也应保持测试边界清晰。

| 建议职责 | 从哪里拆出 | 应当可以独立验证的输出 |
|---|---|---|
| `RuleRepository`、`BackupCodec` | `HostsDatabase`、`VhostsActivity` | 一次事务对应一次版本号，导出再导入保持语义 |
| `RuleSnapshot`、`RuleResolver` | `HostRuleValidator`、`DnsChange` | 给定组、域名和类型，返回固定决策与规则 ID |
| `DnsWireCodec`、`TcpDnsFramer` | `DnsChange`、现有 TCP/UDP 路径 | 给定报文与决策，得到合法的响应帧或错误 |
| `UpstreamResolver`、`NetworkMonitor` | `VhostsService.setupVPN`、转发通道 | 正确的底层网络、上游、超时和取消行为 |
| `VpnController`、`ReloadCoordinator` | 服务启动、停止、热更新及广播 | 服务会话、网络代次与规则版本不会相互覆盖 |
| `DiagnosticsStore` | `LogUtils`、界面与服务统计 | 明确的保留期限、容量与脱敏导出 |

## 10. 回归测试与验收清单

### 10.1 可重复的 14 个匹配样例

以下数据是测试夹具。禁用项不参与匹配，未定义的 AAAA 表示没有该地址。`FORWARD` 仅断言交给模拟上游，不能依赖公网结果。`LOCAL_ONLY` 的测试同时断言外发计数为零。

| ID | 范围和名称 | A | AAAA | 策略 |
|---|---|---|---|---|
| 1 | `SUFFIX example.test` | `192.0.2.1` | 无 | FORWARD |
| 2 | `SUBDOMAINS lab.example.test` | `192.0.2.2` | 无 | FORWARD |
| 3 | `EXACT nas.lab.example.test` | `192.0.2.10`、`192.0.2.11` | `2001:db8::10` | LOCAL_ONLY |
| 4 | `EXACT git.lab.example.test` | `192.0.2.20` | 无 | LOCAL_ONLY |
| 5 | `EXACT off.lab.example.test`，禁用 | `192.0.2.30` | 无 | LOCAL_ONLY |
| 6 | `SUFFIX lab.example.test`，只在 T13、T14 加入 | `192.0.2.40` | 无 | FORWARD |

| 用例 | 查询名称 | 类型 | 命中 ID | 预期结果 |
|---|---|---|---|---|
| T01 | `example.test` | A | 1 | `192.0.2.1`，保留旧版含根域语义 |
| T02 | `lab.example.test` | A | 1 | `192.0.2.1`，规则 2 不覆盖自身根域 |
| T03 | `a.b.lab.example.test` | A | 2 | `192.0.2.2`，优先最长后缀 |
| T04 | `NAS.LAB.Example.Test.` | A | 3 | `192.0.2.10` 和 `192.0.2.11` |
| T05 | `nas.lab.example.test` | AAAA | 3 | `2001:db8::10` |
| T06 | `off.lab.example.test` | A | 2 | `192.0.2.2`，规则 5 被禁用 |
| T07 | `otherexample.test` | A | 无 | FORWARD，不能发生字符串误匹配 |
| T08 | `a.lab.example.test` | AAAA | 2 | FORWARD，记录一次上游调用 |
| T09 | `git.lab.example.test` | AAAA | 4 | NOERROR 且答案为空 |
| T10 | `git.lab.example.test` | HTTPS | 4 | NOERROR 且答案为空 |
| T11 | `git.lab.example.test` | SVCB | 4 | NOERROR 且答案为空 |
| T12 | `git.lab.example.test` | A | 4 | `192.0.2.20` |
| T13 | `lab.example.test` | A | 6 | `192.0.2.40`，加入规则 6 后根域改由该项回答 |
| T14 | `a.lab.example.test` | A | 2 | `192.0.2.2`，同后缀时仅子域规则优先 |

把相同样例分别交给纯匹配器、UDP 回包器和 TCP 回包器。每条至少断言名称、记录类型、地址集合、TTL、规则 ID、响应码和上游调用次数。对只测试匹配器的用例，协议断言移到对应报文层。不依赖设备对 `.test` 的系统解析策略。

### 10.2 构建与自动化检查

在仓库根目录优先使用已有 Wrapper。先用 `:app:tasks --all` 校对变体。下面第一组来自当前工作流，后续命令按已安装 SDK、设备、任务名和签名条件运行。

```bash
./gradlew --no-daemon :app:testGithubDebugUnitTest :app:lintGithubDebug :app:assembleGithubDebug
./gradlew :app:dependencies --configuration githubReleaseRuntimeClasspath
./gradlew :app:connectedGithubDebugAndroidTest
./gradlew :app:lintGithubRelease :app:assembleGithubRelease
apksigner verify --verbose --print-certs "$APK_PATH"
```

运行 `apksigner` 前把 `APK_PATH` 设为本轮实际产物路径。记录 JDK、Gradle、SDK、设备与提交标识。不要在报告中输出签名密码、私钥或凭据。测试报告必须列出实际执行的测试数量和失败项，`NO-SOURCE`、`SKIPPED` 或只有编译成功不视为回归通过。调试包与用户正式包同包名或签名不相容时，在独立测试设备或模拟器执行，避免覆盖个人配置。

| 测试层 | 建议新增的测试 | 最低断言 |
|---|---|---|
| JVM | `RuleResolverTest`、`HostRuleValidatorTest` | T01–T14、非法标签、错误 IP、TTL 上下界、等价 IPv6 去重 |
| JVM / 模拟上游 | `DnsWireCodecTest`、`TcpDnsFramerTest` | 断帧与合帧、EDNS、TC 重试、ID 对应、网络不可用和不外发策略 |
| JVM / 可控调度器 | `ReloadCoordinatorTest`、`NetworkEpochTest` | 旧任务晚到、已停止会话、切网与编辑同时发生、错误回退 |
| Android 仪器测试 | `HostsDatabaseMigrationTest`、`BackupRoundTripTest` | 真实 v1 文件迁入、重新打开、失败回滚、外键、导出再恢复 |
| Android UI | `RuleEditorTest`、`VpnStateTest` | 重复地址、撤销冲突、快速开关、启动失败、旋转与进程恢复 |
| 发布检查 | 同签名连续版本、异签迁移演练、合并 Manifest | 可覆盖、可恢复、版本和标签一致、无调试开关或敏感日志 |

### 10.3 真机与耗电对照

优先使用一台日常 Android 16 手机和一台平板测试。可选一加 Ace 3 与一加平板 Pro 的现有系统，先读取实际 API 和 ROM 版本。另用模拟器补 API 23、28/29、33/34 等兼容分界。若当前构建只提供 arm64，选择匹配 ABI 的设备或单独生成测试变体，不能把不匹配的安装错误当作业务失败。

| 场景 | 建议操作 | 通过条件 |
|---|---|---|
| 升级与回退 | 基线装入禁用、通配、IPv6 规则，备份后先做同签升级，再单独演练异签恢复 | 规则数、匹配语义、开关和可恢复字段一致，无强制卸载 |
| 双栈与协议 | 模拟上游分别提供 A 与 AAAA，覆盖 TCP、UDP、私人 DNS 开关和浏览器自带加密 DNS | 对进入 VPN 的请求结果一致，覆盖不到的路径有准确提示 |
| 网络切换 | Wi-Fi、蜂窝、断网恢复各循环 10 次，另测锁屏切换与无公网校园网 | 不串用旧网络结果，记录恢复耗时、失败和人工干预次数 |
| 生命周期 | 正常停止、系统撤权、进程恢复、通知拒绝、桌面磁贴与组件、最后一条规则关闭 | 界面与真正服务状态一致，资源能回收 |
| 负载 | 同一设备分别装 100、1 万条规则，重复 1,000 次本地命中与受控未命中 | 报告 p50/p95/p99、峰值内存、丢包、超时和队列深度，不拼接不同负载的数据 |
| 待机 | 对照 VPN 关闭、基线开启、候选版开启。相同电量区间、信号、亮度、温度和后台条件，熄屏各 30 分钟，每组至少三轮，交错次序 | 空闲轮询消除，比较 CPU 时间、线程调度、耗电与温度中位数。差异小于波动时写“无明确结论” |
| 长时间运行 | 单独进行一次 8 小时运行，定期切网，开始与结束各测相同域名 | 不出现持续失效、线程与文件描述符单调增加、异常通知或规则丢失 |

性能数据建议用 [Perfetto 系统跟踪](https://developer.android.com/topic/performance/tracing) 结合应用计数器采集。对照包必须使用相同构建类型和日志配置。DNS 应答耗时与页面加载耗时分别记录，不能只据电量百分比或固定休眠次数推断节电幅度。

### 10.4 本手册已做的核验与尚缺证据

- **已核对源码**　上游和分支 5 次新增提交、发布页、构建工作流、主要规则、VPN、SQLite 和界面路径。源码链接固定在所评审提交，后续行号可能变化。
- **已做独立验证**　用原字段约束复现同域名第二个地址写入冲突。将第 3 节 DDL 放在本地 SQLite 内存库中，由独立迁移脚本模拟 0、1、10,000 行，检查元数据、同规则多地址、重复地址与级联删除。第 5,500 行注入失败、非法 IP 和归一化冲突三种场景均能回滚。用独立匹配模型核对 T01–T14 的预期，按基线算法另行复核了通配包含根域的行为。
- **待执行**　上述独立验证不覆盖应用内的 Java 实现、Android SQLiteOpenHelper 实际升级、签名连续性、TCP 帧传输、真实切网、客户端缓存和待机耗电。后续 AI 只有提交对应环境的测试结果才能将这些项目标为通过。

## 11. 交给开发 AI 的执行提示词

复制下方内容，并把本文件和项目源码一并交给开发 AI。首次建议按 B0、B1 执行。后续只需把首行的批次改成 B2、B3 等实际编号，并附上上一轮进度。

```text
本轮批次为 B0 和 B1。

请在 lu9944/Virtual-Hosts 的当前本地工作区按照《Virtual Hosts 优化与验收手册》第 9 节执行所选批次，实际修改代码。先读取本仓库的开发约定、构建脚本及实际 HEAD，核对 65a7bc7 以来的变化，保护现有未提交修改。若某项已完成，给出实现位置和测试证据，不重复重写。

如果本轮包含 B0，先建立可复现基线。明确哪些测试真正执行过，补上旧版通配、单域名唯一、TTL、UDP 与 TCP 现状的特征测试。旧缺陷只用于记录起点，修复时更新期望。确认已有包的签名与迁移条件。缺少旧 APK 或设备时列为待验证，不要推测结果。

如果本轮包含 B1，先实现旧表可用的无损本地 JSON 导出、导入预览、恢复与失败回滚。把普通 CI 和正式发布分离，防止同标签覆盖，默认关闭明文查询日志，拆开普通外部启动与受信任的 VPN 控制。

如果本轮是 B2 或后续批次，先检查前序交付和遗留风险，按本批对应的 R 或 F 编号实施。能够独立验证的任务继续推进。不因建议版本号调整既有发布计划。

默认保留 Java 17、SQLite、minSdk 23、免 Root 和现有界面能力。使用测试数据，不操作真实用户数据和设备安装包，不上传密钥或自行发布新版本。为本批每项添加回归测试，运行可用的 Gradle 单测、Lint 和构建，检查 git diff。遇到缺少设备、依赖或签名配置时，继续推进能独立完成的部分。严禁把 NO-SOURCE、跳过任务或独立模拟当作 Android 真机验证通过。

在 docs/PROGRESS.md 或仓库已有进度文件中追加本轮记录。逐项说明任务编号、原始问题、改动文件、行为变化、实际测试命令及执行数、结果、剩余风险和回退步骤。最后按依赖列出下一批。保持提交大小便于审阅，未指定实验项时不引入新技术栈或 Root 功能。
```

**后续每批统一交付格式**

| 任务编号 | 状态 | 变更文件与关键方法 | 已执行测试与结果 | 尚未验证的条件 | 回退方式 |
|---|---|---|---|---|---|
| 按实际任务填写 | 已实现／已自动验证／待真机／阻塞 | 写明代码位置和行为差异 | 命令、测试数、设备与测量数据 | 缺少的依赖或真实场景 | 数据、配置与代码分别说明 |

**完成标准**　每项能从问题编号追到代码、测试与结果。更新 README 中的免 Root 能力边界、通配符语义、备份恢复、应用范围、私人 DNS、发布安装说明和已知限制。保留原项目许可与归属信息。凡未完成的功能继续标明状态，不能仅因 APK 成功生成就宣布优化完成。
