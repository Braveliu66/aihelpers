"""Synthetic detail page. Only run against a local student build."""
import os
import sys
from time import time
from urllib.parse import urlsplit
from playwright.sync_api import expect, sync_playwright

url = sys.argv[1]
assert url.startswith('http://127.0.0.1:')
identity = 'aaaa1111-2222-3333-4444-555555555555'
replies = [
    dict(id='answer', author='小李', body='可以从北门进', likes=1, liked=False,
         created=int(time()), byline={'avatarVersion':'aaaa1111-2222-3333-4444-555555555555'}),
    dict(id='child1', parent='answer', author='小陈', body='几点开门？'),
    dict(id='child2', parent='answer', author='小李', body='八点'),
]
submitted = []


def mock(route):
    req = route.request
    path = urlsplit(req.url).path.removeprefix('/student/api/v1')
    data = {'items':[]}
    if path == '/me':
        data = dict(account='test', username='测试同学', isolated=True)
    elif path == '/notices':
        data = dict(items=[], activities=[], targeting=False)
    elif path.startswith('/avatars/'):
        route.fulfill(content_type='image/svg+xml',body='<svg xmlns="http://www.w3.org/2000/svg" width="36" height="36"><rect width="36" height="36" fill="#609AA1"/><circle cx="18" cy="14" r="8" fill="white"/><circle cx="18" cy="36" r="13" fill="white"/></svg>')
        return
    elif path == '/experiences':
        if req.method == 'POST':
            submitted.append(req.post_data_json)
        else:
            data = dict(items=[dict(id=identity, kind='help', state='published', author='小陈',
                created=int(time()), title='图书馆怎么走', body='想提前去自习。', owned=True,
                categories=['学习'], photos=[], favorites=0, replies=replies)])
    route.fulfill(json=data)


path = os.environ.get('WEB_BROWSER')
with sync_playwright() as pw, pw.chromium.launch(executable_path=path,channel=None if path else 'msedge') as browser:
    page = browser.new_page(viewport={'width':390, 'height':855})
    page.set_default_timeout(5500)
    page.route('**/student/api/v1/**', mock)
    page.add_init_script("sessionStorage.setItem('wxd:session','isolated-fixture')")
    page.goto(url + '#校园生活/经验分享与求助/' + identity)
    page.locator('.wx-open').click()
    panel = page.locator('.wx-sheet')
    expect(panel).to_be_visible()
    assert panel.evaluate("e=>Math.abs(e.clientHeight-e.parentElement.clientHeight*.60)<1")
    expect(panel.locator('.trade-avatar img')).to_be_visible()
    expect(panel.locator('time')).to_be_visible()
    expect(panel.locator('.wx-row.child')).to_have_count(1)
    panel.locator('.wx-more').click()
    expect(panel.locator('.wx-row.child')).to_have_count(2)
    page.screenshot(path='shots/discussion-mobile.png')
    grip = panel.locator('.wx-grip').bounding_box()
    page.mouse.move(180,grip['y']+12)
    page.mouse.down()
    page.mouse.move(180,grip['y']-70,steps=5)
    page.mouse.up()
    page.wait_for_function("document.querySelector('.wx-sheet').clientHeight > innerHeight*.94")
    page.set_viewport_size({'width':1366,'height':855})
    page.wait_for_function("document.querySelector('.wx-sheet').getBoundingClientRect().left > innerWidth/2")
    panel.get_by_role('button',name='追问',exact=True).click()
    expect(panel.locator('textarea')).to_be_focused()
    panel.locator('textarea').fill('周末也是吗？')
    page.screenshot(path='shots/discussion-desktop.png')
    panel.get_by_role('button',name='发送回复').click()
    expect(page.get_by_text('已发布',exact=True)).to_be_visible()
    assert submitted == [dict(op='reply', id=identity, reply='answer', body='周末也是吗？')]
    print('PASS: mobile 60% sheet, drag, nested replies, desktop side panel, quick reply')
