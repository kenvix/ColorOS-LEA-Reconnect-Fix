# ColorOS 纯 LE Audio 设备显示与自动回连问题分析

本报告分析两个同时影响纯 LE Audio 耳机使用的问题：耳机已经连接，系统蓝牙设置却没有可操作的设备条目；用户主动断开后，系统又自动连接耳机。独立修复模块的包名为 `com.kenvix.coloros.leaudio.reconnectfix`。

**1. 运行环境与现象。** 调查设备为一加 12（PJD110），系统版本为 `PJD110_17.0.0.100(CN01)`，Android 版本为 17。耳机为 Moondrop Golden Ages 2，使用 LE Audio 模式，设备名称为 `Moondrop Golden Ages 2-LEA`。手机启用了 KernelSU、Zygisk、Vector 2.2，以及 LE Audio Native Filter 0.8.17。Vector 的版本代码为 3080，报告的框架 API 版本为 102。

耳机在 LE Audio 模式下具有两个已配对的 LE 设备地址。两者的设备类型均为 `DEVICE_TYPE_LE(2)`，系统记录了以下服务 UUID：

| UUID | 服务 |
| --- | --- |
| `0x180F` | Battery Service |
| `0x1844` | Volume Control Service |
| `0x1846` | Coordinated Set Identification Service |
| `0x184E` | Audio Stream Control Service，也是 Android 用于识别 LE Audio 的服务 UUID |

两者均没有 A2DP 或 HFP 的服务 UUID。耳机另外具有经典蓝牙模式的独立设备条目，名称为 `Moondrop Golden Ages 2`。分析时应分别检查这些地址的状态和连接策略。

故障发生时，耳机报告已连接，手机状态栏也显示蓝牙设备已连接；系统蓝牙设置不显示对应的 LE Audio 设备。通过 ADB 调用系统接口后，可以确认设备仍保留配对记录、UUID、LE Audio 连接状态及音频设备信息。

测试环境始终保留原有 LE Audio 增强模块，未进行停用该模块后的对照。因此，本报告的归因范围是这一 ColorOS 版本及其实际运行环境。

**2. 调查结果概览。** 两个现象分别来自设备列表处理和原生连接状态处理。它们具有不同的直接触发条件，也需要分别修复。

| 现象 | 直接触发条件 | 已定位的位置 |
| --- | --- | --- |
| 蓝牙设置中没有设备 | 设备具有 LE Audio profile，但没有 A2DP profile，因此被识别为成员设备并跳过显示 | `CachedBluetoothDevice.isMemberDevice()` 及设置应用中的调用位置 |
| 主动断开后重新连接 | 原生 LE Audio 客户端在本地主动断开后仍保留 `autoconnect=true`，并安排后台连接 | `OnGattDisconnected()`、`scheduleAutoConnect()`、`BackgroundConnectIfNeeded()` |

原模块负责启用和增强 LE Audio。静态分析确认，它包含原生广播处理、UUID 与可发现性检查修改、VCP 通知处理，以及 Java 连接策略初始化等修改。调查中没有发现它直接修复上述设备列表过滤规则，或在整设备主动断开时关闭原生自动连接状态。

**3. 蓝牙设置隐藏设备的原因。** 当前 ColorOS 的 WirelessSettings 应用包含 `com.android.settingslib.bluetooth.CachedBluetoothDevice`。其中 `hasLeAudioProfile()` 判断缓存的 profile 列表中是否存在 `LeAudioProfile`；`isMemberDevice()` 随后检查是否存在 `A2dpProfile`。在本次系统实现中，只要具有 LE Audio profile 且没有 A2DP profile，就会返回成员设备结果。

该判断会将纯 LE Audio 设备归入成员设备。代码中虽然出现了 `HeadsetProfile` 类型检查，但其结果没有参与最后的返回值。

设置应用中的 `BluetoothViewModel` 在初始化设备列表时跳过成员设备。`DeviceListPreferenceFragment` 在处理部分配对状态更新时，也会跳过成员设备。对于纯 LE Audio 耳机，如果可显示的设备都符合该条件，用户就无法从列表进入设备详情页。

