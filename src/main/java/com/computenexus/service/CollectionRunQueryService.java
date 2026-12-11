package com.computenexus.service;

import com.computenexus.dto.CollectionRunListItem;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 管理员采集记录查询。调用方须先通过 {@link AdminAccessGuard}，本类只处理已获授权的查询。
 *
 * <p>分页沿用公开方案列表的约定（{@link PageQuery}）：页码从 1 开始，单页默认 20 条、最多 100 条，
 * 越界或非数字参数返回 {@code INVALID_INPUT}。
 *
 * <p>采集记录表与写入由 11、12 票负责。表落地前不存在任何记录，因此本类一律返回统一结构的空页
 * （{@code items} 为空数组、{@code totalItems} 与 {@code totalPages} 为 0），而不是 404 或错误响应；
 * 平台筛选条件按接口约定接收，待 11 票建表并接入读取后在同一入口生效。
 */
@Service
public class CollectionRunQueryService {

    /**
     * 管理员查看采集记录。
     *
     * @param platform 可选，第三方平台名称；采集记录表落地前没有可筛选的数据
     * @param page     可选，页码，从 1 开始
     * @param pageSize 可选，单页条数，1 到 100
     */
    public PageResponse<CollectionRunListItem> listCollectionRuns(String platform, String page,
                                                                 String pageSize) {
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        // 采集记录表随 11 票建立：表落地前没有可筛选的记录，平台条件与不筛选得到同样的空页。
        return new PageResponse<>(List.of(), pageQuery.page(), pageQuery.pageSize(), 0L,
                pageQuery.totalPages(0L));
    }
}
