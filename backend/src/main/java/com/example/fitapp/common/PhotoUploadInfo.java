package com.example.fitapp.common;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** 客户端记录的本次处理参数。仅供本人看图，不能作为文件校验或配额依据。 */
public record PhotoUploadInfo(
        @Size(max = 255) String fileName,
        @NotNull @Pattern(regexp = "lossless|high|medium|low") String quality,
        @NotNull @Pattern(regexp = "lossless|small|noSaving|jpeg|motionFallback") String action,
        @Positive long originalBytes,
        @Positive Integer originalWidth,
        @Positive Integer originalHeight,
        @DecimalMin("0.1") @DecimalMax("50") BigDecimal thresholdMb,
        @Min(1) @Max(100) Integer jpegQuality,
        @Size(max = 40) String takenAt,
        @Size(max = 128) String camera,
        @Size(max = 128) String lens,
        @Size(max = 128) String exposure) {

    /** 仅舍弃与实际文件冲突的展示信息。上传文件本身仍由上传策略严格校验。 */
    public PhotoUploadInfo forFile(long bytes, String mime) {
        if ("lossless".equals(quality) != "lossless".equals(action)) {
            return null;
        }
        if ("jpeg".equals(action)) {
            return "image/jpeg".equals(mime) && jpegQuality != null
                    && originalWidth != null && originalHeight != null ? this : null;
        }
        if (jpegQuality != null || originalBytes != bytes) {
            return null;
        }
        if ("small".equals(action) && (thresholdMb == null || bytes > thresholdMb.doubleValue() * 1024 * 1024)) {
            return null;
        }
        return this;
    }
}
