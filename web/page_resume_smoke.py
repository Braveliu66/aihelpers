"""Verify read-only reuse in the student bundle with entirely synthetic data."""
from pathlib import Path
from urllib.parse import urlsplit
import os
from playwright.sync_api import expect, sync_playwright

root = Path(__file__).parent / 'student'
api = '/student/api/v1'
campus = '#校园/通知公告/'
other = '#我的收藏//'
uid = '00000000-0000-0000-0000-000000000001'
story = '#校园生活/经验分享与求助/' + uid
article = dict(id='news', channel='notice', title='模拟校园讲座', revision=1,
               site='today', publishedAt='2026-12-26T00:00:00Z', publisher='测试中心')
post = dict(id=uid, kind='story', state='published', title='模拟经验帖', body='模拟正文',
            author='测试同学', categories=['校园生活'], photos=[], replies=[], created=1798200000,
            likes=1, favorites=0)
data = {
    '/me': dict(account='demo', username='测试同学', schoolLogin=True),
    '/me/local': dict(account='demo', username='同学', localOnly=True),
    '/health': dict(ok=True, isolated=True),
    '/school/profile/verification': dict(bound=True),
    '/campus/sources': dict(items=[]),
    '/campus/articles': dict(items=[article], nextCursor=None),
    '/experiences': dict(items=[post]),
}

def reply(route):
    path = urlsplit(route.request.url).path
    if path.startswith(api):
        key = path.removeprefix(api)
        if key in data:
            route.fulfill(json=data[key], headers={'etag': '"mock"'})
        else:
            route.fulfill(json={}, status=404)
    elif path == '/':
        route.fulfill(path=root / 'index.html')
    elif path.startswith('/assets/'):
        route.fulfill(path=root / 'assets' / Path(path).name)
    else:
        route.abort()

with sync_playwright() as driver:
    browser = driver.chromium.launch(executable_path=os.environ.get('WEB_BROWSER'))
    page = browser.new_page(viewport={'width': 390, 'height': 844}, is_mobile=True, has_touch=True)
    errors, pending = [], []
    page.add_init_script("""sessionStorage.setItem('wxd:session','synthetic-session')
        const get = Headers.prototype.get
        Headers.prototype.get = function (name) {
            return name.toLowerCase() === 'content-length' ? null : get.call(this, name)
        }
    """)
    page.route('**/*', reply)
    page.on('pageerror', lambda e: errors.append(str(e)))
    def go(route):
        page.evaluate('hash => location.hash = hash', route)

    def delay(action, pattern='**/campus/articles?**limit=20*'):
        page.route(pattern, lambda r: pending.append(r), times=1)
        with page.expect_request(pattern):
            action()
        page.wait_for_timeout(120)
        return pending.pop()

    try:
        page.goto('https://test.invalid/' + campus)
        row = page.locator('main .campRow')
        mark = page.get_by_role('button', name='全部已读')
        expect(mark).to_be_enabled()
        go(other)
        expect(row).to_have_count(0)
        held = delay(lambda: go(campus))
        expect(row).to_contain_text(article['title'])
        expect(mark).to_be_disabled()
        page.screenshot(path=root.parent / 'shots' / 'page-resume.png')
        search = page.get_by_label('本栏关键词')
        search.fill('未提交的筛选')
        node = row.element_handle()
        article.update(title='模拟讲座时间调整', revision=2)
        reply(held)
        expect(row).to_contain_text(article['title'])
        expect(mark).to_be_enabled()
        expect(search).to_have_value('未提交的筛选')
        assert node.evaluate('row => row.isConnected')
        assert article['title'] not in page.evaluate('JSON.stringify([localStorage, sessionStorage])')

        # Time passes without reloading the tab. A 304 must not restart the original TTL.
        go(other)
        expect(row).to_have_count(0)
        page.evaluate('''() => {
          const now = Date.now
          window.elapsed = 5 * 60_000
          Date.now = () => now() + window.elapsed
        }''')
        held = delay(lambda: go(campus))
        expect(row).to_contain_text(article['title'])
        assert held.request.headers.get('if-none-match') == '"mock"'
        held.fulfill(status=304)
        expect(mark).to_be_enabled()
        go(other)
        expect(row).to_have_count(0)
        page.evaluate('window.elapsed = 7 * 86400_000')
        held = delay(lambda: go(campus))
        expect(row).to_have_count(0)
        assert 'if-none-match' not in held.request.headers
        reply(held)
        expect(mark).to_be_enabled()

        go(other)
        expect(row).to_have_count(0)
        interrupted = delay(lambda: go(campus))
        expect(row).to_contain_text(article['title'])
        expect(mark).to_be_disabled()
        page.context.set_offline(True)
        expect(row).to_have_count(0)
        held = delay(lambda: page.context.set_offline(False))
        reply(interrupted)
        page.wait_for_timeout(120)
        expect(row).to_have_count(0)
        reply(held)
        expect(mark).to_be_enabled()
        held = delay(lambda: page.reload(wait_until='domcontentloaded'))
        expect(row).to_have_count(0)
        reply(held)
        expect(mark).to_be_enabled()
        go(other)
        expect(row).to_have_count(0)
        held = delay(lambda: go(campus))
        expect(row).to_contain_text(article['title'])
        held.fulfill(status=403, json={})
        expect(row).to_have_count(0)
        expect(page.locator('main .live-status')).to_contain_text('没有此项权限')
        go(other)
        expect(page.locator('.live-campus')).to_have_count(0)
        held = delay(lambda: go(campus))
        expect(row).to_have_count(0)
        reply(held)
        expect(mark).to_be_enabled()

        go(story)
        like = page.get_by_role('button', name='点赞 1')
        expect(like).to_be_enabled()
        go(other)
        expect(like).to_have_count(0)
        held = delay(lambda: go(story), '**/experiences?id=*')
        expect(like).to_be_disabled()
        page.locator('.wx-open').click()
        draft = page.get_by_placeholder('发表评论…')
        draft.fill('保留这条草稿')
        submit = page.get_by_role('button', name='发表评论')
        expect(submit).to_be_disabled()
        reply(held)
        expect(submit).to_be_enabled()
        expect(draft).to_have_value('保留这条草稿')
        assert not errors, errors
        print('PASS: read-only reuse, update in place, filters, draft, 304 absolute TTL, revocation, reconnect, reload')
    except Exception:
        print(page.locator('body').inner_text()[:500], errors)
        raise
    finally:
        browser.close()
