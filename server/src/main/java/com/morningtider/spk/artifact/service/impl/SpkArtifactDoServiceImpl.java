package com.morningtider.spk.artifact.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.service.SpkArtifactDoService;
import org.springframework.stereotype.Service;

/**
 * 基于 MyBatis-Plus 的安装包数据服务实现。
 */
@Service
public class SpkArtifactDoServiceImpl
    extends ServiceImpl<SpkArtifactMapper, SpkArtifactDo>
    implements SpkArtifactDoService {}
