package com.example.fitapp.insights;

import com.example.fitapp.common.Result;
import com.example.fitapp.module.nutrition.storage.PhotoStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/admin/space")
@RequiredArgsConstructor
class SpaceController {
    private final JdbcTemplate db;
    private final PhotoStorage photos;
    private final Volume volume;

    record Table(String name, long dataBytes, long indexBytes, long estimatedRows) {}
    record Directory(long files, long bytes, long available, long total) {}
    record Usage(LocalDateTime measured, List<Table> tables, Directory uploads, Directory logs, List<Volume.Sample> history, boolean limiting) {}

    @GetMapping
    Result<Usage> usage() {
        var tables = db.query("""
                SELECT table_name, data_length, index_length, table_rows
                FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'
                ORDER BY data_length+index_length DESC, table_name
                """, (rs, n) -> new Table(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
        return Result.success(new Usage(TrafficMonitor.now(), tables, measure(photos.root()),
                measure(Path.of("/data/logs")), volume.history(), volume.low()));
    }

    // 无法读取的卷单独标为未知。不返回文件路径，不跟随链接，轮换期间允许文件消失。
    static Directory measure(Path root) {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null;
        class Counter extends SimpleFileVisitor<Path> {
            long count, bytes;

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    count++;
                    bytes += attrs.size();
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                if (error instanceof NoSuchFileException && !file.equals(root)) return FileVisitResult.CONTINUE;
                throw error;
            }
        }
        try {
            Counter counter = new Counter();
            Files.walkFileTree(root, counter);
            var disk = Files.getFileStore(root);
            return new Directory(counter.count, counter.bytes, disk.getUsableSpace(), disk.getTotalSpace());
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }
}
