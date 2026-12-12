package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.CsvImportResponse;
import com.computenexus.service.AdminAccessGuard;
import com.computenexus.service.CsvOfferImportService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * CSV 导入管理接口。
 *
 * <p>与其它管理员接口一致，每个请求先过 {@link AdminAccessGuard}：未登录或会话无效返回
 * 401 / {@code AUTH_REQUIRED}，已登录但没有管理员权限返回 403 / {@code FORBIDDEN}；
 * 门禁先于 CSV 解析，因此身份失败不会泄露格式问题，也不会写入任何记录。
 *
 * <p>请求体是 {@code text/csv} 的 CSV 原文，按已确认口径固定以 UTF-8 解码：以字节接收后
 * 统一转码，客户端省略 charset 参数或声明其他字符集时不会按 ISO-8859-1 等本地默认值
 * 误读中文字段。成功返回 200 与逐行回执。整批性失败由服务层抛出
 * {@link BizException} 转成 400：{@code INVALID_CSV}（格式错误）与 {@code BATCH_TOO_LARGE}
 * （超过单批 100 条），两者都不返回逐行回执。
 */
@RestController
@RequestMapping("/api/v1/admin/offer-imports")
public class AdminOfferImportController {

    private final AdminAccessGuard adminAccessGuard;

    private final CsvOfferImportService csvOfferImportService;

    public AdminOfferImportController(AdminAccessGuard adminAccessGuard,
                                      CsvOfferImportService csvOfferImportService) {
        this.adminAccessGuard = adminAccessGuard;
        this.csvOfferImportService = csvOfferImportService;
    }

    /**
     * 逐条导入一批算力租赁方案及参考报价，返回每个数据行的处理回执。
     */
    @PostMapping(consumes = "text/csv", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Result<CsvImportResponse>> importCsv(
            @RequestBody(required = false) byte[] body,
            HttpServletRequest httpRequest) {
        try {
            adminAccessGuard.requireAdmin(httpRequest);
            // 固定按 UTF-8 解码：格式口径不随客户端声明的字符集漂移。
            String csv = body == null ? null : new String(body, StandardCharsets.UTF_8);
            return ResponseEntity.ok(Result.success(csvOfferImportService.importCsv(csv)));
        } catch (BizException e) {
            HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
            return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
        }
    }
}
