"""从中英文首页检查本地文档、章节导航、图片、标题和命令中的仓库路径。"""
from collections import defaultdict
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[2]
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")
CODE = re.compile(r"(`+).+?\1")
INLINE = re.compile(r'\]\(\s*(<[^>]+>|(?:[^()\s]|\([^()]*\))+)(?:\s+["\'][^"\']*["\'])?\s*\)')
DEFINITION = re.compile(r"^\s{0,3}\[([^\]]+)\]:\s*(<[^>]+>|\S+)")
REFERENCE = re.compile(r"\[([^\[\]]+)\]\[([^\]]*)\]")
HTML = re.compile(r'<(?:img|a)\s+[^>]*?(?:href|src)=["\']([^"\']+)["\']', re.I)
SCRIPT = re.compile(r"(?<![\w./-])(?:\./)?(?:deploy|tools|worker|web|server)/"
                    r"[\w./-]+\.(?:py|sh|mjs|command|conf|service|timer|xml)(?![\w.-])")


def pages(root):
    yield from (root / name for name in ("README.md", "README.en.md", "AGENTS.md"))
    for folder in ("docs", "examples"):
        yield from sorted((root / folder).rglob("*.md"))
    for module in ("server", "web", "worker", "deploy", "tools", "tools/docs"):
        yield from sorted((root / module).glob("*.md"))


def scan(path):
    headings, links, commands, references, errors = set(), [], [], set(), []
    fence = None
    uses = []
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        marker = FENCE.match(line)
        if fence:
            if marker and marker[1].startswith(fence) and not marker[2].strip():
                fence = None
            elif shell:
                commands.extend((number, name) for name in SCRIPT.findall(line))
            continue
        if marker:
            fence, language = marker.groups()
            shell = language.strip() in ("sh", "bash", "zsh", "shell", "console")
            continue
        title = re.match(r"^ {0,3}#{1,6}\s+(.+)", line)
        if title:
            slug = re.sub(r"[^\w -]", "", title[1].strip().lower()).replace(" ", "-")
            anchor, index = slug, 0
            while anchor in headings:
                index += 1
                anchor = f"{slug}-{index}"
            headings.add(anchor)
        for span in CODE.finditer(line):
            commands.extend((number, name) for name in SCRIPT.findall(span[0]))
        line = CODE.sub("⋯", line)
        definition = DEFINITION.match(line)
        if definition:
            references.add(definition[1].casefold())
            links.append((number, definition[2].strip("<>")))
        uses.extend((number, (key or title).casefold()) for title, key in REFERENCE.findall(line))
        links.extend((number, url.strip("<>")) for url in INLINE.findall(line) + HTML.findall(line))
        if "]()" in line:
            errors.append((number, "链接地址为空"))
    if fence:
        errors.append((number, "有未结束的代码块"))
    errors.extend((n, f"缺少引用定义 [{key}]") for n, key in uses if key not in references)
    return headings, links, commands, errors


def reachable(start, edges):
    seen, todo = set(), [start]
    while todo:
        page = todo.pop()
        if page in seen:
            continue
        seen.add(page)
        todo.extend(edges[page] - seen)
    return seen


def check(root):
    root = root.resolve()
    content, edges, errors = {}, defaultdict(set), []
    count = commands = 0
    for page in pages(root):
        if not page.is_file() or not page.resolve().is_relative_to(root):
            errors.append(f"文档不存在或越界 {page.relative_to(root)}")
            continue
        content[page] = scan(page)
    for page, (_, links, paths, findings) in content.items():
        name = page.relative_to(root)
        errors.extend(f"{name}:{n} {problem}" for n, problem in findings)
        for line, item in paths:
            commands += 1
            target = (root / item).resolve()
            if not target.is_relative_to(root) or not target.is_file():
                errors.append(f"{name}:{line} 命令路径不存在 {item}")
        for line, url in links:
            try:
                dest = urlsplit(url)
            except ValueError:
                errors.append(f"{name}:{line} 链接格式错误 {url}")
                continue
            if dest.scheme or dest.netloc:
                continue
            count += 1
            target = (page.parent / unquote(dest.path)).resolve() if dest.path else page
            if not target.is_relative_to(root) or not target.exists():
                errors.append(f"{name}:{line} 找不到本地链接 {url}")
                continue
            if target.is_dir() and target / "README.md" in content:
                target /= "README.md"
            if target in content:
                edges[page].add(target)
                if dest.fragment and unquote(dest.fragment) not in content[target][0]:
                    errors.append(f"{name}:{line} 标题不存在 {url}")
    for start in (root / "README.md", root / "README.en.md"):
        for page in sorted(content.keys() - reachable(start, edges)):
            errors.append(f"从 {start.name} 无法到达 {page.relative_to(root)}")
    home = root / "docs/README.md"
    for document in content:
        if document == home or not document.is_relative_to(home.parent):
            continue
        relative = document.relative_to(home.parent)
        if len(relative.parts) < 2 or home.parent / relative.parts[0] / "README.md" not in content:
            errors.append(f"文档未归入手册分区 {document.relative_to(root)}")
    for page in sorted((root / "docs").glob("*/README.md")):
        if page not in edges[home]:
            errors.append(f"手册首页缺少分区 {page.relative_to(root)}")
        for child in sorted(page.parent.rglob("*.md")):
            if child != page and child not in edges[page]:
                errors.append(f"{page.relative_to(root)} 未列出 {child.relative_to(root)}")
    return errors, (len(content), count, commands)


if __name__ == "__main__":
    problems, totals = check(ROOT)
    if problems:
        raise SystemExit("\n".join(problems))
    print("检查通过，共 %d 篇文档、%d 个本地链接、%d 处命令路径。" % totals)
