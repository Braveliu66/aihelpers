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
    first = page.locator('[data-tile="通知公告"]')
    second = page.locator('[data-tile="学术讲座"]')
    def center(tile):
        b = tile.bounding_box()
        return b['x']+b['width']/2, b['y']+b['height']/2
    def hold(tile):
        page.mouse.move(*center(tile))
        page.mouse.down()
        page.wait_for_timeout(580)
    hold(first)
    # Release in the gap just outside the next tile, not on the card itself.
    page.mouse.move(second.bounding_box()['x']-2,center(second)[1],steps=12)
    page.mouse.up()
    assert center(first)[0] > center(second)[0]
    click("移除学术讲座")
    expect(second).to_have_count(0)
    click("添加卡片")
    page.locator(".home-add-list").get_by_text("学术讲座").click()
    expect(second).to_be_visible()
    click("放大通知公告")
    assert first.bounding_box()["width"] > second.bounding_box()["width"] * 1.5
    third = page.locator('[data-tile="校招信息"]')
    assert abs(third.bounding_box()['y']-second.bounding_box()['y']) < 1
    shot("placement")
    page.locator(".home-edit-bar").get_by_text("完成").click()
    page.reload()
    expect(first).to_be_visible()
    assert first.bounding_box()["width"] > second.bounding_box()["width"] * 1.5
    hold(first)
    page.mouse.up()
    click("缩小通知公告")
    page.mouse.move(*center(first))
    page.mouse.down()
    page.mouse.move(*center(second),steps=8)
    page.mouse.up()
    page.locator(".home-edit-bar").get_by_text("完成").click()
    assert center(first)[0] < center(second)[0]
    page.set_viewport_size({"width":390,"height":844})
    page.emulate_media(color_scheme="dark")
    first.scroll_into_view_if_needed()
    hold(first)
    page.mouse.up()
    click("放大通知公告")
    expect(first.locator(".headline:visible")).to_have_count(5)
    assert page.locator('.home-edit-bar').bounding_box()['width'] < 390
    page.locator(".home-edit-bar").get_by_text("取消").click()
    session = context.new_cdp_session(page)
    x, y = center(first)
    session.send("Input.dispatchTouchEvent", {"type":"touchStart","touchPoints":[{"x":x,"y":y}]})
    page.wait_for_timeout(560)
    session.send("Input.dispatchTouchEvent", {"type":"touchEnd","touchPoints":[]})
    expect(page.locator(".home-edit-bar")).to_be_visible()
    page.locator(".home-edit-bar").get_by_text("取消").click()
    page.set_viewport_size({"width":1440,"height":960})
    page.emulate_media(color_scheme="light")
    expect(page.locator('[data-tile="重要事情"]')).to_be_visible()
    hold(page.locator('[data-tile="重要事情"]'))
    page.mouse.up()
    click("移除重要事情")
    expect(page.locator(".wx-events")).to_have_count(0)
    page.locator(".home-edit-bar").get_by_text("取消").click()
    # Dismissing a card must not complete a task or change the independent assistant advice.
    expect(page.locator(".wx-events")).to_contain_text("高等数学")
    page.locator(".wx-events .side-title").click()
    page.locator(".wx-layer .wx-event button:last-child").click()
    expect(page.locator(".wx-layer")).to_contain_text("还有 5 天")
    page.keyboard.press("Escape")
    page.locator(".wx-events .wx-event button:first-child").click()
    expect(page.locator(".wx-events")).to_have_count(0)
    expect(page.locator(".wx-assistant")).to_contain_text("奶蛙建议")
    for trigger in [".ask-tile", ".advice-preview"]:
        page.locator(".wx-assistant " + trigger).click()
        expect(page.locator(".wx-sheet")).to_contain_text("高等数学")
        expect(page.locator(".wx-sheet")).to_contain_text("还有 5 天")
        expect(page.locator(".wx-sheet")).to_contain_text("查看考试安排")
        page.keyboard.press("Escape")
    page.reload()
    click("全部重要事情")
    page.locator(".wx-sheet .tabs button").last.click()
    page.locator(".wx-sheet .wx-event button:first-child").click()
    page.keyboard.press("Escape")
    expect(page.locator(".wx-events")).to_be_visible()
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
    page.evaluate("""() => {
      const original = window.fetch
      window.fetch = (url,options) => {
        if (url !== 'https://api.deepseek.com/chat/completions') return original(url,options)
        window.fixturePrompt = JSON.parse(options.body).messages.at(-1).content
        return Promise.resolve(Response.json({choices:[{message:{content:'模拟摘录重点'}}]}))
      }
    }""")
    click("提炼这段文字的重点")
    rail = page.locator(".rail")
    rail.get_by_label('API Key').fill('mock-only')
    rail.get_by_text('保存模型',exact=True).click()
    rail.get_by_text('返回当前问题',exact=True).click()
    rail.locator('button[aria-label="发送"]').click()
    expect(rail.locator('.frog-preview')).to_contain_text("期末考试")
    assert not page.evaluate('window.fixturePrompt')
    rail.get_by_text('本次允许',exact=True).click()
    expect(rail).to_contain_text("模拟摘录重点")
    assert '期末考试' in page.evaluate('window.fixturePrompt')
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
    expect(page.locator(".side-task").first).to_contain_text("完成大学物理实验报告")
    expect(page.locator(".side-task").nth(1)).to_contain_text("期末考试")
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
    page.goto(Path("dist/index.html").resolve().as_uri() + "#校园生活/经验分享与求助/post0")
    page.locator(".li-article button").filter(has_text="· 1").click()
    sheet = page.locator(".wx-sheet")
    assert sheet.bounding_box()["x"] > page.viewport_size["width"] / 2
    page.set_viewport_size({"width":390,"height":830})
    page.wait_for_timeout(300)
    before = sheet.bounding_box()["height"]
    assert abs(before / 830 - .6) < .03
    sheet.locator(".wx-grip button").first.click()
    page.wait_for_timeout(300)
    assert sheet.bounding_box()["height"] > before
    page.set_viewport_size({"width":1440,"height":960})
    sheet.locator(".wx-meta button").first.click()
    sheet.locator("textarea").fill("可以说得更详细一点吗？")
    sheet.get_by_role("button", name="发送", exact=True).click()
    expect(sheet.locator(".child")).to_contain_text("可以说得更详细一点吗")
    shot("discussion")
    page.keyboard.press("Escape")
    go("奶蛙助手")
    shot("assistant")
    # Shrink the viewport as a mobile keyboard would. Only the transcript should scroll.
    field = page.locator("main .na-compose textarea")
    page.set_viewport_size({"width":390,"height":830})
    field.fill("多行输入\n检查位置")
    page.set_viewport_size({"width":390,"height":490})
    page.wait_for_timeout(300)
    box = field.bounding_box()
    assert 90 < box["y"] and box["y"] + box["height"] <= 490, box
    expect(field).to_have_value("多行输入\n检查位置")
    page.set_viewport_size({"width":1440,"height":960})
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
