package com.example.givemewifi

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper

class HiddenWifiReflector(private val context: Context) {

    private val serviceManagerClass by lazy { classForName("android.os.ServiceManager") }
    private val iWifiManagerStubClass by lazy { classForName("android.net.wifi.IWifiManager\$Stub") }
    private val wifiConfigurationClass by lazy { classForName("android.net.wifi.WifiConfiguration") }
    private val actionListenerClass by lazy { classForName("android.net.wifi.IActionListener") }
    private val actionListenerStubClass by lazy { classForName("android.net.wifi.IActionListener\$Stub") }

    private val getServiceMethod by lazy {
        reflectedMethod(serviceManagerClass, "getService", String::class.java)
    }
    private val asInterfaceMethod by lazy {
        reflectedMethod(iWifiManagerStubClass, "asInterface", IBinder::class.java)
    }
    private val connectMethod by lazy {
        reflectedMethod(
            asInterfaceMethod.returnType,
            "connect",
            wifiConfigurationClass,
            Int::class.javaPrimitiveType!!,
            actionListenerClass,
            String::class.java,
            Bundle::class.java
        )
    }
    private val disconnectMethod by lazy {
        reflectedMethod(asInterfaceMethod.returnType, "disconnect", String::class.java)
    }
    private val setSecurityParamsMethod by lazy {
        runCatching {
            reflectedMethod(wifiConfigurationClass, "setSecurityParams", Int::class.javaPrimitiveType!!)
        }.getOrNull()
    }

    fun logDiagnostics() {
        enableHiddenApiAccessIfNeeded()
        val details = buildString {
            append("serviceManager=").append(serviceManagerClass.name)
            append(" wifiStub=").append(iWifiManagerStubClass.name)
            append(" connectMethod=").append(connectMethod.toGenericString())
            append(" disconnectMethod=").append(disconnectMethod.toGenericString())
            append(" setSecurityParams=").append(setSecurityParamsMethod?.toGenericString() ?: "<missing>")
        }
        FileLogger.log(context, "HiddenWifi", "reflector_ready $details")
    }

    fun connect(wifiConfiguration: Any, packageName: String, extras: Bundle): HiddenWifiActionResult {
        enableHiddenApiAccessIfNeeded()
        val wifiManager = hiddenWifiManager()
        FileLogger.log(
            context,
            "HiddenWifi",
            "connect_invoke package=$packageName extras=${extras.size()} config=${describeConfig(wifiConfiguration)}"
        )

        val callbackState = ActionListenerState(context)
        val actionListener = createActionListener(callbackState)
        connectMethod.invoke(wifiManager, wifiConfiguration, -1, actionListener, packageName, extras)

        val callbackCode = callbackState.lastCode
        val callbackDetails = callbackState.lastDetails
        val success = callbackCode != ActionListenerState.FAILURE
        val details = if (callbackCode == null) {
            "connect invoked; waiting for Wi-Fi broadcasts"
        } else {
            "connect callback code=$callbackCode details=${callbackDetails ?: "<none>"}"
        }
        FileLogger.log(context, "HiddenWifi", "connect_result success=$success $details")
        return HiddenWifiActionResult(
            success = success,
            stage = "connect_invoked",
            details = details,
            callbackCode = callbackCode,
            callbackDetails = callbackDetails
        )
    }

    fun disconnect(packageName: String): HiddenWifiActionResult {
        enableHiddenApiAccessIfNeeded()
        val wifiManager = hiddenWifiManager()
        FileLogger.log(context, "HiddenWifi", "disconnect_invoke package=$packageName")
        val result = disconnectMethod.invoke(wifiManager, packageName) as? Boolean ?: false
        val details = "disconnect returned=$result"
        FileLogger.log(context, "HiddenWifi", "disconnect_result $details")
        return HiddenWifiActionResult(success = result, stage = "disconnect_invoked", details = details)
    }

    fun buildWifiConfiguration(
        ssid: String,
        bssid: String?,
        securityMode: String,
        passphrase: String
    ): Any {
        enableHiddenApiAccessIfNeeded()
        val config = wifiConfigurationClass.getDeclaredConstructor().newInstance()
        setField(config, "SSID", quoted(ssid))
        if (!bssid.isNullOrBlank() && bssid != "Unknown BSSID") {
            setField(config, "BSSID", bssid)
        }
        setField(config, "preSharedKey", quoted(passphrase))

        val securityParam = when (securityMode.lowercase()) {
            "wpa3" -> constantInt(wifiConfigurationClass, "SECURITY_TYPE_SAE")
            else -> constantInt(wifiConfigurationClass, "SECURITY_TYPE_PSK")
        }

        if (setSecurityParamsMethod != null) {
            setSecurityParamsMethod?.invoke(config, securityParam)
            FileLogger.log(context, "HiddenWifi", "config_security setSecurityParams=$securityParam")
        } else {
            configureLegacyKeyManagement(config, securityMode)
        }

        FileLogger.log(context, "HiddenWifi", "config_built ${describeConfig(config)}")
        return config
    }

