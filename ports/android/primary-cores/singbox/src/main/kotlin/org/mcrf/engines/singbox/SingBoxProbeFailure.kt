package org.mcrf.engines.singbox

/** Native error text stays in this process. Only a fixed category leaves it. */
internal object SingBoxProbeFailure {
    private val words=setOf("eof","goaway","http","https","http2","http3","tls","quic","reality","vless",
        "application","transport","protocol","closed","shutdown","cancelled","canceled","deadline","context",
        "exceeded","failed","failure","handshake","verify","verification","certificate","invalid","connection",
        "stream","refused","lost","reset","timeout","error","response","status","unexpected","unauthorized",
        "authentication","password","remote","local","read","write","dial","network","activity","version",
        "unsupported","unavailable","retry","limit","idle","dns","lookup","no","route","unreachable",
        "available","address","request","tls alert","bad","internal","crypto","peer","server","client",
        "aborted","operation","already","broken","pipe","unrecognized","message","first","record","listener",
        "outbound","packet","end","socks","disconnect","untrusted","denied","forward","proxy","receive","send")
    private val tokens=Regex("[a-z][a-z0-9_]*")
    private val urls=Regex("""[a-z][a-z0-9+.-]*://[^\s"'<>]+""")
    private val unexpectedStatus=Regex("""\bunexpected\b[^\r\n]{0,40}\bstatus\b""")

    /** Fixed dictionary only; addresses, IDs, native messages, codes and values never leave this function. */
    fun safeUnknownShape(message:String):String =
        tokens.findAll(urls.replace(message.take(8192).lowercase(java.util.Locale.ROOT)," "))
            .map {it.value}.filter(words::contains).take(24).joinToString(" ").ifBlank {"no recognized terms"}

    fun classify(message: String): String {
        val text = message.take(8192).lowercase(java.util.Locale.ROOT)
        return when {
            listOf("authentication failed", "authentication rejected", "invalid password", "proxy authentication required").any(text::contains) -> "AUTH"
            listOf("certificate verify", "certificate has expired", "certificate signed by", "x509:", "tls handshake", "sslhandshake").any(text::contains) -> "TLS"
            listOf("no such host", "dns exchange", "dns: ", "lookup ", "name resolution").any(text::contains) -> "DNS"
            listOf("network is unreachable", "no route to host", "network unreachable").any(text::contains) -> "NETWORK"
            listOf("connection refused", "actively refused").any(text::contains) -> "REFUSED"
            listOf("timeout", "timed out", "deadline exceeded", "no recent network activity", "handshake did not complete in time").any(text::contains) -> "TIMEOUT"
            text.trim().substringAfterLast(':').trim()=="eof" ||
                listOf("connection reset", "broken pipe", "unexpected eof", "connection closed",
                    "closed network connection", "client connection lost", "closed pipe").any(text::contains) -> "CLOSED"
            unexpectedStatus.containsMatchIn(text) ||
                listOf("unexpected http", "bad status", "http status").any(text::contains) -> "HTTP"
            "context canceled" in text || "context cancelled" in text -> "CANCELLED"
            else -> "UNKNOWN"
        }
    }
}
