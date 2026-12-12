package com.example.fitapp.module.nutrition.dto;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;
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
        @NotNull @Pattern(regexp = "lossless|small|noSaving|jpeg") String action,
        @Positive long originalBytes,
        @Positive Integer originalWidth,
        @Positive Integer originalHeight,
        @DecimalMin("0.1") @DecimalMax("50") BigDecimal thresholdMb,
        @Min(1) @Max(100) Integer jpegQuality,
        @Size(max = 40) String takenAt,
        @Size(max = 128) String camera,
        @Size(max = 128) String lens,
        @Size(max = 128) String exposure) {

    public void checkFile(long bytes, String mime) {
        boolean jpeg = "jpeg".equals(action);
        if (jpeg != (jpegQuality != null)
                || jpeg && (!"image/jpeg".equals(mime) || originalWidth == null || originalHeight == null)
                || !jpeg && originalBytes != bytes
                || "lossless".equals(quality) != "lossless".equals(action)
                || "small".equals(action) && (thresholdMb == null || originalBytes > thresholdMb.doubleValue() * 1024 * 1024)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "照片处理参数与上传文件不符");
        }
    }
}
