package com.kenvix.coloros.leaudio.reconnectfix

import android.bluetooth.BluetoothDevice
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.AccessibleObject
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "LeAudioColorOSFix"
private val deviceClass = BluetoothDevice::class.java

private fun BluetoothDevice.pure(): Boolean {
    if (type != BluetoothDevice.DEVICE_TYPE_LE) return false
    val ids = uuids ?: return false
    return DeviceRules.isPureLeAudio(2, Array(ids.size) { ids[it]?.uuid })
}

private fun BluetoothDevice.suffix() = address.takeLast(5)

private fun Class<*>.lookup(name: String, field: Boolean, deviceArg: Boolean): AccessibleObject {
    var owner: Class<*>? = this
    while (owner != null) {
        try {
            val member = when {
                field -> owner.getDeclaredField(name)
                deviceArg -> owner.getDeclaredMethod(name, deviceClass)
                else -> owner.getDeclaredMethod(name)
            }
            return member.apply { isAccessible = true }
        } catch (_: ReflectiveOperationException) {
            owner = owner.superclass
        }
    }
    throw NoSuchMethodException("${this.name}.$name")
}

class HookEntry : XposedModule() {
    private val methods = ConcurrentHashMap<Class<*>, ConcurrentHashMap<String, AccessibleObject>>()
    private val logged = ConcurrentHashMap.newKeySet<String>()

    private fun Any.access(name: String, field: Boolean, deviceArg: Boolean): AccessibleObject {
        val owner = javaClass
        val cache = methods.computeIfAbsent(owner) { ConcurrentHashMap() }
        val key = if (field) "#$name" else if (deviceArg) "$name(device)" else name
        return cache[key] ?: cache.computeIfAbsent(key) { owner.lookup(name, field, deviceArg) }
    }

    private fun Any.field(name: String) = (access(name, true, false) as Field).get(this)!!
    private fun Any.call(name: String) = (access(name, false, false) as Method).invoke(this)
    private fun Any.call(name: String, device: BluetoothDevice) =
        (access(name, false, true) as Method).invoke(this, device)

    private fun info(message: String) = log(Log.INFO, TAG, message)
    private inline fun <T> guarded(event: String, fallback: T, block: () -> T): T =
        try { block() } catch (error: Throwable) {
            log(Log.ERROR, TAG, event, error)
            fallback
        }

    override fun onPackageReady(param: PackageReadyParam) {
        val loader = param.classLoader
        when (param.packageName) {
            "com.android.bluetooth" -> guarded("INSTALL_FAILED", Unit) { bluetooth(loader) }
            "com.oplus.wirelesssettings" -> {
                guarded("VISIBILITY_INSTALL_FAILED", Unit) { predicate(loader, false) }
                guarded("CONNECTABILITY_INSTALL_FAILED", Unit) { predicate(loader, true) }
            }
        }
    }

    private fun bluetooth(loader: ClassLoader) {
        val adapter = loader.loadClass("com.android.bluetooth.btservice.AdapterService")
        val service = loader.loadClass("com.android.bluetooth.le_audio.LeAudioService")
        val enabled = service.getDeclaredMethod("setEnabledState", deviceClass, Boolean::class.javaPrimitiveType)
        check(enabled.returnType == Void.TYPE)
        enabled.isAccessible = true
        val disconnect = adapter.getDeclaredMethod("disconnectAllEnabledProfiles", deviceClass, Int::class.javaPrimitiveType)
        val connect = adapter.getDeclaredMethod("connectAllEnabledProfiles", deviceClass)
        check(connect.returnType == Integer.TYPE && disconnect.returnType == Integer.TYPE)
        hook(disconnect).intercept { chain ->
            guarded("DISCONNECT_PREPARE_FAILED", Unit) {
                group(chain.thisObject!!, chain.getArg(0))?.enable(enabled, false)
                Unit
            }
            chain.proceed()
        }
        hook(connect).intercept { chain ->
            guarded("CONNECT_PREPARE_FAILED", Unit) {
                group(chain.thisObject!!, chain.getArg(0))?.enable(enabled, true)
                Unit
            }
            val result = chain.proceed()
            if (result == 0) guarded("EXPLICIT_LE_CONNECT_FAILED", Unit) {
                group(chain.thisObject!!, chain.getArg(0))?.connectAllowed()
                Unit
            }
            result
        }
        info("CONNECTION_HOOKS_INSTALLED")
    }

