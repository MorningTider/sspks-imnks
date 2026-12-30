package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.vo.UpstreamResourceVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工作台中的共享上游资源。 */
@RestController
@RequestMapping("/api/admin/upstream/resources")
public class UpstreamResourceController {

    @Resource
    private UpstreamResourceService resources;

    /** 按关键词和类型分页查询资源。 */
    @GetMapping
    public Result<ListPage<UpstreamResourceVo>> page(@RequestParam(required = false) String keyword,
        @RequestParam(required = false) Type type,
        @RequestParam(defaultValue = "false") boolean archived,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(resources
                .page(keyword, type, archived, page, pageSize)
                .map(UpstreamResourceVo::from));
    }

    /** 新建一项可复用资源。 */
    @PostMapping
    public Result<UpstreamResourceVo> create(@RequestBody UpstreamResourceVo.Save request) {
        return ResultUtils.success(UpstreamResourceVo.from(resources.save(null,
                    null,
                    request.name(),
                    request.type(),
                    request.location())));
    }

    /** 保存新的资源修订。 */
    @PutMapping("/{id}")
    public Result<UpstreamResourceVo> save(@PathVariable String id,
        @RequestBody UpstreamResourceVo.Save request) {
        return ResultUtils.success(UpstreamResourceVo.from(resources.save(id,
                    request.previousRevisionId(),
                    request.name(),
                    request.type(),
                    request.location())));
    }

    /**
     * 手动检查正式版 SPK，沿用原有的取件、校验和修订冲突规则。
     *
     * @param id 资源标识
     * @param revision 当前修订标识
     * @return 通过检查的资源
     */
    @PostMapping("/{id}/refresh")
    public Result<UpstreamResourceVo> refresh(@PathVariable String id,
        @RequestParam String revision) {
        return ResultUtils.success(UpstreamResourceVo.from(resources.refresh(id, revision)));
    }

    /** 从新增绑定的候选中移除资源，保留历史修订。 */
    @PostMapping("/{id}/archive")
    public Result<Void> archive(@PathVariable String id,
        @RequestParam String revision) {
        resources.archive(id, revision);
        return ResultUtils.success();
    }

    /**
     * 永久删除未被引用的资源配置，保留对应的安装包和文件。
     *
     * @param id 资源标识
     * @param revision 用户确认删除时看到的最新修订标识
     * @return 删除成功的空响应
     */
    // prettier-ignore
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id
            , @RequestParam String revision) {
        resources.delete(id, revision);
        return ResultUtils.success();
    }
}