系统仍然能够通过其他组件获得连接状态。状态栏显示蓝牙连接、耳机提示已连接，与设置应用没有显示设备条目可以同时发生。恢复条目显示后，设置中可以看到设备名称、LC3 标识、使用状态和设备详情页中的断开操作。

此外，CSIP 分组管理也会将同组成员从顶层设备缓存中移出，并附加到代表该组的缓存设备上。这种分组机制需要保留。修复时应恢复纯 LE Audio 耳机组的可操作条目，同时继续使用系统已经确定的分组关系。

本次采用了普通反编译和保留跳转关系的反编译输出，核对 `hasLeAudioProfile()` 与 `isMemberDevice()` 的返回分支。判断依据是实际分支关系。

设备条目的可连接性还有另一处独立判断。`com.oplus.wirelesssettings.utils.d.h(CachedBluetoothDevice)` 只识别 A2DP、Headset、HID 和 Hearing Aid profile，没有识别 LeAudioProfile。`BluetoothDevicePreference.onClicked()` 在设备已经配对但未连接时调用这一方法；结果为 false 时，点击会被转到设备详情处理，不会执行缓存设备的连接方法。设备详情页又只在已经连接时显示断开操作，因此纯 LE Audio 设备可能出现可见但无法从界面重新连接的情况。

**4. 主动断开后自动回连的过程。** 蓝牙设置中的 `CachedBluetoothDevice.disconnect()` 最终调用 `BluetoothDevice.disconnect()`，蓝牙服务随后执行 `AdapterService.disconnectAllEnabledProfiles(BluetoothDevice, int)`，断开各个已启用的 profile。

本次直接调用这一整设备接口进行复现。接口返回成功，Java 状态机先从 `Connected` 进入 `Disconnecting`，再进入 `Disconnected`，随后又收到原生连接事件并恢复为 `Connected`。

一次重复复现的状态记录如下，时间来自手机日志，日期为 2026 年 12 月 12 日：

| 设备地址后缀 | 发出断开操作 | 完成断开 | 再次连接 | 从完成断开到再次连接 |
| --- | --- | --- | --- | --- |
| `1C:82` | `00:58:36.063` | `00:58:36.096` | `00:58:40.900` | 约 4.8 秒 |
| `39:FB` | `00:58:36.067` | `00:58:36.117` | `00:58:42.401` | 约 6.3 秒 |

原生日志记录了本地主动终止连接的原因 `0x16`，即 `CONNECTION_TERMINATED_BY_LOCAL_HOST`。但 `OnGattDisconnected()` 同时记录了 `autoconnect true`，随后调用 `scheduleAutoConnect()`。约一秒后，`BackgroundConnectIfNeeded()` 开始处理后台连接。系统在收到耳机的定向广播后，再次建立 GATT 连接，并恢复 LE Audio 状态。

具有代表性的日志内容为：

```text
OnGattDisconnected: autoconnect true, reason 0x16,
connection state DISCONNECTING (0x03)
scheduleAutoConnect: Schedule auto connect
BackgroundConnectIfNeeded
target_announcement_observe_results_cb: Found targeted announcement
```

这次复现没有出现新的 Java `CONNECT` 请求，CSIP 的 Java 状态仍为断开。连接由原生 GATT 事件恢复。因此，这次自动回连应沿原生自动连接过程处理。

设置持久化连接策略为 `FORBIDDEN(0)` 可以停止回连。在该操作中，`LeAudioService.setConnectionPolicy(device, 0)` 会先调用 `setEnabledState(device, false)`，再执行断开。原生日志也出现了 `autoconnect false`。这说明持久化连接策略和原生组的启用状态应分开管理：用户临时断开设备时，可以暂停该组的自动连接，同时保留已允许连接的偏好。

自动回连的相似处理也存在于 [AOSP LE Audio 客户端参考实现](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/bb46e9c8b5c6bc960ed6e5f1640047d422b9683e/system/bta/le_audio/client.cc)。该实现会在定向广播重连模式下保留自动连接标记，断开回调同时检查组是否启用；`SetEnableState(false)` 通过禁用组限制后续连接。本次 ColorOS 日志与这一过程相符。修复策略针对主动断开时的组启用状态，避免将自动回连分支本身归为 ColorOS 独有实现。

