"""Single-account walkthrough. Emit only fixed stage names and control counts."""
import argparse
from html.parser import HTMLParser
from http.client import HTTPConnection, HTTPException
import os
import sys
import time
from contextlib import contextmanager
import uuid
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import Error, sync_playwright

HOME = "https://www.hitwh.edu.cn/"
PORTAL = "https://i.hitwh.edu.cn/mhsy/index"
HOSTS = {
    "www.hitwh.edu.cn": "CAMPUS",
    "webvpn.hitwh.edu.cn": "VPN",
    "i.hitwh.edu.cn": "PORTAL_HOST",
    "jwts.hitwh.edu.cn": "JWTS",
}


class PublicEntry(HTMLParser):
    """Only report a known visible label and the shape of its link."""
    def __init__(self):
        super().__init__()
        self.path = []
        self.matches = []
        self.target = None

    def handle_starttag(self, tag, attrs):
        if tag in ("div", "a", "script", "style"):
            self.path.append(tag)
        if tag == "a":
            a = dict(attrs)
            href = (a.get("href") or "").strip()
            kind = "EVENT" if not href or href.startswith("#") or "onclick" in a else {
                "https": "HTTPS", "http": "HTTP", "": "RELATIVE"
            }.get(urlsplit(href).scheme, "OTHER")
            self.target = kind, "NEW" if a.get("target") == "_blank" else "CURRENT"

    def handle_endtag(self, tag):
        if self.path and self.path[-1] == tag:
            self.path.pop()
        if tag == "a":
            self.target = None

    def handle_data(self, data):
        if self.target and self.path[-1:] == ["a"] and data.strip() == "统一身份认证登录":
            self.matches.append((" > ".join(self.path[-4:]), *self.target))


def public_structure(html):
    parser = PublicEntry()
    parser.feed(html)
    parser.close()
    if len(parser.matches) != 1:
        raise ValueError("unexpected public page")
    return parser.matches[0]


def inspect_public_entry():
    # HITWH 的 HTTP 例外仅允许匿名读取固定首页，不共享浏览器、凭据或重定向。
    client = HTTPConnection("jwts.hitwh.edu.cn", timeout=8)
    try:
        client.request("GET", "/", headers={"Accept": "text/html", "Connection": "close"})
        response = client.getresponse()
        if response.status != 200 or response.headers.get_content_type() != "text/html":
            raise ValueError("unexpected public response")
        body = response.read(1024 * 1024 + 1)
        if len(body) > 1024 * 1024:
            raise ValueError("oversize public response")
        print("PUBLIC_HTTP_ONLY", *public_structure(body.decode("utf-8", "replace")))
    finally:
        client.close()


def failure_stage(error):
    if error.startswith("net::ERR_CERT_"):
        return "CERTIFICATE_ERROR"
    if error.startswith("net::ERR_SSL_"):
        return "TLS_ERROR"
    return "CONNECTION_FAILED"


def stage(url):
    try:
        parts = urlsplit(url)
        if parts.scheme != "https":
            return "INSECURE"
        if parts.username is not None or parts.port not in (None, 443):
            return "OUTSIDE"
        host = parts.hostname or ""
    except ValueError:
        return "OUTSIDE"
    if not host.endswith((".hitwh.edu.cn", ".hit.edu.cn")):
        return "OUTSIDE"
    return HOSTS.get(host, "SCHOOL_HOST")


def navigation_issue(url, error=None):
    # 页面类别仅供诊断，不能将 HTTP 页面当作可信认证结果。
    role = stage(url)
    if role == "INSECURE" and url.startswith("http:"):
        role = HOSTS.get(urlsplit(url).hostname, "INSECURE")
        return f"{role} HTTP_BLOCKED"
    return f"{role} {failure_stage(error) if error else 'OUTSIDE_BLOCKED'}"


# Only known navigation labels may be emitted, never arbitrary DOM text or field values.
PORTAL_STRUCTURE = """() => {
 const result = [];
 const seenEntries = new Set();
 for (const e of document.querySelectorAll('li,a,button,p,div,span,[role=tab]')) {
   const text = e.textContent.trim();
   if (!['应用','新教务平台','统一身份认证登录'].includes(text) ||
       !e.getClientRects().length || [...e.children].some(c=>c.textContent.trim()===text)) continue;
   // 同一张应用卡片可能同时含标题和悬停文案，独立的同名卡片仍需分别核对。
   const item = e.closest('li');
   if (text === '新教务平台' && item) {
     if (seenEntries.has(item)) continue;
     seenEntries.add(item);
   }
   const a = e.closest('a') || item?.querySelector('a');
   const path = [];
   for (let node=e; node && path.length<5; node=node.parentElement)
     path.push(node.localName);
   const proto = a?.getAttribute('href') ? a.protocol : 'none';
   result.push([text, path.reverse().join(' > '),
       ['http:', 'https:', 'none'].includes(proto) ? proto : 'event',
       a?.target==='_blank' ? 'new-tab' : 'unspecified',
       getComputedStyle(e).cursor==='pointer' ? 'pointer' : 'default']);
 }
 return result;
}"""

