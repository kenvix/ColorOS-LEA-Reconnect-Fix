package com.kenvix.coloros.leaudio.reconnectfix;

import android.bluetooth.BluetoothDevice;
import android.os.ParcelUuid;
import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.lang.reflect.Member;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "LeAudioColorOSFix";
    private final Set<String> visibleLogged = new HashSet<>();
    private final Set<String> connectableLogged = new HashSet<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        try {
            if ("com.android.bluetooth".equals(param.packageName)) {
                installConnectionHooks(param.classLoader);
            } else if ("com.oplus.wirelesssettings".equals(param.packageName)) {
                installVisibilityHook(param.classLoader);
                installConnectabilityHook(param.classLoader);
            }
        } catch (Throwable error) {
            failure("INSTALL_FAILED " + param.packageName, error);
        }
    }

    private void installConnectionHooks(ClassLoader loader) throws Exception {
        Class<?> adapter = XposedHelpers.findClass("com.android.bluetooth.btservice.AdapterService", loader);
        Class<?> leAudio = XposedHelpers.findClass("com.android.bluetooth.le_audio.LeAudioService", loader);
        Method disconnect = adapter.getDeclaredMethod("disconnectAllEnabledProfiles", BluetoothDevice.class, int.class);
        Method connect = adapter.getDeclaredMethod("connectAllEnabledProfiles", BluetoothDevice.class);
        Method enabled = leAudio.getDeclaredMethod("setEnabledState", BluetoothDevice.class, boolean.class);
        if (disconnect.getReturnType() != int.class || connect.getReturnType() != int.class
                || enabled.getReturnType() != void.class) {
            throw new IllegalStateException("Unexpected Bluetooth service methods");
        }
        enabled.setAccessible(true);
        XposedBridge.hookMethod(disconnect, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    setGroupAutoConnect(param.thisObject, (BluetoothDevice) param.args[0], false, enabled);
                } catch (Throwable error) {
                    failure("DISCONNECT_PREPARE_FAILED", error);
                }
            }
        });
        XposedBridge.hookMethod(connect, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    setGroupAutoConnect(param.thisObject, (BluetoothDevice) param.args[0], true, enabled);
                } catch (Throwable error) {
                    failure("CONNECT_PREPARE_FAILED", error);
                }
            }
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !Integer.valueOf(0).equals(param.getResult())) return;
                try {
                    connectPureGroup(param.thisObject, (BluetoothDevice) param.args[0]);
                } catch (Throwable error) {
                    failure("EXPLICIT_LE_CONNECT_FAILED", error);
                }
            }
        });
        info("CONNECTION_HOOKS_INSTALLED");
    }

    private void setGroupAutoConnect(Object adapter, BluetoothDevice device, boolean enable,
                                    Method enabled) throws Exception {
        if (!isPure(device)) return;
        Object optional = XposedHelpers.callMethod(adapter, "getLeAudioService");
        Object service = optional instanceof Optional ? ((Optional<?>) optional).orElse(null) : optional;
        if (service == null) return;
        Set<BluetoothDevice> devices = new LinkedHashSet<>();
        devices.add(device);
        Object group = XposedHelpers.callMethod(service, "getGroupDevices", device);
        if (group instanceof Collection) {
            for (Object member : (Collection<?>) group) {
                if (!(member instanceof BluetoothDevice) || !isPure((BluetoothDevice) member)) return;
                devices.add((BluetoothDevice) member);
            }
        }
        for (BluetoothDevice member : devices) {
            if (enable && ((Number) XposedHelpers.callMethod(service, "getConnectionPolicy", member)).intValue() != 100) {
                continue;
            }
            enabled.invoke(service, member, enable);
            info((enable ? "AUTO_CONNECT_RESUMED " : "AUTO_CONNECT_SUSPENDED ") + suffix(member));
        }
    }

    private void connectPureGroup(Object adapter, BluetoothDevice device) {
        if (!isPure(device)) return;
        Object optional = XposedHelpers.callMethod(adapter, "getLeAudioService");
        Object service = optional instanceof Optional ? ((Optional<?>) optional).orElse(null) : optional;
        if (service == null) return;
        Set<BluetoothDevice> members = new LinkedHashSet<>();
        members.add(device);
        Object group = XposedHelpers.callMethod(service, "getGroupDevices", device);
        if (group instanceof Collection) {
            for (Object member : (Collection<?>) group) {
                if (!(member instanceof BluetoothDevice) || !isPure((BluetoothDevice) member)) return;
                members.add((BluetoothDevice) member);
            }
        }
        for (BluetoothDevice member : members) {
            int policy = ((Number) XposedHelpers.callMethod(service, "getConnectionPolicy", member)).intValue();
            int state = ((Number) XposedHelpers.callMethod(service, "getConnectionState", member)).intValue();
            if (policy == 100 && state == 0) {
                Object accepted = XposedHelpers.callMethod(service, "connect", member);
                info("EXPLICIT_LE_CONNECT " + suffix(member) + " accepted=" + accepted);
            }
        }
    }

    private void installVisibilityHook(ClassLoader loader) throws Exception {
        Class<?> cached = XposedHelpers.findClass("com.android.settingslib.bluetooth.CachedBluetoothDevice", loader);
        Method member = cached.getDeclaredMethod("isMemberDevice");
        if (member.getReturnType() != boolean.class) throw new IllegalStateException("Unexpected member predicate");
        XposedBridge.hookMethod(member, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !Boolean.TRUE.equals(param.getResult())) return;
                try {
                    Object cachedDevice = param.thisObject;
                    BluetoothDevice device = (BluetoothDevice) XposedHelpers.callMethod(cachedDevice, "getDevice");
                    if (!isPure(device) || hasClassicGroupPeer(cachedDevice)) return;
                    param.setResult(false);
                    synchronized (visibleLogged) {
                        if (visibleLogged.add(device.getAddress())) info("PURE_LE_DEVICE_VISIBLE " + suffix(device));
                    }
                } catch (Throwable error) {
                    failure("VISIBILITY_CHECK_FAILED", error);
                }
            }
        });
        info("VISIBILITY_HOOK_INSTALLED");
    }

    private boolean hasClassicGroupPeer(Object cachedDevice) {
        int groupId = ((Number) XposedHelpers.callMethod(cachedDevice, "getGroupId")).intValue();
        if (groupId == -1) return false;
        Object profiles = XposedHelpers.getObjectField(cachedDevice, "mProfileManager");
        Object manager = XposedHelpers.getObjectField(profiles, "mDeviceManager");
        Collection<?> top = (Collection<?>) XposedHelpers.callMethod(manager, "getCachedDevicesCopy");
        List<Object> pending = new ArrayList<>(top);
        Set<Object> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (int index = 0; index < pending.size(); index++) {
            Object peer = pending.get(index);
            if (!visited.add(peer)) continue;
            if (((Number) XposedHelpers.callMethod(peer, "getGroupId")).intValue() != groupId) continue;
            BluetoothDevice device = (BluetoothDevice) XposedHelpers.callMethod(peer, "getDevice");
            if (!isPure(device)) return true;
            Object members = XposedHelpers.callMethod(peer, "getMemberDevice");
            if (members instanceof Collection) pending.addAll((Collection<?>) members);
        }
        return false;
    }

    private void installConnectabilityHook(ClassLoader loader) throws Exception {
        Class<?> cached = XposedHelpers.findClass("com.android.settingslib.bluetooth.CachedBluetoothDevice", loader);
        Class<?> utilities = XposedHelpers.findClass("com.oplus.wirelesssettings.utils.d", loader);
        Method connectable = utilities.getDeclaredMethod("h", cached);
        if (connectable.getReturnType() != boolean.class || !Modifier.isStatic(connectable.getModifiers())) {
            throw new IllegalStateException("Unexpected connectability predicate");
        }
        XposedBridge.hookMethod(connectable, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !Boolean.FALSE.equals(param.getResult())) return;
                try {
                    Object cachedDevice = param.args[0];
                    if (cachedDevice == null) return;
                    BluetoothDevice device = (BluetoothDevice) XposedHelpers.callMethod(cachedDevice, "getDevice");
                    if (!isPure(device) || hasClassicGroupPeer(cachedDevice)) return;
                    param.setResult(true);
                    synchronized (connectableLogged) {
                        if (connectableLogged.add(device.getAddress())) info("PURE_LE_DEVICE_CONNECTABLE " + suffix(device));
                    }
                } catch (Throwable error) {
                    failure("CONNECTABILITY_CHECK_FAILED", error);
                }
            }
        });
        try {
            Class<?> preference = XposedHelpers.findClass("com.android.settings.bluetooth.BluetoothDevicePreference", loader);
            Method onClicked = preference.getDeclaredMethod("onClicked");
            Method deoptimize = XposedBridge.class.getDeclaredMethod("deoptimizeMethod", Member.class);
            deoptimize.invoke(null, onClicked);
        } catch (Throwable error) {
            failure("CONNECTABILITY_CALLER_DEOPT_FAILED", error);
        }
        info("CONNECTABILITY_HOOK_INSTALLED");
    }

    private static boolean isPure(BluetoothDevice device) {
        if (device == null) return false;
        ParcelUuid[] parcelUuids = device.getUuids();
        if (parcelUuids == null) return false;
        UUID[] uuids = new UUID[parcelUuids.length];
        for (int index = 0; index < parcelUuids.length; index++) {
            uuids[index] = parcelUuids[index] == null ? null : parcelUuids[index].getUuid();
        }
        return DeviceRules.isPureLeAudio(device.getType(), uuids);
    }

    private static String suffix(BluetoothDevice device) {
        String address = device.getAddress();
        return address.length() > 5 ? address.substring(address.length() - 5) : address;
    }

    private static void info(String message) {
        Log.i(TAG, message);
        XposedBridge.log(TAG + " " + message);
    }

    private static void failure(String message, Throwable error) {
        Log.e(TAG, message, error);
        XposedBridge.log(TAG + " " + message + " " + error);
    }
}