**5. 与原有增强模块有关的检查。** 原模块的 shell 脚本和 WebUI 主要管理音频配置与游戏模式；检查到的 `system.prop` 没有启用持续修改蓝牙属性的配置。运行时信息采集读取 BluetoothManager 和 AudioFlinger 状态。

原模块的 Java 部分只在连接策略为 `UNKNOWN(-1)` 等特定条件下改变初始化行为。真机的 `isDualModeAudioEnabled` 为 `false`，可以排除依赖双模音频开启的初始化分支。检查到的初始化代码没有持续把已经禁止连接的设备重新改为允许连接。

针对原模块实际 ARM64 库完成了 8 组函数仿真测试，覆盖 ASCS、CSIS、已有 UUID 列表、重复 UUID、仅包含 Flags 的广播，以及不完整广播。测试中，补充 UUID 的函数保留了原广播的 GAP Flags。该函数可以在已有 UUID 列表中加入从服务数据获得的 UUID，或追加一个不完整 UUID 列表。测试没有观察到该路径通过清除 GAP Flags 隐藏设备。

在已复现的主动断开过程中，最直接的回连触发点是原生 `autoconnect` 状态和后续调度。独立补丁据此处理会话中的自动连接状态。

**6. 独立补丁的设备识别。** `DeviceRules.isPureLeAudio()` 要求设备类型为 LE、UUID 列表包含 `0x184E`，并且没有以下经典音频服务 UUID：`0x1108`、`0x110A`、`0x110B`、`0x110D`、`0x111E`、`0x111F`、`0x1131`。

UUID 列表缺失、没有 LE Audio UUID、设备类型为 BR/EDR 或 DUAL，以及存在经典音频服务时，补丁保留系统原有行为。识别过程使用设备类型和服务信息，不按设备名称或固定 MAC 地址匹配。

设备分类测试覆盖了 23 项检查，包括纯 LE Audio 服务组合、缺失或空的 UUID、空元素、BR/EDR 与 DUAL 类型、逐项经典音频服务排除，以及无关的 128 位 UUID。

**7. 设备显示修复。** 在 `com.oplus.wirelesssettings` 进程中，模块对 `CachedBluetoothDevice.isMemberDevice()` 添加结果处理。只有原方法已经返回成员设备、当前设备符合纯 LE Audio 条件，并且缓存的同组设备中没有发现经典音频设备时，模块才将结果改为非成员设备。

模块通过缓存中的 group ID 和成员集合检查同组设备；如果已经存在经典音频代表设备，或有同组设备无法确认为纯 LE Audio，则保留原有结果。系统仍负责实际的 CSIP 分组与成员管理。模块不更改设备类型、服务 UUID 或配对记录。

对于设备条目的连接入口，模块对 `com.oplus.wirelesssettings.utils.d.h()` 添加结果处理：原结果为 false，但设备及已知同组缓存符合纯 LE Audio 条件时，返回可连接结果。点击随后继续使用系统原有的 `CachedBluetoothDevice.connect(true)` 过程。模块同时请求 Vector 对 `BluetoothDevicePreference.onClicked()` 取消已编译优化，以便该调用位置能够经过更新后的判断。此处依赖当前 WirelessSettings 的类名和方法签名。

**8. 主动断开修复。** 在 `com.android.bluetooth` 进程中，模块在 `AdapterService.disconnectAllEnabledProfiles()` 执行前取得 LE Audio 服务和已知耳机组。只有请求设备及该组成员都符合纯 LE Audio 条件时，才对组内设备调用：

```java
LeAudioService.setEnabledState(device, false);
```

该方法向原生 LE Audio 接口传递组的启用状态。原来的整设备断开过程随后继续执行。由于暂停发生在断开之前，原生客户端处理断开结果时可以根据组的启用状态限制后续自动连接。

补丁不会为这一操作写入 `FORBIDDEN(0)`。已经允许连接的设备仍保留 `ALLOWED(100)`，用于后续手动连接。

