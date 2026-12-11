package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Team;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 团队服务：团队初始化与团队负责人关联。
 * 团队负责人身份只记录在团队上；账号实体不因负责团队而改变。
 */
@Service
public class TeamService {

    /** 团队名称在数据库 VARCHAR(255) 列上的长度上限。 */
    private static final int MAX_NAME_LENGTH = 255;

    private static final String OWNER_NOT_FOUND_MESSAGE = "团队负责人账号不存在";

    private static final String NAME_REQUIRED_MESSAGE = "团队名称不能为空";

    private final TeamRepository teamRepository;

    private final AccountRepository accountRepository;

    public TeamService(TeamRepository teamRepository, AccountRepository accountRepository) {
        this.teamRepository = teamRepository;
        this.accountRepository = accountRepository;
    }

    /**
     * 应用内部的团队初始化入口：用已有账号作为团队负责人创建团队。
     * 账号不存在时直接失败，不写任何团队记录；团队与负责人在同一次事务内落库。
     */
    @Transactional
    public Team initializeTeam(String name, Long ownerAccountId) {
        String teamName = trimToNull(name);
        if (teamName == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, NAME_REQUIRED_MESSAGE);
        }
        if (teamName.length() > MAX_NAME_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "团队名称长度不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        if (ownerAccountId == null || accountRepository.findById(ownerAccountId).isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, OWNER_NOT_FOUND_MESSAGE);
        }

        // 本票只初始化团队与团队负责人关联；模拟业务数据标记默认 FALSE，由种子数据票按需置位。
        return teamRepository.save(new Team(teamName, ownerAccountId));
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
