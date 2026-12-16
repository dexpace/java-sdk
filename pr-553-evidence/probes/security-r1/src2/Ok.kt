import okhttp3.HttpUrl.Companion.toHttpUrl
fun main() { for (h in listOf("ſey.example", "Key.example", "ıbm.example", "İbm.example")) println(h.map { "U+%04X".format(it.code) }.first() + " -> " + "https://$h/".toHttpUrl().host) }
