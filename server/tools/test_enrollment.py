"""Offline fixtures for the exact script used in the authorized enrollment report."""
from pathlib import Path
import tempfile
import unittest

from playwright.sync_api import sync_playwright
from walk import session


class EnrollmentReport(unittest.TestCase):
    def test_report_origin_and_exact_whitelist(self):
        script = (Path(__file__).parents[1] / "crates/school/src/enrollment.js").read_text(encoding="utf-8")
        html = """
        <table><tbody>
          <tr><td>姓名</td><td colspan="2">示例</td></tr>
          <tr><td>学号：</td><td colspan="2">fixture</td></tr>
          <tr><td>性 别</td><td colspan="2">女</td></tr>
          <tr hidden><td>性别</td><td colspan="2">男</td></tr>
          <tr><th>学籍状态</th><td colspan="2">在读</td></tr>
          <tr><td>年级</td><td colspan="2">2026</td></tr>
          <tr><td>学院</td><td colspan="2">示例学院</td></tr>
        </tbody></table>"""
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            with session(pw.chromium, Path(root), False) as context:
                context.route("**/*", lambda r: r.fulfill(content_type="text/html; charset=utf-8", body=html))
                page = context.pages[0]
                page.goto("https://example.invalid/")
                self.assertIsNone(page.evaluate(script))
                page.goto("https://fanruan.hitwh.edu.cn/example")
                self.assertEqual(page.evaluate(script), {
                    "学号": "fixture", "性别": "女", "学籍状态": "在读", "年级": "2026", "学院": "示例学院"})
                identity = script.replace("/*identity*/false", "true")
                self.assertEqual(page.evaluate(identity), {"学号": "fixture"})
                page.locator("tr[hidden]").evaluate("el => el.hidden=false")
                self.assertIsNone(page.evaluate(script))
                self.assertEqual(page.evaluate(identity), {"学号": "fixture"})
                page.set_content(html.replace('性 别', '学号'))
                self.assertIsNone(page.evaluate(identity))
                page.set_content(html.replace('colspan="2">女', 'colspan="1">女'))
                self.assertIsNone(page.evaluate(script))
