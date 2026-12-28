"""检查开发清单与阶段、验收记录的对应关系，按需更新进度。"""

import argparse
from collections import Counter
from pathlib import Path
import re


ROADMAP = Path(__file__).resolve().parents[2] / "docs/development/roadmap.md"
SCOPE = {f"{group}{i:02}" for group, start, end in
         (("A", 1, 7), ("B", 1, 10), ("C", 0, 8), ("D", 1, 9))
         for i in range(start, end + 1)}
ONSITE = {"B08", "B09", "C02", "C04"}


def expand(items):
    for item in items.split("、"):
        match = re.fullmatch(r"([A-D])(\d{2})(?:–\1(\d{2}))?", item.strip())
        if not match or int(match[2]) > int(match[3] or match[2]):
            raise ValueError(f"阶段任务编号错误 {item}")
        for index in range(int(match[2]), int(match[3] or match[2]) + 1):
            yield f"{match[1]}{index:02d}"


def progress(text, check_local=False):
    phases = re.findall(r"^\| ([1-4])　[^|]+\| ([^|]+)\|", text, re.M)
    if [number for number, _ in phases] != list("1234"):
        raise ValueError("请按顺序填写四个阶段")
    groups = [list(expand(items)) for _, items in phases]
    tasks = re.findall(r"^- \[([ xX])\] \*\*([A-D]\d{2})　", text, re.M)
    listed = Counter(code for _, code in tasks)
    if listed.keys() != SCOPE:
        raise ValueError(f"原四阶段范围已变化 {sorted(listed.keys() ^ SCOPE)}")
    scheduled = Counter(code for group in groups for code in group)
    invalid = sorted(code for code in listed | scheduled if listed[code] != 1 or scheduled[code] != 1)
    if invalid:
        raise ValueError(f"每项须有一个勾选框并且只安排一次 {invalid}")
    done = {code for mark, code in tasks if mark.lower() == "x"}
    records = Counter(re.findall(r"^\| ([A-D]\d{2}) \| [^|\n]*\S[^|\n]* \| [^|\n]*\S[^|\n]* \|$", text, re.M))
    if records != Counter(done):
        raise ValueError("原任务的勾选项和完成记录须一一对应")
    counts = [f"第{name}阶段 {len(done.intersection(group))}/{len(group)}"
              for name, group in zip("一二三四", groups)]
    local = re.findall(r"^- \[([ xX])\] \*\*(F\d{2})　([^。]+)。", text, re.M)
    if [code for _, code, _ in local] != [f"F{n:02}" for n in range(1, 11)]:
        raise ValueError("本地验收范围应为 F01 到 F10，每项仅出现一次")
    evidence = Counter(re.findall(r"^\| (F\d{2}) \| [^|\n]*\S[^|\n]* \| [^|\n]*\S[^|\n]* \|$", text, re.M))
    checked = {code for mark, code, _ in local if mark.lower() == "x"}
    if evidence != Counter(checked):
        raise ValueError("本地验收勾选项和证据须一一对应")
    for _, code, label in local:
        refs = re.findall(r"[A-D]\d{2}", label)
        if not refs or set(refs) - listed.keys():
            raise ValueError(f"本地验收项未正确引用原任务 {code}")
    if check_local:
        missing = (SCOPE - ONSITE - done) | {code for _, code, _ in local if code not in checked}
        if missing:
            raise ValueError(f"本地验收未通过 {sorted(missing)}")
    counts.extend([f"合计 {len(done)}/{len(tasks)}",
                   f"本地原任务 {len(done - ONSITE)}/{len(SCOPE - ONSITE)}",
                   f"本地补充验收 {len(checked)}/10",
                   f"现场验收 {len(done & ONSITE)}/{len(ONSITE)}"])
    return "**当前进度**　" + " · ".join(counts)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--update", action="store_true", help="写入最新进度")
    parser.add_argument("--check-local", action="store_true", help="要求本地任务和补充验收全部勾选并提供证据")
    args = parser.parse_args()
    text = ROADMAP.read_text(encoding="utf-8")
    try:
        summary = progress(text, args.check_local)
    except ValueError as error:
        raise SystemExit(str(error)) from error
    updated, count = re.subn(r"^\*\*当前进度\*\*.*$", summary, text, flags=re.M)
    if count != 1:
        raise SystemExit("清单应包含一行当前进度")
    if updated != text:
        if not args.update:
            raise SystemExit("进度与清单不符，请加 --update 更新")
        ROADMAP.write_text(updated, encoding="utf-8")
    print(summary)


if __name__ == "__main__":
    main()
