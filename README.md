# ColorOS LE Audio Reconnect Fix

修复 ColorOS 中纯 LE Audio 耳机从蓝牙设置消失，以及主动断开后自动重新连接的问题。

包名：`com.kenvix.coloros.leaudio.reconnectfix`。版本：`0.1.2`。

模块通过 Xposed 在系统进程和设置应用中修改相关方法。设备识别使用原有类型和 UUID，连接控制调用系统的 `setEnabledState()` 接口。

**功能。** 纯 LE Audio 耳机可以显示在蓝牙设置中，并参与设备条目的可连接性判断。断开后点击设备条目时，可以进入系统的连接流程。通过设置主动断开时，模块暂停该耳机组的原生自动连接；通过整设备连接接口重新连接时，模块恢复连接策略允许的设备。主动断开不会将已经允许连接的设备永久改为禁止连接。

**框架兼容。** 模块使用 Legacy Xposed API 82，可由 [JingMatrix/Vector](https://github.com/JingMatrix/Vector) 的兼容层加载。已在 Vector 2.2、版本代码 3080 的环境中验证修复逻辑。Vector 官方同时支持 Legacy Xposed API 与 Modern libxposed API。

**适用环境。** 当前适配依据是一加 12（PJD110）、ColorOS `PJD110_17.0.0.100(CN01)`、Android 17，以及 Moondrop Golden Ages 2 的 LE Audio 模式。该环境同时启用了 LE Audio Native Filter 0.8.17。模块依赖这一系统版本中的具体 Java 方法与字段；其他版本需要确认这些接口是否一致。

**安装。** 下载并安装 [coloros-leaudio-fix-0.1.2.apk](dist/coloros-leaudio-fix-0.1.2.apk)，在 Vector 中启用模块，并选择以下两个作用范围：

- `com.android.bluetooth`
- `com.oplus.wirelesssettings`

重新启动手机后生效。模块应与提供 LE Audio 连接能力的原有模块共同使用。安装本模块后，避免同时启用功能相同的其他修复模块。

在支持 Vector CLI 的设备上，也可以使用 root 执行：

```text
/data/adb/lspd/cli modules enable com.kenvix.coloros.leaudio.reconnectfix
/data/adb/lspd/cli scope set com.kenvix.coloros.leaudio.reconnectfix com.android.bluetooth/0 com.oplus.wirelesssettings/0
```

**停用。** 在 Vector 中停用模块并重新启动手机，即可恢复系统原有处理方式。模块不修改设备配对记录。

**构建。** 使用 Windows PowerShell 7、JDK 17、Android SDK Platform 36 和 Build Tools 36.0.0。在仓库根目录执行：

```powershell
./build.ps1 -Sdk 'C:\Android\Sdk' -Jdk 'C:\Java\jdk-17'
```

也可通过 `ANDROID_SDK_ROOT`、`ANDROID_HOME` 和 `JAVA_HOME` 指定工具目录。首次构建会从 Xposed 官方仓库下载 API 82 编译依赖。生成的 APK 位于 `build/coloros-leaudio-fix-0.1.2.apk`。开发签名密钥保存在 `build/development.jks`，不提交到 Git；后续安装更新时应保留同一密钥。

**技术资料。** [详细分析报告与修复策略](docs/analysis.zh-CN.md) 说明了故障发生过程、修改位置、兼容条件和验证范围。`tests/DeviceRulesTest.java` 包含纯 LE Audio 设备分类测试。

