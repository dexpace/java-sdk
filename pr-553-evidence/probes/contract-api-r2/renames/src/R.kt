package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.Builder as SdkBuilder

@ConsistentCopyVisibility
public data class Request2 internal constructor(val url: String) {
    public fun newBuilder(): Builder = Builder(this)
    public class Builder() : SdkBuilder<Request2> {
        private var url: String = ""
        public constructor(request: Request2) : this() { url = request.url }
        public fun url(value: String): Builder = apply { url = value }
        override fun build(): Request2 = Request2(url)
    }
    public companion object { @JvmStatic public fun builder(): Builder = Builder() }
}
