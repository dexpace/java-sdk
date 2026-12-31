# Copyright (c) 2026 dexpace and Omar Aljarrah
#
# Licensed under the MIT License. See LICENSE in the project root.
# SPDX-License-Identifier: MIT

# Consumer ProGuard/R8 keep rules for sdk-core.
#
# R8 and the Android Gradle Plugin automatically apply any rules packaged under
# META-INF/proguard/ in a dependency jar, so a downstream application that shrinks its
# build inherits these without extra configuration. They protect the parts of the toolkit
# that a shrinker cannot prove are reachable on its own:
#
#   * the SPI seams that callers wire at runtime (the I/O provider, the transport clients,
#     the serde), whose implementations live in separate modules and are referenced only
#     through interfaces;
#   * the immutable HTTP models, which Jackson and other reflective serializers bind by walking
#     constructors, accessors, and Kotlin metadata rather than through direct call sites the
#     shrinker can see; and
#   * the Tristate, JsonField, and JsonValue types, whose adapter modules (e.g. sdk-serde-jackson)
#     branch on their runtime variants.

# --- SPI contracts wired at runtime --------------------------------------------------

# The single I/O seam. Io.installProvider(...) is the documented entry point and IoProvider
# is implemented in an adapter module, so keep both surfaces intact.
-keep class org.dexpace.sdk.core.io.Io { *; }
-keep class org.dexpace.sdk.core.io.IoProvider { *; }

# Transport SPI. Concrete transports (e.g. OkHttpTransport) are reached only through this
# interface, and the default HttpTransport.isNonBlocking() inspects executeAsync(Request, Call)
# by reflection, so its member names must survive.
-keep class org.dexpace.sdk.core.client.HttpTransport { *; }

# Serde SPI. JacksonSerde and any other implementation are reached through this interface.
-keep class org.dexpace.sdk.core.serde.Serde { *; }

# TypeRef captures its generic type argument from the direct anonymous subclass's genericSuperclass
# (via the JVM Signature attribute). Keep the base class and any subclass that survives shrinking
# so R8 preserves their superclass Signature while still allowing renaming and dead-code removal.
-keep,allowobfuscation,allowshrinking class org.dexpace.sdk.core.serde.TypeRef
-keep,allowobfuscation,allowshrinking class * extends org.dexpace.sdk.core.serde.TypeRef

# --- Immutable HTTP models and their builders ----------------------------------------

# Request / Response and their nested builders are constructed and read reflectively by
# serializers and assertion frameworks; preserving every member keeps the public surface
# (factories, builder fluents, component accessors) callable after shrinking.
-keep class org.dexpace.sdk.core.http.request.Request { *; }
-keep class org.dexpace.sdk.core.http.request.Request$Builder { *; }
-keep class org.dexpace.sdk.core.http.request.RequestBody { *; }
-keep class org.dexpace.sdk.core.http.request.Method { *; }
-keep class org.dexpace.sdk.core.http.response.Response { *; }
-keep class org.dexpace.sdk.core.http.response.Response$Builder { *; }
-keep class org.dexpace.sdk.core.http.response.ResponseBody { *; }
-keep class org.dexpace.sdk.core.http.response.Status { *; }
-keep class org.dexpace.sdk.core.http.common.Headers { *; }
-keep class org.dexpace.sdk.core.http.common.Headers$Builder { *; }
-keep class org.dexpace.sdk.core.http.common.MediaType { *; }
-keep class org.dexpace.sdk.core.http.common.CommonMediaTypes { *; }
-keep class org.dexpace.sdk.core.http.common.Protocol { *; }

# --- Tristate ------------------------------------------------------------------------

# Tristate models the absent / null / present distinction a serializer must reconstruct from
# the wire. The custom Jackson binding (shipped by sdk-serde-jackson) checks the runtime type
# of each variant, so the sealed hierarchy and the Present payload accessor must remain.
-keep class org.dexpace.sdk.core.serde.Tristate { *; }
-keep class org.dexpace.sdk.core.serde.Tristate$Absent { *; }
-keep class org.dexpace.sdk.core.serde.Tristate$Null { *; }
-keep class org.dexpace.sdk.core.serde.Tristate$Present { *; }

# --- JsonField and JsonValue ---------------------------------------------------------

# JsonField (Absent / Null / Known / Raw) and the JsonValue tree are declared as field types in models
# that serializers bind reflectively, and sdk-serde-jackson's JsonFieldModule branches on the runtime
# type of each variant. Keep both sealed hierarchies with their factories and accessors.
-keep class org.dexpace.sdk.core.serde.JsonField { *; }
-keep class org.dexpace.sdk.core.serde.JsonField$Absent { *; }
-keep class org.dexpace.sdk.core.serde.JsonField$Null { *; }
-keep class org.dexpace.sdk.core.serde.JsonField$Known { *; }
-keep class org.dexpace.sdk.core.serde.JsonField$Raw { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonObject { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonArray { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonString { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonNumber { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonBoolean { *; }
-keep class org.dexpace.sdk.core.serde.JsonValue$JsonNull { *; }

# Kotlin emits @Metadata on every class; reflective Kotlin tooling (including Jackson's Kotlin
# module) reads it to recover constructor parameter names and nullability. Signature is required
# by TypeRef subclasses to read their reified genericSuperclass at runtime. Strip either and
# reflective binding or TypeRef capture breaks, so keep these attributes across the program.
#
# Scope note: `-keepattributes` is a global directive. Because this file ships under
# META-INF/proguard, depending on sdk-core adds these attributes to the consumer's *entire*
# program, not just the SDK's classes.
-keepattributes Signature,RuntimeVisibleAnnotations,AnnotationDefault
-keep class kotlin.Metadata { *; }
