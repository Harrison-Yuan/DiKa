package com.dika.app.tts.vendor

/**
 * 厂商语音 SDK 的 native 库加载入口。库文件随 APK 打包在 jniLibs/arm64-v8a，
 * 按 DT_NEEDED 顺序先加载依赖再加载主库。
 */
object VendorLibraries {
    private val loaded = mutableSetOf<String>()

    @JvmStatic
    @Synchronized
    fun loadVendor(name: String) {
        if (name in loaded) return
        dependenciesOf(name).forEach { System.loadLibrary(it) }
        System.loadLibrary(name)
        loaded += name
    }

    private fun dependenciesOf(name: String): List<String> = when (name) {
        // libbl_vcs.so DT_NEEDED: libopenssl.so, libc++_shared.so (其余为系统库)
        "bl_vcs" -> listOf("c++_shared", "openssl")
        else -> emptyList()
    }
}
