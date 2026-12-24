package com.morningtider.spk.storage.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.repository.vo.RepositoryRetentionVo.PreviewVo;
import com.morningtider.spk.storage.dto.StorageReportDto.Thresholds;
import com.morningtider.spk.storage.service.StorageService;
import com.morningtider.spk.storage.vo.StorageReportVo;
import com.morningtider.spk.storage.vo.StorageThresholdsVo;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Pattern;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员容量盘点及告警配置，不提供文件操作。 */
@RestController
@RequestMapping("/api/admin/storage")
public class StorageController {

    @Resource
    private StorageService storage;

    /**
     * 按需盘点平台文件和工作节点。
     *
     * @return 当前盘点汇总
     */
    @GetMapping
    public Result<StorageReportVo> report() {
        return ResultUtils.success(StorageReportVo.from(storage.report()));
    }

    /**
     * 使用已保存的保留规则预览，不领取或执行清理任务。
     *
     * @param packageId 套件标识
     * @return 预计清理的版本及文件大小
     */
    @GetMapping("/preview/{packageId}")
    public Result<PreviewVo> preview(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        return ResultUtils.success(PreviewVo.from(storage.preview(packageId)));
    }

    /**
     * 修改容量告警设置。
     *
     * @param data 新设置
     * @param principal 登录管理员
     * @return 最新设置及修订号
     */
    @PutMapping("/thresholds")
    public Result<StorageThresholdsVo> save(@RequestBody StorageThresholdsVo data,
        Principal principal) {
        Thresholds saved = storage.save(new Thresholds(data.volumeGib(), data.workerGib(), data.revision()),
            principal.getName());
        return ResultUtils.success(new StorageThresholdsVo(saved.volumeGib(),
                saved.workerGib(),
                saved.revision()));
    }
}
