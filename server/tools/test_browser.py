"""Offline Chromium checks. No real URLs are contacted."""
import tempfile
import unittest
from pathlib import Path
from playwright.sync_api import sync_playwright
from walk import (HOME, session, check_entry, STRUCTURE, PORTAL_STRUCTURE,
                  PROFILE_STRUCTURE, enrollment_structure, profile_link)


class BrowserTest(unittest.TestCase):
    def test_persistent_context_is_closed_and_isolated(self):
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            for profile, expected in [("a", False), ("a", True), ("b", False)]:
                directory = Path(root) / profile
                observed = []
                def fixture(route):
                    if route.request.url != HOME:
                        return route.abort()
                    route.fulfill(content_type="text/html; charset=utf-8", body="""
                        <a href="http://webvpn.hitwh.edu.cn/">数据库VPN</a>
                        <a href="https://webvpn.hitwh.edu.cn/">数据库VPN</a>
                        <a href="https://webvpn.hitwh.edu.cn/">数据库VPN</a>
                    """)
                def check(page):
                    observed.append(page.evaluate("document.cookie.includes('demo=1')"))
                    page.evaluate("document.cookie='demo=1; Secure; Max-Age=300'")
                with session(pw.chromium, directory, False) as context:
                    context.route("**/*", fixture)
                    page = context.pages[0]
                    check_entry(page)
                    check(page)
                self.assertEqual(observed, [expected])

    def test_portal_entries_and_trust_prompt(self):
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            with session(pw.chromium, Path(root), False) as context:
                page = context.pages[0]
                page.set_content("<div>可信浏览器提示</div><p>是否信任此登录设备？</p><span>hidden-value</span>")
                self.assertEqual(page.evaluate(STRUCTURE)[-1], ["WAITING_DEVICE_TRUST"])
                page.set_content("<span>应用</span>")
                self.assertEqual(page.evaluate(STRUCTURE)[-1], ["应用"])
                page.set_content('<div><div><ul><li><p style="cursor:pointer">新教务平台</p></li></ul></div></div>')
                self.assertEqual(page.evaluate(PORTAL_STRUCTURE),
                                 [["新教务平台", "div > div > ul > li > p", "none", "unspecified", "pointer"]])
                page.set_content("<ul><li><div>新教务平台</div><span>新教务平台</span></li></ul>")
                self.assertEqual(len(page.evaluate(PORTAL_STRUCTURE)), 1)
                page.set_content("<ul><li><span>新教务平台</span></li><li><p>新教务平台</p></li></ul>")
                self.assertEqual(len(page.evaluate(PORTAL_STRUCTURE)), 2)

    def test_profile_reports_labels_not_values(self):
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            with session(pw.chromium, Path(root), False) as context:
                page = context.pages[0]
                page.set_content("""
                    <div><p>个人中心</p><ul><li>姓名：示例同学</li><li>学院：示例学院</li>
                    <li>123456789</li><li hidden>学号：private</li></ul>
                    <a href="/?secret=example">查看详情</a></div><div>班级：无关</div>""")
                self.assertEqual(page.evaluate(PROFILE_STRUCTURE),
                                 {"fields": ["姓名", "学院"], "actions": ["查看详情"]})
                page.set_content("""
                    <div><div><p>个人中心</p><a href="#"><i></i></a></div>
                    <div><div>姓名：示例</div><div><span>学工号</span>未公开</div></div></div>
                    <div>班级：无关</div>""")
                self.assertEqual(page.evaluate(PROFILE_STRUCTURE),
                                 {"fields": ["姓名", "学工号"], "actions": []})
                page.set_content("<div>学号：无关</div>")
                self.assertIsNone(page.evaluate(PROFILE_STRUCTURE))

    def test_portal_profile_link_and_enrollment_structure(self):
        with tempfile.TemporaryDirectory() as root, sync_playwright() as pw:
            with session(pw.chromium, Path(root), False) as context:
                page = context.pages[0]
                def fixture(route):
                    route.fulfill(content_type="text/html; charset=utf-8", body="""
                        <div><p>个人中心</p><a href="/profile"><img></a></div>
                        <a>学籍信息</a><iframe src="https://fanruan.hitwh.edu.cn/example"></iframe>
                        """ if route.request.url == HOME else """
                        <table>
                          <tr><td>专业</td><td colspan="2">示例专业</td><td>姓名：</td><td colspan="2">示例人</td></tr>
                          <tr><td>学号</td><td>学院</td><td colspan="2">示例学院</td></tr>
                          <tr><td>班级</td></tr>
                          <tr hidden><td>学制</td><td colspan="2">secret</td></tr>
                        </table>""")
                context.route("**/*", fixture)
                page.goto(HOME)
                self.assertIsNone(profile_link(page))
                self.assertIsNone(enrollment_structure(page))
                context.route("https://i.hitwh.edu.cn/", lambda r: r.fulfill(
                    content_type="text/html; charset=utf-8", body="""
                    <div><p>个人中心</p><a href="/profile"><img></a></div>
                    <a>学籍信息</a><iframe src="https://fanruan.hitwh.edu.cn/example"></iframe>
                    """))
                page.goto("https://i.hitwh.edu.cn/")
                self.assertIsNotNone(profile_link(page))
                self.assertEqual(enrollment_structure(page), {
                    "专业": "PAIR", "姓名": "PAIR", "学号": "CHECK_LAYOUT",
                    "学院": "PAIR", "班级": "CHECK_LAYOUT",
                })
                page.locator("p + a").evaluate("e => e.href='http://i.hitwh.edu.cn/profile'")
                self.assertIsNone(profile_link(page))
