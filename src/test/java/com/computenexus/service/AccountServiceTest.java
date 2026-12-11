package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.PasswordHasher;
import com.computenexus.domain.Account;
import com.computenexus.dto.RegisterRequest;
import com.computenexus.mapper.AccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 账号服务单元测试：覆盖数据库唯一约束兜底分支（DuplicateKeyException → 409 CONFLICT）。
 * 该分支在真实并发下才与预查询判重错开，集成测试难以确定性触发，故用 Mockito 直接覆盖。
 */
class AccountServiceTest {

    @Test
    void duplicateKeyFromUniqueConstraintIsConvertedToConflict() {
        AccountRepository repository = mock(AccountRepository.class);
        PasswordHasher passwordHasher = mock(PasswordHasher.class);

        // 预查询判重未命中，但 save 时数据库唯一约束兜底抛出 DuplicateKeyException。
        when(repository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(passwordHasher.hash(anyString())).thenReturn("pbkdf2sha256:600000:c2FsdA==:aGFzaA==");
        when(repository.save(any(Account.class))).thenThrow(new DuplicateKeyException("unique constraint violation"));

        AccountService service = new AccountService(repository, passwordHasher);

        RegisterRequest request = new RegisterRequest();
        request.setUsername("alice");
        request.setPassword("S3cret!Pass");

        assertThatThrownBy(() -> service.register(request))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(biz.getMessage()).isEqualTo("用户名已存在");
                });
    }
}
