/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * Enforces repository Kotlin conventions that neither ktlint nor detekt checks:
 *
 * 1. **No `::addSuppressed` method references in `src/main` Kotlin sources** (`#508`): a bound
 *    reference to `Throwable::addSuppressed` resolves to the JDK method, which throws
 *    `IllegalArgumentException` on self-suppression instead of Kotlin's stdlib extension.
 * 2. **No Java-callable `internal` declarations in published modules** (`#605`):
 *    - Bytecode scan (ASM): every `ACC_PUBLIC` class (including Kotlin `internal` classes) must
 *      not expose an `ACC_PUBLIC` method lacking `ACC_SYNTHETIC` whose name contains the module
 *      mangling suffix (`$org_dexpace_`).
 *    - Source scan: every top-level `internal fun` must carry `@JvmSynthetic`, every top-level
 *      non-`const` / non-`@JvmField` `internal val` must carry `@get:JvmSynthetic` (or
 *      `@JvmSynthetic` on an explicit `get`), and every top-level non-`@JvmField` `internal var`
 *      must carry `@get:JvmSynthetic` and `@set:JvmSynthetic` (unless `private set` or annotated
 *      explicitly on its accessors).
 */
@CacheableTask
public abstract class VerifyKotlinConventionsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val kotlinSources: ConfigurableFileCollection

    @get:Input
    public abstract val checkInternalVisibility: Property<Boolean>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:Optional
    public abstract val compiledClassesDirs: ConfigurableFileCollection

    @get:Internal
    public abstract val projectPath: Property<String>

    @get:Internal
    public abstract val rootDirPath: Property<String>

    @get:OutputFile
    public abstract val reportFile: RegularFileProperty

    @TaskAction
    public fun verify() {
        val violations = ArrayList<String>()
        val sourceFiles = kotlinSources.files.filter { it.isFile && it.name.endsWith(".kt") }.sorted()
        val rootPath = File(rootDirPath.get()).toPath()

        for (file in sourceFiles) {
            val relPath = rootPath.relativize(file.toPath()).toString()
            val text = file.readText(Charsets.UTF_8)
            checkAddSuppressed(relPath, text, violations)
            if (checkInternalVisibility.get()) {
                checkTopLevelInternalDeclarations(relPath, text, violations)
            }
        }

        if (checkInternalVisibility.get()) {
            val classFiles =
                compiledClassesDirs.files
                    .flatMap { root ->
                        if (root.isDirectory) {
                            root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.toList()
                        } else if (root.isFile && root.name.endsWith(".class")) {
                            listOf(root)
                        } else {
                            emptyList()
                        }
                    }
                    .sorted()
            for (classFile in classFiles) {
                checkBytecodeInternalMembers(classFile, violations)
            }
        }

        val marker = reportFile.get().asFile
        if (violations.isNotEmpty()) {
            marker.delete()
            val report = violations.joinToString(separator = "\n  - ", prefix = "  - ")
            throw GradleException(
                "Kotlin convention verification failed for ${projectPath.get()} " +
                    "(${violations.size} violation(s)):\n$report",
            )
        }
        marker.parentFile?.mkdirs()
        marker.writeText("ok\n", Charsets.UTF_8)
    }

    private fun checkAddSuppressed(
        relPath: String,
        text: String,
        violations: MutableList<String>,
    ) {
        text.lineSequence().forEachIndexed { index, line ->
            if (line.contains(FORBIDDEN_METHOD_REF)) {
                violations.add(
                    "[addSuppressed] $relPath:${index + 1}: forbidden '$FORBIDDEN_METHOD_REF' reference; " +
                        "call `primary.addSuppressed(secondary)` via Kotlin's stdlib extension or `closeSuppressing`",
                )
            }
        }
    }

    private fun checkBytecodeInternalMembers(
        classFile: File,
        violations: MutableList<String>,
    ) {
        val reader = ClassReader(classFile.readBytes())
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private var inspectClass = false
                private var className = ""

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    inspectClass = (access and Opcodes.ACC_PUBLIC) != 0
                    className = name.replace('/', '.')
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor? {
                    if (!inspectClass) return null
                    val isPublic = (access and Opcodes.ACC_PUBLIC) != 0
                    val isSynthetic = (access and Opcodes.ACC_SYNTHETIC) != 0
                    val isMangledInternal =
                        name.contains(INTERNAL_MANGLE_MARKER) && !name.endsWith("\$default")
                    if (isPublic && !isSynthetic && isMangledInternal) {
                        violations.add(
                            "[internal-bytecode] $className.$name$descriptor: public non-synthetic internal method — " +
                                "annotate with @JvmSynthetic (or @get:JvmSynthetic / @set:JvmSynthetic on properties)",
                        )
                    }
                    return null
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
    }

    private fun checkTopLevelInternalDeclarations(
        relPath: String,
        text: String,
        violations: MutableList<String>,
    ) {
        val tokens = TopLevelKotlinLexer(text).tokenize()
        var idx = 0
        while (idx < tokens.size) {
            if (tokens[idx].text != "internal") {
                idx++
                continue
            }

            // Collect annotations and modifiers preceding `internal`.
            val annotations = LinkedHashSet<String>()
            val modifiers = LinkedHashSet<String>()
            var back = idx - 1
            while (back >= 0) {
                val tok = tokens[back].text
                when {
                    tok.startsWith("@") -> annotations.add(tok)
                    tok in DECLARATION_MODIFIERS -> modifiers.add(tok)
                    else -> break
                }
                back--
            }

            // Walk forward past modifiers/annotations between `internal` and the declaration keyword.
            var fwd = idx + 1
            while (fwd < tokens.size) {
                val tok = tokens[fwd].text
                when {
                    tok.startsWith("@") -> {
                        annotations.add(tok)
                        fwd++
                    }
                    tok in DECLARATION_MODIFIERS -> {
                        modifiers.add(tok)
                        fwd++
                    }
                    else -> break
                }
            }
            if (fwd >= tokens.size) break

            val keyword = tokens[fwd]
            val nextTok = tokens.getOrNull(fwd + 1)?.text
            when (keyword.text) {
                "fun" -> {
                    // `internal fun interface Foo` declares an interface, not a function.
                    if (nextTok != "interface" && !hasFunctionSynthetic(annotations)) {
                        val name = declarationNameAfter(tokens, fwd + 1)
                        violations.add(
                            "[internal-top-level] $relPath:${keyword.line}: top-level internal fun '$name' " +
                                "is missing @JvmSynthetic",
                        )
                    }
                }
                "val" -> {
                    if ("const" !in modifiers && !hasJvmField(annotations)) {
                        val accessors = scanPropertyAccessors(tokens, fwd + 1)
                        if (!hasGetterSynthetic(annotations) && !accessors.getterSynthetic) {
                            val name = declarationNameAfter(tokens, fwd + 1)
                            violations.add(
                                "[internal-top-level] $relPath:${keyword.line}: top-level internal val '$name' " +
                                    "is missing @get:JvmSynthetic",
                            )
                        }
                    }
                }
                "var" -> {
                    if (!hasJvmField(annotations)) {
                        val accessors = scanPropertyAccessors(tokens, fwd + 1)
                        val name = declarationNameAfter(tokens, fwd + 1)
                        if (!hasGetterSynthetic(annotations) && !accessors.getterSynthetic) {
                            violations.add(
                                "[internal-top-level] $relPath:${keyword.line}: top-level internal var '$name' " +
                                    "is missing @get:JvmSynthetic",
                            )
                        }
                        val setterHidden =
                            hasSetterSynthetic(annotations) || accessors.setterPrivate || accessors.setterSynthetic
                        if (!setterHidden) {
                            violations.add(
                                "[internal-top-level] $relPath:${keyword.line}: top-level internal var '$name' " +
                                    "is missing @set:JvmSynthetic",
                            )
                        }
                    }
                }
            }
            idx = fwd + 1
        }
    }

    private fun scanPropertyAccessors(
        tokens: List<Token>,
        startIndex: Int,
    ): PropertyAccessors {
        var getterSynthetic = false
        var setterPrivate = false
        var setterSynthetic = false
        var i = startIndex
        while (i < tokens.size) {
            val tok = tokens[i].text
            if (tok in NEXT_DECLARATION_KEYWORDS) break
            if (tok == "private") {
                val afterPrivate = tokens.getOrNull(i + 1)?.text
                if (afterPrivate == "set") {
                    setterPrivate = true
                    i += 2
                    continue
                }
                break
            }
            if (tok == "get" || tok == "set") {
                val accessorAnnotations = LinkedHashSet<String>()
                var back = i - 1
                while (back >= startIndex) {
                    val prev = tokens[back].text
                    when {
                        prev.startsWith("@") -> accessorAnnotations.add(prev)
                        prev in ACCESSOR_MODIFIERS -> Unit
                        else -> break
                    }
                    back--
                }
                if (hasFunctionSynthetic(accessorAnnotations)) {
                    if (tok == "get") getterSynthetic = true else setterSynthetic = true
                }
            }
            i++
        }
        return PropertyAccessors(
            getterSynthetic = getterSynthetic,
            setterPrivate = setterPrivate,
            setterSynthetic = setterSynthetic,
        )
    }

    private fun declarationNameAfter(
        tokens: List<Token>,
        startIndex: Int,
    ): String {
        var i = startIndex
        if (i < tokens.size && tokens[i].text == "<") {
            var angleDepth = 0
            while (i < tokens.size) {
                when (tokens[i].text) {
                    "<" -> angleDepth++
                    ">" -> {
                        angleDepth--
                        if (angleDepth == 0) {
                            i++
                            break
                        }
                    }
                }
                i++
            }
        }
        val parts = ArrayList<String>()
        while (i < tokens.size) {
            val t = tokens[i].text
            if (t == "." || t.firstOrNull()?.let { it.isLetterOrDigit() || it == '_' || it == '`' } == true) {
                parts.add(t)
                i++
            } else {
                break
            }
        }
        return parts.joinToString("").ifEmpty { "<unnamed>" }
    }

    private fun hasFunctionSynthetic(annotations: Set<String>): Boolean =
        annotations.any { it == "@JvmSynthetic" || it == "@kotlin.jvm.JvmSynthetic" }

    private fun hasGetterSynthetic(annotations: Set<String>): Boolean =
        annotations.any { it == "@get:JvmSynthetic" || it == "@get:kotlin.jvm.JvmSynthetic" }

    private fun hasSetterSynthetic(annotations: Set<String>): Boolean =
        annotations.any { it == "@set:JvmSynthetic" || it == "@set:kotlin.jvm.JvmSynthetic" }

    private fun hasJvmField(annotations: Set<String>): Boolean =
        annotations.any { it == "@JvmField" || it == "@kotlin.jvm.JvmField" }

    private data class PropertyAccessors(
        val getterSynthetic: Boolean,
        val setterPrivate: Boolean,
        val setterSynthetic: Boolean,
    )

    private data class Token(
        val text: String,
        val line: Int,
    )

    /**
     * Minimal Kotlin lexer that strips comments and string/char literals (including nested block
     * comments and `${...}` templates inside strings) and emits only tokens occurring at top level
     * (`braceDepth == 0`, `parenDepth == 0`, `bracketDepth == 0`).
     */
    private class TopLevelKotlinLexer(
        private val src: String,
    ) {
        private var pos = 0
        private var line = 1
        private var braceDepth = 0
        private var parenDepth = 0
        private var bracketDepth = 0
        private val out = ArrayList<Token>()

        fun tokenize(): List<Token> {
            scanUntil(stopAtBraceDepth = -1)
            return out
        }

        private fun isTopLevel(): Boolean = braceDepth == 0 && parenDepth == 0 && bracketDepth == 0

        private fun scanUntil(stopAtBraceDepth: Int) {
            val len = src.length
            while (pos < len) {
                val c = src[pos]
                when {
                    c == '\n' -> {
                        line++
                        pos++
                    }
                    c.isWhitespace() -> pos++
                    c == '/' && pos + 1 < len && src[pos + 1] == '/' -> skipLineComment()
                    c == '/' && pos + 1 < len && src[pos + 1] == '*' -> skipBlockComment()
                    c == '"' && pos + 2 < len && src[pos + 1] == '"' && src[pos + 2] == '"' -> skipTripleQuotedString()
                    c == '"' -> skipQuotedString()
                    c == '\'' -> skipCharLiteral()
                    c == '{' -> {
                        braceDepth++
                        pos++
                    }
                    c == '}' -> {
                        if (braceDepth > 0) braceDepth--
                        pos++
                        if (stopAtBraceDepth >= 0 && braceDepth == stopAtBraceDepth) {
                            return
                        }
                    }
                    c == '(' -> {
                        parenDepth++
                        pos++
                    }
                    c == ')' -> {
                        if (parenDepth > 0) parenDepth--
                        pos++
                    }
                    c == '[' -> {
                        bracketDepth++
                        pos++
                    }
                    c == ']' -> {
                        if (bracketDepth > 0) bracketDepth--
                        pos++
                    }
                    c == '@' -> readAnnotation()
                    c == '`' -> readBacktickIdentifier()
                    c.isLetter() || c == '_' -> readWord()
                    c.isDigit() -> readNumber()
                    else -> {
                        if (isTopLevel()) {
                            out.add(Token(c.toString(), line))
                        }
                        pos++
                    }
                }
            }
        }

        private fun skipLineComment() {
            pos += 2
            while (pos < src.length && src[pos] != '\n') {
                pos++
            }
        }

        private fun skipBlockComment() {
            pos += 2
            var depth = 1
            while (pos < src.length && depth > 0) {
                when {
                    src[pos] == '\n' -> {
                        line++
                        pos++
                    }
                    src[pos] == '/' && pos + 1 < src.length && src[pos + 1] == '*' -> {
                        depth++
                        pos += 2
                    }
                    src[pos] == '*' && pos + 1 < src.length && src[pos + 1] == '/' -> {
                        depth--
                        pos += 2
                    }
                    else -> pos++
                }
            }
        }

        private fun skipQuotedString() {
            pos++ // opening "
            while (pos < src.length) {
                val c = src[pos]
                when {
                    c == '\\' -> pos = (pos + 2).coerceAtMost(src.length)
                    c == '$' && pos + 1 < src.length && src[pos + 1] == '{' -> {
                        pos += 2
                        val savedBrace = braceDepth
                        braceDepth++
                        scanUntil(stopAtBraceDepth = savedBrace)
                        braceDepth = savedBrace
                    }
                    c == '"' -> {
                        pos++
                        return
                    }
                    c == '\n' -> {
                        line++
                        pos++
                    }
                    else -> pos++
                }
            }
        }

        private fun skipTripleQuotedString() {
            pos += 3
            while (pos < src.length) {
                val c = src[pos]
                when {
                    c == '\n' -> {
                        line++
                        pos++
                    }
                    c == '$' && pos + 1 < src.length && src[pos + 1] == '{' -> {
                        pos += 2
                        val savedBrace = braceDepth
                        braceDepth++
                        scanUntil(stopAtBraceDepth = savedBrace)
                        braceDepth = savedBrace
                    }
                    c == '"' && pos + 2 < src.length && src[pos + 1] == '"' && src[pos + 2] == '"' -> {
                        while (pos + 3 < src.length && src[pos + 3] == '"') {
                            pos++
                        }
                        pos += 3
                        return
                    }
                    else -> pos++
                }
            }
        }

        private fun skipCharLiteral() {
            pos++ // opening '
            while (pos < src.length) {
                val c = src[pos]
                when {
                    c == '\\' -> pos = (pos + 2).coerceAtMost(src.length)
                    c == '\'' -> {
                        pos++
                        return
                    }
                    c == '\n' -> {
                        line++
                        pos++
                    }
                    else -> pos++
                }
            }
        }

        private fun readAnnotation() {
            val startLine = line
            pos++ // skip '@'
            val first = readQualifiedIdent()
            if (first.isEmpty()) return
            if (pos < src.length && src[pos] == ':') {
                pos++ // skip ':'
                skipInlineWhitespace()
                if (pos < src.length && src[pos] == '[') {
                    readBracketedAnnotations(first, startLine)
                    return
                }
                val target = readQualifiedIdent()
                if (isTopLevel() && target.isNotEmpty()) {
                    out.add(Token("@$first:$target", startLine))
                }
            } else if (isTopLevel()) {
                out.add(Token("@$first", startLine))
            }
        }

        private fun readBracketedAnnotations(
            useSite: String,
            startLine: Int,
        ) {
            pos++ // skip '['
            var nestedParens = 0
            while (pos < src.length) {
                val c = src[pos]
                when {
                    c == '\n' -> {
                        line++
                        pos++
                    }
                    c.isWhitespace() -> pos++
                    c == '(' -> {
                        nestedParens++
                        pos++
                    }
                    c == ')' -> {
                        if (nestedParens > 0) nestedParens--
                        pos++
                    }
                    c == ']' && nestedParens == 0 -> {
                        pos++
                        return
                    }
                    nestedParens == 0 && (c.isLetter() || c == '_') -> {
                        val name = readQualifiedIdent()
                        if (isTopLevel() && name.isNotEmpty()) {
                            out.add(Token("@$useSite:$name", startLine))
                        }
                    }
                    else -> pos++
                }
            }
        }

        private fun skipInlineWhitespace() {
            while (pos < src.length && (src[pos] == ' ' || src[pos] == '\t')) {
                pos++
            }
        }

        private fun readQualifiedIdent(): String {
            val start = pos
            while (pos < src.length) {
                val c = src[pos]
                if (c.isLetterOrDigit() || c == '_' || c == '.') {
                    pos++
                } else {
                    break
                }
            }
            return src.substring(start, pos).trimEnd('.')
        }

        private fun readBacktickIdentifier() {
            val startLine = line
            val start = pos
            pos++ // opening `
            while (pos < src.length && src[pos] != '`' && src[pos] != '\n') {
                pos++
            }
            if (pos < src.length && src[pos] == '`') pos++
            if (isTopLevel()) {
                out.add(Token(src.substring(start, pos), startLine))
            }
        }

        private fun readWord() {
            val startLine = line
            val start = pos
            while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) {
                pos++
            }
            if (isTopLevel()) {
                out.add(Token(src.substring(start, pos), startLine))
            }
        }

        private fun readNumber() {
            val startLine = line
            val start = pos
            while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) {
                pos++
            }
            if (isTopLevel()) {
                out.add(Token(src.substring(start, pos), startLine))
            }
        }
    }

    private companion object {
        private const val FORBIDDEN_METHOD_REF: String = "::addSuppressed"
        private const val INTERNAL_MANGLE_MARKER: String = "\$org_dexpace_"
        private val DECLARATION_MODIFIERS: Set<String> =
            setOf(
                "actual",
                "const",
                "expect",
                "external",
                "infix",
                "inline",
                "lateinit",
                "operator",
                "suspend",
                "tailrec",
            )
        private val ACCESSOR_MODIFIERS: Set<String> = setOf("inline", "external")
        private val NEXT_DECLARATION_KEYWORDS: Set<String> =
            setOf(
                "annotation",
                "class",
                "enum",
                "fun",
                "interface",
                "internal",
                "object",
                "protected",
                "public",
                "typealias",
                "val",
                "var",
            )
    }
}
