package firefly.artifact.dto;

import java.util.List;

/**
 * 一页结果。
 *
 * @param page 页码，从 1 开始
 * @param size 每页条数
 * @param total 全部条数
 */
public record PageResponse<T>(List<T> items, int page, int size, long total) {

}
