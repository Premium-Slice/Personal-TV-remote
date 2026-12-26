package tvremote.core

import java.net.Inet4Address
import java.util.concurrent.Callable
import java.util.concurrent.Executors

object NetworkScan {
    /** Addresses of the Fire TV devices that share this phone's network. */
    fun fireTvs(local: Inet4Address): List<String> {
        val prefix = local.hostAddress!!.substringBeforeLast('.')
        val pool = Executors.newFixedThreadPool(64)
        try {
            val checks = (1..254).map { "$prefix.$it" }.filter { it != local.hostAddress }
                .map { host -> Callable { host.takeIf(FireTv::isFireTv) } }
            return pool.invokeAll(checks).mapNotNull { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
