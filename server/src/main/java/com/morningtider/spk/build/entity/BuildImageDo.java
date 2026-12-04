package com.morningtider.spk.build.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 构建节点的固定镜像缓存任务。
 */
@Data
@TableName("spk_build_image_preparations")
public class BuildImageDo {

    private String id;
    private String image;
    private String state;
    private String actualImageId;
    private String failure;
    private long updatedAt;
    private String leaseId;
}
