package com.computenexus.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 演示种子启动器：正式可运行的种子加载入口。
 *
 * <p>只在显式启用 demo profile 时注册并执行，默认启动不加载任何演示账号。
 * 演示密码取自外部配置 {@code computenexus.seed.demo-password}（环境变量 {@code DEMO_SEED_PASSWORD}），
 * 未配置时由 {@link FoundationSeedService} 在写库前失败，避免写入半套数据或悄悄使用默认口令。
 *
 * <p>启动方式：{@code --spring.profiles.active=demo} 且设置 {@code DEMO_SEED_PASSWORD}。
 */
@Component
@Profile("demo")
public class DemoSeedRunner implements ApplicationRunner {

    private final FoundationSeedService foundationSeedService;

    private final String demoPassword;

    public DemoSeedRunner(FoundationSeedService foundationSeedService,
                          @Value("${computenexus.seed.demo-password:}") String demoPassword) {
        this.foundationSeedService = foundationSeedService;
        this.demoPassword = demoPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        foundationSeedService.load(demoPassword);
    }
}
