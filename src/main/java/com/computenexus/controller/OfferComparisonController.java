package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.OfferComparisonRequest;
import com.computenexus.dto.OfferComparisonResponse;
import com.computenexus.service.OfferComparisonService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 方案对比公开接口：一次请求并排展示去重后的方案配置与费用结果。
 *
 * <p>不要求登录：未登录用户、个人用户、普通成员和团队负责人得到相同的公开数据。
 * 编号超过 20 条或格式非法返回 400 / INVALID_INPUT，未知方案返回 404 / OFFER_NOT_FOUND，
 * 错误码与费用估算同一口径。对比只在本次响应中计算，不改变方案或报价。
 */
@RestController
public class OfferComparisonController {

    private final OfferComparisonService offerComparisonService;

    public OfferComparisonController(OfferComparisonService offerComparisonService) {
        this.offerComparisonService = offerComparisonService;
    }

    @PostMapping("/api/v1/offer-comparisons")
    public ResponseEntity<Result<OfferComparisonResponse>> compare(
            @RequestBody(required = false) OfferComparisonRequest request) {
        try {
            return ResponseEntity.ok(Result.success(offerComparisonService.compare(request)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
