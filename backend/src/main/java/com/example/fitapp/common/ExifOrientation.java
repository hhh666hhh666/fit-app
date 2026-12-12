package com.example.fitapp.common;

import org.springframework.core.io.InputStreamSource;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 从 JPEG 里读出 EXIF 方向（1～8，读不到就是 1）。手机拍的照片常常是「像素横着存、靠这个标记竖过来」，
 * 浏览器显示时会按它摆正，ImageIO 却不管——不读它，裁剪框框的位置和服务端裁出来的就对不上（ADR 0051）。
 *
 * <p>只看文件开头的 APP1 段，不引第三方库。PNG、WebP 以及任何读不懂的情况都按 1（不旋转）处理。
 */
public final class ExifOrientation {

    private ExifOrientation() {
    }

    public static int read(InputStreamSource src) {
        try (InputStream in = src.getInputStream()) {
            return read(in);
        } catch (IOException e) {
            return 1;
        }
    }

    /** 按 EXIF 方向把解出来的像素摆正。 */
    public static BufferedImage orient(BufferedImage img, int o) {
        if (o <= 1 || o > 8) {
            return img;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        boolean swap = o >= 5;
        // 原始 (x, y) → 摆正后 (x', y')；构造参数顺序是 (m00, m10, m01, m11, m02, m12)
        AffineTransform t = switch (o) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            default -> new AffineTransform(0, -1, 1, 0, 0, w);
        };
        BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.drawImage(img, t, null);
        g.dispose();
        return out;
    }

    public static int read(InputStream raw) {
        try {
            DataInputStream in = new DataInputStream(raw);
            if (in.readUnsignedShort() != 0xFFD8) {
                return 1;
            }
            while (true) {
                int marker = in.readUnsignedShort();
                if ((marker & 0xFF00) != 0xFF00 || marker == 0xFFDA || marker == 0xFFD9) {
                    return 1;
                }
                int len = in.readUnsignedShort() - 2;
                if (len < 0) {
                    return 1;
                }
                if (marker != 0xFFE1) {
                    in.skipNBytes(len);
                    continue;
                }
                byte[] seg = new byte[len];
                in.readFully(seg);
                int o = parseApp1(seg);
                if (o > 0) {
                    return o;
                }
            }
        } catch (IOException | RuntimeException e) {
            return 1;
        }
    }

    /** APP1 段：「Exif\0\0」＋ TIFF 头 ＋ IFD0；在 IFD0 里找 0x0112。不是 EXIF 的 APP1（如 XMP）返回 0。 */
    static int parseApp1(byte[] s) {
        if (s.length < 14 || s[0] != 'E' || s[1] != 'x' || s[2] != 'i' || s[3] != 'f' || s[4] != 0 || s[5] != 0) {
            return 0;
        }
        int t = 6;
        boolean le;
        if (s[t] == 'I' && s[t + 1] == 'I') {
            le = true;
        } else if (s[t] == 'M' && s[t + 1] == 'M') {
            le = false;
        } else {
            return 1;
        }
        int ifd = t + (int) u32(s, t + 4, le);
        int n = u16(s, ifd, le);
        for (int i = 0; i < n; i++) {
            int e = ifd + 2 + i * 12;
            if (e + 12 > s.length) {
                break;
            }
            if (u16(s, e, le) == 0x0112) {
                int v = u16(s, e + 8, le);
                return v >= 1 && v <= 8 ? v : 1;
            }
        }
        return 1;
    }

    private static int u16(byte[] b, int i, boolean le) {
        int a = b[i] & 0xFF;
        int c = b[i + 1] & 0xFF;
        return le ? (c << 8) | a : (a << 8) | c;
    }

    private static long u32(byte[] b, int i, boolean le) {
        long hi = u16(b, le ? i + 2 : i, le);
        long lo = u16(b, le ? i : i + 2, le);
        return (hi << 16) | lo;
    }
}
