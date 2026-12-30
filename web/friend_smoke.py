"""Isolated student Web fixtures for visible friend messages and revocation. No school traffic."""
from datetime import datetime, timedelta, timezone
import os
import sys
from urllib.parse import urlsplit, parse_qs
from playwright.sync_api import sync_playwright, expect

url = sys.argv[1]
assert url.startswith('http://127.0.0.1:')
now = int(datetime.now().timestamp() * 1000)
thread = '12345678-c60c-4ff0-8ee9-999999999999'
peer = dict(id='peer', nickname='测试同学', gender='female', authenticated=True)
contact = dict(id=thread, peer=peer, unread=2, at=now, commonActivities=[dict(id='ball',name='羽毛球')],
               invitations=[], friendship='none', partner='none', recallVersion=0)
recalls, reads, paths, errors = [], [], [], []
contacts = [contact]
choice = ['pending']
offers = []
seen = '/friendship/matches/card/seen'


def route_api(route):
    req = route.request
    u = urlsplit(req.url)
    path = u.path.removeprefix('/student/api/v1')
    paths.append(path)
    data = {'items': []}
    if path == '/me':
        data = dict(account='fixture', username='合成账号', isolated=True)
    elif path == '/school/profile/verification':
        data = {'bound': True}
    elif path == '/notices':
        data = dict(items=[], activities=[], targeting=False)
    elif path in ('/school/exams', '/school/scores'):
        data = []
    elif path == '/school/schedule/snapshot':
        data = dict(weeks=[], version='0')
    elif path == '/market/inbox':
        data = dict(me=dict(id='self', name='我', label='测试', student=True), threads=[], schoolsReady=True)
    elif path == '/friendship/status':
        data = dict(eligible=True, authenticated=True, registered=True, paused=False, unread=contact['unread'],
                    roundId='2027-01-01', cutoffAt=now, revealAt=now, resultRoundId='2026-12-25', resultState='ready')
    elif path == '/friendship/rounds/2026-12-25/candidates':
        data = dict(items=[dict(card, decision=choice[0]) for card in offers])
    elif path == seen:
        assert req.method == 'POST'
        if paths.count(seen) == 1:
            return route.fulfill(status=503, json={})
        data = {'ok': True}
    elif path == '/friendship/matches/card/decision':
        assert req.method == 'PUT'
        choice[0] = req.post_data_json['decision']
    elif path == '/friendship/conversations':
        data = dict(items=contacts)
    elif path == '/friendship/messages/pending':
        query = parse_qs(u.query)
        reads.append(query)
        second = 'after' in query
        data = dict(messages=[dict(id='m2' if second else 'm1', thread=thread,
                                   text='下午有空吗' if second else '周末见', at=now-2000 if second else now-3000)],
                    more=not second, expired=[])
    elif path == '/friendship/relationships/' + thread:
        body = req.post_data_json
        if body['action'] == 'read':
            assert body['lastId'] == 'm2'
            contact['unread'] = 0
        else:
            assert body == dict(action='request',kind='friendship')
            contact['friendship'] = 'sent'
    elif path == '/friendship/invitations':
        invite = req.post_data_json
        assert req.method == 'POST' and invite['thread'] == thread and invite['activity'] == 'ball'
        assert invite['at'] == int(when.timestamp() * 1000) and invite['end'] == invite['at'] + 3600000
        contact['invitations'].append(dict(invite, revision=1, mine=True, state='pending'))
    elif path == '/friendship/conversations/' + thread + '/messages':
        assert req.post_data_json['text'] == '合成会话回复'
        data = dict(id='m3', thread=thread, at=now, recalled=False)
    elif path == '/friendship/conversations/' + thread + '/messages/m3/recall':
        assert req.method == 'POST'
        recalls.append(dict(id='m3', mine=True, at=now))
        contact['recallVersion'] = len(recalls)
    elif path == '/friendship/recalls':
        data = dict(items=recalls, ids=[m['id'] for m in recalls])
    route.fulfill(json=data)


