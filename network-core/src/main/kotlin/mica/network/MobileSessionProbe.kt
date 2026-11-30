package mica.network

import mica.protocol.ProtocolLog

/** Exactly one sessionInit. This entry point has no authorization callback. */
fun main(args: Array<String>) {
    require(args.size == 2 && args[0] in setOf("kotlin", "kolibri") && args[1] == "--confirm-launch")
    val mobile = if (args[0] == "kotlin") MobileTls(MobileTarget.real(true)) else null
    val network = if (mobile == null) KolibriTransport.network(true)
        else Network(mobile, ProtocolLog {}, MaxMobileContract(DeviceProfile.installed()))
    network.use {
        try {
            it.start()
            println("APPLICATION.OPEN")
        } catch (error: NetworkFailure) {
            println("APPLICATION." + error.problem.name)
            error.sessionReply?.let { println("Session reply: " + it.summary()) }
        } finally {
            if (mobile != null) println("TCP=" + mobile.tcpEstablished + " TLS=" + mobile.tlsEstablished + " " + mobile.diagnostic)
        }
    }
}
