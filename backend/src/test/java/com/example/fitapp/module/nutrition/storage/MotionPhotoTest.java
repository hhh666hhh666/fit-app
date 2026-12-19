package com.example.fitapp.module.nutrition.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class MotionPhotoTest {
    @Test
    void listChecksTheVideoBoundaryInsteadOfTrustingMetadata(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("test.jpg");
        assertFalse(MotionPhoto.detect(path));
        var bytes = new ByteArrayOutputStream();
        var stream = new DataOutputStream(bytes);
        stream.writeShort(0xffd8);
        stream.writeShort(0xffe1);
        byte[] xml = ("http://ns.adobe.com/xap/1.0/\0<GCamera:MotionPhotoVersion>"
                + "<Container:Item Item:Semantic=\"MotionPhoto\" Item:Mime=\"video/mp4\" Item:Length=\"24\"/>")
                .getBytes(StandardCharsets.US_ASCII);
        stream.writeShort(xml.length + 2);
        stream.write(xml);
        stream.writeShort(0xffd9);
        Files.write(path, bytes.toByteArray());
        assertFalse(MotionPhoto.detect(path));
        stream.writeInt(24);
        stream.writeBytes("ftyp");
        stream.write(new byte[16]);
        Files.write(path, bytes.toByteArray());
        assertTrue(MotionPhoto.detect(path));
        byte[] live = bytes.toByteArray();
        var padded = new ByteArrayOutputStream();
        padded.write(HexFormat.of().parseHex("ffd8ffffe000040000ff01ffffd0ffd7ffff"));
        Files.write(path, padded.toByteArray());
        assertFalse(MotionPhoto.detect(path));
        padded.write(live, 2, live.length - 2);
        Files.write(path, padded.toByteArray());
        assertTrue(MotionPhoto.detect(path));
        Files.write(path, HexFormat.of().parseHex("ffd8ffffe000040000ff01ffffd0ffd7ffffda0002ffd9"));
        assertFalse(MotionPhoto.detect(path));
        stream.writeByte(1);
        Files.write(path, bytes.toByteArray());
        assertFalse(MotionPhoto.detect(path));
    }
}
