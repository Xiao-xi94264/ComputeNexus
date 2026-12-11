package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.CollectionRunListItem;
import com.computenexus.dto.PageResponse;
import com.computenexus.service.AdminAccessGuard;
import com.computenexus.service.CollectionRunQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员采集记录查询接口。
 *
 * <p>每次请求先过 {@link AdminAccessGuard}：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 已登录但没有管理员权限返回 403 / {@code FORBIDDEN}；只有通过门禁的请求才进入查询，
 * 因此身份失败时不会执行查询，也不会返回任何采集记录。
 *
 * <p>查询参数按字符串接收，由服务层统一校验：非法分页返回 400 / {@code INVALID_INPUT}。
 */
@RestController
@RequestMapping("/api/v1/admin/collection-runs")
public class AdminCollectionRunController {

    private final AdminAccessGuard adminAccessGuard;

    private final CollectionRunQueryService collectionRunQueryService;

    public AdminCollectionRunController(AdminAccessGuard adminAccessGuard,
                                        CollectionRunQueryService collectionRunQueryService) {
        this.adminAccessGuard = adminAccessGuard;
        this.collectionRunQueryService = collectionRunQueryService;
    }

    /**
     * 采集记录分页。第三方平台筛选为可选入参，采集记录表落地后生效（11 票）。
     */
    @GetMapping
    public ResponseEntity<Result<PageResponse<CollectionRunListItem>>> list(
            @RequestParam(required = false) String platform,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于查询：401/403 在读取任何采集记录之前返回。
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(
                    collectionRunQueryService.listCollectionRuns(platform, page, pageSize)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
