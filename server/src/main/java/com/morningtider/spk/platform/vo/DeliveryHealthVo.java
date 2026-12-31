package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.DeliveryHealth;

/** 管理端专用，不向公开健康检查泄露项目明细。 */
public record DeliveryHealthVo(DeliveryHealth snapshot) {}
