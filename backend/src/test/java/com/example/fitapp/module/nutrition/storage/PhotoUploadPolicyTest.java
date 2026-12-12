package com.example.fitapp.module.nutrition.storage;

import com.example.fitapp.common.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhotoUploadPolicyTest {

    private static byte[] jpeg(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", bos);
        return bos.toByteArray();
    }

    @Test
    void 超过上限给出带数字的提示() {
        PhotoUploadPolicy p = new PhotoUploadPolicy(1);
        MockMultipartFile big = new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[1024 * 1024 + 1]);
        BusinessException e = assertThrows(BusinessException.class, () -> p.validate(big));
        assertEquals("照片超过 1MB", e.getMessage());
    }

    @Test
    void 上限之内放行并返回类型() {
        PhotoUploadPolicy p = new PhotoUploadPolicy(1);
        MockMultipartFile ok = new MockMultipartFile("file", "a.png", "image/png", new byte[1024 * 1024]);
        assertEquals("image/png", p.validate(ok));
    }

    @Test
    void 只认三种图片类型() {
        PhotoUploadPolicy p = new PhotoUploadPolicy(50);
        MockMultipartFile gif = new MockMultipartFile("file", "a.gif", "image/gif", new byte[]{1});
        assertThrows(BusinessException.class, () -> p.validate(gif));
    }

    /** 大图降采样解码后缩到长边 320，比例不变（ADR 0051）。 */
    @Test
    void 大图生成长边320的缩略图() throws Exception {
        byte[] thumb = PhotoUploadPolicy.makeThumb(jpeg(4000, 3000));
        assertNotNull(thumb);
        BufferedImage t = ImageIO.read(new ByteArrayInputStream(thumb));
        assertEquals(320, t.getWidth());
        assertEquals(240, t.getHeight());
    }

    /** 横向存储的 JPEG，左半红、右半蓝，旋转方向错了会把上下颠倒。 */
    private static byte[] orientedJpeg(int orientation) throws Exception {
        BufferedImage img = new BufferedImage(1600, 800, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 800, 800);
        g.setColor(Color.BLUE);
        g.fillRect(800, 0, 800, 800);
        g.dispose();
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", raw);
        byte[] jpeg = raw.toByteArray();
        // 在 SOI 后插入 EXIF APP1 段，IFD0 只含 Orientation。
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.writeBytes(new byte[]{
                (byte) 0xff, (byte) 0xe1, 0, 34, 'E', 'x', 'i', 'f', 0, 0,
                'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
                1, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, 0, 0, 0, 0});
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    @ParameterizedTest
    @ValueSource(ints = {6, 8})
    void 竖拍原件的缩略图按方向摆正且原件不变(int orientation) throws Exception {
        byte[] original = orientedJpeg(orientation);
        assertTrue(original.length < 2 * 1024 * 1024);
        MockMultipartFile file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", original.clone());
        byte[] thumb = PhotoUploadPolicy.makeThumb(file);
        assertNotNull(thumb);
        BufferedImage t = ImageIO.read(new ByteArrayInputStream(thumb));
        assertEquals(160, t.getWidth());
        assertEquals(320, t.getHeight());
        Color top = new Color(t.getRGB(80, 40));
        Color bottom = new Color(t.getRGB(80, 280));
        assertEquals(orientation == 6, top.getRed() > top.getBlue());
        assertEquals(orientation == 8, bottom.getRed() > bottom.getBlue());
        assertArrayEquals(original, file.getBytes());
    }

    @Test
    void 小图不放大() throws Exception {
        BufferedImage t = ImageIO.read(new ByteArrayInputStream(PhotoUploadPolicy.makeThumb(jpeg(100, 50))));
        assertEquals(100, t.getWidth());
        assertEquals(50, t.getHeight());
    }

    @Test
    void 解不出来的内容返回空_不抛错() {
        assertNull(PhotoUploadPolicy.makeThumb(new byte[]{1, 2, 3}));
    }

    @Test
    void 降采样读出的图不比目标的两倍大太多() throws Exception {
        BufferedImage img = PhotoUploadPolicy.readScaled(
                new org.springframework.core.io.ByteArrayResource(jpeg(6000, 4000)), 320);
        assertNotNull(img);
        assertTrue(img.getWidth() <= 320 * 4, "宽 " + img.getWidth());
    }
}
