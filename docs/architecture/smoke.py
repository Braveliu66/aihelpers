"""Verify every diagram against the generated, offline architecture workbench."""
import os
from pathlib import Path

from playwright.sync_api import sync_playwright

root = Path(__file__).resolve().parents[2]
folder = root / ".arch"
graphs = sorted(folder.rglob("*.mmd"))
if not graphs:
    raise RuntimeError("No architecture diagrams found")

with sync_playwright() as playwright:
    options = {}
    if os.name == "nt" and not Path(playwright.chromium.executable_path).is_file():
        cache = Path(os.environ["LOCALAPPDATA"]) / "ms-playwright"
        shells = list(cache.glob("chromium_headless_shell-*/**/chrome-headless-shell.exe"))
        if shells:
            options["executable_path"] = max(shells, key=lambda f: f.stat().st_mtime)

    browser = playwright.chromium.launch(**options)
    page = browser.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))

    def block(route):
        errors.append("Unexpected HTTP request")
        route.abort()

    page.route("http://**/*", block)
    page.route("https://**/*", block)
    page.goto((root / ".local/arch-preview/index.html").as_uri())
    for path in graphs:
        file = path.relative_to(folder).as_posix()
        try:
            page.evaluate("async src => { await window.mermaid.parse(src) }", path.read_text("utf-8"))
            page.evaluate("file => { location.hash = file }", file)
            page.wait_for_function("""file => {
                const canvas = document.querySelector('#canvas')
                const rect = canvas?.querySelector('svg')?.getBoundingClientRect()
                return canvas?.dataset.file === file && rect?.width > 0 && rect.height > 0
            }""", arg=file, timeout=10000)
            if errors:
                raise RuntimeError(errors)
        except Exception as error:
            raise RuntimeError(f"Diagram check failed: {file}") from error
    page.set_default_timeout(10000)
    search = page.locator('#search input')
    for name in ['奶蛙推荐', '组织认证', '账号同步', '跨端待办', '教务采集', '模型授权']:
        search.fill(name)
        entry = page.locator('#catalog a').first
        if entry.inner_text().strip() != name:
            raise RuntimeError(f"Topic not ranked first: {name}")
        entry.click()
        topic = page.locator('.topic[open]').filter(has_text=name)
        topic.wait_for()
        if topic.locator('a[target="_blank"]').count() != 2 or not topic.locator('a[href^="#"]').count():
            raise RuntimeError(f"Missing topic references: {name}")
        if topic.locator('button').get_attribute('data-command') != f'node docs/architecture/build.mjs --context "{name}"':
            raise RuntimeError(f"Incorrect topic command: {name}")
        if name == '奶蛙推荐':
            page.locator('.topic summary').filter(has_text='组织认证').click()
            page.wait_for_selector('.topic[open][data-topic="组织认证"]')
            if page.evaluate('decodeURIComponent(location.hash)') != '#topic/组织认证' or page.locator('#catalog .active').inner_text().strip() != '组织认证':
                raise RuntimeError("Switching topics on the same diagram left a stale selection")
    search.clear()
    page.click('#catalog a[href="#domains.mmd"]')
    page.wait_for_selector('#canvas[data-file="domains.mmd"] svg')
    targets = set(page.locator('#canvas svg [data-target]').evaluate_all("ns => ns.map(n => n.dataset.target)"))
    expected = {g.relative_to(folder).as_posix() for g in graphs if g.name == 'flow.mmd'}
    if targets != expected:
        raise RuntimeError(f"Incorrect domain links: {targets ^ expected}")
    page.click('#canvas svg [data-target="assistant/flow.mmd"]')
    page.wait_for_selector('#canvas[data-file="assistant/flow.mmd"] svg')
    page.click('#tabs a[href="#sandbox"]')
    page.select_option('#choose', value='assistant/impl/tools.mmd')
    page.wait_for_selector('#choose option[selected][value="assistant/impl/tools.mmd"]', state="attached")
    page.fill('#candidate', 'flowchart TD\n A[离线演练] --> B[本人授权]')
    page.click('#refresh')
    page.wait_for_selector('#diff .good')
    page.wait_for_selector('#diff .pair .card:last-child .preview img')
    with page.expect_download():
        page.click('#proposal')
    page.set_viewport_size({'width': 390, 'height': 844})
    page.click('#tabs a[href="#context.mmd"]')
    page.wait_for_selector('.reading .paths a')
    if page.evaluate("document.querySelector('nav').scrollWidth > document.querySelector('nav').clientWidth"):
        raise RuntimeError("Mobile navigation overflow")
    page.locator('.paths a').first.click()
    page.wait_for_selector('#canvas[data-file$="/flow.mmd"] svg')
    page.click('#menu')
    search.fill('组织认证')
    search.press('Enter')
    page.wait_for_selector('.panel.show .topic[open]')
    page.click('#dismiss')
    page.wait_for_selector('#canvas[data-file="events/flow.mmd"] svg')
    if errors:
        raise RuntimeError(errors)
    browser.close()
    print(f"Rendered {len(graphs)} diagrams without HTTP requests or page errors.")
