"""Read-only student Web check. Only GET /health is allowed to reach the public service."""
from pathlib import Path
import sys
from urllib.parse import urlsplit
from playwright.sync_api import sync_playwright, expect

hosted = '--hosted' in sys.argv
origin = 'https://wenxiaodong.braveniu.top' if hosted else 'http://127.0.0.1:18773'
health = origin + '/student/api/v1/health'
with sync_playwright() as p, p.chromium.launch(channel='msedge') as browser:
    page = browser.new_page(viewport={'width': 1440, 'height': 960})
    seen, errors = [], []
    page.on('request', lambda r: seen.append(r))
    page.on('pageerror', lambda err: errors.append(err.name))
    with page.expect_response(health, timeout=25000) as result:
        page.goto(origin)
    res = result.value
    if hosted:
        expect(page.get_by_text('公网版由 Cloudflare', exact=False)).to_be_visible()
    expect(page.locator('.continue')).to_be_disabled()
    if res.ok:
        assert res.json() in ({'ok': True, 'isolated': False}, {'ok': True, 'isolated': False, 'observeOnce': True})
        expect(page.locator('.connection')).to_contain_text('学生公网服务已连接')
        page.get_by_role('checkbox').check()
        expect(page.locator('.continue')).to_be_enabled()
        page.get_by_role('checkbox').uncheck()
    else:
        expect(page.locator('.connection')).not_to_contain_text('正在检查')
        if res.status == 521:
            expect(page.locator('.connection')).to_contain_text('学生公网入口尚未开放')
        page.get_by_role('checkbox').check()
        expect(page.locator('.continue')).to_be_disabled()
        page.get_by_role('checkbox').uncheck()
    Path('shots').mkdir(exist_ok=True)
    page.screenshot(path='shots/public-login.png')
    for width in (1280, 1024, 750, 540, 390):
        page.set_viewport_size({'width':width, 'height':800})
        assert page.evaluate('document.querySelector(".access").scrollWidth <= innerWidth')
    for mode in ('注册', '账号登录'):
        page.get_by_role('button', name=mode, exact=True).click()
        expect(page.locator('.continue')).to_be_enabled(enabled=res.ok)
    assert not errors, errors
    for request in seen:
        url = request.url
        assert request.method == 'GET'
        # The edge can inject a beacon. Accept only an explicit browser CSP rejection.
        if hosted and url.startswith('https://static.cloudflareinsights.com/beacon.min.js/'):
            assert request.failure == 'csp' and request.response() is None
            continue
        assert url.startswith(origin + '/') and (
            url == health or urlsplit(url).path == '/' or urlsplit(url).path.startswith('/assets/')
        )
    print(f'Login checks passed. Student health at {origin}: {res.status}')
    if not res.ok:
        raise SystemExit('Public sign-in unavailable. No credentials submitted.')
