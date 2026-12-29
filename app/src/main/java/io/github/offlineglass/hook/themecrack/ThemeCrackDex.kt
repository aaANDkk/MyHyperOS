package io.github.offlineglass.hook.themecrack

import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Small, read-only DEX string/instruction index used to find the two method
 * names that ThemeManager obfuscates in each release. The original module used
 * DexKit's default SIMILAR_REGEX matching (a plain substring match when the
 * pattern has no ^/$ anchors), so the local search uses substring matching too.
 */
internal object ThemeCrackDex {
    private val DEX_ENTRY = Regex("classes[0-9]*\\.dex")
    private const val MAX_DEX_BYTES = 64L * 1024L * 1024L

    class Query(
        val required: Set<String>,
        val accept: (Method) -> Boolean = { true },
    )

    fun find(
        apkPath: String,
        queries: Map<String, Query>,
        loader: ClassLoader,
    ): Map<String, Method> {
        if (queries.isEmpty()) return emptyMap()
        val pending = LinkedHashMap(queries)
        val found = LinkedHashMap<String, Method>()
        runCatching {
            ZipFile(apkPath).use { apk ->
                val entries = apk.entries()
                while (entries.hasMoreElements() && pending.isNotEmpty()) {
                    val entry = entries.nextElement()
                    if (!DEX_ENTRY.matches(entry.name) || entry.size > MAX_DEX_BYTES) continue
                    val bytes = apk.getInputStream(entry).use { it.readBytes() }
                    if (bytes.size <= 112) continue
                    val probe = String(bytes, Charsets.ISO_8859_1)
                    val candidates = LinkedHashMap<String, Query>()
                    pending.forEach { (key, query) ->
                        if (query.required.all { probe.contains(it) }) candidates[key] = query
                    }
                    if (candidates.isEmpty()) continue
                    val dex = Dex(bytes)
                    val matches = runCatching { dex.find(candidates, loader) }.getOrDefault(emptyMap())
                    if (matches.isNotEmpty()) {
                        found.putAll(matches)
                        matches.keys.forEach { key -> pending.remove(key) }
                    }
                }
            }
        }
        return found
    }

    private class Dex(private val bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        private fun u16(p: Int) = b.getShort(p).toInt() and 0xffff
        private fun u32(p: Int) = b.getInt(p)

        private val stringIds = u32(60)
        private val typeIds = u32(68)
        private val protoIds = u32(76)
        private val methodIds = u32(92)

        private fun string(index: Int): String {
            var p = u32(stringIds + index * 4)
            while ((bytes[p++].toInt() and 0x80) != 0) {
            }
            val start = p
            while (bytes[p] != 0.toByte()) p++
            return String(bytes, start, p - start, Charsets.UTF_8)
        }

        private fun type(index: Int) = string(u32(typeIds + index * 4))
        private fun methodOwner(index: Int) = type(u16(methodIds + index * 8))
        private fun methodName(index: Int) = string(u32(methodIds + index * 8 + 4))

        private fun methodDescriptor(index: Int): String {
            val proto = protoIds + u16(methodIds + index * 8 + 2) * 12
            val returnType = type(u32(proto + 4))
            val paramsOff = u32(proto + 8)
            val descriptor = StringBuilder("(")
            if (paramsOff != 0) {
                val count = u32(paramsOff)
                for (i in 0 until count) {
                    descriptor.append(type(u16(paramsOff + 4 + i * 2)))
                }
            }
            return descriptor.append(')').append(returnType).toString()
        }

        fun find(
            candidates: Map<String, Query>,
            loader: ClassLoader,
        ): Map<String, Method> {
            val result = LinkedHashMap<String, Method>()
            val pending = LinkedHashMap(candidates)
            if (pending.isEmpty()) return result
            val classDefs = u32(100)
            val classCount = u32(96)
            for (classIndex in 0 until classCount) {
                if (pending.isEmpty()) break
                var cursor = u32(classDefs + classIndex * 32 + 24)
                if (cursor == 0) continue

                fun leb(): Int {
                    var value = 0
                    var shift = 0
                    do {
                        val byte = bytes[cursor++].toInt() and 255
                        value = value or ((byte and 127) shl shift)
                        shift += 7
                        if (shift > 35) return value
                    } while (byte and 128 != 0)
                    return value
                }

                val staticFields = leb()
                val instanceFields = leb()
                val directMethods = leb()
                val virtualMethods = leb()
                repeat(staticFields + instanceFields) {
                    leb()
                    leb()
                }
                for (group in 0 until 2) {
                    var methodIndex = 0
                    repeat(if (group == 0) directMethods else virtualMethods) {
                        methodIndex += leb()
                        leb() // access flags
                        val codeOff = leb()
                        if (codeOff != 0 && pending.isNotEmpty()) {
                            consider(methodIndex, codeOff, pending, loader, result)
                        }
                    }
                }
            }
            return result
        }

        private fun consider(
            methodIndex: Int,
            codeOff: Int,
            pending: MutableMap<String, Query>,
            loader: ClassLoader,
            result: MutableMap<String, Method>,
        ) {
            val strings = collectStrings(codeOff) ?: return
            if (pending.values.none { matches(strings, it.required) }) return
            val method = resolveMethod(methodIndex, loader) ?: return
            val iterator = pending.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (matches(strings, entry.value.required) && entry.value.accept(method)) {
                    result[entry.key] = method
                    iterator.remove()
                }
            }
        }

