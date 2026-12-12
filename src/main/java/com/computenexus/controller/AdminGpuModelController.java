package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.GpuModelRequest;
import com.computenexus.dto.GpuModelResponse;
import com.computenexus.service.AdminAccessGuard;
import com.computenexus.service.GpuModelMaintenanceService;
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
 * GPU 型号管理接口。
 *
 * <p>每个请求先过 {@link AdminAccessGuard}：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 已登录但没有管理员权限返回 403 / {@code FORBIDDEN}；只有通过门禁的请求才进入校验与写入，
 * 因此身份失败时不会改动任何记录。
 *
 * <p>新建返回 201，更新返回 200；业务错误由服务层抛出 {@link BizException}，在本类统一转成规格
 * 第 4 节约定的错误码（400 {@code INVALID_INPUT}、404 {@code GPU_MODEL_NOT_FOUND}、
 * 409 {@code DUPLICATE_RECORD}、422 {@code INVALID_SOURCE}）。
 */
@RestController
@RequestMapping("/api/v1/admin/gpu-models")
public class AdminGpuModelController {

    private final AdminAccessGuard adminAccessGuard;

    private final GpuModelMaintenanceService gpuModelMaintenanceService;

    public AdminGpuModelController(AdminAccessGuard adminAccessGuard,
                                   GpuModelMaintenanceService gpuModelMaintenanceService) {
        this.adminAccessGuard = adminAccessGuard;
        this.gpuModelMaintenanceService = gpuModelMaintenanceService;
    }

    /**
     * 新建 GPU 型号：保存型号名称、GPU 参数与厂商官方来源链接。
     */
    @PostMapping
    public ResponseEntity<Result<GpuModelResponse>> create(
            @RequestBody(required = false) GpuModelRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于请求体校验：身份失败不会被改判为入参错误，也不会写入记录。
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(Result.success(GpuModelResponse.of(gpuModelMaintenanceService.create(request))));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 更新指定编号的 GPU 型号，原位覆盖名称、参数与来源链接。
     */
    @PutMapping("/{gpuModelId}")
    public ResponseEntity<Result<GpuModelResponse>> update(
            @PathVariable String gpuModelId,
            @RequestBody(required = false) GpuModelRequest request,
            HttpServletRequest httpRequest) {
        try {
            adminAccessGuard.requireAdmin(httpRequest);
            return ResponseEntity.ok(Result.success(
                    GpuModelResponse.of(gpuModelMaintenanceService.update(gpuModelId, request))));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
