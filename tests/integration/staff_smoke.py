import http.cookiejar
import json
import os
import unittest
import uuid
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlparse
from urllib.request import HTTPCookieProcessor, Request, build_opener

from compose_smoke import BASE_URL

REQUIRED_ENV = (
    "PROOFFLOW_STAFF_USERNAME",
    "PROOFFLOW_STAFF_PASSWORD",
    "PROOFFLOW_STAFF_OTHER_USERNAME",
    "PROOFFLOW_STAFF_OTHER_PASSWORD",
)
ENV_HINT = (
    "Requires a running stack with PROOFFLOW_STAFF_ENABLED=true, MySQL migrations V001-V005, "
    "PROOFFLOW_EVIDENCE_PERSISTENCE=true (MinIO), two staff accounts in different tenants, and env vars: "
    + ", ".join(REQUIRED_ENV)
    + " (plus PROOFFLOW_SMOKE_URL if not http://127.0.0.1:8080)."
)


def _is_loopback_http(url):
    parsed = urlparse(url)
    return parsed.scheme == "http" and parsed.hostname in {"127.0.0.1", "localhost", "::1"}


def _encode_multipart(field_name, filename, content_type, payload):
    boundary = f"proofflow-{uuid.uuid4().hex}"
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode("utf-8") + payload + f"\r\n--{boundary}--\r\n".encode("utf-8")
    return body, f"multipart/form-data; boundary={boundary}"


class StaffSession:
    def __init__(self):
        self.jar = http.cookiejar.CookieJar()
        self.opener = build_opener(HTTPCookieProcessor(self.jar))
        self.loopback_http = _is_loopback_http(BASE_URL)
        self.csrf = None

    def _clear_secure_on_loopback(self):
        if not self.loopback_http:
            return
        for cookie in self.jar:
            cookie.secure = False

    def request(self, path, *, method="GET", body=None, headers=None, include_csrf=False):
        req_headers = dict(headers or {})
        if include_csrf:
            if not self.csrf:
                raise RuntimeError("CSRF token has not been fetched yet")
            req_headers[self.csrf["headerName"]] = self.csrf["token"]
        req = Request(f"{BASE_URL}{path}", data=body, headers=req_headers, method=method)
        try:
            response = self.opener.open(req, timeout=10)
            self._clear_secure_on_loopback()
            return response
        except HTTPError:
            self._clear_secure_on_loopback()
            raise

    def request_json(self, path, *, method="GET", payload=None, include_csrf=False):
        data = None
        headers = {}
        if payload is not None:
            data = json.dumps(payload).encode("utf-8")
            headers["Content-Type"] = "application/json"
        with self.request(path, method=method, body=data, headers=headers, include_csrf=include_csrf) as response:
            return response.status, response.headers, json.load(response)

    def fetch_csrf(self):
        _, _, body = self.request_json("/api/v1/staff/csrf")
        for key in ("headerName", "parameterName", "token"):
            if not body.get(key):
                raise AssertionError(f"Missing {key} in /api/v1/staff/csrf response")
        self.csrf = body
        return body

    def login(self, username, password):
        self.fetch_csrf()
        form = urlencode({"username": username, "password": password}).encode("utf-8")
        with self.request(
            "/api/v1/staff/login",
            method="POST",
            body=form,
            headers={"Content-Type": "application/x-www-form-urlencoded"},
            include_csrf=True,
        ) as response:
            if response.status != 204:
                raise AssertionError(f"Expected 204 from /api/v1/staff/login, got {response.status}")
        # Spring Security rotates the CSRF token upon authentication.
        self.fetch_csrf()
        status, _, identity = self.request_json("/api/v1/staff/me")
        if status != 200:
            raise AssertionError(f"Expected 200 from /api/v1/staff/me, got {status}")
        return identity

    def logout(self):
        if not self.csrf:
            self.fetch_csrf()
        with self.request("/api/v1/staff/logout", method="POST", body=b"", include_csrf=True) as response:
            return response.status


class StaffSmokeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        missing = [name for name in REQUIRED_ENV if not os.environ.get(name)]
        if missing:
            raise unittest.SkipTest(f"Missing {', '.join(missing)}. {ENV_HINT}")
        cls.username_a = os.environ["PROOFFLOW_STAFF_USERNAME"]
        cls.password_a = os.environ["PROOFFLOW_STAFF_PASSWORD"]
        cls.username_b = os.environ["PROOFFLOW_STAFF_OTHER_USERNAME"]
        cls.password_b = os.environ["PROOFFLOW_STAFF_OTHER_PASSWORD"]

        probe = StaffSession()
        try:
            probe.fetch_csrf()
        except HTTPError as error:
            if error.code == 404:
                raise unittest.SkipTest(f"Staff mode is disabled at {BASE_URL} (/api/v1/staff/csrf returned 404). {ENV_HINT}")
            raise
        except URLError as error:
            raise unittest.SkipTest(f"Target stack is unreachable at {BASE_URL} ({error.reason}). {ENV_HINT}")

    def test_staff_session_case_evidence_and_tenant_isolation(self):
        session_a = StaffSession()
        session_b = StaffSession()
        logged_in_a = False
        logged_in_b = False
        try:
            me_a = session_a.login(self.username_a, self.password_a)
            logged_in_a = True
            self.assertTrue(me_a.get("tenantId"))
            self.assertTrue(me_a.get("actorId"))

            status, headers, created = session_a.request_json(
                "/api/v1/cases",
                method="POST",
                payload={"title": f"Staff smoke {uuid.uuid4().hex[:8]}", "description": "Staff session smoke"},
                include_csrf=True,
            )
            self.assertEqual(status, 201)
            case_id = created["id"]
            case_path = f"/api/v1/cases/{case_id}"
            self.assertEqual(headers["Location"], case_path)
            self.assertEqual((created["status"], created["version"]), ("OPEN", 1))

            payload = b"%PDF-1.7\nProofFlow staff session smoke\n"
            multipart_body, content_type = _encode_multipart("file", "smoke.pdf", "application/pdf", payload)
            try:
                with session_a.request(
                    f"{case_path}/evidence",
                    method="POST",
                    body=multipart_body,
                    headers={"Content-Type": content_type},
                    include_csrf=True,
                ) as response:
                    self.assertEqual(response.status, 201)
                    uploaded = json.load(response)
            except HTTPError as error:
                if error.code in (404, 405):
                    raise unittest.SkipTest(
                        f"Evidence endpoints are disabled at {BASE_URL} (HTTP {error.code}). {ENV_HINT}"
                    )
                raise

            evidence_id = uploaded["id"]
            self.assertEqual(uploaded["caseId"], case_id)
            self.assertEqual(uploaded["filename"], "smoke.pdf")
            self.assertEqual(uploaded["sizeBytes"], len(payload))
            self.assertEqual(uploaded["uploadedBy"], me_a["actorId"])

            list_status, _, attachments = session_a.request_json(f"{case_path}/evidence")
            self.assertEqual(list_status, 200)
            self.assertTrue(any(item["id"] == evidence_id and item["sizeBytes"] == len(payload) for item in attachments))

            with session_a.request(f"{case_path}/evidence/{evidence_id}") as response:
                self.assertEqual(response.status, 200)
                self.assertEqual(response.read(), payload)

            me_b = session_b.login(self.username_b, self.password_b)
            logged_in_b = True
            self.assertNotEqual(
                me_b["tenantId"],
                me_a["tenantId"],
                "PROOFFLOW_STAFF_OTHER_USERNAME must belong to a different tenant to verify tenant isolation",
            )

            for hidden_path in (case_path, f"{case_path}/evidence", f"{case_path}/evidence/{evidence_id}"):
                with self.assertRaises(HTTPError) as error:
                    session_b.request(hidden_path)
                self.assertEqual(error.exception.code, 404)

            search_status, _, page = session_b.request_json(f"/api/v1/cases?q={case_id}&limit=25&offset=0")
            self.assertEqual(search_status, 200)
            self.assertFalse(any(item["id"] == case_id for item in page["items"]))

            self.assertEqual(session_a.logout(), 204)
            logged_in_a = False
            with self.assertRaises(HTTPError) as error:
                session_a.request("/api/v1/staff/me")
            self.assertEqual(error.exception.code, 401)

            self.assertEqual(session_b.logout(), 204)
            logged_in_b = False
        finally:
            for active, session in ((logged_in_a, session_a), (logged_in_b, session_b)):
                if active:
                    try:
                        session.logout()
                    except Exception:
                        pass


if __name__ == "__main__":
    unittest.main(verbosity=2)
