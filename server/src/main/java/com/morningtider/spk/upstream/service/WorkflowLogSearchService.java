package com.morningtider.spk.upstream.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.WorkflowLogMatch;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper.LogFilter;

/** 跨运行搜索已保存日志和完整构建归档。 */
public interface WorkflowLogSearchService {
    /** 返回匹配日志及所在运行或构建尝试。 */
    ListPage<WorkflowLogMatch> search(LogFilter filter, int page, int size);
}
