package com.morningtider.spk.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.scheduling.UpstreamCheckScheduler;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UpstreamCheckSchedulerTest {

    @Test
    void continuesAfterProjectFailureButStopsWhenGithubRateLimits() {
        List<String> checked = new ArrayList<>();
        UpstreamProjectService projects = new UpstreamProjectService() {
            @Override
            public List<UpstreamProjectDto> list() {
                return List.of("offline", "working", "limited", "later")
                    .stream()
                    .map(id ->
                        new UpstreamProjectDto(
                            id,
                            id,
                            "https://github.com/example/demo",
                            "RELEASE",
                            "",
                            ""
                        )
                    )
                    .toList();
            }

            @Override
            public UpstreamCheckDto check(String id) {
                checked.add(id);
                return switch (id) {
                    case "offline" -> throw new ServiceException(
                        PlatformErrorCode.UPSTREAM_UNAVAILABLE
                    );
                    case "limited" -> throw new ServiceException(
                        PlatformErrorCode.UPSTREAM_RATE_LIMITED
                    );
                    default -> new UpstreamCheckDto(
                        new UpstreamCandidateDto("RELEASE", null, null),
                        "NO_CANDIDATE",
                        null
                    );
                };
            }

            @Override
            public UpstreamProjectDto save(
                String id,
                UpstreamProjectDto draft
            ) {
                throw new AssertionError("调度不得修改项目配置");
            }

            @Override
            public List<UpstreamFailureDto> recentFailures(String id) {
                throw new AssertionError("调度不需要读取历史");
            }

            @Override
            public UpstreamCheckDto latestCheck(String id) {
                throw new AssertionError("调度必须执行新查询");
            }
        };
        UpstreamCheckScheduler scheduler = new UpstreamCheckScheduler();
        ReflectionTestUtils.setField(scheduler, "projects", projects);

        scheduler.checkProjects();

        assertEquals(List.of("offline", "working", "limited"), checked);
    }
}
