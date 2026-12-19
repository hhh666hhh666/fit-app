package com.example.fitapp.module.nutrition.storage;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 列表标记仅作提示。按需读 JPEG 的 APP1 和视频起点，历史原件无需回填。 */
final class MotionPhoto {
    private static final int HEADER_LIMIT = 256 * 1024;
    private static final Pattern LENGTH = Pattern.compile(":Length\\s*=\\s*['\"](\\d{1,9})['\"]");
    private static final Pattern ITEM = Pattern.compile("<[\\w.-]+:Item\\b[^>]*>");

    private MotionPhoto() {}

    static boolean detect(Path path) {
        if (path == null) return false;
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            if (file.readUnsignedShort() != 0xffd8) return false;
            while (file.getFilePointer() < HEADER_LIMIT && file.read() == 0xff) {
                // 与前端一致，跳过标记前的 FF 填充以及无长度字段的 TEM、RST0–7。
                int remaining = HEADER_LIMIT - (int) file.getFilePointer();
                int marker;
                do {
                    if (remaining-- <= 0) return false;
                    marker = file.readUnsignedByte();
                } while (marker == 0xff);
                if (marker == 0xda || marker == 0xd9) break;
                if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
                if (marker == 0 || remaining < 2) return false;
                int n = file.readUnsignedShort() - 2;
                if (n < 0 || n > remaining - 2) break;
                if (marker != 0xe1 || n < 30) {
                    file.seek(file.getFilePointer() + n);
                    continue;
                }
                byte[] data = new byte[n];
                file.readFully(data);
                String xml = new String(data, StandardCharsets.ISO_8859_1);
                if (!xml.startsWith("http://ns.adobe.com/xap/1.0/\0") || !xml.contains("MotionPhotoVersion")) continue;
                Matcher items = ITEM.matcher(xml);
                while (items.find()) {
                    String item = items.group();
                    Matcher length = LENGTH.matcher(item);
                    if (!item.contains("MotionPhoto") || !item.contains("video/mp4") || !length.find()) continue;
                    long start = file.length() - Long.parseLong(length.group(1));
                    if (start < file.getFilePointer() + 2 || start > file.length() - 24) return false;
                    file.seek(start - 2);
                    if (file.readUnsignedShort() != 0xffd9) return false;
                    file.seek(start + 4);
                    return file.readInt() == 0x66747970; // ftyp
                }
            }
        } catch (IOException ignored) {
            // 缺图或损坏不影响列表的其他记录。
        }
        return false;
    }
}
