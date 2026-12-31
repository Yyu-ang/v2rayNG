package com.easytier.jni

/** JNI names are the ABI of EasyTier's easytier-android-jni crate. */
internal object EasyTierJNI {
    init {
        System.loadLibrary("easytier_android_jni")
    }

    @JvmStatic external fun runNetworkInstance(config: String): Int
    @JvmStatic external fun collectNetworkInfos(maxLength: Int): String?
    @JvmStatic external fun setRelayPreference(localId: Int, last: IntArray): Int
    @JvmStatic external fun setTunFd(instanceName: String, fd: Int): Int
    @JvmStatic external fun deleteNetworkInstance(instanceName: String): Int
}
