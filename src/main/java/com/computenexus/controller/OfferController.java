package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.OfferDetail;
import com.computenexus.dto.OfferListItem;
import com.computenexus.dto.OfferQuoteView;
import com.computenexus.dto.PageResponse;
import com.computenexus.service.OfferQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 算力租赁方案公开查询接口。
 *
 * <p>公开查询不要求登录：未登录用户、个人用户、普通成员和团队负责人得到相同的公开数据。
 * 查询参数按字符串接收，由服务层统一校验，非法输入返回 400 / INVALID_INPUT，
 * 方案不存在返回 404 / OFFER_NOT_FOUND。
 */
@RestController
@RequestMapping("/api/v1/offers")
public class OfferController {

    private final OfferQueryService offerQueryService;

    public OfferController(OfferQueryService offerQueryService) {
        this.offerQueryService = offerQueryService;
    }

    @GetMapping
    public ResponseEntity<Result<PageResponse<OfferListItem>>> list(
            @RequestParam(required = false) String gpuModel,
            @RequestParam(required = false) String gpuCount,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize) {
        try {
            return ResponseEntity.ok(Result.success(
                    offerQueryService.listPublicOffers(gpuModel, gpuCount, page, pageSize)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/{offerId}")
    public ResponseEntity<Result<OfferDetail>> detail(@PathVariable("offerId") String offerId) {
        try {
            return ResponseEntity.ok(Result.success(offerQueryService.getOfferDetail(offerId)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/{offerId}/quotes")
    public ResponseEntity<Result<PageResponse<OfferQuoteView>>> quotes(
            @PathVariable("offerId") String offerId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize) {
        try {
            return ResponseEntity.ok(Result.success(offerQueryService.listOfferQuotes(offerId, page, pageSize)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 公开官方租赁跳转：用已确认可用的官方租赁入口前往第三方平台（规格第 4 节）。
     *
     * <p>成功返回 302，Location 为入口状态维护保存的第三方地址，正文为空；客户端不应自动跟随
     * 跳转时仍能看到状态码与地址。入口尚未确认可用或已确认失效返回
     * 409 / {@code ENTRY_UNAVAILABLE}，方案不存在返回 404 / {@code OFFER_NOT_FOUND}。
     * 跳转是纯读取，方案、入口状态与报价记录保持原值。
     */
    @GetMapping("/{offerId}/rental-entry")
    public ResponseEntity<?> rentalEntry(@PathVariable("offerId") String offerId) {
        try {
            String entryUrl = offerQueryService.resolveRentalEntryUrl(offerId);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(entryUrl))
                    .build();
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
