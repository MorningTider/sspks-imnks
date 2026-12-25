package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.support.BuildAttemptLogCodec;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.WorkflowLogMatch;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper.LogFilter;
import com.morningtider.spk.upstream.service.WorkflowLogSearchService;
import jakarta.annotation.Resource;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

/** 使用数据库筛选与分页，并在查询连接中读取压缩日志。 */
@Service
public class WorkflowLogSearchServiceImpl implements WorkflowLogSearchService {

    private static final String FUNCTION = "spk_build_log_match";

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private WorkflowLogSearchMapper logs;

    @Resource
    private BuildAttemptLogCodec codec;

    @Override
    @Transactional(readOnly = true)
    public ListPage<WorkflowLogMatch> search(LogFilter filter,
        int page,
        int size) {
        if ((filter.suppressSecrets() &&
                (filter.projectId() == null || filter.projectId().isBlank())) ||
            filter.keyword() == null ||
            filter.keyword().isBlank() ||
            filter.keyword().length() > 240) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOG_SEARCH_INPUT);
        }
        return jdbc.execute((ConnectionCallback<ListPage<WorkflowLogMatch>>) connection -> {
                SQLiteConnection raw = connection.unwrap(SQLiteConnection.class);
                Map<String, String> matches = new HashMap<>();
                Function.create(raw,
                    FUNCTION,
                    new Function() {
                        @Override
                        protected void xFunc() throws SQLException {
                            String key = value_text(0);
                            String attempt = value_text(1);
                            String content = value_text(2);
                            String keyword = value_text(3);
                            String snippet;
                            if (attempt == null) {
                                snippet = codec.searchSnippet(null,
                                    content,
                                    keyword,
                                    filter.suppressSecrets());
                            } else {
                                if (!matches.containsKey(key)) {
                                    matches.put(key,
                                        codec.searchSnippet(attempt,
                                            content,
                                            keyword,
                                            filter.suppressSecrets()));
                                }
                                snippet = matches.get(key);
                            }
                            if (snippet == null) result();
                            else result(snippet);
                        }
                    },
                    4,
                    Function.FLAG_DETERMINISTIC);
                try {
                    return ListPage.read(page,
                        size,
                        logs.count(filter),
                        (offset, limit) -> logs.page(filter, offset, limit));
                } finally {
                    Function.destroy(raw, FUNCTION, 4);
                }
            });
    }
}
