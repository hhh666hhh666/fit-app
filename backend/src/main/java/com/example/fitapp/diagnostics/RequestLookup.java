package com.example.fitapp.diagnostics;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.util.concurrent.TimeUnit.SECONDS;

@Component
class RequestLookup {
    enum Kind { TRACE, ERROR, OPERATION }
    record Query(Kind kind, String id, long start, long end) {}
    record Request(long time, String traceId, String errorId, String operationId, String route,
                   String outcome, long duration, Integer http, Integer biz, Integer retries) {}
    record Matches(String code, List<Request> rows, Long resume) {}
    private record File(Path path, Object key, long length, long day, int part) {}
    private static final Pattern ACCESS = Pattern.compile(
            "access-([0-9]{4}-[0-9]{2}-[0-9]{2})[.]([0-9]+)[.]log(?:[.]gz|([.][0-9]+[.]tmp))?");
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final AtomicBoolean scanning = new AtomicBoolean();
    private final Path root;

    RequestLookup() { this(Path.of("/data/logs")); }
    RequestLookup(Path root) { this.root = root; }

    Matches find(Query query) {
        long now = System.currentTimeMillis();
        if (query.kind == null || SafeFields.id(query.id) == null || query.start <= 0 || query.end <= query.start
                || query.end > now + 30_000 || query.start > now || query.end - query.start > ErrorIndex.DAY) throw new IllegalArgumentException();
        if (expired(query.start, now)) throw new ErrorIndex.Expired();
        if (!scanning.compareAndSet(false, true)) return new Matches("BUSY", List.of(), null);
        // 在发布结果前释放扫描权。超时后也必须等实际扫描退出，不能让下一次并发读盘。
        FutureTask<Matches> result = new FutureTask<>(() -> {
            try {
                return new Scan(new Query(query.kind, query.id, query.start, Math.min(query.end, now + 1))).run();
            } finally {
                scanning.set(false);
            }
        });
        Thread worker = Thread.ofPlatform().daemon().name("log-scan").start(result);
        try {
            return result.get(5, SECONDS);
        } catch (TimeoutException timeout) {
            worker.interrupt();
            return new Matches("TIMEOUT", List.of(), query.start);
        } catch (InterruptedException interrupted) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch (ExecutionException failed) {
            throw new IllegalStateException();
        }
    }

    private static boolean expired(long start, long now) {
        return now / ErrorIndex.DAY - start / ErrorIndex.DAY >= 13;
    }

    // access 终态自身已有三个编号，直接匹配，禁止依据缺失的访问记录推测请求结果。
    private final class Scan {
        final Query q;
        final long deadline = System.nanoTime() + SECONDS.toNanos(5);
        final List<Request> rows = new ArrayList<>();
        final byte[] line = new byte[32768];
        int remaining = 64 * 1024 * 1024;
        Long subject;
        String code = "OK";
        long resume;

        Scan(Query q) { this.q = q; resume = q.start; }

        Matches run() {
            try {
                var before = inventory();
                for (File item : before) {
                    limit();
                    Path path = item.path;
                    try (var raw = Files.newInputStream(path, NOFOLLOW_LINKS);
                         var input = new BufferedInputStream(path.toString().endsWith(".gz")
                                 ? new GZIPInputStream(raw) : raw)) {
                        read(input, item.day);
                    } catch (IOException damaged) {
                        // 压缩流损坏或轮转移走文件时，仍可读取其他分片。
                        if ("TIMEOUT".equals(code)) break;
                        code = "PARTIAL";
                    }
                    if (remaining == 0 || rows.size() == 100) {
                        code = "PARTIAL";
                        break;
                    }
                }
                if ("OK".equals(code) && !before.equals(inventory())) code = "PARTIAL";
            } catch (IOException | RuntimeException bad) {
                if (code.equals("OK")) code = "PARTIAL";
            }
            if (expired(q.start, System.currentTimeMillis())) return new Matches("EXPIRED", List.of(), null);
            if (q.kind == Kind.OPERATION && !code.equals("OK"))
                return new Matches(code.equals("TIMEOUT") ? code : "UNVERIFIED", List.of(), q.start);
            rows.sort(Comparator.comparingLong(Request::time));
            return new Matches(code, rows, code.equals("OK") ? null : resume);
        }

