package mica.network

internal object KolibriNative {
    init { System.loadLibrary("mica_kolibri") }
    external fun create(): Long
    external fun connect(id: Long): Int
    external fun send(id: Long, frame: ByteArray): Int
    external fun receive(id: Long): ByteArray?
    external fun diagnostic(id: Long): String
    external fun close(id: Long)
}
