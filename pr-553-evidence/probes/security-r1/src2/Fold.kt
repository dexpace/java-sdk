import java.util.Locale
fun main() {
    val toAscii = mutableListOf<String>()
    val ignoreCaseAscii = mutableListOf<String>()
    var cp = 0x80
    while (cp <= 0x10FFFF) {
        if (cp in 0xD800..0xDFFF) { cp++; continue }
        val s = String(Character.toChars(cp))
        val lower = s.lowercase() // Kotlin: Locale.ROOT
        if (lower.all { it.code < 128 }) toAscii += "U+%04X->%s".format(cp, lower)
        if (s.length == 1) {
            val c = s[0]
            for (a in ('a'..'z')) if (c.equals(a, ignoreCase = true)) ignoreCaseAscii += "U+%04X~%s".format(cp, a)
        }
        cp++
    }
    println("lowercase() to all-ASCII: $toAscii")
    println("Char.equals(ascii, ignoreCase): $ignoreCaseAscii")
}
