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

/** remoteAddr 可能已经被转发头重写。只采信已配置直连对端转发的单值。 */
@Component
class ClientAddress implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private static final String KEY = ClientAddress.class.getName();
    private final String peer;

    ClientAddress(@Value("${fitapp.diagnostics.peer:}") String peer) {
        this.peer = peer;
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
        if (!peer.isBlank() && peer.equals(remote)) {
            var values = request.getHeaders("X-Real-IP");
            if (!values.hasMoreElements()) return "";
            String value = values.nextElement();
            return values.hasMoreElements() ? "" : normalize(value);
        }
        return normalize(remote);
    }

    static String require(String value) {
        String ip = normalize(value);
        if (ip.isEmpty()) throw new BusinessException(ResultCode.BAD_REQUEST, "请输入完整 IPv4 或 IPv6 地址");
        return ip;
    }

    static String normalize(String value) {
        if (value == null || value.length() > 45) return "";
        if (value.contains(":") ? !value.matches("[0-9A-Fa-f:.]+")
                : !value.matches("[0-9]{1,3}([.][0-9]{1,3}){3}")) return "";
        try {
            return InetAddress.getByName(value).getHostAddress();
        } catch (UnknownHostException ignored) {
            return "";
        }
    }
}
