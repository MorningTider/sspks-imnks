package com.morningtider.spk.portable.mapper;

import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.Template;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 模板只追加版本，导入草稿与活动工作流分表保存。
 */
@Mapper
public interface WorkflowLibraryMapper {
    /**
     * 在前一版本仍为最新版本时追加声明。
     *
     * @param item 待保存的记录
     * @param content 声明文件正文
     * @return 写入的行数
     */
    int publish(@Param("item") Template item, @Param("content") String content);

    /**
     * 按名称或说明查找所有版本。
     *
     * @param keyword 名称或说明中的关键词
     * @return 匹配的全部模板版本
     */
    List<Template> templates(@Param("keyword") String keyword);

    /**
     * 按版本标识查询规范化的声明。
     *
     * @param id 指定版本或草稿的标识
     * @return 指定模板版本的声明
     */
    String template(@Param("id") String id);

    /**
     * 查询是否有成功准备该镜像的记录，不向 Worker 下发任务。
     *
     * @param image 镜像摘要引用
     * @return 是否有准备成功的记录
     */
    boolean cached(@Param("image") String image);

    /**
     * 写入经过重新绑定的独立草稿。
     *
     * @param item 待保存的记录
     * @param workflow 待处理的工作流
     * @param context 目标项目环境摘要
     * @return 写入的行数
     */
    int save(@Param("item") Draft item,
        @Param("workflow") String workflow,
        @Param("context") String context);

    /**
     * 查询目标项目的草稿概要。
     *
     * @param project 上游项目
     * @return 独立草稿概要
     */
    List<Draft> drafts(@Param("project") String project);

    /**
     * 查找指定草稿摘要。
     *
     * @param id 指定版本或草稿的标识
     * @return 指定草稿
     */
    Draft draft(@Param("id") String id);

    /**
     * 仅在目标环境仍匹配时读取待校验工作流。
     *
     * @param id 指定版本或草稿的标识
     * @param context 目标项目环境摘要
     * @return 配置匹配时返回工作流正文
     */
    String workflow(@Param("id") String id, @Param("context") String context);
}