    private fun group(adapter: Any, arg: Any?): Group? {
        val device = arg as? BluetoothDevice ?: return null
        if (!device.pure()) return null
        val raw = adapter.call("getLeAudioService")
        val service = (if (raw is Optional<*>) raw.orElse(null) else raw) ?: return null
        val members = linkedSetOf(device)
        val peers = service.call("getGroupDevices", device) as? Collection<*> ?: return null
        for (peer in peers) {
            if (peer !is BluetoothDevice || (peer != device && !peer.pure())) return null
            members.add(peer)
        }
        return Group(service, members)
    }

    private inner class Group(val service: Any, val members: Set<BluetoothDevice>) {
        fun enable(method: Method, on: Boolean) {
            for (device in members) {
                if (on && service.call("getConnectionPolicy", device) != 100) continue
                method.invoke(service, device, on)
                info((if (on) "AUTO_CONNECT_RESUMED " else "AUTO_CONNECT_SUSPENDED ") + device.suffix())
            }
        }

        fun connectAllowed() {
            for (device in members) {
                if (service.call("getConnectionPolicy", device) != 100 ||
                    service.call("getConnectionState", device) != 0) continue
                val accepted = service.call("connect", device)
                info("EXPLICIT_LE_CONNECT ${device.suffix()} accepted=$accepted")
            }
        }
    }

    private fun predicate(loader: ClassLoader, connectable: Boolean) {
        val cached = loader.loadClass("com.android.settingslib.bluetooth.CachedBluetoothDevice")
        val method = if (connectable) loader.loadClass("com.oplus.wirelesssettings.utils.d")
            .getDeclaredMethod("h", cached) else cached.getDeclaredMethod("isMemberDevice")
        check(method.returnType == java.lang.Boolean.TYPE && Modifier.isStatic(method.modifiers) == connectable)
        val event = if (connectable) "CONNECTABILITY" else "VISIBILITY"
        hook(method).intercept { chain ->
            val result = chain.proceed()
            if (result != !connectable) return@intercept result
            guarded("${event}_CHECK_FAILED", result) {
                val row = (if (connectable) chain.getArg(0) else chain.thisObject) ?: return@guarded result
                val device = row.call("getDevice") as? BluetoothDevice ?: return@guarded result
                if (!device.pure() || hasOtherPeer(row)) return@guarded result
                val action = if (connectable) "CONNECTABLE" else "VISIBLE"
                if (logged.add(action + device.address)) info("PURE_LE_DEVICE_$action " + device.suffix())
                connectable
            }
        }
        if (connectable) guarded("CONNECTABILITY_CALLER_DEOPT_FAILED", Unit) {
            val preference = loader.loadClass("com.android.settings.bluetooth.BluetoothDevicePreference")
            check(deoptimize(preference.getDeclaredMethod("onClicked")))
        }
        info("${event}_HOOK_INSTALLED")
    }

    private fun hasOtherPeer(row: Any): Boolean {
        val id = row.call("getGroupId") as Int
        if (id == -1) return false
        val manager = row.field("mProfileManager").field("mDeviceManager")
        val pending = ArrayList<Any?>(manager.call("getCachedDevicesCopy") as Collection<*>)
        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        var index = 0
        while (index < pending.size) {
            val peer = pending[index++] ?: continue
            if (!visited.add(peer) || peer.call("getGroupId") != id) continue
            if (peer !== row && (peer.call("getDevice") as? BluetoothDevice)?.pure() != true) return true
            val children = peer.call("getMemberDevice")
            if (children is Collection<*>) pending.addAll(children)
        }
        return false
    }
}
