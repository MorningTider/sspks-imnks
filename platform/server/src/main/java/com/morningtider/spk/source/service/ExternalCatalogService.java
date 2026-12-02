package com.morningtider.spk.source.service;

import com.morningtider.spk.source.dto.ExternalPackageDto;
import java.io.InputStream;
import java.util.List;

/**
 * 读取第三方 DSM 套件源目录。
 */
public interface ExternalCatalogService {
    /**
     * 解析 DSM 目录并校验套件声明。
     *
     * @param input 目录响应输入流
     * @return 套件声明列表
     */
    List<ExternalPackageDto> preview(InputStream input);
}
