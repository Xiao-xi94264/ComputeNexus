package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.SourceLinkValidator;
import com.computenexus.domain.GpuModel;
import com.computenexus.dto.GpuModelRequest;
import com.computenexus.mapper.GpuModelRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * GPU 型号维护：管理员逐条新建或更新型号名称、GPU 参数与厂商官方来源链接。
 *
 * <p>校验顺序固定：编号格式 → 请求体（名称、参数、来源）→ 记录存在性 → 写入。
 * 因此入参问题先于数据库访问报出；更新在写入前完成全部校验，校验失败时不会触碰原记录。
 *
 * <p>来源判定沿用 {@link SourceLinkValidator} 的结构校验口径，不判断域名归属；
 * 来源链接的唯一性由 V6 的唯一约束保证，撞约束时转成 {@code DUPLICATE_RECORD}。
 */
@Service
public class GpuModelMaintenanceService {

    /** 与 V6 迁移 {@code gpu_model.name VARCHAR(255)} 一致。 */
    private static final int NAME_MAX_LENGTH = 255;

    /** 与 V6 迁移 {@code gpu_model.parameters VARCHAR(2048)} 一致。 */
    private static final int PARAMETERS_MAX_LENGTH = 2048;

    private static final String GPU_MODEL_ID_MESSAGE = "GPU 型号编号必须是正整数";

    private static final String GPU_MODEL_NOT_FOUND_MESSAGE = "GPU 型号不存在";

    private final GpuModelRepository gpuModelRepository;

    public GpuModelMaintenanceService(GpuModelRepository gpuModelRepository) {
        this.gpuModelRepository = gpuModelRepository;
    }

    /**
     * 新建 GPU 型号。
     *
     * @throws BizException 名称或参数不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      来源链接已存在返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    public GpuModel create(GpuModelRequest request) {
        GpuModel model = validated(new GpuModel(), request);
        try {
            model.setId(gpuModelRepository.insert(model));
        } catch (DuplicateKeyException e) {
            throw duplicateRecord();
        }
        return model;
    }

    /**
     * 按编号更新 GPU 型号，原位覆盖名称、参数与来源链接。
     *
     * @throws BizException 编号非法、名称或参数不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      编号不存在返回 {@link ErrorCode#GPU_MODEL_NOT_FOUND}；
     *                      来源链接已被其他型号占用返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    public GpuModel update(String gpuModelId, GpuModelRequest request) {
        long id = parseGpuModelId(gpuModelId);
        // 校验在写入前完成：来源不合规或入参越界时，原记录不会被更新语句碰到。
        GpuModel values = validated(new GpuModel(), request);
        values.setId(id);
        int updatedRows;
        try {
            updatedRows = gpuModelRepository.update(id, values);
        } catch (DuplicateKeyException e) {
            throw duplicateRecord();
        }
        if (updatedRows == 0) {
            throw new BizException(ErrorCode.GPU_MODEL_NOT_FOUND, GPU_MODEL_NOT_FOUND_MESSAGE);
        }
        return values;
    }

    private GpuModel validated(GpuModel target, GpuModelRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }
        target.setName(requireText(request.getName(), "型号名称", NAME_MAX_LENGTH));
        target.setParameters(requireText(request.getParameters(), "GPU 参数", PARAMETERS_MAX_LENGTH));
        target.setSourceUrl(SourceLinkValidator.requirePublicPageUrl(request.getSourceUrl()));
        return target;
    }

    private String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(field + "不能为空");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw invalidInput(field + "长度不能超过 " + maxLength + " 字符");
        }
        return value;
    }

    private long parseGpuModelId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(GPU_MODEL_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(GPU_MODEL_ID_MESSAGE);
        }
        if (value < 1) {
            throw invalidInput(GPU_MODEL_ID_MESSAGE);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    private BizException duplicateRecord() {
        return new BizException(ErrorCode.DUPLICATE_RECORD, "来源链接已被其他 GPU 型号使用");
    }
}
