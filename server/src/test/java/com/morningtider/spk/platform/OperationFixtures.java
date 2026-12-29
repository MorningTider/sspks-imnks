package com.morningtider.spk.platform;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;

/**
 * 为不启动 Spring 的客户端测试提供相互独立的运行策略。
 */
public final class OperationFixtures {

    private OperationFixtures() {}

    /**
     * 提供可替换的部署基线及生效值。
     *
     * @param dependencyBytes 本用例的归档上限
     * @return 模拟平台配置
     */
    public static PlatformSettingsService settings(long dependencyBytes) {
        PlatformSettingsService settings = mock(PlatformSettingsService.class);
        OperationsPolicy baseline = new OperationsPolicy(15,
            24,
            true,
            true,
            1073741824L,
            dependencyBytes,
            60000L,
            30000L);
        when(settings.automation()).thenReturn(AutomationSettings.defaults());
        when(settings.operationLimits()).thenReturn(baseline);
        when(settings.operations()).thenReturn(baseline);
        return settings;
    }
}
