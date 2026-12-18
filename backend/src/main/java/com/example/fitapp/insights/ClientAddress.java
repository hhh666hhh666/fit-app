package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/** remoteAddr 可能已经被转发头重写。只采信已配置直连对端转发的单值。 */
@Component
class ClientAddress implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private static final String KEY = ClientAddress.class.getName();
    private static final Pattern IPV4 = Pattern.compile("(?:0|[1-9][0-9]{0,2})(?:[.](?:0|[1-9][0-9]{0,2})){3}");
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9A-Fa-f:.]+");
    private final String peer;

    ClientAddress(@Value("${fitapp.diagnostics.peer:}") String peer) {
        this.peer = normalize(peer.strip());
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addContextValves(new ValveBase(true) {
            @Override
            public void invoke(Request req, Response res) throws IOException, ServletException {
                req.setAttribute(KEY, req.getPeerAddr());
                getNext().invoke(req, res);
            }
        });
    }

    String get(HttpServletRequest request) {
        String remote = (String) request.getAttribute(KEY);
        if (remote == null) remote = request.getRemoteAddr();
        String direct = normalize(remote);
        if (!peer.isEmpty() && peer.equals(direct)) {
            var values = request.getHeaders("X-Real-IP");
            if (!values.hasMoreElements()) return "";
            String value = values.nextElement();
            return values.hasMoreElements() ? "" : normalize(value);
        }
        return direct;
    }

    static String require(String value) {
        String ip = normalize(value == null ? null : value.strip());
        if (ip.isEmpty()) throw new BusinessException(ResultCode.BAD_REQUEST, "请输入完整 IPv4 或 IPv6 地址");
        return ip;
    }

    static String normalize(String value) {
        InetAddress address = literal(value);
        return address == null ? "" : address.getHostAddress();
    }

    static InetAddress literal(String value) {
        if (value == null || value.length() > 45) return null;
        int colon = value.lastIndexOf(':');
        try {
            // 独立 IPv4 和 IPv6 内嵌的点分尾段均按十进制严格校验，禁止缩写和前导零。
            if (colon < 0 || value.contains(".")) {
                String dotted = value.substring(colon + 1);
                if (!IPV4.matcher(dotted).matches()) return null;
                String[] parts = dotted.split("[.]");
                byte[] bytes = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int octet = Integer.parseInt(parts[i]);
                    if (octet > 255) return null;
                    bytes[i] = (byte) octet;
                }
                if (colon < 0) return InetAddress.getByAddress(bytes);
            }
            // JDK 21 方括号形式限定为 IPv6 字面量，格式错误不会回退到主机名解析。
            if (!IPV6_CHARS.matcher(value).matches()) return null;
            return InetAddress.getByName("[" + value + "]");
        } catch (UnknownHostException ignored) {
            return null;
        }
    }
}
