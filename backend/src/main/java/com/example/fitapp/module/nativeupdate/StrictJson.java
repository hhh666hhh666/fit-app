package com.example.fitapp.module.nativeupdate;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** 信封、载荷和受控状态均禁止隐式类型转换，不能按字符集猜测或重组签名输入。 */
final class StrictJson {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static JsonNode object(byte[] bytes) throws IOException {
        var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
        var node = JSON.readTree(text.toString());
        require(node.isObject());
        return node;
    }

    static String text(JsonNode node, String key) {
        var value = node.required(key);
        require(value.isTextual());
        return value.textValue();
    }

    static String sha256(JsonNode node, String key) {
        String value = text(node, key);
        require(value.matches("[0-9a-f]{64}"));
        return value;
    }

    static long positive(JsonNode node, String key) {
        var value = node.required(key);
        require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0);
        return value.longValue();
    }

    static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    private StrictJson() {}
}
