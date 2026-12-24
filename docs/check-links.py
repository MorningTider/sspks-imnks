"""离线检查本仓库手册中的 Markdown 行内链接、图片、标题锚点及导航。"""

from pathlib import Path
import re
from urllib.parse import unquote, urlsplit


ROOT = Path(__file__).resolve().parents[1]
HOME = ROOT / "README.md"


def scan(path):
    headings, links = set(), []
    fence = None
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        marker = re.match(r"^ {0,3}(`{3,}|~{3,})", line)
        if marker:
            if fence is None:
                fence = marker[1]
            elif marker[1].startswith(fence):
                fence = None
            continue
        if fence:
            continue
        title = re.match(r"^#{1,6}\s+(.+)", line)
        if title:
            slug = re.sub(r"[^\w -]", "", title[1].strip().lower()).replace(" ", "-")
            anchor, index = slug, 0
            while anchor in headings:
                index += 1
                anchor = f"{slug}-{index}"
            headings.add(anchor)
        for url in re.findall(r"\]\(([^)\s]+)\)", line):
            dest = urlsplit(url)
            if not dest.scheme and not dest.netloc:
                links.append((number, url, unquote(dest.path), unquote(dest.fragment)))
    if fence:
        raise ValueError(f"{path.relative_to(ROOT)} 有未结束的代码块")
    return headings, links


def main():
    pages = [HOME, ROOT / "README.en.md", *sorted(ROOT.glob("docs/**/*.md")),
             *sorted(ROOT.glob("examples/*/README.md"))]
    content = {page: scan(page) for page in pages}
    edges = {page: set() for page in pages}
    errors, count = [], 0
    for page, (_, links) in content.items():
        for line, url, name, anchor in links:
            count += 1
            target = (page.parent / name).resolve() if name else page
            if not target.is_relative_to(ROOT) or not target.exists():
                errors.append(f"{page.relative_to(ROOT)}:{line} 找不到 {url}")
            elif target in content:
                edges[page].add(target)
                if anchor and anchor not in content[target][0]:
                    errors.append(f"{page.relative_to(ROOT)}:{line} 标题不存在 {url}")

    seen, todo = set(), [HOME]
    while todo:
        page = todo.pop()
        seen.add(page)
        todo.extend(edges[page] - seen)
    for page in sorted(content.keys() - seen):
        errors.append(f"从 README.md 无法到达 {page.relative_to(ROOT)}")
    if errors:
        raise SystemExit("\n".join(errors))
    print(f"检查通过，共 {len(pages)} 篇文档，{count} 个本地链接。")


if __name__ == "__main__":
    main()
