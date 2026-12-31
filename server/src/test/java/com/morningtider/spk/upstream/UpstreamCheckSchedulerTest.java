package com.morningtider.spk.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper.ScheduleRow;
import com.morningtider.spk.upstream.scheduling.UpstreamCheckScheduler;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.impl.UpstreamWorkflowServiceImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UpstreamCheckSchedulerTest {

    @Test
    void continuesWithIndependentGitWhenGithubRateLimits() {
        List<String> checked = java.util.Collections.synchronizedList(new ArrayList<>());
        UpstreamProjectService projects = new UpstreamProjectService() {
            @Override
            public void delete(String id, boolean purgeHistory) {
                throw new UnsupportedOperationException();
            }

            @Override
            public UpstreamCandidateDto preview(UpstreamProjectDto draft) {
                throw new AssertionError("定时检测应读取已保存的项目配置");
            }

            @Override
            public UpstreamProjectDto read(String id) {
                throw new AssertionError("轮询已加载项目列表");
            }

            @Override
            public List<UpstreamProjectDto> list() {
                return List.of("offline",
                    "not-due",
                    "working",
                    "limited",
                    "later")
                    .stream()
                    .map(id ->
                        new UpstreamProjectDto(id,
                            id,
                            "later".equals(id)
                                ? "https://git.example.org/example/demo"
                                : "https://github.com/example/demo",
                            "later".equals(id) ? "BRANCH" : "RELEASE",
                            "",
                            "",
                            null,
                            "NATIVE_PREFERRED",
                            false,
                            "",
                            "",
                            null))
                    .toList();
            }

            @Override
            public ListPage<UpstreamProjectDto> page(int page,
                int size,
                String keyword,
                String source,
                String policy,
                String kind) {
                throw new AssertionError("调度不需要读取工作台列表");
            }

            @Override
            public ListPage<ScheduleRow> schedules(int page,
                int size,
                String keyword,
                String status,
                String projectId,
                boolean platformEnabled,
                String platformZone,
                Long platformNext) {
                throw new AssertionError("调度不需要读取工作台列表");
            }

            @Override
            public UpstreamCheckDto check(String id, BooleanSupplier current) {
                checked.add(id);
                return switch (id) {
                    case "offline" -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    case "limited" -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED);
                    default -> new UpstreamCheckDto(new UpstreamCandidateDto("RELEASE", null, null),
                        "NO_CANDIDATE",
                        null);
                };
            }

            @Override
            public UpstreamProjectDto save(String id,
                UpstreamProjectDto draft) {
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
        ReflectionTestUtils.setField(scheduler,
            "workflows",
            new UpstreamWorkflowServiceImpl() {
                @Override
                public boolean checkPlatformSchedule(String id, long now) {
                    return false;
                }
            });

        ReflectionTestUtils.setField(scheduler,
            "upstreamScheduleService",
            new UpstreamScheduleService() {
                @Override
                public Schedule schedule(String id) {
                    throw new AssertionError("调度只需要领取检测");
                }

                @Override
                public int setInterval(String id, int minutes) {
                    throw new AssertionError("调度不得修改周期");
                }

                @Override
                public boolean claim(String id, long now) {
                    return !"not-due".equals(id);
                }
            });

        scheduler.checkProjects();

        assertEquals(List.of("later", "limited", "offline", "working"),
            checked.stream().sorted().toList());
    }
}
