from __future__ import annotations

from pathlib import Path
from fastapi.testclient import TestClient

from app.main import create_app


def _sample_report(
    report_id: str = "11111111-1111-1111-1111-111111111111",
    brand: str = "Xiaomi",
    rom_type: str = "MIUI_HYPEROS",
    sdk: int = 34,
    vd_tier: str = "TIER1_TRUSTED",
    issue_codes: list[str] | None = None,
) -> dict:
    return {
        "report_id": report_id,
        "app_version": "1.0.0",
        "brand": brand,
        "manufacturer": brand,
        "model": "23127PN0CC",
        "rom_type": rom_type,
        "rom_version": "OS1.0.12",
        "android_version": "14",
        "android_sdk_int": sdk,
        "virtual_display_tier": vd_tier,
        "system_freeform_supported": True,
        "audio_mute_status": "SUPPORTED_VERIFIED",
        "global_volume_unchanged": True,
        "checks": [
            {"code": "SHIZUKU", "status": "PASS", "error_code": "", "detail": "ok"},
            {"code": "TOUCH", "status": "FAIL", "error_code": "INJECT_EVENTS_DENIED", "detail": "blocked"},
        ],
        "issue_codes": issue_codes if issue_codes is not None else ["TOUCH:INJECT_EVENTS_DENIED"],
        "advice": [{"title": "模拟上滑手势被拦截", "severity": "FAIL", "action": "OPEN_DEVELOPER_OPTIONS"}],
    }


def test_submit_idempotent_summary_and_export(tmp_path: Path, monkeypatch):
    monkeypatch.delenv("COMPAT_API_KEY", raising=False)
    app = create_app(db_path=str(tmp_path / "test.db"))
    client = TestClient(app)

    assert client.get("/health").status_code == 200

    r1 = client.post("/api/v1/compat-reports", json=_sample_report())
    assert r1.status_code == 200
    assert r1.json()["created"] is True

    # Duplicate report_id must be idempotent
    r1_dup = client.post("/api/v1/compat-reports", json=_sample_report())
    assert r1_dup.status_code == 200
    assert r1_dup.json()["created"] is False

    r2 = client.post(
        "/api/v1/compat-reports",
        json=_sample_report(
            report_id="22222222-2222-2222-2222-222222222222",
            brand="OPPO",
            rom_type="COLOROS_OPLUS",
            sdk=35,
            vd_tier="TIER2_UNTRUSTED",
            issue_codes=["VIRTUAL_DISPLAY:TIER2_FALLBACK"],
        ),
    )
    assert r2.status_code == 200

    # Filtering
    filtered = client.get("/api/v1/compat-reports", params={"brand": "Xiaomi"})
    assert filtered.status_code == 200
    assert filtered.json()["count"] == 1

    # Summary aggregation
    summary = client.get("/api/v1/compat-reports/summary").json()
    assert summary["total_reports"] == 2
    assert summary["global_volume_violations"] == 0
    assert summary["virtual_display_tiers"]["TIER1_TRUSTED"] == 1
    assert summary["virtual_display_tiers"]["TIER2_UNTRUSTED"] == 1

    # Markdown export
    md = client.get("/api/v1/compat-reports/export?format=markdown")
    assert md.status_code == 200
    assert "TOUCH:INJECT_EVENTS_DENIED" in md.text
    assert "VIRTUAL_DISPLAY:TIER2_FALLBACK" in md.text


def test_rejects_extra_pii_fields(tmp_path: Path, monkeypatch):
    monkeypatch.delenv("COMPAT_API_KEY", raising=False)
    app = create_app(db_path=str(tmp_path / "test.db"))
    client = TestClient(app)

    bad = _sample_report()
    bad["ocr_text"] = "should be rejected"
    res = client.post("/api/v1/compat-reports", json=bad)
    assert res.status_code == 422


