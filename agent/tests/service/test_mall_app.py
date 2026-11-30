from fastapi.testclient import TestClient

from service import app


def test_application_serves_mall_api_without_standalone_support_routes():
    with TestClient(app) as client:
        assert client.get("/ready").json() == {"status": "ready"}
        assert client.post("/internal/mall/chat").status_code == 401
        assert client.post("/internal/mall/chat/stream").status_code == 401
        for path in ("/", "/web/status", "/info", "/database/tables"):
            assert client.get(path).status_code == 404
        for path in ("/invoke", "/stream", "/customer-support/invoke"):
            assert client.post(path).status_code == 404
