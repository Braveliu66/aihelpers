"""Offline fixtures for the authorized fields on the academic profile page."""
from pathlib import Path
import tempfile
import unittest

from playwright.sync_api import sync_playwright
from walk import session


class EnrollmentReport(unittest.TestCase):
    def test_profile_origin_and_exact_whitelist(self):
        source = (Path(__file__).parents[1] / "crates/school/src/read.js").read_text(encoding="utf-8")
        source = source.replace("__OP__", "'profile'").replace("__ARG__", "null")
        script = source.replace("__FIELDS__", "['学号','性别','学籍状态','年级','学院']")
        identity = source.replace("__FIELDS__", "['学号']")
        parent = '<a href="/profile" target="student">个人信息</a><iframe name="student" src="/profile"></iframe>'
        html = """
        <table><tbody>
          <tr><th>姓名：</th><td>示例</td></tr>
          <tr><th>学号：</th><td>fixture</td></tr>
          <tr><th>性 别：</th><td>女</td></tr>
          <tr hidden><th>性别：</th><td>男</td></tr>
          <tr><th>学籍状态：</th><td>在读</td></tr>
          <tr><th>年级：</th><td>2026</td></tr>
          <tr><th>学院：</th><td>示例学院</td></tr>
        </tbody></table>"""
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            with session(pw.chromium, Path(root), False) as context:
                context.route("**/*", lambda r: r.fulfill(
                    content_type="text/html; charset=utf-8",
                    body=html if r.request.url.endswith("/profile") else parent))
                page = context.pages[0]
                page.goto("https://example.invalid/")
                self.assertEqual(page.evaluate(script), "verification")
                page.goto("https://jwts.hitwh.edu.cn/example")
                self.assertEqual(page.evaluate(script), {
                    "学号": "fixture", "性别": "女", "学籍状态": "在读", "年级": "2026", "学院": "示例学院"})
                self.assertEqual(page.evaluate(identity), {"学号": "fixture"})
                frame = page.frame(name="student")
                frame.locator("tr[hidden]").evaluate("el => el.hidden=false")
                self.assertEqual(page.evaluate(script), "profile_changed")
                self.assertEqual(page.evaluate(identity), {"学号": "fixture"})
                frame.set_content(html.replace('性 别', '学号'))
                self.assertEqual(page.evaluate(identity), "profile_changed")
                frame.set_content(html.replace('<td>女', '<th>女'))
                self.assertEqual(page.evaluate(script), "profile_changed")
                frame.set_content(html.replace('学籍状态', '未知栏'))
                self.assertEqual(page.evaluate(script), "profile_changed")
                self.assertEqual(page.evaluate(identity), {"学号": "fixture"})
