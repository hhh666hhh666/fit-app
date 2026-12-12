package com.example.fitapp.common;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExifOrientationTest {

    @Test
    void 读EXIF方向_大端与小端() {
        assertEquals(6, ExifOrientation.parseApp1(app1(false, 6)));
        assertEquals(8, ExifOrientation.parseApp1(app1(true, 8)));
        assertEquals(0, ExifOrientation.parseApp1("http://ns.adobe.com/xap/1.0/\0".getBytes()));
    }

    @Test
    void 不是JPEG按不旋转() {
        assertEquals(1, ExifOrientation.read(new ByteArrayInputStream(new byte[]{(byte) 0x89, 'P', 'N', 'G'})));
    }

    /** 拼一个只有方向标记的 APP1 段。 */
    private static byte[] app1(boolean le, int orientation) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        b.writeBytes(le ? new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0} : new byte[]{'M', 'M', 0, 42, 0, 0, 0, 8});
        b.writeBytes(le ? new byte[]{1, 0} : new byte[]{0, 1});
        byte[] entry = le
                ? new byte[]{0x12, 0x01, 3, 0, 1, 0, 0, 0, (byte) orientation, 0, 0, 0}
                : new byte[]{0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0};
        b.writeBytes(entry);
        b.writeBytes(new byte[]{0, 0, 0, 0});
        return b.toByteArray();
    }
}
