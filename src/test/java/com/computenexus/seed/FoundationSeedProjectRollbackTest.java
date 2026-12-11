package com.computenexus.seed;

import com.computenexus.domain.Project;
import com.computenexus.mapper.ProjectRepository;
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
 * 种子写入后段（项目）失败时的回滚行为。
 * 与团队阶段失败互补：此处账号、团队与成员关系都已写入，失败点在项目，用来确认整批仍然全部回滚。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed-project-rollback;DB_CLOSE_DELAY=-1;MODE=MySQL")
class FoundationSeedProjectRollbackTest {

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private ProjectRepository projectRepository;

    @Test
    void failureWhileWritingProjectRollsBackAccountsTeamAndMembership() {
        given(projectRepository.findFirstByNameAndTeamId(anyString(), anyLong())).willReturn(Optional.empty());
        given(projectRepository.save(any(Project.class)))
                .willThrow(new DataIntegrityViolationException("模拟种子项目写入失败"));

        assertThatThrownBy(() -> foundationSeedService.load(SeedFixtures.DEMO_PASSWORD))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 失败前写入的账号、团队和成员关系必须一并回滚。
        assertThat(SeedFixtures.count(jdbcTemplate, "account")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team_membership")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "project")).isZero();
    }
}
