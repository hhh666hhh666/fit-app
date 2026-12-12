package com.example.fitapp.common;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Part;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;

/** 可选的 multipart 展示信息。直接读取 Part，避免 JSON 转换或字段校验失败导致整次上传被拒。 */
@Component
@RequiredArgsConstructor
public class PhotoUploadInfoReader {

    private static final int MAX_INFO_BYTES = 16 * 1024;
    private final ObjectMapper mapper;
    private final Validator validator;

    public PhotoUploadInfo read(Part part) {
        if (part == null || part.getSize() == 0 || part.getSize() > MAX_INFO_BYTES) {
            return null;
        }
        try (InputStream in = part.getInputStream()) {
            PhotoUploadInfo info = mapper.readerFor(PhotoUploadInfo.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(in);
            return info != null && validator.validate(info).isEmpty() ? info : null;
        } catch (IOException e) {
            // 客户端可能提交了不完整的 JSON，不记录含拍摄信息的原文。
            return null;
        }
    }
}
