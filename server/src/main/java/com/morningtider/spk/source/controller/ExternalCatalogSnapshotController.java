package com.morningtider.spk.source.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.ExternalCatalogSnapshotService;
import com.morningtider.spk.source.service.ExternalCatalogSnapshotService.Entry;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 套件源目录的短期查询快照。 */
@RestController
@RequestMapping("/api/admin/sources/catalog-pages")
public class ExternalCatalogSnapshotController {

    @Resource
    private ExternalCatalogSnapshotService snapshots;

    /** 读取已配置源的默认目录或指定目标矩阵。 */
    @PostMapping("/saved/{sourceId}")
    public Result<String> saved(Principal principal,
        @PathVariable String sourceId,
        @RequestBody(required = false) List<ExternalCatalogTargetDto> targets) {
        return ResultUtils.success(snapshots.saved(principal.getName(), sourceId, targets));
    }

    /** 读取临时配置的目录并创建短期快照。 */
    @PostMapping("/temporary")
    public Result<String> temporary(Principal principal,
        @RequestParam String url,
        @RequestParam String firmware,
        @RequestParam(required = false) String model) {
        return ResultUtils.success(snapshots.temporary(principal.getName(), url, firmware, model));
    }

    /** 从上传的 DSM 目录建立可查询快照。 */
    @PostMapping("/upload")
    public Result<String> upload(Principal principal,
        @RequestParam MultipartFile catalog) throws IOException {
        if (catalog.getSize() > 2 * 1024 * 1024) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
        return ResultUtils.success(snapshots.upload(principal.getName(), catalog.getBytes()));
    }

    /** 分页查询快照中的套件。 */
    @GetMapping("/{id}")
    public Result<ListPage<Entry>> page(Principal principal,
        @PathVariable String id,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(snapshots.page(principal.getName(), id, keyword, page, pageSize));
    }

    /** 导入选定套件时取回原始目录，以验证条目及原索引。 */
    @GetMapping("/{id}/file")
    public Result<byte[]> file(Principal principal, @PathVariable String id) {
        return ResultUtils.success(snapshots.raw(principal.getName(), id));
    }
}
