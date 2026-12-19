package com.example.fitapp.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockPart;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class PhotoUploadInfoReaderTest {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private final PhotoUploadInfoReader reader = new PhotoUploadInfoReader(new ObjectMapper(), FACTORY.getValidator());

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    private PhotoUploadInfo parse(String json) {
        return reader.read(new MockPart("info", json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void missingMalformedAndOutOfRangePartsAreIgnored() {
        assertNull(reader.read(null));
        assertNull(parse(""));
        assertNull(parse("null"));
        assertNull(parse("{"));
        assertNull(parse("""
                {"quality":"high","action":"jpeg","originalBytes":10,"jpegQuality":101}
                """));
        assertNull(parse("""
                {"quality":"high","action":"lossless","originalBytes":-1}
                """));
        assertNull(parse("""
                {"quality":"high","action":"small","thresholdMb":2,"originalBytes":8}
                """.repeat(2)));
        assertNull(reader.read(new MockPart("info", new byte[32 * 1024])));
    }

    @Test
    void directUploadAtThresholdIsValidButMismatchedSizesAreDropped() {
        PhotoUploadInfo info = parse("""
                {"quality":"low","action":"small","thresholdMb":2,"originalBytes":2097152,"fileName":"餐照.jpg"}
                """);
        assertNotNull(info);
        assertEquals("餐照.jpg", info.fileName());
        assertSame(info, info.forFile(2097152, "image/jpeg"));
        assertNull(info.forFile(2097151, "image/jpeg"));
        PhotoUploadInfo above = parse("""
                {"quality":"low","action":"small","thresholdMb":2,"originalBytes":2097153}
                """);
        assertNull(above.forFile(2097153, "image/png"));
    }

    @Test
    void motionFallbackRequiresAnUnchangedFileAndNoJpegQuality() {
        PhotoUploadInfo info = parse("""
                {"quality":"low","action":"motionFallback","originalBytes":900}
                """);
        assertNotNull(info);
        assertSame(info, info.forFile(900, "image/jpeg"));
        assertNull(info.forFile(899, "image/jpeg"));
        PhotoUploadInfo reencoded = parse("""
                {"quality":"low","action":"motionFallback","originalBytes":900,"jpegQuality":70}
                """);
        assertNotNull(reencoded);
        assertNull(reencoded.forFile(900, "image/jpeg"));
    }

    @Test
    void jpegRequiresQualityDimensionsAndMatchingMime() {
        PhotoUploadInfo info = parse("""
                {"quality":"high","action":"jpeg","originalBytes":900,"jpegQuality":90,
                 "originalWidth":640,"originalHeight":480}
                """);
        assertSame(info, info.forFile(400, "image/jpeg"));
        assertNull(info.forFile(400, "image/png"));
        PhotoUploadInfo incomplete = parse("""
                {"quality":"high","action":"jpeg","originalBytes":900,"jpegQuality":90}
                """);
        assertNull(incomplete.forFile(400, "image/jpeg"));
    }
}