        private fun matches(found: Set<String>, required: Set<String>): Boolean =
            required.all { needle -> found.any { value -> value.contains(needle) } }

        private fun collectStrings(codeOff: Int): Set<String>? = runCatching {
            val insnsSize = u32(codeOff + 12)
            if (insnsSize <= 0) return@runCatching null
            val strings = HashSet<String>()
            var unit = 0
            while (unit < insnsSize) {
                val at = codeOff + 16 + unit * 2
                val word = u16(at)
                val op = word and 255
                when (op) {
                    0x1a -> strings.add(string(u16(at + 2)))
                    0x1b -> strings.add(string(u32(at + 2)))
                }
                val width = width(op, word, at)
                if (width <= 0) return@runCatching null
                unit += width
            }
            strings
        }.getOrNull()

        private fun resolveMethod(methodIndex: Int, loader: ClassLoader): Method? = runCatching {
            val owner = methodOwner(methodIndex)
            val className = owner.substring(1, owner.length - 1).replace('/', '.')
            val name = methodName(methodIndex)
            val descriptor = methodDescriptor(methodIndex)
            val type = Class.forName(className, false, loader)
            type.declaredMethods.firstOrNull { it.name == name && descriptorOf(it) == descriptor }
                ?.also { it.isAccessible = true }
        }.getOrNull()

        private fun typeDescriptor(type: Class<*>): String = when {
            type.isArray -> "[" + typeDescriptor(type.componentType)
            type.isPrimitive -> when (type.name) {
                "boolean" -> "Z"
                "byte" -> "B"
                "char" -> "C"
                "short" -> "S"
                "int" -> "I"
                "long" -> "J"
                "float" -> "F"
                "double" -> "D"
                "void" -> "V"
                else -> "V"
            }
            else -> "L" + type.name.replace('.', '/') + ";"
        }

        private fun descriptorOf(method: Method): String = buildString {
            append('(')
            method.parameterTypes.forEach { append(typeDescriptor(it)) }
            append(')')
            append(typeDescriptor(method.returnType))
        }

        private fun width(op: Int, word: Int, at: Int): Int = when {
            op == 0 && word ushr 8 == 1 -> 4 + 2 * u16(at + 2)
            op == 0 && word ushr 8 == 2 -> 2 + 4 * u16(at + 2)
            op == 0 && word ushr 8 == 3 -> 4 + (u16(at + 2) * u32(at + 4) + 1) / 2
            op == 0x18 -> 5
            op == 0xfa || op == 0xfb -> 4
            op in listOf(3, 6, 9, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c, 0xfc, 0xfd) ||
                op in 0x6e..0x72 || op in 0x74..0x78 -> 3
            op in listOf(2, 5, 8, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29, 0xfe, 0xff) ||
                op in 0x2d..0x3d || op in 0x44..0x6d || op in 0x90..0xaf || op in 0xd0..0xe2 -> 2
            else -> 1
        }
    }
}
