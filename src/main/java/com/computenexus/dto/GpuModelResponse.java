package com.computenexus.dto;

import com.computenexus.domain.GpuModel;

/**
 * GPU 型号维护结果：新建与更新共用，返回落库后的编号、名称、参数与来源链接。
 */
public record GpuModelResponse(long gpuModelId, String name, String parameters, String sourceUrl) {

    public static GpuModelResponse of(GpuModel model) {
        return new GpuModelResponse(model.getId(), model.getName(), model.getParameters(),
                model.getSourceUrl());
    }
}