    private fun configureLegacyKeyManagement(config: Any, securityMode: String) {
        val allowedKeyManagement = getField(config, "allowedKeyManagement")
        val keyMgmtClass = classForName("android.net.wifi.WifiConfiguration\$KeyMgmt")
        val bitSetClass = Class.forName("java.util.BitSet")
        val setMethod = reflectedMethod(bitSetClass, "set", Int::class.javaPrimitiveType!!)
        val keyConstant = when (securityMode.lowercase()) {
            "wpa3" -> constantInt(keyMgmtClass, "SAE")
            else -> constantInt(keyMgmtClass, "WPA_PSK")
        }
        setMethod.invoke(allowedKeyManagement, keyConstant)
        FileLogger.log(context, "HiddenWifi", "config_security legacyKeyMgmt=$keyConstant")
    }

    private fun hiddenWifiManager(): Any {
        val rawBinder = getServiceMethod.invoke(null, WIFI_SERVICE_NAME) as? IBinder
            ?: error("Wifi binder was null")
        val wrappedBinder = ShizukuBinderWrapper(rawBinder)
        FileLogger.log(context, "HiddenWifi", "binder_wrapped class=${wrappedBinder.javaClass.name}")
        return asInterfaceMethod.invoke(null, wrappedBinder)
            ?: error("IWifiManager asInterface returned null")
    }

    private fun createActionListener(state: ActionListenerState): Any {
        val stub = actionListenerStubClass.getDeclaredConstructor().newInstance() as Binder
        val methods = actionListenerClass.methods.associateBy { it.name }
        val onSuccess = methods.getValue("onSuccess")
        val onFailure = methods.getValue("onFailure")
        val handler = java.lang.reflect.InvocationHandler { _, method, args ->
            when (method.name) {
                onSuccess.name -> {
                    state.success()
                    null
                }
                onFailure.name -> {
                    val code = args?.getOrNull(0) as? Int ?: ActionListenerState.FAILURE
                    state.failure(code)
                    null
                }
                else -> method.invoke(stub, *(args ?: emptyArray()))
            }
        }
        return Proxy.newProxyInstance(
            actionListenerClass.classLoader,
            arrayOf(actionListenerClass),
            handler
        )
    }

    private fun enableHiddenApiAccessIfNeeded() {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
            .onFailure {
                FileLogger.log(context, "HiddenWifi", "hidden_api_bypass_failed error=${it.message ?: it.javaClass.simpleName}")
            }
    }

    private fun classForName(name: String): Class<*> {
        return Class.forName(name)
    }

    private fun reflectedMethod(owner: Class<*>, name: String, vararg parameterTypes: Class<*>): Method {
        return owner.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
    }

    private fun constantInt(owner: Class<*>, name: String): Int {
        val field = owner.getDeclaredField(name).apply { isAccessible = true }
        return field.getInt(null)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        field.set(target, value)
    }

    private fun getField(target: Any, name: String): Any {
        val field: Field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        return field.get(target) ?: error("Field $name was null")
    }

    private fun quoted(value: String): String = "\"$value\""

    private fun describeConfig(config: Any): String {
        val ssid = runCatching { getField(config, "SSID") as? String }.getOrNull() ?: "<null>"
        val bssid = runCatching { getField(config, "BSSID") as? String }.getOrNull() ?: "<null>"
        val preSharedKey = runCatching { getField(config, "preSharedKey") as? String }.getOrNull()?.length ?: -1
        return "ssid=$ssid bssid=$bssid preSharedKeyLength=$preSharedKey"
    }

    private class ActionListenerState(private val context: Context) {
        @Volatile
        var lastCode: Int? = null
            private set

        @Volatile
        var lastDetails: String? = null
            private set

        fun success() {
            lastCode = SUCCESS
            lastDetails = "success"
            FileLogger.log(context, "HiddenWifi", "action_listener success")
        }

        fun failure(code: Int) {
            lastCode = code
            lastDetails = "failure"
            FileLogger.log(context, "HiddenWifi", "action_listener failure code=$code")
        }

        companion object {
            const val SUCCESS = 0
            const val FAILURE = -1
        }
    }

    companion object {
        private const val WIFI_SERVICE_NAME = "wifi"
    }
}
