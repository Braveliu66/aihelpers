import unittest
from walk import stage

class WalkTests(unittest.TestCase):
    def test_public_entry_does_not_follow_or_expose_destinations(self):
        from walk import public_structure
        fixture = """<div><div><div><a href="/?ticket=secret">统一身份认证登录</a></div></div></div>"""
        self.assertEqual(public_structure(fixture), ("div > div > div > a", "RELATIVE", "CURRENT"))
        with self.assertRaises(ValueError):
            public_structure("<a>错误页面</a>")
        with self.assertRaises(ValueError):
            public_structure(fixture + fixture)

    def test_navigation_diagnostics_keep_only_role_and_reason(self):
        from walk import navigation_issue
        self.assertEqual(navigation_issue("http://jwts.hitwh.edu.cn/?ticket=private"), "JWTS HTTP_BLOCKED")
        self.assertEqual(navigation_issue("https://jwts.hitwh.edu.cn/path", "net::ERR_CERT_DATE_INVALID"),
                         "JWTS CERTIFICATE_ERROR")
        self.assertEqual(navigation_issue("https://i.hitwh.edu.cn/?account=secret", "net::ERR_SSL_PROTOCOL_ERROR"),
                         "PORTAL_HOST TLS_ERROR")
        self.assertEqual(navigation_issue("https://other.example/?token=secret"), "OUTSIDE OUTSIDE_BLOCKED")
        self.assertEqual(stage("http://jwts.hitwh.edu.cn/"), "INSECURE")

    def test_login_errors_never_include_urls_or_tickets(self):
        from walk import failure_stage
        self.assertEqual(failure_stage("net::ERR_CERT_DATE_INVALID"), "CERTIFICATE_ERROR")
        self.assertEqual(failure_stage("net::ERR_SSL_PROTOCOL_ERROR"), "TLS_ERROR")
        self.assertEqual(failure_stage("net::ERR_CONNECTION_TIMED_OUT https://example.org/?ticket=secret"), "CONNECTION_FAILED")

    def test_no_url_data_is_echoed(self):
        self.assertEqual(stage("https://webvpn.hitwh.edu.cn/?ticket=private"), "VPN")
        self.assertEqual(stage("https://i.hitwh.edu.cn/path?token=private"), "PORTAL_HOST")
        self.assertEqual(stage("https://hitwh.edu.cn.evil.example/"), "OUTSIDE")
        self.assertEqual(stage("http://i.hitwh.edu.cn/path"), "INSECURE")
        self.assertEqual(stage("https://a.hitwh.edu.cn/"), "SCHOOL_HOST")
        self.assertEqual(stage("https://user:pass@i.hitwh.edu.cn/"), "OUTSIDE")
        self.assertEqual(stage("https://webvpn.hitwh.edu.cn:444/"), "OUTSIDE")
