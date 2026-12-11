package com.computenexus.service;

import com.computenexus.common.PasswordHasher;
import com.computenexus.domain.Account;
import com.computenexus.domain.Project;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembership;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.ProjectRepository;
import com.computenexus.mapper.TeamMembershipRepository;
import com.computenexus.mapper.TeamRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * 基础种子数据加载入口：写入可供 HTTP 验收使用的账号、演示团队、团队负责人关联和所属项目。
 *
 * <p>可重复加载：账号按用户名（不区分大小写）复用，团队按「名称 + 负责人」复用，项目按「名称 + 团队」复用，
 * 成员关系按「团队 + 账号」复用；重复加载只补齐缺失记录，不重复创建，也不覆盖既有记录的编号。
 * 团队名称按规格不设唯一约束，去重完全依赖本入口的复用查询。
 *
 * <p>既有数据优先：同名账号已存在时保留其密码哈希与管理员标记，演示密码只用于本次新建的账号。
 *
 * <p>整批原子：整个加载过程在一个事务内完成，任一步失败则本批写入全部回滚，不留下半套数据。
 *
 * <p>凭据处理：演示密码由调用方从外部配置传入，只经 {@link PasswordHasher} 转成哈希后落库，
 * 本类不保存、不打印明文密码，SQL 与日志中也不出现凭据。
 */
@Service
public class FoundationSeedService {

    /** 演示团队负责人账号的用户名。 */
    public static final String DEMO_OWNER_USERNAME = "demo-owner";

    /** 演示团队普通成员账号的用户名。 */
    public static final String DEMO_MEMBER_USERNAME = "demo-member";

    /** 已注册但未入队的账号用户名（个人用户，不属于任何团队），供后续验证权限与直接添加成员使用。 */
    public static final String DEMO_UNJOINED_USERNAME = "demo-unjoined";

    /** 平台管理员账号的用户名，与演示团队负责人保持独立身份。 */
    public static final String DEMO_ADMIN_USERNAME = "demo-admin";

    /** 演示团队名称。 */
    public static final String DEMO_TEAM_NAME = "演示团队";

    /** 演示团队的所属项目名称。 */
    public static final List<String> DEMO_PROJECT_NAMES = List.of("选型比价演示项目", "预算结算演示项目");

    /** 缺少演示密码时的提示：只指出配置项，不回显任何凭据。 */
    private static final String MISSING_PASSWORD_MESSAGE =
            "缺少演示账号密码：请设置配置项 computenexus.seed.demo-password（环境变量 DEMO_SEED_PASSWORD）后重试";

    private static final Logger log = LoggerFactory.getLogger(FoundationSeedService.class);

    private final AccountRepository accountRepository;

    private final TeamRepository teamRepository;

    private final TeamMembershipRepository teamMembershipRepository;

    private final ProjectRepository projectRepository;

    private final PasswordHasher passwordHasher;

    public FoundationSeedService(AccountRepository accountRepository,
                                 TeamRepository teamRepository,
                                 TeamMembershipRepository teamMembershipRepository,
                                 ProjectRepository projectRepository,
                                 PasswordHasher passwordHasher) {
        this.accountRepository = accountRepository;
        this.teamRepository = teamRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.projectRepository = projectRepository;
        this.passwordHasher = passwordHasher;
    }

    /**
     * 加载基础种子数据。可对同一数据库重复调用，结果收敛为同一套记录。
     *
     * @param demoPassword 新建演示账号使用的密码，由外部配置提供；已存在的同名账号不受影响
     * @throws IllegalStateException 未提供演示密码时，在写库前失败
     */
    @Transactional
    public void load(String demoPassword) {
        String password = requirePassword(demoPassword);

        Account owner = reuseOrCreateAccount(DEMO_OWNER_USERNAME, false, password);
        Account member = reuseOrCreateAccount(DEMO_MEMBER_USERNAME, false, password);
        reuseOrCreateAccount(DEMO_UNJOINED_USERNAME, false, password);
        // 平台管理员与团队负责人是两个独立身份：管理员标记不进入团队负责人判定。
        reuseOrCreateAccount(DEMO_ADMIN_USERNAME, true, password);

        Team team = reuseOrCreateDemoTeam(owner.getId());
        reuseOrCreateMembership(team.getId(), member.getId());
        DEMO_PROJECT_NAMES.forEach(name -> reuseOrCreateProject(team.getId(), name));

        log.info("演示种子数据已就绪：团队「{}」编号 {}，所属项目 {} 个", team.getName(), team.getId(),
                DEMO_PROJECT_NAMES.size());
    }

    /**
     * 复用同名账号；只有不存在时才按演示密码新建。既有账号的密码哈希与管理员标记一律保持原样。
     */
    private Account reuseOrCreateAccount(String username, boolean admin, String demoPassword) {
        Optional<Account> existing = accountRepository.findByUsernameIgnoreCase(username);
        if (existing.isPresent()) {
            return existing.get();
        }
        Account account = new Account(username, passwordHasher.hash(demoPassword));
        account.setAdmin(admin);
        return accountRepository.save(account);
    }

    /**
     * 复用本次种子的演示团队：按「名称 + 负责人」定位；已存在时只确保演示团队标记为 TRUE。
     */
    private Team reuseOrCreateDemoTeam(Long ownerAccountId) {
        Optional<Team> existing = teamRepository.findFirstByNameAndOwnerAccountId(DEMO_TEAM_NAME, ownerAccountId);
        if (existing.isPresent()) {
            Team team = existing.get();
            if (team.isSimulatedBusinessData()) {
                return team;
            }
            team.setSimulatedBusinessData(true);
            return teamRepository.save(team);
        }
        Team team = new Team(DEMO_TEAM_NAME, ownerAccountId);
        team.setSimulatedBusinessData(true);
        return teamRepository.save(team);
    }

    /**
     * 复用团队与账号之间已有的成员关系；不存在时才补一条有效成员关系。
     * 既有关系保持原状态与编号，不把已退出或已移除的成员重新激活。
     */
    private void reuseOrCreateMembership(Long teamId, Long memberAccountId) {
        if (teamMembershipRepository.findByTeamIdAndAccountId(teamId, memberAccountId).isPresent()) {
            return;
        }
        teamMembershipRepository.save(new TeamMembership(teamId, memberAccountId, TeamMembershipStatus.ACTIVE));
    }

    /**
     * 复用演示团队的所属项目：按「名称 + 团队」定位；不存在时才新建并写入团队归属。
     */
    private void reuseOrCreateProject(Long teamId, String name) {
        if (projectRepository.findFirstByNameAndTeamId(name, teamId).isPresent()) {
            return;
        }
        projectRepository.save(new Project(name, teamId));
    }

    private String requirePassword(String demoPassword) {
        if (demoPassword == null || demoPassword.trim().isEmpty()) {
            throw new IllegalStateException(MISSING_PASSWORD_MESSAGE);
        }
        // 与登录、注册一致：密码首尾空格不参与校验。
        return demoPassword.trim();
    }
}
