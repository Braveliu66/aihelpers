"""Two isolated Edge profiles against the synthetic student test database only."""
import os
import secrets
from pathlib import Path
from playwright.sync_api import expect, sync_playwright

assert os.environ.get("STUDENT_TEST") == "1" and os.environ["STUDENT_PORT"] in ("18778", "30778")
origin = "http://127.0.0.1:" + os.environ["STUDENT_PORT"]


def click(page, name):
    page.get_by_role("button", name=name, exact=True).first.click()


def go(page, name):
    page.locator(".left").get_by_role("button", name=name, exact=True).click()


def open_board(page):
    go(page, "学习规划")
    page.locator("main .tabs").get_by_text("待办清单", exact=True).first.click()
    expect(page.get_by_label("快速添加事项")).to_be_visible()


def enable(page):
    go(page, "个人设置")
    click(page, "数据同步")
    click(page, "预览并开启")
    expect(page.get_by_text("确认合并待办")).to_be_visible()
    page.get_by_label("同步附件原件").check()
    click(page, "确认合并")
    expect(page.get_by_text("停止同步")).to_be_visible()


def run(browser):
    password = secrets.token_hex(12)
    pages = [browser.new_page(viewport={"width": 1440, "height": 960}) for _ in range(2)]
    a, b = pages
    errors = []
    try:
        for i, page in enumerate(pages):
            page.set_default_timeout(12000)
            page.on("pageerror", lambda e: errors.append(str(e)[:100]))
            page.goto(origin)
            expect(page.locator(".connection")).to_contain_text("已连接")
            click(page, "账号登录" if i else "注册")
            page.locator("[name=username]").fill("tasksyncfixture")
            page.locator("[name=password]").fill(password)
            click(page, "登录" if i else "注册并登录")
            expect(page.locator(".identity")).to_be_visible()
        open_board(a)
        a.get_by_label("快速添加事项").fill("收集实验资料\n提交报告")
        click(a, "拆分并串联")
        expect(a.locator(".td-name")).to_have_count(1)
        a.locator(".td-name").first.click()
        payload = b"test fixture content" * 30000
        a.locator(".td-detail input[type=file]").set_input_files(
            {"name": "report.txt", "mimeType": "text/plain", "buffer": payload})
        expect(a.get_by_text("report.txt", exact=True)).to_be_visible()
        a.locator(".td-detail button[type=submit]").click()
        expect(a.locator(".td-name")).to_contain_text("1 个附件")
        enable(a)
        expect(a.locator(".task-settings")).to_contain_text("上次同步", timeout=20000)
        enable(b)
        open_board(b)
        expect(b.locator(".td-name")).to_contain_text("收集实验资料", timeout=12000)
        b.locator(".td-name").first.click()
        with b.expect_download() as download:
            click(b, "report.txt")
        assert Path(download.value.path()).read_bytes() == payload
        click(b, "关闭详情")
        open_board(a)
        click(b, "完成收集实验资料")
        expect(a.locator(".td-name")).to_contain_text("提交报告", timeout=10000)
        a.context.set_offline(True)
        a.get_by_label("快速添加事项").fill("断网新增")
        a.get_by_label("快速添加事项").press("Enter")
        expect(a.locator(".td-row").filter(has_text="断网新增")).to_be_visible()
        a.context.set_offline(False)
        expect(b.locator(".td-row").filter(has_text="断网新增")).to_be_visible(timeout=12000)
        # Edit the same title while both devices are offline. Neither copy may disappear.
        for page, title in [(a, "手机改名"), (b, "电脑改名")]:
            page.context.set_offline(True)
            page.locator(".td-name").filter(has_text="断网新增").click()
            page.locator(".td-title").fill(title)
            page.locator(".td-detail button[type=submit]").click()
            expect(page.locator(".td-name").filter(has_text=title)).to_be_visible()
        a.context.set_offline(False)
        go(a, "个人设置")
        click(a, "数据同步")
        expect(a.locator(".task-settings")).to_contain_text("0 项本机变更", timeout=15000)
        b.context.set_offline(False)
        go(b, "个人设置")
        click(b, "数据同步")
        expect(b.locator(".task-settings")).to_contain_text("手机改名", timeout=15000)
        expect(b.locator(".task-settings")).to_contain_text("电脑改名")
        click(b, "保留本机版本")
        expect(b.locator(".task-settings")).to_contain_text("0 项本机变更", timeout=15000)
        open_board(a)
        expect(a.locator(".td-name").filter(has_text="电脑改名")).to_be_visible(timeout=12000)
        click(b, "停止同步")
        expect(b.get_by_text("预览并开启")).to_be_visible()
        assert not errors, errors
        print("PASS: tasks opt-in, two clients, dependency unlock, offline replay, conflicting edits, file integrity and revoke")
    finally:
        for page in pages:
            page.context.close()


if __name__ == "__main__":
    with sync_playwright() as p:
        path = os.environ.get('WEB_BROWSER')
        with p.chromium.launch(executable_path=path, channel=None if path else 'msedge') as browser:
            run(browser)
