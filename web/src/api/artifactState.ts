export function stateLabel(state: string) {
    return (
        (
            {
                DRAFT: "草稿",
                VERIFICATION_ONLY: "仅验证",
                APPROVED: "已审核",
                PUBLISHED: "已发布",
                UNLISTED: "已下架",
                WITHDRAWN: "已撤回",
                ARCHIVED: "已归档",
                PURGING: "待清理重试",
                DELETING: "待删除重试",
                PURGED: "文件已清理",
            } as Record<string, string>
        )[state] || state
    );
}
