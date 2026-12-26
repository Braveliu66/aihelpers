"""Offline Playwright checks on the single-file build, in a fresh browser profile."""
import os
from pathlib import Path

from playwright.sync_api import expect, sync_playwright


def run(browser):
    context = browser.new_context(viewport={"width": 1440, "height": 960})
    errors, requests = [], []
    context.on("page", lambda tab: tab.on("pageerror", lambda error: errors.append(str(error))))
    context.on("request", lambda req: requests.append(req.url) if req.url.startswith("http") else None)
    context.route("https://**/*", lambda route: route.abort())
    context.route("http://**/*", lambda route: route.abort())
    page = context.new_page()
    page.set_default_timeout(4500)
    page.goto(Path("dist/index.html").resolve().as_uri())
    shots = Path("shots")
    shots.mkdir(exist_ok=True)

    def shot(name):
        page.locator(".toast").wait_for(state="hidden")
        page.wait_for_timeout(120)
        page.screenshot(path=shots / (name + ".png"))

    def go(name):
        page.locator(".left").get_by_role("button", name=name, exact=True).click()
        page.wait_for_timeout(80)

    def click(name):
        page.get_by_role("button", name=name, exact=True).first.click()

    def tabs(name):
        page.locator("main .tabs").get_by_text(name, exact=True).first.click()

    expect(page.locator(".headline")).to_have_count(30)
    shot("home")
    page.keyboard.press("Control+k")
    page.locator(".finder input").fill("期末考试")
    page.locator(".finder input").press("Enter")
    expect(page.locator("main")).to_contain_text("关于期末考试安排的通知")
    shot("campus")
    click("收藏")
    click("加入待办")
    expect(page.locator(".new-task input").first).to_have_value("关于期末考试安排的通知")
    click("确认添加")
    click("询问奶蛙")
    click("提炼这段文字的重点")
    expect(page.locator(".rail")).to_contain_text("从所选内容摘录的重点")
    go("我的收藏")
    expect(page.locator(".saved-line")).to_contain_text("关于期末考试安排")
    go("学习规划")
    page.locator(".pl-queue").first.drag_to(page.locator('.pl-cell.pl-today[data-hour="13"]'))
    expect(page.locator('.pl-cell.pl-today[data-hour="13"]')).to_contain_text("期末考试")
    shot("calendar")
    click("月")
    expect(page.locator(".pl-month")).to_be_visible()
    tabs("番茄专注")
    click("开始专注")
    go("资料库")
    expect(page.locator(".pl-timer")).to_contain_text("专注中")
    click("暂停专注")
    page.locator(".pl-timer button").first.click()
    click("结束本轮")
    go("资料库")
    page.locator(".libBook").first.click()
    page.locator(".libSheet p").first.evaluate(
        "(p)=>{let r=document.createRange();r.selectNodeContents(p);getSelection().removeAllRanges();getSelection().addRange(r)}"
    )
    click("摘录")
    expect(page.locator(".libRef")).to_contain_text("第 1 页")
    page.get_by_title("下一页").click()
    expect(page.get_by_label("页码")).to_have_value("2")
    page.locator(".libRef").first.click()
    expect(page.get_by_label("页码")).to_have_value("1")
    shot("reading")
    with page.expect_popup() as popup:
        page.get_by_title("在独立窗口打开笔记").click()
    child = popup.value
    child.get_by_text("接管编辑").click(timeout=4500)
    expect(page.get_by_label("笔记正文")).not_to_be_editable()
    child.get_by_label("笔记正文").fill("第二屏修改")
    expect(page.get_by_label("笔记正文")).to_have_value("第二屏修改")
    child.close()
    expect(page.get_by_label("笔记正文")).to_be_editable()
    context.set_offline(True)
    expect(page.locator(".status")).to_contain_text("离线")
    page.get_by_label("笔记正文").fill("离线续写")
    go("首页")
    expect(page.locator(".headline")).to_have_count(5)
    expect(page.locator(".side-task").first).to_contain_text("期末考试")
    page.reload()
    go("资料库")
    tabs("笔记")
    expect(page.get_by_label("笔记正文")).to_have_value("离线续写")
    context.set_offline(False)
    go("个人设置")
    tabs("数据同步")
    for kind in ["日程", "待办", "文字笔记", "阅读位置"]:
        page.get_by_role("switch", name=kind, exact=True).click()
    click("模拟日程冲突")
    expect(page.locator(".status")).to_contain_text("存在冲突")
    click("保留两份")
    click("模拟同步")
    expect(page.locator(".settings")).to_contain_text("离线续写")
    expect(page.locator(".settings")).to_contain_text("关于期末考试安排的通知")
    click("确认已保留或导出")
    expect(page.locator(".settings")).to_contain_text("手机无法再领取")
    click("取消")
    tabs("账号与身份")
    click("切换演示账号")
    expect(page.locator(".avatar")).to_have_text("陈")
    go("首页")
    expect(page.locator(".identity")).to_contain_text("核验本校学生身份")
    expect(page.locator("body")).not_to_contain_text("期末考试")
    go("资料库")
    tabs("笔记")
    expect(page.get_by_label("笔记正文")).not_to_have_value("离线续写")
    go("个人设置")
    click("切换演示账号")
    expect(page.locator(".avatar")).to_have_text("林")
    go("校园生活")
    shot("life")
    go("奶蛙助手")
    shot("assistant")
    go("教务")
    shot("academic")
    go("首页")
    click("自定义")
    page.locator("dialog label").first.click()
    click("保存")
    expect(page.locator(".digest")).to_have_count(5)
    click("自定义")
    click("恢复默认")
    click("保存")
    expect(page.locator(".digest")).to_have_count(6)
    for width in (1440, 1280, 1024, 780, 620):
        page.set_viewport_size({"width": width, "height": 800})
        page.emulate_media(color_scheme="dark" if width == 1280 else "light")
        page.wait_for_timeout(80)
        assert page.locator("main").evaluate("e=>e.scrollWidth<=e.clientWidth+1"), width
        if width == 1280:
            shot("dark")
    assert not errors, errors
    assert not requests, requests
    print("PASS: search, tasks, calendar, focus, citations, windows, offline, sync preview, account isolation, layout. No HTTP requests.")
    context.close()


if __name__ == "__main__":
    with sync_playwright() as driver:
        path = os.getenv("WEB_BROWSER")
        with driver.chromium.launch(executable_path=path) as browser:
            run(browser)
