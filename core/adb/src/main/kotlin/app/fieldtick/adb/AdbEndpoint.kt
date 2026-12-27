package app.fieldtick.adb

/** A `host:port` the watch's Wireless debugging screen shows (or mDNS discovered). */
data class AdbEndpoint(val host: String, val port: Int) {
    override fun toString(): String = if (':' in host) "[$host]:$port" else "$host:$port"

    companion object {
        /**
         * Parses what a person types: `192.168.1.57:37123`, `watch.local:37123` or `[fe80::1]:37123`
         * (surrounding whitespace ignored). Null for anything else — no port, a port outside 1..65535,
         * or a host with characters no hostname/IP literal has.
         */
        fun parse(input: String): AdbEndpoint? {
            val text = input.trim()
            val host: String
            val portText: String
            if (text.startsWith("[")) {
                val close = text.indexOf("]:")
                if (close < 0) return null
                host = text.substring(1, close)
                portText = text.substring(close + 2)
                if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' }) return null
            } else {
                val colon = text.lastIndexOf(':')
                if (colon <= 0) return null
                host = text.substring(0, colon)
                portText = text.substring(colon + 1)
                if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' } || host.startsWith(".") || host.endsWith(".")) return null
            }
            val port = portText.toIntOrNull() ?: return null
            return if (port in 1..65535 && portText.all { it.isDigit() }) AdbEndpoint(host, port) else null
        }
    }
}
