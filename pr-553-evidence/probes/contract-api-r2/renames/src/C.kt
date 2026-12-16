package org.dexpace.sdk.core.config

import org.dexpace.sdk.core.Builder as SdkBuilder

public class Configuration2 private constructor(private val values: Map<String, String>) {
    public fun get(key: String): String? = values[key]
    public fun newBuilder(): Builder = Builder(this)
    public class Builder() : SdkBuilder<Configuration2> {
        private val values = LinkedHashMap<String, String>()
        public constructor(source: Configuration2) : this() { values.putAll(source.values) }
        public fun put(key: String, value: String): Builder = apply { values[key] = value }
        override fun build(): Configuration2 = Configuration2(LinkedHashMap(values))
    }
    public companion object { @JvmStatic public fun builder(): Builder = Builder() }
}
