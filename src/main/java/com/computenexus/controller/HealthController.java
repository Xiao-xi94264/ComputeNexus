package com.computenexus.controller;

import com.computenexus.common.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康探活端点。验证 controller 层与统一返回体链路。
 */
@RestController
public class HealthController {

    @GetMapping("/api/v1/health")
    public Result<String> health() {
        return Result.success("ok");
    }
}
