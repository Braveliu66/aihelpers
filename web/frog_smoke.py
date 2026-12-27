"""Edge against the local demo only. No real profiles, accounts or school network."""
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

entry = (Path(__file__).parent / 'dist/index.html').resolve().as_uri()
with sync_playwright() as p:
    browser = p.chromium.launch(channel="msedge")
    page = browser.new_page(viewport={"width": 1350, "height": 900})
    page.set_default_timeout(8000)
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto(entry)
    dialog = page.locator("dialog.frog-closet")

    def open_editor():
        page.locator(".frog-open:visible").first.click()
        expect(dialog).to_be_visible()

    def button(name):
        return dialog.get_by_role("button", name=name, exact=True)

    open_editor()
    for name in ("水漾蓝", "微笑", "水手服", "贝雷帽"):
        button(name).click()
        expect(button(name)).to_have_attribute("aria-pressed", "true")
    avatar = button("和奶蛙打招呼")
    for i in range(1, 4):
        avatar.press("Enter")
        expect(avatar).to_have_attribute("data-gesture", str(i))
    button("保存装扮").click()
    expect(dialog).not_to_be_visible()
    page.reload()
    open_editor()
    expect(button("水手服")).to_have_attribute("aria-pressed", "true")
    expect(dialog.locator('[data-part="accessory2"]')).to_have_count(1)
    button("随机搭配").click()
    button("恢复默认").click()
    expect(button("草芽绿")).to_have_attribute("aria-pressed", "true")
    button("取消").click()
    page.set_viewport_size({"width": 390, "height": 800})
    page.emulate_media(reduced_motion="reduce", color_scheme="dark")
    open_editor()
    expect(button("贝雷帽")).to_have_attribute("aria-pressed", "true")
    assert dialog.evaluate("el => el.scrollWidth <= el.clientWidth + 1")
    button("星星发卡").click()
    button("眨眼").click()
    expect(dialog.locator('[data-part="rightEye"]')).to_have_count(0)
    page.keyboard.press("Escape")
    expect(dialog).not_to_be_visible()
    page.evaluate("localStorage.setItem('wxd:demo','2')")
    page.reload()
    open_editor()
    expect(button("草芽绿")).to_have_attribute("aria-pressed", "true")
    assert not errors, errors
    browser.close()
    print("PASS: frog wardrobe, gestures, persistence, cancel, reset, narrow layout, account isolation")
