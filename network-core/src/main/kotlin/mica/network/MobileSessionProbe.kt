package mica.network

import mica.protocol.ProtocolLog

/** Exactly one sessionInit. This entry point has no authorization callback. */
fun main(args: Array<String>) {
    val showError = args.size == 3 && args[2] == "--show-session-error"
    require((args.size == 2 || showError) && args[0] in setOf("kotlin", "kolibri") && args[1] == "--confirm-launch")
    val terminal = if (showError) checkNotNull(System.console()) {
        "Detailed session diagnostics require an interactive terminal."
    } else null
    val mobile = if (args[0] == "kotlin") MobileTls(MobileTarget.real(true)) else null
    val network = if (mobile == null) KolibriTransport.network(true)
        else Network(mobile, ProtocolLog {}, MaxMobileContract(DeviceProfile.installed()))
    network.use {
        try {
            it.start()
            println("APPLICATION.OPEN")
        } catch (error: NetworkFailure) {
            println("APPLICATION." + error.problem.name)
            error.sessionReply?.let {
                println("Session reply: " + it.summary())
                if (terminal != null) {
                    System.out.flush()
                    val utf8 = java.io.PrintWriter(java.io.OutputStreamWriter(System.out, Charsets.UTF_8), true)
                    (listOf(it.terminalSummary()) + it.additionalFields).forEach { line ->
                        line.chunked(60).forEach { chunk -> utf8.println("DETAIL $chunk") }
                        utf8.println("DETAIL-END")
                    }
                }
                System.out.flush()
            }
        } finally {
            if (mobile != null) println("TCP=" + mobile.tcpEstablished + " TLS=" + mobile.tlsEstablished + " " + mobile.diagnostic)
        }
    }
}
