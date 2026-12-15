package com.example.fitapp.diagnostics;

import com.example.fitapp.common.Result;
import com.example.fitapp.security.UserContext;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只接受预定义事件，不反序列化业务对象或原始错误。 */
@RestController
final class ClientReports {
    static final Set<String> TYPES = Set.of("RENDER", "SCRIPT", "UNHANDLED_REJECTION");
    static final Set<String> ROUTES = Set.of("client.request", "client.workout", "client.photo",
            "client.upload", "client.recognize", "client.retry", "private", "client.app");
    private static final Set<String> MODULES = Set.of("app", "workout", "photo", "diet");
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final LogIndex index;
    private final Map<Long,Integer> counts = new HashMap<>();
    private long minute;
    private int total;
    @Value("${fitapp.logs.receive:false}") private boolean enabled;
    @Value("${fitapp.logs.hmac:}") String key;
    @Value("${fitapp.logs.previous:}") String previous;
    @Value("${FITAPP_JWT_SECRET:}") String jwt;
    @Value("${fitapp.logs.assets:}") String assets;

    ClientReports(LogIndex index) { this.index = index; }

    synchronized boolean permit(long actor, long now) {
        long current = now / 60000;
        if (current < minute) return false;
        if (current > minute) {
            counts.clear();
            minute = current;
            total = 0;
        }
        int used = counts.getOrDefault(actor, 0);
        if (total >= 100 || used >= 5) return false;
        counts.put(actor, used + 1);
        total++;
        return true;
    }

    @PostMapping(value = "/api/diagnostics/client", consumes = "application/json")
    Result<?> receive(HttpServletRequest request) {
        long now = System.currentTimeMillis();
        if (!enabled) return unavailable();
        if (!permit(UserContext.requireUserId(), now)) return Result.fail(429, "上报过于频繁");
        try {
            byte[] body = request.getInputStream().readNBytes(32769);
            if (body.length > 32768) return Result.fail(413, "事件过大");
            return index.receive(parse(JSON.readTree(body), now)) ? Result.success() : unavailable();
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            return Result.fail(400, "事件格式错误");
        } catch (Exception failure) {
            return unavailable();
        }
    }

    private Result<?> unavailable() { return Result.fail(503, "暂停接收"); }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    private static int number(JsonNode value) {
        check(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() > 0 && value.intValue() <= 1000000);
        return value.intValue();
    }

    private String sign(String secret, String id) throws Exception {
        if (!secret.matches("[a-f0-9]{64}") || secret.equals(jwt)) throw new IllegalStateException();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HexFormat.of().parseHex(secret), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(("CLIENT|" + id).getBytes(StandardCharsets.US_ASCII)));
    }

    LogEvent parse(JsonNode node, long now) throws Exception {
        check(node.isObject() && node.size() == 6);
        String id = node.path("id").asText(), version = node.path("version").asText();
        String type = node.path("type").asText(), route = node.path("route").asText();
        check(node.path("id").isTextual() && id.matches("[0-9a-f]{32}") && TYPES.contains(type)
                && ROUTES.contains(route) && !Trace.version(version).equals("unknown"));
        var steps = node.path("actions");
        check(steps.isArray() && steps.size() <= 20);
        var actions = new StringJoiner(",");
        for (var step : steps) {
            check(ROUTES.contains(step.asText()));
            actions.add(step.asText().replace("client.", ""));
        }
        var stack = node.path("frames");
        check(stack.isArray() && stack.size() <= 3);
        var frames = new StringJoiner(",");
        String site = "";
        for (var frame : stack) {
            String module = frame.path("module").asText(), asset = frame.path("asset").asText();
            check(frame.isObject() && frame.size() == 4 && MODULES.contains(module)
                    && asset.matches("assets/[a-zA-Z0-9_-]{1,80}[.]js")
                    && Arrays.asList(assets.split(",")).contains(version + "=" + asset));
            int line = number(frame.path("line")), column = number(frame.path("column"));
            if (!route.equals("private")) {
                if (site.isEmpty()) site = module;
                frames.add(module + ":" + line + ":" + column);
            }
        }
        String old = "NONE".equals(previous) ? null : sign(previous, id);
        return new LogEvent(sign(key, id), route, type, "UNKNOWN", now, now, null, version, 0, null, 0,
                frames.length() == 0 ? null : frames.toString(), null, null, null,
                new LogEvent.Client(site, actions.length() == 0 ? null : actions.toString(), old));
    }

    static String frames(String route, String value) {
        if (route.equals("private") || value == null) return null;
        String item = "(app|workout|photo|diet)(:[1-9][0-9]{0,6}){2}";
        return value.matches(item + "(," + item + "){0,2}") ? value : null;
    }

    static String actions(String value) {
        if (value == null) return null;
        var list = value.split(",", -1);
        if (list.length > 20) return null;
        for (String step : list) if (!step.equals("private") && !ROUTES.contains("client." + step)) return null;
        return value;
    }
}
