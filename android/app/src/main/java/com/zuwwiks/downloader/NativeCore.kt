package com.zuwwiks.downloader

object NativeCore {
    init { System.loadLibrary("zuwwiks_core") }
    @JvmStatic external fun open(config: String): Long
    @JvmStatic external fun request(handle: Long, request: String): String
    @JvmStatic external fun close(handle: Long)
}
