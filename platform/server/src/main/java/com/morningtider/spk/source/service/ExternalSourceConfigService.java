package com.morningtider.spk.source.service;

import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import java.util.List;

/**
 * 管理可反复查询的第三方套件源。
 */
public interface ExternalSourceConfigService {
    /**
     * 列出已保存的套件源。
     *
     * @return 套件源配置
     */
    List<ExternalSourceConfigDto> list();

    /**
     * 校验并保存套件源配置。
     *
     * @param id 已保存的套件源标识，新建时为空
     * @param config 待保存的配置
     * @return 保存后的套件源配置
     */
    ExternalSourceConfigDto save(String id, ExternalSourceConfigDto config);
}
