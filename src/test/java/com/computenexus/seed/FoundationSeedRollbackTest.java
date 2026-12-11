package com.computenexus.seed;

import com.computenexus.domain.Team;
import com.computenexus.mapper.TeamRepository;
import com.computenexus.service.FoundationSeedService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

/**
 * 种子写入中途失败时的回滚行为：整批数据要么全部落库，要么一条都不留。
 * 通过让团队写入抛出数据完整性异常注入失败，账号在本批中先于团队写入，可直接检验是否被回滚。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed-rollback;DB_CLOSE_DELAY=-1;MODE=MySQL")
class FoundationSeedRollbackTest {

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private TeamRepository teamRepository;

    @Test
    void failureWhileWritingTeamRollsBackWholeBatch() {
        given(teamRepository.findFirstByNameAndOwnerAccountId(anyString(), anyLong())).willReturn(Optional.empty());
        given(teamRepository.save(any(Team.class)))
                .willThrow(new DataIntegrityViolationException("模拟种子团队写入失败"));

        assertThatThrownBy(() -> foundationSeedService.load(SeedFixtures.DEMO_PASSWORD))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 失败前已写入的账号必须随本批回滚，不留下半套数据。
        assertThat(SeedFixtures.count(jdbcTemplate, "account")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "project")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team_membership")).isZero();
    }
}
