package com.morningtider.spk.common.vo;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 保存数据库分页查询的行和页码。 */
public record ListPage<T>(List<T> items, long total, int page, int pageSize) {
    /**
     * 将页码约束在查询结果范围内，再按数据库偏移量读取当前页。
     *
     * @param requested 请求页码
     * @param size 请求页大小
     * @param total 数据库匹配行数
     * @param load 使用偏移量和页大小读取数据库的函数
     * @return 当前页
     */
    public static <T> ListPage<T> read(int requested,
        int size,
        long total,
        BiFunction<Long, Integer, List<T>> load) {
        int limit = Math.max(1, Math.min(size, 100));
        int current = (int) Math.max(1,
            Math.min(requested, (total + limit - 1) / limit));
        return new ListPage<>(total == 0
                ? List.of()
                : load.apply((long) (current - 1) * limit, limit),
            total,
            current,
            limit);
    }

    /** 转换页面行的显示结构，保留页码及总数。 */
    public <R> ListPage<R> map(Function<T, R> convert) {
        return new ListPage<>(items.stream().map(convert).toList(),
            total,
            page,
            pageSize);
    }
}