PROFILE_STRUCTURE = """() => {
 const visible = e => e.getClientRects().length && getComputedStyle(e).visibility === 'visible';
 const title = [...document.querySelectorAll('p,h2,h3,h4,span')]
     .find(e => visible(e) && e.textContent.trim() === '个人中心');
 if (!title) return null;
 let card = title.parentElement;
 // 门户把标题和图标放在同一行，资料位于紧随其后的内容区。
 if (card?.children.length === 2 && title.nextElementSibling?.matches('a') &&
     card.nextElementSibling?.matches('div') && card.parentElement?.children.length === 2)
   card = card.parentElement;
 while (card && card !== document.body && card.children.length === 1)
   card = card.parentElement;
 if (!card || card === document.body) return null;
 const labels = ['姓名','学号','学工号','工号','学院','院系','部门','单位','专业','年级',
                 '班级','学制','身份','校区','学校','所在单位','所属学院','人员类别'];
 const links = ['查看详情','个人信息','个人资料','基本信息','我的信息','身份信息','更多','详情'];
 const fields = new Set(), actions = new Set();
 for (const el of card.querySelectorAll('label,dt,th,td,li,span,p,div,a,button,strong,b,[role=button]')) {
   if (!visible(el)) continue;
   const text = el.innerText.trim();
   const key = text.split(/[：:]/, 1)[0].trim();
   if (labels.includes(key)) fields.add(key);
   const action = text || el.getAttribute('aria-label') || el.title;
   if (links.includes(action) && (el.closest('a,button,[role=button]') ||
       getComputedStyle(el).cursor === 'pointer')) actions.add(action);
 }
 return {fields:[...fields], actions:[...actions]};
}"""

def profile_link(page):
    """Identify the adjacent portal icon. The user chooses whether to open it."""
    if stage(page.url) != "PORTAL_HOST":
        return None
    title = page.locator("p:visible").and_(page.get_by_text("个人中心", exact=True))
    icon = title.locator("xpath=following-sibling::*[1][self::a][img]")
    if icon.count() != 1:
        return None
    href = icon.evaluate("el => el.href")
    return icon if href and stage(href) == "PORTAL_HOST" else None


def enrollment_structure(page):
    """Report only allowlisted labels and cell layout, never the adjacent values."""
    if stage(page.url) != "PORTAL_HOST" or not page.get_by_text("学籍信息", exact=True).count():
        return None
    reports = [frame for frame in page.frames
               if frame.url.startswith("https://fanruan.hitwh.edu.cn/")]
    if len(reports) != 1:
        return None
    return reports[0].evaluate("""() => {
        const fields = ['学号','姓名','性别','学院','专业','班级','年级','学制','入学日期','学籍状态'];
        const result = {};
        for (const cell of document.querySelectorAll('td,th')) {
            if (cell.colSpan !== 1 || !cell.getClientRects().length ||
                getComputedStyle(cell).visibility === 'hidden') continue;
            const key = cell.innerText.replace(/[\\s：:]/g, '');
            if (!fields.includes(key)) continue;
            const next = cell.nextElementSibling;
            // 标签跨一列，值跨两列。重复或版式变化时不推断对应关系。
            const paired = next?.matches('td,th') && next.colSpan === 2 &&
                next.getClientRects().length && getComputedStyle(next).visibility !== 'hidden';
            result[key] = paired && !(key in result) ? 'PAIR' : 'CHECK_LAYOUT';
        }
        return result;
    }""")


STRUCTURE = """() => {
 const visible = e => e.getClientRects().length > 0;
 const count = css => [...document.querySelectorAll(css)].filter(visible).length;
 const labels = ['数据库VPN','统一身份认证','应用','新教务平台','统一身份认证登录','个人信息','统一认证',
                 '哈工大APP验证码','短信验证码'];
 const trust = [...document.querySelectorAll('div,p,span,h2,h3,[role=dialog]')]
    .some(e => visible(e) && e.innerText?.includes('是否信任此登录设备'));
 const nav = new Set([...document.querySelectorAll('a,button,span,li,p,[role=tab]')]
    .filter(visible).map(e => e.textContent.replace(/\\s/g,'')));
 return [count('form'), count('iframe'), count('button,[role=button]'),
         trust ? ['WAITING_DEVICE_TRUST'] : labels.filter(label => nav.has(label))];
}"""


