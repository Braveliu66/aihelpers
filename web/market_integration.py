"""Two local sessions against test-service.ps1 -MarketChat. Never use public accounts."""
import secrets
import base64
import os
from playwright.sync_api import sync_playwright, expect
from live_smoke import base, sql

assert base in ('http://127.0.0.1:18778', 'http://127.0.0.1:30778')
assert sql('SELECT current_database()') == 'aihelper_test'

def register(browser,name):
    p = browser.new_page(viewport={'width':1440,'height':900})
    p.set_default_timeout(10000)
    p.goto(base)
    expect(p.locator('.connection')).to_contain_text('隔离测试')
    p.get_by_role('button',name='注册',exact=True).click()
    p.locator('[name=username]').fill(name)
    p.locator('[name=password]').fill(secrets.token_hex(15))
    p.get_by_role('button',name='注册并登录').click()
    expect(p.locator('.welcome')).to_contain_text(name)
    return p

path = os.environ.get('WEB_BROWSER')
with sync_playwright() as pw, pw.chromium.launch(executable_path=path,channel=None if path else 'msedge') as browser:
    seller = register(browser,'测试卖家')
    seller.on('dialog',lambda d:d.accept())
    buyer = register(browser,'测试买家')
    sql("""INSERT INTO school_identity(school,student,profile_id,account_id)
        SELECT 'hitwh','fixture-chat-seller',uuidv7(),id FROM app_account
        WHERE username='测试卖家' AND current_database()='aihelper_test'""")
    ok = seller.evaluate("""async () => {
        const r=await fetch('/student/api/v1/market/action',{method:'POST',
          headers:{'Content-Type':'application/json','X-Student-Web':'1','X-Web-Session':sessionStorage.getItem('wxd:session')},
          body:JSON.stringify({op:'publish',scope:'city',title:'同城测试教材',price:900,condition:'九成新',category:'教材',description:'无划线',place:'图书馆'})})
        return r.status
    }""")
    assert ok==200,ok
    buyer.locator('nav').get_by_text('校园生活',exact=True).click()
    buyer.get_by_text('同城测试教材',exact=True).click()
    buyer.get_by_label('联系内容').fill('这本书还在吗？')
    buyer.get_by_text('发送联系申请',exact=True).click()
    expect(buyer.locator('.market-chat')).to_contain_text('等待卖家',timeout=8000)
    expect(seller.locator('.market-alert')).to_contain_text('联系申请',timeout=26500)
    seller.locator('.market-alert').get_by_text('查看').click()
    expect(seller.locator('.ll-log')).to_contain_text('这本书还在吗？')
    seller.get_by_role('button',name='同意联系').click()
    seller.get_by_label('联系内容').fill('还在，图书馆见。')
    seller.get_by_role('button',name='发送',exact=True).click()
    expect(buyer.locator('.ll-log')).to_contain_text('还在，图书馆见。',timeout=12500)
    expect(buyer.locator('[title="集市聊天"] .market-count')).to_have_count(0)
    expect(seller.locator('[title="集市聊天"] .market-count')).to_have_count(0)
    import time
    for _ in range(15):
        if sql("select count(*) from market.delivery where status='waiting' and seen")=='2': break
        time.sleep(.4)
    else: raise AssertionError("Expected two seen, unacknowledged relay messages")
    seller.locator('.own .chat-bubble').click(button='right')
    seller.get_by_role('menuitem',name='撤回').click()
    for user in (seller,buyer):
        expect(user.locator('.ll-log')).to_contain_text('撤回了一条消息',timeout=18000)
        expect(user.locator('.ll-log')).not_to_contain_text('还在，图书馆见。')
    photo = seller.evaluate("document.createElement('canvas').toDataURL().split(',')[1]")
    seller.locator('.trade-picker input').set_input_files({
        'name':'test.png','mimeType':'image/png','buffer':base64.b64decode(photo)})
    seller.get_by_role('button',name='发送图片').click()
    buyer.locator('.trade-thumbnail').wait_for(timeout=18000)
    seller.locator('.own .chat-bubble').click(button='right')
    seller.get_by_role('menuitem',name='撤回').click()
    for user in (seller,buyer):
        expect(user.locator('.ll-log .trade-thumbnail')).to_have_count(0,timeout=18000)
        expect(user.locator('.ll-log .chat-stamp').filter(has_text='撤回了一条消息')).to_have_count(2)
    buyer.reload()
    expect(buyer.locator('.ll-log .chat-stamp').filter(has_text='撤回了一条消息')).to_have_count(2,timeout=18000)
    expect(buyer.locator('.ll-log .trade-thumbnail')).to_have_count(0)
    expect(buyer.locator('.ll-log')).not_to_contain_text('还在，图书馆见。')
    print('PASS: separate buyer and seller, real local TLS gateway, alert, approval, seen without ack, text and photo recall')
