package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import java.util.List;

/**
 * 制品原始来源和近期重复提交记录，历史缺失时不猜测首次来源。
 */
public record SpkOriginVo(boolean known, List<SpkOriginSnapshot> events) {}
