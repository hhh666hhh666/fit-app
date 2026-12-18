package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.Result;
import com.example.fitapp.common.ResultCode;
import com.example.fitapp.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 仅清理预览时选中的一批。请求不接受表名、文件名或主键。 */
@RestController
@RequestMapping("/api/admin/space")
@RequiredArgsConstructor
class SpaceCleanup {
    static final int LIMIT = 5000;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Path LOGS = Path.of("/data/logs");
    private static final Pattern ARCHIVE = Pattern.compile(
            "(?:access|running|error|perf)-([0-9]{4}-[0-9]{2}-[0-9]{2})[.][0-9]+[.]log[.]gz");
    private final JdbcTemplate db;
    private final PlatformTransactionManager transactions;

    enum Category {
        TRAFFIC("traffic_event", "id", "happened"),
        ERRORS("log_error_event", "event_key", "written_ms"),
        AUDIT("log_audit", "event_key", "written_ms"),
        EMPTY_GROUPS("log_error_group", "fingerprint", "last_ms"),
        ARCHIVES(null, null, null);

        final String table, key, time;
        Category(String table, String key, String time) {
            this.table = table;
            this.key = key;
            this.time = time;
        }

        String filter() {
            return time + " < ?" + (this == EMPTY_GROUPS ? """
                     AND NOT EXISTS (SELECT 1 FROM log_error_event e WHERE e.fingerprint=log_error_group.fingerprint)
                    """ : "");
        }

        Object cutoff(LocalDate before) {
            return this == TRAFFIC ? before.atStartOfDay() : before.atStartOfDay(ZONE).toInstant().toEpochMilli();
        }
    }

    record Selection(String category, LocalDate before) {}
    record Preview(String ticket, int count, boolean more, long fileBytes) {}
    record Confirm(String ticket, String confirmation) {}
    record Outcome(int removed, int skipped) {}
    record Archive(Path path, LocalDate day, Object key, long size, long modified) {}
    private record Plan(UUID ticket, Instant expires, Category category, LocalDate before,
                        List<Object> keys, List<Archive> files) {}

    // 每个管理员只保留最近一次预览，进程重启、过期或再次确认均须重新预览。
    private final Map<Long, Plan> pending = new HashMap<>();

    private synchronized void remember(long actor, Plan plan) {
        pending.values().removeIf(p -> !p.expires.isAfter(Instant.now()));
        if (pending.size() >= 32 && !pending.containsKey(actor))
            throw new BusinessException(ResultCode.CONFLICT, "待确认的清理过多，请稍后重试");
        pending.put(actor, plan);
    }

