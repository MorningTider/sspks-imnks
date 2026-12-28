"""验证手册导航与本地文件校验，测试仅在临时目录构造仓库。"""
import importlib.util
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("check_links", Path(__file__).with_name("check-links.py"))
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


class CheckLinks(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.put("README.md", "[中文](docs/) [English](README.en.md) [约定](AGENTS.md)")
        self.put("README.en.md", "[中文](README.md)")
        self.put("AGENTS.md", "")
        self.put("docs/README.md", "[任务](task/)")
        self.put("docs/task/README.md", "[手册](guide.md#%E5%AE%89%E8%A3%85)")
        self.put("docs/task/guide.md", "# 安装")

    def put(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def findings(self):
        return "\n".join(checker.check(self.root)[0])

    def test_complete_journey(self):
        self.put("docs/task/screen shot.png", "")
        self.put("deploy/start.sh", "")
        self.put("docs/task/guide.md", """# 安装
![图片](screen%20shot.png)
[帮助][Help] [目录][]
[help]: README.md
[目录]: ../README.md
~~~sh
bash deploy/start.sh
~~~
`[非链接](nothing.md)`
~~~text
[非链接](nothing.md)
~~~
## Setup
## Setup
[第二节](#setup-1)
""")
        findings, (documents, _, commands) = checker.check(self.root)
        self.assertEqual([], findings)
        self.assertEqual((6, 1), (documents, commands))

    def test_bad_targets_and_references(self):
        self.put("docs/task/guide.md", "# 安装\n[丢失][help] [节](#other) ![错误](missing.png)\n[越界](../../..)")
        result = self.findings()
        for item in ("[help]", "#other", "missing.png", "../../.."):
            self.assertIn(item, result)

    def test_broken_commands_and_fence(self):
        self.put("docs/task/guide.md", "# 安装\n`python3 tools/docs/check.py`\n~~~bash\nbash deploy/start.sh")
        result = self.findings()
        self.assertIn("deploy/start.sh", result)
        self.assertIn("tools/docs/check.py", result)
        self.assertIn("未结束", result)

    def test_root_and_nested_index(self):
        self.put("docs/task/nested/supplement.md", "# 补充")
        self.put("docs/other.md", "# 其他")
        self.put("docs/README.md", "[操作](task/guide.md)")
        result = self.findings()
        self.assertIn("未列出 docs/task/nested/supplement.md", result)
        self.assertIn("未归入手册分区 docs/other.md", result)
        self.assertIn("手册首页缺少分区", result)

    def test_both_home_pages_must_reach_guide(self):
        self.put("README.en.md", "# English")
        self.assertIn("从 README.en.md 无法到达 docs/task/guide.md", self.findings())


if __name__ == "__main__":
    unittest.main()
