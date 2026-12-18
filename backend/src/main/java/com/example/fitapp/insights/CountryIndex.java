package com.example.fitapp.insights;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** IPtoASN 离线范围表。每行是大端起止地址和两位地区代码，不把访客地址发往第三方。 */
@Component
class CountryIndex {
    private final byte[] v4 = load("ipv4", 10);
    private final byte[] v6 = load("ipv6", 34);

    CountryIndex() throws IOException {}

    private static byte[] load(String name, int width) throws IOException {
        try (var stream = CountryIndex.class.getResourceAsStream("/geo/" + name + ".gz");
             var gzip = new GZIPInputStream(stream)) {
            byte[] bytes = gzip.readAllBytes();
            if (bytes.length == 0 || bytes.length % width != 0) throw new IOException("Invalid IP index");
            return bytes;
        }
    }

    String region(String value) {
        String normalized = ClientAddress.normalize(value);
        if (normalized.isEmpty()) return "未知";
        try {
            InetAddress ip = InetAddress.getByName(normalized);
            if (ip.isSiteLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()) return "本地网络";
            byte[] key = ip.getAddress();
            int size = key.length;
            byte[] table = size == 4 ? v4 : v6;
            int width = size * 2 + 2;
            int lo = 0, hi = table.length / width - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int pos = mid * width;
                if (Arrays.compareUnsigned(key, 0, size, table, pos, pos + size) < 0) hi = mid - 1;
                else if (Arrays.compareUnsigned(key, 0, size, table, pos + size, pos + size * 2) > 0) lo = mid + 1;
                else {
                    String code = new String(table, pos + size * 2, 2, StandardCharsets.US_ASCII);
                    return Locale.of("", code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE);
                }
            }
        } catch (UnknownHostException ignored) {
            return "未知";
        }
        return "未匹配";
    }
}