with sync_playwright() as pw, pw.chromium.launch(executable_path=os.environ.get('WEB_BROWSER')) as browser:
    page = browser.new_page(viewport={'width': 390, 'height': 844})
    page.set_default_timeout(10000)
    page.route('**/student/api/v1/**', route_api)
    page.on('pageerror', lambda e: errors.append(e.name))
    page.on('dialog', lambda d: d.accept())
    page.add_init_script("sessionStorage.setItem('wxd:session','isolated-fixture')")
    page.goto(url)
    expect(page.locator('.welcome')).to_be_visible(timeout=12000)
    page.evaluate("location.hash='#'+['校园生活','同频交友',''].map(encodeURIComponent).join('/')")
    expect(page.locator('.friends-list button')).to_be_visible()
    assert seen not in paths and not reads
    offscreen = page.add_style_tag(content='.friend-cards { margin-top: 1500px }')
    offers.append(dict(matchId='card', peer=dict(peer, publicId='peer'), decisionUntil=now+999999, state='ready',
                       scores=dict(friendship=84), relaxed=True, commonCount=8, reasons=['都喜欢读书'],
                       sourceCategories=None, mySourceCategories=['questionnaire', 'private-fixture']))
    page.get_by_text('刷新状态', exact=True).click()
    cards = page.locator('.friend-cards')
    expect(cards).to_contain_text('同频 84 分')
    expect(cards).to_contain_text('放宽')
    expect(cards).not_to_be_in_viewport()
    assert seen not in paths
    page.evaluate("Object.defineProperty(document, 'hidden', {configurable: true, value: true})")
    offscreen.evaluate('e=>e.remove()')
    cards.scroll_into_view_if_needed()
    expect(cards).to_be_in_viewport()
    assert seen not in paths
    with page.expect_response('**' + seen) as first:
        page.evaluate("delete document.hidden; document.dispatchEvent(new Event('visibilitychange'))")
        cards.scroll_into_view_if_needed()
    assert first.value.status == 503
    with page.expect_response('**' + seen) as retry:
        page.get_by_text('刷新状态', exact=True).click()
        cards.scroll_into_view_if_needed()
    assert retry.value.ok
    cards.get_by_text('查看匹配依据').click()
    expect(cards).to_contain_text('共同回答 8 题')
    expect(cards).to_contain_text('对方 · 仅基本条件')
    expect(cards).to_contain_text('我 · 性格问答')
    expect(cards).not_to_contain_text('private-fixture')
    assert not reads
    page.locator('.friend-cards').get_by_text('想认识', exact=True).click()
    expect(page.locator('.friend-cards')).to_contain_text('撤回选择')
    page.locator('.friends-list button').click()
    log = page.locator('.friend-chat .ll-log')
    expect(log).to_contain_text('下午有空吗')
    assert all(q['thread'] == [thread] for q in reads) and any(q.get('after') == ['m1'] for q in reads)
    page.get_by_label('好友消息').fill('合成会话回复')
    page.get_by_label('好友消息').press('Enter')
    expect(log).to_contain_text('合成会话回复')
    log.locator('.own .chat-bubble').press('Shift+F10')
    page.get_by_role('menuitem', name='撤回').click()
    expect(log).to_contain_text('你撤回了一条消息')
    expect(log).not_to_contain_text('合成会话回复')
    assert recalls and page.evaluate("!JSON.stringify([sessionStorage,localStorage]).includes('合成会话回复')")
    assert contact['unread'] == 0
    recalls.append(dict(id='m2',mine=False,at=now-2000))
    contact['recallVersion'] = len(recalls)
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
    expect(log).to_contain_text('测试同学撤回了一条消息')
    expect(log).not_to_contain_text('下午有空吗')
    assert page.locator('.friend-chat').evaluate('e=>e.scrollWidth<=e.clientWidth+1')
    page.get_by_label('邀约与好友管理').click()
    page.get_by_text('申请成为好友', exact=True).click()
    expect(page.locator('.friend-relations')).to_contain_text('等待对方确认')
    page.get_by_text('发起邀约', exact=True).click()
    expect(page.get_by_label('共同活动')).to_have_value('ball')
    when = (datetime.now(timezone(timedelta(hours=8))) + timedelta(days=2)).replace(hour=9,minute=0,second=0,microsecond=0)
    page.locator('input[name=at]').fill(when.strftime('%Y-%m-%dT%H:%M'))
    page.locator('input[name=end]').fill((when + timedelta(hours=1)).strftime('%Y-%m-%dT%H:%M'))
    page.locator('input[name=place]').fill('测试球馆')
    page.get_by_text('发送邀约', exact=True).click()
    expect(page.locator('.friend-relations')).to_contain_text('测试球馆')
    contacts.clear()
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
    expect(page.locator('.ll-state')).to_contain_text('权限已变化')
    expect(page.locator('.friend-chat')).to_have_count(0)
    assert paths.count(seen) == 2
    assert '/friendship/messages/ack' not in paths and not errors, errors
    print('friend scores, visibility, seen retry, scoped pending, read, send, recall, relationships and revocation passed')
