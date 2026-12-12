package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.OfferConfigurationRequest;
import com.computenexus.dto.OfferConfigurationResponse;
import com.computenexus.dto.OfferEntryStatusRequest;
import com.computenexus.dto.OfferEntryStatusResponse;
import com.computenexus.service.AdminAccessGuard;
import com.computenexus.service.OfferConfigurationService;
import com.computenexus.service.OfferEntryStatusService;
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
 * 算力租赁方案管理接口。
 *
 * <p>每个请求先过 {@link AdminAccessGuard}：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 已登录但没有管理员权限返回 403 / {@code FORBIDDEN}；只有通过门禁的请求才进入校验与写入，
 * 因此身份失败时不会改动任何记录。
 *
 * <p>新建返回 201，更新与入口核对返回 200；业务错误由服务层抛出 {@link BizException}，在本类统一
 * 转成规格第 4 节约定的错误码（400 {@code INVALID_INPUT}、404 {@code PLATFORM_NOT_FOUND} /
 * {@code GPU_MODEL_NOT_FOUND} / {@code OFFER_NOT_FOUND}、409 {@code DUPLICATE_RECORD} /
 * {@code INVALID_TRANSITION}、422 {@code INVALID_SOURCE}）。
 */
@RestController
@RequestMapping("/api/v1/admin/offers")
public class AdminOfferController {

    private final AdminAccessGuard adminAccessGuard;

    private final OfferConfigurationService offerConfigurationService;

    private final OfferEntryStatusService offerEntryStatusService;

    public AdminOfferController(AdminAccessGuard adminAccessGuard,
                                OfferConfigurationService offerConfigurationService,
                                OfferEntryStatusService offerEntryStatusService) {
        this.adminAccessGuard = adminAccessGuard;
        this.offerConfigurationService = offerConfigurationService;
        this.offerEntryStatusService = offerEntryStatusService;
    }

    /**
     * 新建算力租赁方案：保存第三方平台、GPU 型号、卡数、配套配置、来源链接与官方租赁入口。
     */
    @PostMapping
    public ResponseEntity<Result<OfferConfigurationResponse>> create(
            @RequestBody(required = false) OfferConfigurationRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于请求体校验：身份失败不会被改判为入参错误，也不会写入记录。
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(Result.success(offerConfigurationService.create(request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 更新指定编号的方案配置；入口状态由服务层按地址是否变更决定是否回落。
     */
    @PutMapping("/{offerId}")
    public ResponseEntity<Result<OfferConfigurationResponse>> update(
            @PathVariable("offerId") String offerId,
            @RequestBody(required = false) OfferConfigurationRequest request,
            HttpServletRequest httpRequest) {
        try {
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(offerConfigurationService.update(offerId, request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 核对指定编号方案的官方租赁入口：确认可用、核实失效，或在地址变更后回到尚未确认可用。
     *
     * <p>只写入口状态与入口地址，方案配置与参考报价不受影响。
     */
    @PutMapping("/{offerId}/entry-status")
    public ResponseEntity<Result<OfferEntryStatusResponse>> updateEntryStatus(
            @PathVariable("offerId") String offerId,
            @RequestBody(required = false) OfferEntryStatusRequest request,
            HttpServletRequest httpRequest) {
        try {
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(offerEntryStatusService.update(offerId, request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