    private synchronized Plan consume(long actor, Confirm input) {
        var plan = pending.get(actor);
        if (plan == null || !plan.expires.isAfter(Instant.now()) || !plan.ticket.toString().equals(input.ticket)
                || !"永久删除".equals(input.confirmation))
            throw new BusinessException(ResultCode.CONFLICT, "确认无效或预览已过期，请重新预览");
        return pending.remove(actor);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    Result<Void> unreadable() {
        return Result.fail(ResultCode.BAD_REQUEST, "请检查请求格式和日期");
    }

    @PostMapping("/preview")
    Result<Preview> preview(@RequestBody Selection input) {
        long actor = UserContext.requireUserId();
        Category category;
        try {
            category = Category.valueOf(Objects.toString(input.category, ""));
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "不支持清理该类别");
        }
        if (input.before == null || input.before.isAfter(LocalDate.now(ZONE).plusDays(1))
                || input.before.getYear() < 1970)
            throw new BusinessException(ResultCode.BAD_REQUEST, "请选择有效截止日期");
        List<Object> keys = List.of();
        List<Archive> files = List.of();
        if (category == Category.ARCHIVES) {
            files = archives(LOGS, input.before, LIMIT + 1);
        } else {
            if (!Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE()
                    AND table_name=?)""", Boolean.class, category.table)))
                throw new BusinessException(ResultCode.BAD_REQUEST, "该日志表尚未启用");
            keys = db.queryForList("SELECT " + category.key + " FROM " + category.table + " WHERE "
                    + category.filter() + " ORDER BY " + category.time + "," + category.key + " LIMIT " + (LIMIT + 1),
                    Object.class, category.cutoff(input.before));
        }
        int found = files.size() + keys.size();
        Plan plan = new Plan(UUID.randomUUID(), Instant.now().plusSeconds(300), category, input.before,
                keys.stream().limit(LIMIT).toList(), files.stream().limit(LIMIT).toList());
        remember(actor, plan);
        return Result.success(new Preview(plan.ticket.toString(), Math.min(LIMIT, found), found > LIMIT,
                plan.files.stream().mapToLong(Archive::size).sum()));
    }

    @PostMapping("/clean")
    Result<Outcome> clean(@RequestBody Confirm input) {
        Plan plan = consume(UserContext.requireUserId(), input);
        if (plan.category == Category.ARCHIVES) return Result.success(removeArchives(LOGS, plan.files));
        if (plan.keys.isEmpty()) return Result.success(new Outcome(0, 0));
        var tx = new TransactionTemplate(transactions);
        tx.setTimeout(15);
        return Result.success(tx.execute(status -> removeRows(plan)));
    }

    private Outcome removeRows(Plan plan) {
        Category c = plan.category;
        var args = new ArrayList<>(plan.keys);
        args.add(c.cutoff(plan.before));
        var marks = String.join(",", Collections.nCopies(plan.keys.size(), "?"));
        int removed = db.update("DELETE FROM " + c.table + " WHERE " + c.key + " IN (" + marks + ") AND "
                + c.filter(), args.toArray());
        return new Outcome(removed, plan.keys.size() - removed);
    }

    // 只选截止时刻前已完整结束的 UTC 日归档。排除活动、临时、压缩未收尾及多硬链接文件。
    static List<Archive> archives(Path root, LocalDate before, int limit) {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS))
            throw new BusinessException(ResultCode.CONFLICT, "日志目录不可用");
        // 目录迭代无序，只保留最早的一批和判断是否还有下一批所需的一项。
        var result = new TreeSet<>(Comparator.comparing(Archive::day)
                .thenComparing(file -> file.path().getFileName().toString()));
        var today = LocalDate.now(ZoneOffset.UTC);
        var cutoff = before.atStartOfDay(ZONE).toInstant();
        try (var paths = Files.newDirectoryStream(root, "*.log.gz")) {
            for (var path : paths) {
                var match = ARCHIVE.matcher(path.getFileName().toString());
                if (!match.matches()) continue;
                var day = LocalDate.parse(match.group(1));
                if (!day.isBefore(today) || day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().isAfter(cutoff))
                    continue;
                var file = snapshot(path, day);
                if (file != null) result.add(file);
                if (result.size() > limit) result.pollLast();
            }
        } catch (IOException | DirectoryIteratorException | DateTimeException error) {
            throw new BusinessException(ResultCode.CONFLICT, "无法核验日志归档，请刷新后重试");
        }
        return List.copyOf(result);
    }

    private static Archive snapshot(Path path, LocalDate day) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()
                || !Files.notExists(path.resolveSibling(path.getFileName().toString().replace(".gz", "")), NOFOLLOW_LINKS)
                || path.getFileSystem().supportedFileAttributeViews().contains("unix")
                && !Integer.valueOf(1).equals(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))) return null;
        return new Archive(path, day, Objects.requireNonNullElse(attrs.fileKey(), attrs.creationTime()),
                attrs.size(), attrs.lastModifiedTime().toMillis());
    }

    static Outcome removeArchives(Path root, List<Archive> files) {
        int removed = 0;
        for (var file : files) {
            try {
                if (file.path.getParent().equals(root) && Files.isDirectory(root, NOFOLLOW_LINKS)
                        && ARCHIVE.matcher(file.path.getFileName().toString()).matches()
                        && file.equals(snapshot(file.path, file.day)) && Files.deleteIfExists(file.path)) removed++;
            } catch (IOException | SecurityException skipped) {
                // 文件已变化或不可删时保留其他成功项，返回实际进度。
            }
        }
        return new Outcome(removed, files.size() - removed);
    }
}
