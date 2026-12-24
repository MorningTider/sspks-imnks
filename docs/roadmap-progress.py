"""检查开发清单与阶段、验收记录的对应关系，按需更新进度。"""

import argparse
from collections import Counter
from pathlib import Path
import re


ROADMAP = Path(__file__).with_name("roadmap.md")


def expand(items):
    for item in items.split("、"):
        match = re.fullmatch(r"([A-D])(\d{2})(?:–\1(\d{2}))?", item.strip())
        if not match or int(match[2]) > int(match[3] or match[2]):
            raise ValueError(f"阶段任务编号错误 {item}")
        for index in range(int(match[2]), int(match[3] or match[2]) + 1):
            yield f"{match[1]}{index:02d}"


def progress(text):
    phases = re.findall(r"^\| ([1-4])　[^|]+\| ([^|]+)\|", text, re.M)
    if [number for number, _ in phases] != list("1234"):
        raise ValueError("请按顺序填写四个阶段")
    groups = [list(expand(items)) for _, items in phases]
    tasks = re.findall(r"^- \[([ xX])\] \*\*([A-D]\d{2})　", text, re.M)
    listed = Counter(code for _, code in tasks)
    scheduled = Counter(code for group in groups for code in group)
    invalid = sorted(code for code in listed | scheduled if listed[code] != 1 or scheduled[code] != 1)
    if invalid:
        raise ValueError(f"每项须有一个勾选框并且只安排一次 {invalid}")
    done = {code for mark, code in tasks if mark.lower() == "x"}
    records = set(re.findall(r"^\| ([A-D]\d{2}) \| [^|\n]*\S[^|\n]* \| [^|\n]*\S[^|\n]* \|$", text, re.M))
    if done - records:
        raise ValueError(f"已勾选但缺少完成记录 {sorted(done - records)}")
    if records - listed.keys():
        raise ValueError(f"完成记录中出现未知任务 {sorted(records - listed.keys())}")
    counts = [f"第{name}阶段 {len(done.intersection(group))}/{len(group)}"
              for name, group in zip("一二三四", groups)]
    return "**当前进度**　" + " · ".join(counts + [f"合计 {len(done)}/{len(tasks)}"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--update", action="store_true", help="写入最新进度")
    args = parser.parse_args()
    text = ROADMAP.read_text(encoding="utf-8")
    try:
        summary = progress(text)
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
