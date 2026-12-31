package com.fitapp.nativeapp.update

import java.io.IOException

internal class UpdateException(override val message: String) : IOException(message)

internal fun invalidUpdate(): Nothing = throw UpdateException("更新信息校验失败，请稍后重试")

internal fun updateFailure(status: Int): Nothing = throw UpdateException(when (status) {
    401 -> "检查更新需要重新登录"
    403 -> "当前账号没有获取更新的资格"
    404 -> "更新暂不可用，请重新检查"
    429 -> "请求过于频繁，请稍后重试"
    else -> "更新服务暂不可用，请稍后重试"
})

/**
 * v1 的 Result 只允许一层 data 对象。保留对象原文字节以限长和比对，
 * 在构造 Map 之前识别重复键，数字全程不经过浮点类型。
 */
internal class WireObject private constructor(
    private val fields: Map<String, Any?>,
    val raw: ByteArray
) {
    fun exact(vararg names: String) {
        if (fields.keys != names.toSet()) invalidUpdate()
    }

    fun string(key: String) = fields[key] as? String ?: invalidUpdate()
    fun number(key: String) = fields[key] as? Long ?: invalidUpdate()

    fun result(): WireObject? {
        if (fields.keys.any { it !in resultFields }) invalidUpdate()
        if ("message" in fields) string("message")
        if ("timestamp" in fields) number("timestamp")
        val code = number("code")
        if (code !in 0..Int.MAX_VALUE.toLong()) invalidUpdate()
        if (code != 0L) updateFailure(code.toInt())
        val data = fields["data"] ?: return null
        return data as? WireObject ?: invalidUpdate()
    }

    companion object {
        private val resultFields = setOf("code", "message", "timestamp", "data")

        fun parse(bytes: ByteArray): WireObject {
            val text = try {
                bytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: java.nio.charset.CharacterCodingException) {
                invalidUpdate()
            }
            return Reader(text).read()
        }
    }

    private class Reader(private val text: String) {
        private var index = 0

        fun read(): WireObject {
            val result = obj(nested = false)
            whitespace()
            if (index != text.length) invalidUpdate()
            return result
        }

        private fun whitespace() {
            while (index < text.length && text[index] in " \n\r\t") index++
        }

        private fun take(char: Char): Boolean {
            whitespace()
            if (text.getOrNull(index) != char) return false
            index++
            return true
        }

        private fun obj(nested: Boolean): WireObject {
            whitespace()
            val start = index
            if (!take('{')) invalidUpdate()
            val fields = mutableMapOf<String, Any?>()
            if (!take('}')) {
                do {
                    val key = quoted()
                    if (key in fields || fields.size >= 20 || !take(':')) invalidUpdate()
                    whitespace()
                    fields[key] = when (text.getOrNull(index)) {
                        '"' -> quoted()
                        '{' -> if (!nested && key == "data") obj(nested = true) else invalidUpdate()
                        'n' -> {
                            if (!text.startsWith("null", index)) invalidUpdate()
                            index += 4
                            null
                        }
                        else -> number()
                    }
                } while (take(','))
                if (!take('}')) invalidUpdate()
            }
            return WireObject(fields, text.substring(start, index).toByteArray())
        }

        private fun number(): Long {
            val start = index
            while (index < text.length && text[index] in '0'..'9') index++
            if (index == start || index - start > 1 && text[start] == '0') invalidUpdate()
            return text.substring(start, index).toLongOrNull() ?: invalidUpdate()
        }

        private fun quoted(): String {
            if (!take('"')) invalidUpdate()
            val value = StringBuilder()
            while (index < text.length) {
                when (val c = text[index++]) {
                    '"' -> {
                        // Reject unpaired surrogate escapes before converting back to UTF-8.
                        val string = value.toString()
                        var i = 0
                        while (i < string.length) {
                            val code = string.codePointAt(i)
                            if (code in 0xd800..0xdfff) invalidUpdate()
                            i += Character.charCount(code)
                        }
                        return string
                    }
                    '\\' -> value.append(escape())
                    in '\u0000'..'\u001f' -> invalidUpdate()
                    else -> value.append(c)
                }
            }
            invalidUpdate()
        }

        private fun escape(): Char = when (val c = text.getOrNull(index++)) {
            '"', '\\', '/' -> c
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (index + 4 > text.length) invalidUpdate()
                val hex = text.substring(index, index + 4)
                if (hex.any { it !in "0123456789abcdefABCDEF" }) invalidUpdate()
                index += 4
                hex.toInt(16).toChar()
            }
            else -> invalidUpdate()
        }
    }
}
