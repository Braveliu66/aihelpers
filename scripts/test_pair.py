import ssl
import tempfile
import unittest
from pathlib import Path

from pair import provision, new_key, parse_address
from cryptography import x509



class PairTest(unittest.TestCase):
    def test_reject_address_injection(self):
        for value in ["http://host:123", "x:70000", "a:0", "a@b:443", "x:1/path", "x:1\nx", "*.com:1"]:
            with self.assertRaises(ValueError):
                parse_address(value)

    def test_public_only(self):
        key = new_key()
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "keys"
            provision(dest, "api.example.org:4567", key.public_key())
            self.assertEqual(x509.load_pem_x509_certificate((dest / "client.pem").read_bytes()).public_key(), key.public_key())
            self.assertEqual([f.name for f in dest.iterdir() if b"PRIVATE KEY" in f.read_bytes()], ["key.pem"])
            self.assertNotEqual((dest / "client-ca.pem").read_bytes(), (dest / "ca.pem").read_bytes())
            server = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server.load_cert_chain(dest / "server.pem", dest / "key.pem")
            self.assertEqual((dest / "endpoint.txt").read_text(), "api.example.org:4567")
            with self.assertRaises(FileExistsError):
                provision(dest, "api.example.org:4567", new_key().public_key())


if __name__ == "__main__":
    unittest.main()
