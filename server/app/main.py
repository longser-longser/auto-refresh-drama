from __future__ import annotations

import os
from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.responses import PlainTextResponse

from .aggregator import build_bug_summary, build_summary, export_bug_markdown, export_markdown
from .db import CompatDatabase
from .models import AppReleaseIn, BugReportIn, CompatReportIn

MAX_BODY_BYTES = 32 * 1024


def create_app(db_path: str | None = None) -> FastAPI:
    app = FastAPI(
        title="Auto-Refresh Drama Compatibility Diagnostics Server",
        version="1.0.0",
    )
    db = CompatDatabase(db_path=db_path)

    def verify_api_key(x_api_key: str | None = Header(default=None)) -> None:
        expected = os.getenv("COMPAT_API_KEY", "").strip()
        if expected and x_api_key != expected:
            raise HTTPException(status_code=401, detail="Invalid or missing X-API-Key")

    @app.get("/health")
    def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.post("/api/v1/compat-reports", dependencies=[Depends(verify_api_key)])
    async def submit_report(request: Request, report: CompatReportIn) -> dict[str, object]:
        cl = request.headers.get("content-length")
        if cl and int(cl) > MAX_BODY_BYTES:
            raise HTTPException(status_code=413, detail="Payload too large")
        created = db.insert_report(report)
        return {"ok": True, "created": created, "report_id": report.report_id}

    @app.get("/api/v1/compat-reports", dependencies=[Depends(verify_api_key)])
    def list_reports(
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
        limit: int = Query(default=100, ge=1, le=1000),
    ) -> dict[str, object]:
        rows = db.list_reports(brand=brand, rom_type=rom_type, android_sdk_int=android_sdk_int, limit=limit)
        return {"count": len(rows), "items": rows}

    @app.get("/api/v1/compat-reports/summary", dependencies=[Depends(verify_api_key)])
    def summary(
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
    ) -> dict[str, object]:
        rows = db.list_reports(brand=brand, rom_type=rom_type, android_sdk_int=android_sdk_int, limit=1000)
        return build_summary(rows)

    @app.get("/api/v1/compat-reports/export", dependencies=[Depends(verify_api_key)])
    def export(
        format: str = Query(default="markdown", pattern="^(markdown|json)$"),
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
    ):
        rows = db.list_reports(brand=brand, rom_type=rom_type, android_sdk_int=android_sdk_int, limit=1000)
        if format == "json":
            return {"summary": build_summary(rows), "items": rows}
        return PlainTextResponse(export_markdown(rows), media_type="text/markdown; charset=utf-8")

    @app.post("/api/v1/bug-reports", dependencies=[Depends(verify_api_key)])
    async def submit_bug_report(request: Request, bug: BugReportIn) -> dict[str, object]:
        cl = request.headers.get("content-length")
        if cl and int(cl) > MAX_BODY_BYTES:
            raise HTTPException(status_code=413, detail="Payload too large")
        created = db.insert_bug_report(bug)
        return {"ok": True, "created": created, "report_id": bug.report_id}

    @app.get("/api/v1/bug-reports", dependencies=[Depends(verify_api_key)])
    def list_bug_reports(
        trigger_type: str | None = Query(default=None),
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
        limit: int = Query(default=100, ge=1, le=1000),
    ) -> dict[str, object]:
        rows = db.list_bug_reports(
            trigger_type=trigger_type,
            brand=brand,
            rom_type=rom_type,
            android_sdk_int=android_sdk_int,
            limit=limit,
        )
        return {"count": len(rows), "items": rows}

    @app.get("/api/v1/bug-reports/summary", dependencies=[Depends(verify_api_key)])
    def bug_summary(
        trigger_type: str | None = Query(default=None),
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
    ) -> dict[str, object]:
        rows = db.list_bug_reports(
            trigger_type=trigger_type,
            brand=brand,
            rom_type=rom_type,
            android_sdk_int=android_sdk_int,
            limit=1000,
        )
        return build_bug_summary(rows)

    @app.get("/api/v1/bug-reports/export", dependencies=[Depends(verify_api_key)])
    def bug_export(
        format: str = Query(default="markdown", pattern="^(markdown|json)$"),
        trigger_type: str | None = Query(default=None),
        brand: str | None = Query(default=None),
        rom_type: str | None = Query(default=None),
        android_sdk_int: int | None = Query(default=None),
    ):
        rows = db.list_bug_reports(
            trigger_type=trigger_type,
            brand=brand,
            rom_type=rom_type,
            android_sdk_int=android_sdk_int,
            limit=1000,
        )
        if format == "json":
            return {"summary": build_bug_summary(rows), "items": rows}
        return PlainTextResponse(export_bug_markdown(rows), media_type="text/markdown; charset=utf-8")

    @app.post("/api/v1/app-version/latest", dependencies=[Depends(verify_api_key)])
    def publish_latest_release(rel: AppReleaseIn) -> dict[str, object]:
        db.upsert_release(rel)
        return {"ok": True, "latest": db.get_latest_release()}

    @app.get("/api/v1/app-version/latest")
    def get_latest_release() -> dict[str, object]:
        return {"latest": db.get_latest_release()}

    @app.get("/api/v1/app-version/check")
    def check_update(current_version_code: int = Query(ge=1)) -> dict[str, object]:
        latest = db.get_latest_release()
        has_update = bool(latest and latest["version_code"] > current_version_code)
        return {"has_update": has_update, "latest": latest}

    return app


app = create_app()
