package com.computenexus.mapper;

import com.computenexus.domain.Account;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 账号仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface AccountRepository extends CrudRepository<Account, Long> {

    /**
     * 按用户名不区分大小写查询账号，用于注册前判重。
     */
    @Query("SELECT id, username, password_hash, is_admin FROM account WHERE UPPER(username) = UPPER(:username)")
    Optional<Account> findByUsernameIgnoreCase(@Param("username") String username);
}
