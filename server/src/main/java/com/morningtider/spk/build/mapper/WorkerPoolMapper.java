package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.entity.WorkerPoolDo.Credential;
import com.morningtider.spk.build.entity.WorkerPoolDo.Event;
import com.morningtider.spk.build.entity.WorkerPoolDo.Instance;
import com.morningtider.spk.build.entity.WorkerPoolDo.Trend;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 调度写入与构建领取共用 SQLite 队列事务。 */
@Mapper
public interface WorkerPoolMapper {
    /** 首次接入时将管理账号绑定到唯一主机。 */
    int register(@Param("pool") String pool,
        @Param("host") String host,
        @Param("now") long now);
    /** 仅在新建主机时初始化伸缩专属状态。 */
    void setup(String pool);
    /** 保存新增的弹性及缓存选项。 */
    void tune(WorkerPoolDo pool);
    /** 同步主机统计，不覆盖领取事务的排队计数。 */
    void counters(WorkerPoolDo pool);
    /** 复用本次构建领取的排队时间。 */
    void queueTime(@Param("name") String name,
        @Param("attempt") String attempt);
    /** 进程数或繁忙数变化时立即记录，其余时间按分钟采样。 */
    int sample(@Param("pool") String pool, @Param("point") Trend point);
    /** 每台主机保留最近六十条资源样本。 */
    void trimTrend(String pool);
    /** 返回按时间升序排列的样本。 */
    List<Trend> trend(String pool);
    /** 按管理账号读取。 */
    WorkerPoolDo find(String pool);
    /** 查看所有主机。 */
    List<WorkerPoolDo> all();
    /** 乐观更新管理员策略。 */
    int save(WorkerPoolDo pool);
    /** 调度心跳只更新运行状态。 */
    void observe(WorkerPoolDo pool);
    /** 读取当前实例，不包含已销毁的历史记录。 */
    List<Instance> instances(String pool);
    /** 仅认证时读取单个实例的哈希。 */
    Credential credential(String name);
    /** 绑定首次启动的凭证，不允许替换在线实例。 */
    int provision(@Param("pool") String pool,
        @Param("name") String name,
        @Param("hash") String hash,
        @Param("now") long now);
    /** 仅已签发的动态账号可在绑定的在线主机上领取新任务。 */
    boolean accepting(@Param("name") String name,
        @Param("host") String host,
        @Param("since") long since);
    /** 已由其他主机申请，等待实例启动领取的短期任务标识。 */
    Set<String> intents(long since);
    /** 创建无凭证的实例申请。 */
    void create(@Param("pool") String pool,
        @Param("name") String name,
        @Param("now") long now,
        @Param("intent") String intent);
    /** 记录失败次数及下次可尝试时间。 */
    void backoff(@Param("name") String name,
        @Param("failures") int failures,
        @Param("retryAt") long retryAt,
        @Param("replacement") boolean replacement);
    /** 确认没有进程和有效租约后撤销旧凭证并释放启动预约。 */
    void invalidate(String name);
    /** 开始稳定期观察。 */
    void started(@Param("name") String name, @Param("now") long now);
    /** 稳定运行后清零连续失败次数。 */
    void stable(String name);
    /** 记录排空起点。 */
    void draining(@Param("name") String name, @Param("now") long now);
    /** 长时间排空告警去重。 */
    void warn(String name);
    /** 记录实测 PID 和最后的繁忙时间。 */
    void report(@Param("name") String name,
        @Param("pid") Integer pid,
        @Param("busy") boolean busy,
        @Param("now") long now);
    /** 快速任务可能在两次管理心跳之间完成，领取时也要重置空闲计时。 */
    void claimed(@Param("name") String name, @Param("now") long now);
    /** 先停止派发，不中断续租。 */
    void retire(String name);
    /** 主机确认退出且已无租约时移除实例和凭证。 */
    void destroy(String name);
    /** 保存事件，不记录任何密钥。 */
    void event(@Param("pool") String pool,
        @Param("at") long at,
        @Param("action") String action,
        @Param("detail") String detail);
    /** 控制每台主机的历史总量。 */
    void trim(String pool);
    /** 返回近期调度变化。 */
    List<Event> events(String pool);
}