def test_api_key_enforcement(tmp_path: Path, monkeypatch):
    monkeypatch.setenv("COMPAT_API_KEY", "secret-key-123")
    app = create_app(db_path=str(tmp_path / "test.db"))
    client = TestClient(app)

    assert client.post("/api/v1/compat-reports", json=_sample_report()).status_code == 401
    ok = client.post(
        "/api/v1/compat-reports",
        json=_sample_report(),
        headers={"X-API-Key": "secret-key-123"},
    )
    assert ok.status_code == 200


def _sample_bug_report(report_id: str = "aaaa1111-1111-1111-1111-111111111111") -> dict:
    return {
        "report_id": report_id,
        "trigger_type": "SWIPE_INEFFECTIVE",
        "app_version": "1.0.0",
        "brand": "Xiaomi",
        "model": "23127PN0CC",
        "rom_type": "MIUI_HYPEROS",
        "rom_version": "OS1.0.12",
        "android_sdk_int": 34,
        "run_mode": "FOREGROUND_WATCH",
        "watch_state": "VERIFYING_SWIPE",
        "baseline_focus": "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01",
        "last_focus": "com.tencent.mm/.plugin.appbrand.ui.AppBrandUI01",
        "last_ocr_summary": "cd=3s, adBadge",
        "last_bottom_ocr_hint": "3秒后可上滑看短剧@0.95",
        "last_error": "连续 3 次上滑未离开广告页",
        "recent_logs": ["[19:00:01] [OCR] cd=3s", "[19:00:05] [ACTION] 上滑"],
    }


def test_bug_report_ingest_rejects_extra_and_exports(tmp_path: Path, monkeypatch):
    monkeypatch.delenv("COMPAT_API_KEY", raising=False)
    app = create_app(db_path=str(tmp_path / "test.db"))
    client = TestClient(app)

    r1 = client.post("/api/v1/bug-reports", json=_sample_bug_report())
    assert r1.status_code == 200
    assert r1.json()["created"] is True

    dup = client.post("/api/v1/bug-reports", json=_sample_bug_report())
    assert dup.status_code == 200
    assert dup.json()["created"] is False

    bad = _sample_bug_report("bbbb2222-2222-2222-2222-222222222222")
    bad["screenshot_base64"] = "illegal"
    assert client.post("/api/v1/bug-reports", json=bad).status_code == 422

    s = client.get("/api/v1/bug-reports/summary").json()
    assert s["total_bug_reports"] == 1
    assert s["by_trigger_type"]["SWIPE_INEFFECTIVE"] == 1

    md = client.get("/api/v1/bug-reports/export?format=markdown")
    assert md.status_code == 200
    assert "SWIPE_INEFFECTIVE" in md.text
    assert "3秒后可上滑看短剧" in md.text


def test_app_release_publish_and_update_check(tmp_path: Path, monkeypatch):
    monkeypatch.setenv("COMPAT_API_KEY", "dev-key")
    app = create_app(db_path=str(tmp_path / "test.db"))
    client = TestClient(app)

    # Empty initially
    assert client.get("/api/v1/app-version/latest").json()["latest"] is None
    assert client.get("/api/v1/app-version/check", params={"current_version_code": 1}).json()["has_update"] is False

    payload = {
        "version_code": 2,
        "version_name": "1.1.0",
        "changelog": "1. 修复广告倒计时归零不上滑问题\n2. 新增应用内新版本通知",
        "download_url": "https://example.com/app-v1.1.0.apk",
        "force_update": False,
    }
    assert client.post("/api/v1/app-version/latest", json=payload).status_code == 401
    pub = client.post("/api/v1/app-version/latest", json=payload, headers={"X-API-Key": "dev-key"})
    assert pub.status_code == 200
    assert pub.json()["latest"]["version_code"] == 2

    # Public client check (no API key needed)
    c1 = client.get("/api/v1/app-version/check", params={"current_version_code": 1}).json()
    assert c1["has_update"] is True
    assert c1["latest"]["version_name"] == "1.1.0"

    c2 = client.get("/api/v1/app-version/check", params={"current_version_code": 2}).json()
    assert c2["has_update"] is False
