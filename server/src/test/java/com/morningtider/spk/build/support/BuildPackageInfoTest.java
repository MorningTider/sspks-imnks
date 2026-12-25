package com.morningtider.spk.build.support;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.build.exception.BuildException;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 推荐依赖在保存组包修订时应与发布检查使用相同的语法。
 */
class BuildPackageInfoTest {

    @Test
    void recommendedDependenciesAreCheckedWhenSaving() {
        for (String field : new String[] {
            "",
            "Lib >= 1_2:Other",
            "Service<=2.3-4",
            "Lib:".repeat(127) + "Lib",
        }) {
            BuildPackageInfo.validateDsmPresentation(Map.of("sspks_recommend_packages", field));
        }
        for (String field : new String[] {
            "..",
            "a::b",
            "Lib>=3..4",
            "Lib:",
            "Lib!=1",
            "Lib:".repeat(128) + "Lib",
        }) {
            assertThrows(BuildException.class,
                () ->
                    BuildPackageInfo.validateDsmPresentation(Map.of("sspks_recommend_packages", field)),
                field);
        }
    }
}
