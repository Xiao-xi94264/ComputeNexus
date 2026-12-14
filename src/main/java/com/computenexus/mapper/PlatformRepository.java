package com.computenexus.mapper;

import com.computenexus.domain.Platform;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 第三方平台仓储。Spring Data JDBC 的 Repository 接口，表结构由 V6 迁移建立。
 *
 * <p>只提供本票需要的判重与写入：按来源链接读取既有记录，以及保存新登记的平台。
 * 平台改名、调整报价有效期等维护入口由后续票在本类旁补充。
 */
public interface PlatformRepository extends CrudRepository<Platform, Long> {

    /**
     * 按来源链接查询平台，用于登记前判重。来源链接在库内唯一。
     */
    @Query("SELECT id, name, source_url, quote_validity_hours, mainland_china_verified FROM platform WHERE source_url = :sourceUrl")
    Optional<Platform> findBySourceUrl(@Param("sourceUrl") String sourceUrl);

    @Modifying
    @Query("UPDATE platform SET mainland_china_verified = :verified WHERE id = :platformId")
    void updateMainlandChinaVerification(@Param("platformId") long platformId, @Param("verified") boolean verified);

    @Modifying
    @Query("UPDATE platform SET quote_validity_hours = :hours WHERE id = :platformId")
    void updateQuoteValidityHours(@Param("platformId") long platformId, @Param("hours") int hours);
}