        private List<File> inventory() throws IOException {
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw new IOException();
            var files = new ArrayList<File>();
            try (var paths = Files.newDirectoryStream(root, "access-*")) {
                for (Path p : paths) {
                    limit();
                    var name = ACCESS.matcher(p.getFileName().toString());
                    if (!name.matches()) {
                        code = "PARTIAL";
                        continue;
                    }
                    try {
                        long day = LocalDate.parse(name.group(1)).toEpochDay();
                        if (day < q.start / ErrorIndex.DAY || day > (q.end - 1) / ErrorIndex.DAY) continue;
                        if (name.group(3) != null) {
                            code = "PARTIAL";
                            continue;
                        }
                        var a = Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
                        if (!a.isRegularFile() || p.getFileSystem().supportedFileAttributeViews().contains("unix")
                                && !Integer.valueOf(1).equals(Files.getAttribute(p, "unix:nlink", NOFOLLOW_LINKS))) {
                            code = "PARTIAL";
                            continue;
                        }
                        if (files.size() >= 1024) {
                            code = "PARTIAL";
                            break;
                        }
                        files.add(new File(p, a.fileKey(), a.size(), day, Integer.parseInt(name.group(2))));
                    } catch (IOException | DateTimeException | NumberFormatException invalid) {
                        code = "PARTIAL";
                    }
                }
            }
            files.sort(Comparator.comparingLong(File::day).thenComparingInt(File::part).thenComparing(File::path));
            return files;
        }

        private void limit() throws IOException {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                code = "TIMEOUT";
                throw new IOException();
            }
        }

        private void read(InputStream stream, long day) throws IOException {
            int length = 0;
            while (remaining > 0 && rows.size() < 100) {
                if ((remaining & 4095) == 0) limit();
                int b = stream.read();
                if (b == -1) {
                    if (length != 0) code = "PARTIAL";
                    return;
                }
                remaining--;
                if (b != '\n') {
                    // 超长行只消耗读取预算，不扩容，也不把后半截解析为新记录。
                    if (length < line.length) line[length] = (byte) b;
                    length++;
                    continue;
                }
                if (length >= line.length) code = "PARTIAL";
                else {
                    try {
                        accept(JSON.readTree(line, 0, length), day);
                    } catch (IOException | IllegalArgumentException | DateTimeException badRow) {
                        code = "PARTIAL";
                    }
                }
                length = 0;
            }
        }

        private void accept(JsonNode row, long day) throws IOException {
            if (row == null || !row.path("schemaVersion").isInt() || row.get("schemaVersion").intValue() != 1
                    || !"access".equals(row.path("type").textValue())) throw new IOException();
            long time = Instant.parse(row.path("time").asText()).toEpochMilli();
            if (time / ErrorIndex.DAY != day) throw new IOException();
            if (time < q.start || time >= q.end) return;
            String trace = id(row,"traceId"), error = id(row,"errorId"), operation = id(row,"operationId");
            if (trace == null) throw new IOException();
            resume = time;
            if (!q.id.equals(switch (q.kind) {
                case TRACE -> trace;
                case ERROR -> error;
                case OPERATION -> operation;
            })) return;
            if (q.kind == Kind.OPERATION) {
                JsonNode user = row.path("userId");
                if (!user.isIntegralNumber() || !user.canConvertToLong() || user.longValue() <= 0
                        || subject != null && subject != user.longValue()) throw new IOException();
                subject = user.longValue();
            }
            String route = row.path("route").asText();
            if (!Trace.ROUTES.contains(route) && !Set.of("private","unknown","image","token","closeAccount","saveWorkout").contains(route))
                throw new IOException();
            String outcome = Trace.Outcome.valueOf(row.path("outcome").asText()).name();
            JsonNode duration = row.path("durationMs");
            if (!duration.isIntegralNumber() || !duration.canConvertToLong() || duration.longValue() < 0)
                throw new IOException();
            rows.add(new Request(time, trace, error, operation, route, outcome, duration.longValue(),
                    number(row,"httpStatus"), number(row,"bizCode"), number(row,"retries")));
        }

        private String id(JsonNode row, String field) throws IOException {
            if (!row.hasNonNull(field)) return null;
            String value = SafeFields.id(row.get(field).textValue());
            if (value == null) throw new IOException();
            return value;
        }

        private Integer number(JsonNode row, String field) {
            return row.path(field).isInt() ? row.get(field).intValue() : null;
        }
    }
}
