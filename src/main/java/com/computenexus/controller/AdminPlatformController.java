package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.PlatformRegistrationRequest;
import com.computenexus.dto.PlatformRegistrationResponse;
import com.computenexus.dto.QuoteWindowUpdateRequest;
import com.computenexus.dto.QuoteWindowUpdateResponse;
import com.computenexus.service.AdminAccessGuard;
import com.computenexus.service.PlatformRegistrationService;
import com.computenexus.service.PlatformQuoteWindowService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员第三方平台接口：登记平台与配置报价有效期。
 *
 * <p>每个请求先过 {@link AdminAccessGuard}：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 已登录但没有管理员权限返回 403 / {@code FORBIDDEN}；只有通过门禁的请求才进入业务处理，
 * 因此身份失败时不会写入或改动任何平台记录。
 *
 * <p>登记成功返回 201，响应体带平台编号与生效的报价有效期。来源链接重复返回 409 / {@code PLATFORM_EXISTS}，
 * 来源链接不合规返回 422 / {@code INVALID_SOURCE}，其余入参非法返回 400 / {@code INVALID_INPUT}。
 *
 * <p>报价有效期更新成功返回 200，响应体带新有效期与生效范围（仅用于随后登记的报价，规格第 2.2 节）。
 * 入参非法返回 400 / {@code INVALID_INPUT}，平台不存在返回 404 / {@code PLATFORM_NOT_FOUND}。
 */
@RestController
@RequestMapping("/api/v1/admin/platforms")
public class AdminPlatformController {

    private final AdminAccessGuard adminAccessGuard;

    private final PlatformRegistrationService platformRegistrationService;

    private final PlatformQuoteWindowService platformQuoteWindowService;

    public AdminPlatformController(AdminAccessGuard adminAccessGuard,
                                   PlatformRegistrationService platformRegistrationService,
                                   PlatformQuoteWindowService platformQuoteWindowService) {
        this.adminAccessGuard = adminAccessGuard;
        this.platformRegistrationService = platformRegistrationService;
        this.platformQuoteWindowService = platformQuoteWindowService;
    }

    @PostMapping
    public ResponseEntity<Result<PlatformRegistrationResponse>> register(
            @RequestBody(required = false) PlatformRegistrationRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于登记：401/403 在写入任何平台记录之前返回。
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(Result.success(platformRegistrationService.register(request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 配置指定平台后续报价登记使用的报价有效期；已登记报价的到期时间保持原值。
     */
    @PutMapping("/{platformId}/quote-window")
    public ResponseEntity<Result<QuoteWindowUpdateResponse>> updateQuoteWindow(
            @PathVariable("platformId") String platformId,
            @RequestBody(required = false) QuoteWindowUpdateRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于请求体校验：身份失败不会被改判为入参错误，也不会改动记录。
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(platformQuoteWindowService.update(platformId, request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PutMapping("/{platformId}/mainland-china-status")
    public ResponseEntity<Result<PlatformRegistrationResponse>> updateMainlandChinaStatus(
            @PathVariable Long platformId, @RequestBody(required = false) MainlandChinaStatusRequest request,
            HttpServletRequest httpRequest) {
        try {
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(platformRegistrationService.updateMainlandChinaVerification(
                    platformId, request == null ? null : request.mainlandChinaVerified())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    public record MainlandChinaStatusRequest(Boolean mainlandChinaVerified) {
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