**9. 手动连接恢复。** 模块在 `AdapterService.connectAllEnabledProfiles()` 执行前检查同一耳机组。对于持久化连接策略仍为 `ALLOWED(100)` 的组成员，调用 `setEnabledState(device, true)`，再继续执行系统连接过程。策略已经禁止连接的成员会被跳过。整设备连接流程成功返回后，模块还会检查组内成员：对于仍处于断开状态且策略为 ALLOWED(100) 的纯 LE Audio 设备，直接调用 LeAudioService.connect()，确保厂商整设备连接流程没有发出 LE Audio 请求时仍能连接。正在连接或已经连接的成员不重复发起请求。

暂停状态属于当前蓝牙服务会话。蓝牙服务重新初始化时，系统仍按照保存的连接策略恢复正常行为。当前补丁覆盖整设备连接与断开接口；第三方应用直接操作单独的 profile 接口时，需要另行检查其调用过程。

**10. Vector 模块实现。** 从 0.2.0 起，模块使用 Kotlin 和 [libxposed API 102](https://github.com/libxposed/api)。入口类继承 XposedModule，在 onPackageReady 中使用目标应用的类加载器查找方法。每个回调调用一次 chain.proceed()，保留原方法的执行顺序和异常传递方式。模块直接调用 deoptimize() 处理设置应用中的 onClicked()。

模块按运行时类型和成员签名缓存反射结果，并复用预先构造的服务 UUID。每次判断时仍读取设备当前的 UUID、分组和连接状态，以免沿用过期信息。

作用范围只包含 `com.android.bluetooth` 和 `com.oplus.wirelesssettings`。安装时检查预期方法的参数与返回类型，运行时在 hook 内处理反射异常。若对应检查失败，模块记录日志，并保留系统原有处理过程。

正式包名为 `com.kenvix.coloros.leaudio.reconnectfix`。入口类为 `com.kenvix.coloros.leaudio.reconnectfix.HookEntry`。Vector 从 `META-INF/xposed/` 目录中的 `java_init.list`、`module.prop` 和 `scope.list` 分别读取入口类、API 版本和作用范围。

**11. 已有验证记录。** 以下真机记录来自 0.1 系列，测试环境为上述设备和 Vector 2.2。修复后，蓝牙设置显示 LE Audio 设备条目，并可以进入设备详情页查看 LC3、使用状态和断开操作。

通过蓝牙设置页面实际点击断开后，两只耳机在 15 秒观察期内均保持 `STATE_DISCONNECTED(0)`，连接策略均保持 `ALLOWED(100)`。模块日志记录了对两个组成员的 `AUTO_CONNECT_SUSPENDED` 操作。该观察时间已超过同一环境下未修复时约 4.8 秒和 6.3 秒的回连间隔。

进一步的接口测试中，整设备断开后约 6.6、16.7、31.8 和 61.8 秒，两只耳机均保持断开，连接策略仍为 100。随后调用 `BluetoothDevice.connect()`，两只耳机在约 9.5 秒内恢复连接；Vector 日志分别记录了两只耳机的 `AUTO_CONNECT_RESUMED`。接口测试覆盖了暂停和恢复原生组启用状态的过程。

0.2.0 已通过 23 项设备识别测试。点击蓝牙设置中的设备条目后能否恢复连接，仍需在手机上验证。

**12. 系统层面的修复策略。** 若可以直接修改 ColorOS 源码，设备列表应依据实际分组中的代表设备与成员关系决定是否隐藏条目。缺少 A2DP 服务是纯 LE Audio 设备的正常特征，单独使用这一条件会造成错误分类。对于纯 LE Audio 耳机组，需要保留至少一个可以管理连接和配对的条目。

连接管理应明确处理用户主动断开。发出主动断开请求前，应暂停该组的原生自动连接，并取消或限制已经安排的后台连接操作；处理本地主动终止结果时，也应检查当前是否仍允许自动恢复。用户明确重新连接后，再根据保存的连接偏好恢复自动连接。

在后续系统版本中，建议覆盖单只与双只耳机、已有与未知分组、纯 LE 与双模设备、组内经典蓝牙代表设备、主动断开后持续广播、蓝牙服务重启，以及设置页面与第三方应用的不同连接接口。独立补丁通过 Vector 拦截相关方法。系统实现可以直接维护这些状态和分组条件。
