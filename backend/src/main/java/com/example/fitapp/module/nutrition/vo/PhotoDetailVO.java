package com.example.fitapp.module.nutrition.vo;

import com.example.fitapp.module.nutrition.dto.PhotoUploadInfo;

import java.time.LocalDateTime;

/** 真实文件属性来自存储记录，旧照片没有客户端处理参数。 */
public record PhotoDetailVO(String mime, Integer sizeBytes, LocalDateTime createdAt, PhotoUploadInfo uploadInfo) {}
