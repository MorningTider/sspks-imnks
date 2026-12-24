package com.morningtider.spk.storage.mapper;

import com.morningtider.spk.storage.entity.StorageRows.Limits;
import com.morningtider.spk.storage.entity.StorageRows.Logs;
import com.morningtider.spk.storage.entity.StorageRows.Owner;
import com.morningtider.spk.storage.entity.StorageRows.Retention;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 数据库内取长度和所属项目，将大字段留在 SQLite。 */
@Mapper
public interface StorageMapper {
    /** @return 已保存的阈值，未设置时为空 */
    Limits limits();

    /**
     * 仅当修订一致时保存。
     *
     * @param limits 当前修订和新阈值
     * @param user 操作账号
     * @return 成功保存的行数
     */
    int save(@Param("limits") Limits limits, @Param("user") String user);

    /** @return SQLite 当前主库的真实路径，限服务内部使用 */
    String database();

    /** @return 按文件归并后的归属信息 */
    List<Owner> owners();

    /**
     * 汇总构建尝试及实时输出。
     *
     * @param cutoff 日志过期时间界限
     * @return 项目与执行节点的日志占用
     */
    List<Logs> logs(@Param("cutoff") String cutoff);

    /** @return 现存套件的保留设置及上一轮清理证据 */
    List<Retention> retention();
}