@contextmanager
def session(browser, directory, visible):
    options = {"channel": "msedge"} if sys.platform == "win32" else {}
    if executable := os.environ.get("YOUPU_CHROMIUM"):
        options = {"executable_path": executable}
    context = browser.launch_persistent_context(
        directory, headless=not visible, permissions=[], accept_downloads=False,
        service_workers="block", chromium_sandbox=True, no_viewport=visible,
        **options,
    )
    try:
        def guard(route):
            req = route.request
            if req.url.startswith("http:") or (req.is_navigation_request()
                    and stage(req.url) in ("INSECURE", "OUTSIDE")):
                if req.is_navigation_request():
                    print(navigation_issue(req.url), flush=True)
                route.abort()
            else:
                route.continue_()

        def failed(req):
            if req.is_navigation_request() and req.failure != "net::ERR_FAILED":
                print(navigation_issue(req.url, req.failure or ""), flush=True)

        context.on("requestfailed", failed)
        context.route("**/*", guard)
        yield context
    finally:
        context.close()


def check_entry(page):
    page.goto(HOME, wait_until="domcontentloaded", timeout=30000)
    if stage(page.url) != "CAMPUS":
        raise ValueError("unexpected landing page")
    if page.evaluate("async () => (await navigator.permissions.query({name:'geolocation'})).state") != "denied":
        raise ValueError("location permission")
    print("CAMPUS LOCATION_DENIED", flush=True)
    entry = page.locator('a[href^="https://"]').filter(has_text="数据库VPN")
    hrefs = entry.evaluate_all("els => [...new Set(els.map(e => e.href))]")
    if hrefs != ["https://webvpn.hitwh.edu.cn/"]:
        raise ValueError("unverified entrance")
    print("DATABASE_VPN_LINK_VERIFIED", flush=True)
    return hrefs[0]


def walk(browser, directory, visible, open_login=False, portal=False):
    with session(browser, directory, visible) as context:
        page = context.pages[0] if context.pages else context.new_page()
        address = PORTAL if portal else check_entry(page)
        if not visible:
            return
        if open_login or portal:
            try:
                page.goto(address, wait_until="domcontentloaded", timeout=30000)
            except Error:
                print("NAVIGATION_STOPPED", flush=True)
        # User operates the window. No screenshots, tracing, storage export or form entry.
        previous = {}
        deadline = time.monotonic() + 900
        while context.pages and time.monotonic() < deadline:
            for tab in context.pages:
                current = stage(tab.url)
                if current in ("OUTSIDE", "INSECURE"):
                    continue
                try:
                    details = tab.evaluate(PORTAL_STRUCTURE) if current == "PORTAL_HOST" else []
                    profile = tab.evaluate(PROFILE_STRUCTURE) if current == "PORTAL_HOST" else None
                    has_icon = profile_link(tab) is not None
                    enrollment = enrollment_structure(tab)
                    result = (current, tab.evaluate(STRUCTURE), details, profile, has_icon, enrollment)
                    if previous.get(tab) != result:
                        previous[tab] = result
                        forms, frames, buttons, labels = result[1]
                        print(current, "forms", forms, "frames", frames, "buttons", buttons,
                              "nav", labels, flush=True)
                        if details:
                            print("STRUCTURE", details, flush=True)
                        if profile is not None:
                            print("PROFILE_LABELS", profile, flush=True)
                        if has_icon:
                            print("PORTAL_PROFILE_ICON", flush=True)
                        if enrollment is not None:
                            print("ENROLLMENT_LAYOUT", enrollment, flush=True)
                except Error:
                    if not tab.is_closed():
                        previous.pop(tab, None)
            if context.pages:
                try:
                    context.pages[-1].wait_for_timeout(1000)
                except Error:
                    if not context.pages:
                        return


def main():
    cli = argparse.ArgumentParser()
    cli.add_argument("--visible", action="store_true")
    cli.add_argument("--open-login", action="store_true")
    cli.add_argument("--portal", action="store_true")
    cli.add_argument("--inspect-jwts", action="store_true")
    cli.add_argument("--profile", type=uuid.UUID)
    args = cli.parse_args()
    if args.inspect_jwts:
        if args.profile or args.open_login or args.visible or args.portal:
            cli.error("Public inspection must be isolated")
        return inspect_public_entry()
    if not args.profile:
        cli.error("A dedicated profile UUID is required")
    if (args.portal or args.open_login) and not args.visible:
        cli.error("Interactive navigation requires --visible")
    root = Path(os.environ.get("PROFILE_ROOT", Path(__file__).resolve().parents[2] / ".local" / "campus-walk-v1"))
    directory = root / str(args.profile)
    directory.mkdir(mode=0o700, exist_ok=True, parents=True)
    with sync_playwright() as pw:
        walk(pw.chromium, directory, args.visible, args.open_login, args.portal)


if __name__ == "__main__":
    try:
        main()
    except (Error, ValueError, OSError, HTTPException) as exc:
        print("WALK_STOPPED", type(exc).__name__, flush=True)
        sys.exit(1)
