package com.computenexus.service;

import com.computenexus.domain.CollectionRun;
import com.computenexus.dto.CollectionRunListItem;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.CollectionRunRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 管理员采集记录查询。调用方须先通过 {@link AdminAccessGuard}，本类只处理已获授权的查询。
 *
 * <p>分页沿用公开方案列表的约定（{@link PageQuery}）：页码从 1 开始，单页默认 20 条、最多 100 条，
 * 越界或非数字参数返回 {@code INVALID_INPUT}。
 *
 * <p>11 票起采集记录表落地并写入成功采集记录，本类改为真实读取：按记录时间倒序、
 * 同时间按编号倒序返回，保证结果稳定可复现。第三方平台筛选按平台名称精确匹配，
 * 未知平台名返回空页而不是错误（本接口的业务错误只有 {@code INVALID_INPUT}）。
 * 管理员权限、平台筛选与分页约定延续 2-2 的接口契约。
 */
@Service
public class CollectionRunQueryService {

    private final CollectionRunRepository collectionRunRepository;

    public CollectionRunQueryService(CollectionRunRepository collectionRunRepository) {
        this.collectionRunRepository = collectionRunRepository;
    }

    /**
     * 管理员查看采集记录。
     *
     * @param platform 可选，第三方平台名称；空白视为未筛选
     * @param page     可选，页码，从 1 开始
     * @param pageSize 可选，单页条数，1 到 100
     */
    public PageResponse<CollectionRunListItem> listCollectionRuns(String platform, String page,
                                                                 String pageSize) {
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        String platformName = platform == null || platform.isBlank() ? null : platform.trim();

        long totalItems = collectionRunRepository.count(platformName);
        List<CollectionRunListItem> items = collectionRunRepository
                .findPage(platformName, pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(this::toItem)
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    /**
     * 列表项映射：状态返回 {@link CollectionRunStatus} 名称；成功采集不写原因，
     * 响应体按 {@code NON_NULL} 省略该字段。
     */
    private CollectionRunListItem toItem(CollectionRun run) {
        return new CollectionRunListItem(run.getId(), run.getPlatformName(), run.getRecordedAt(),
                run.getStatus().name(), run.getReason(), run.getOfferId());
    }
}
