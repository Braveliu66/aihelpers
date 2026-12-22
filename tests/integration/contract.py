"""Verify shared examples and optionally a local HTTPS instance with both sources off."""
import json
import ssl
import sys
from pathlib import Path
from urllib.request import HTTPSHandler, ProxyHandler, build_opener

import jsonschema
import yaml

root = Path(__file__).resolve().parents[2]
api = root / "contracts/openapi"
spec = yaml.safe_load((api / "aihelper.yaml").read_text(encoding="utf-8"))


def validate(data, schema):
    validator = jsonschema.Draft202012Validator
    schema = {**schema, "components": spec["components"]}
    validator.check_schema(schema)
    validator(schema, format_checker=validator.FORMAT_CHECKER).validate(data)


validate(json.loads((api / "feed.json").read_text(encoding="utf-8")),
         spec["components"]["schemas"]["Feed"])
if "--live" in sys.argv:
    context = ssl.create_default_context(cafile=str(root / ".local/cert.pem"))
    client = build_opener(ProxyHandler({}), HTTPSHandler(context=context))
    for route, details in spec["paths"].items():
        response = details["get"]["responses"]["200"]
        if "$ref" in response:
            response = spec["components"]["responses"][response["$ref"].split("/")[-1]]
        with client.open("https://127.0.0.1:8443" + route, timeout=5) as stream:
            assert stream.headers.get_content_type() == "application/json"
            body = json.load(stream)
        validate(body, response["content"]["application/json"]["schema"])
        if route == "/api/v1/feed":
            for section in body.values():
                assert section["status"] == "disabled" and not section["items"]
        print(route, "OK")
print("Contract OK")
