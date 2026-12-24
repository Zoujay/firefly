package firefly.query.dto;

import java.util.List;

/**
 * 分页列表的响应，与制品库服务的分页相同。
 *
 * @param page 页码，从 1 开始
 * @param total 符合条件的总数；页码超出范围时 items 是空的，total 仍然是总数
 */
public record PageResponse<T>(List<T> items, int page, int size, long total) {

}
