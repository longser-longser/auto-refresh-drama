from __future__ import annotations

import json
import os
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .models import AppReleaseIn, BugReportIn, CompatReportIn


def default_db_path() -> str:
    env_path = os.getenv("COMPAT_DB_PATH")
    if env_path:
        return env_path
    data_dir = Path(__file__).resolve().parent.parent / "data"
    data_dir.mkdir(parents=True, exist_ok=True)
    return str(data_dir / "compat_reports.db")


class CompatDatabase:
    def __init__(self, db_path: str | None = None) -> None:
        self.db_path = db_path or default_db_path()
        Path(self.db_path).parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.db_path)
        conn.row_factory = sqlite3.Row
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS compat_reports (
                    report_id TEXT PRIMARY KEY,
                    received_at TEXT NOT NULL,
                    app_version TEXT NOT NULL,
                    brand TEXT NOT NULL,
                    manufacturer TEXT NOT NULL,
                    model TEXT NOT NULL,
                    rom_type TEXT NOT NULL,
                    rom_version TEXT NOT NULL,
                    android_version TEXT NOT NULL,
                    android_sdk_int INTEGER NOT NULL,
                    virtual_display_tier TEXT NOT NULL,
                    system_freeform_supported INTEGER NOT NULL,
                    audio_mute_status TEXT NOT NULL,
                    global_volume_unchanged INTEGER NOT NULL,
                    issue_codes_json TEXT NOT NULL,
                    checks_json TEXT NOT NULL,
                    advice_json TEXT NOT NULL
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_reports_rom_sdk ON compat_reports(brand, rom_type, android_sdk_int)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_reports_received ON compat_reports(received_at)"
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS bug_reports (
                    report_id TEXT PRIMARY KEY,
                    received_at TEXT NOT NULL,
                    trigger_type TEXT NOT NULL,
                    app_version TEXT NOT NULL,
                    brand TEXT NOT NULL,
                    model TEXT NOT NULL,
                    rom_type TEXT NOT NULL,
                    rom_version TEXT NOT NULL,
                    android_sdk_int INTEGER NOT NULL,
                    run_mode TEXT NOT NULL,
                    watch_state TEXT NOT NULL,
                    baseline_focus TEXT NOT NULL,
                    last_focus TEXT NOT NULL,
                    last_ocr_summary TEXT NOT NULL,
                    last_bottom_ocr_hint TEXT NOT NULL,
                    last_error TEXT NOT NULL,
                    recent_logs_json TEXT NOT NULL
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_bugs_trigger_rom ON bug_reports(trigger_type, brand, rom_type, android_sdk_int)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_bugs_received ON bug_reports(received_at)"
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS app_releases (
                    version_code INTEGER PRIMARY KEY,
                    version_name TEXT NOT NULL,
                    changelog TEXT NOT NULL,
                    download_url TEXT NOT NULL,
                    force_update INTEGER NOT NULL,
                    published_at TEXT NOT NULL
                )
                """
            )
            conn.commit()

    def insert_report(self, report: CompatReportIn) -> bool:
        """Inserts report idempotently. Returns True if newly inserted, False if duplicate report_id."""
        now = datetime.now(timezone.utc).isoformat()
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT OR IGNORE INTO compat_reports (
                    report_id, received_at, app_version, brand, manufacturer, model,
                    rom_type, rom_version, android_version, android_sdk_int,
                    virtual_display_tier, system_freeform_supported, audio_mute_status,
                    global_volume_unchanged, issue_codes_json, checks_json, advice_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    report.report_id,
                    now,
                    report.app_version,
                    report.brand,
                    report.manufacturer,
                    report.model,
                    report.rom_type,
                    report.rom_version,
                    report.android_version,
                    report.android_sdk_int,
                    report.virtual_display_tier,
                    1 if report.system_freeform_supported else 0,
                    report.audio_mute_status,
                    1 if report.global_volume_unchanged else 0,
                    json.dumps(report.issue_codes, ensure_ascii=False),
                    json.dumps([c.model_dump() for c in report.checks], ensure_ascii=False),
                    json.dumps([a.model_dump() for a in report.advice], ensure_ascii=False),
                ),
            )
            conn.commit()
            return cur.rowcount > 0

    def list_reports(
        self,
        brand: str | None = None,
        rom_type: str | None = None,
        android_sdk_int: int | None = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses = []
        params: list[Any] = []
        if brand:
            clauses.append("LOWER(brand) = LOWER(?)")
            params.append(brand)
        if rom_type:
            clauses.append("rom_type = ?")
            params.append(rom_type)
        if android_sdk_int is not None:
            clauses.append("android_sdk_int = ?")
            params.append(android_sdk_int)

        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        sql = f"SELECT * FROM compat_reports {where} ORDER BY received_at DESC LIMIT ?"
        params.append(max(1, min(limit, 1000)))

        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()

        results: list[dict[str, Any]] = []
        for r in rows:
            results.append(
                {
                    "report_id": r["report_id"],
                    "received_at": r["received_at"],
                    "app_version": r["app_version"],
                    "brand": r["brand"],
                    "manufacturer": r["manufacturer"],
                    "model": r["model"],
                    "rom_type": r["rom_type"],
                    "rom_version": r["rom_version"],
                    "android_version": r["android_version"],
                    "android_sdk_int": r["android_sdk_int"],
                    "virtual_display_tier": r["virtual_display_tier"],
                    "system_freeform_supported": bool(r["system_freeform_supported"]),
                    "audio_mute_status": r["audio_mute_status"],
                    "global_volume_unchanged": bool(r["global_volume_unchanged"]),
                    "issue_codes": json.loads(r["issue_codes_json"]),
                    "checks": json.loads(r["checks_json"]),
                    "advice": json.loads(r["advice_json"]),
                }
            )
        return results

    def upsert_release(self, rel: AppReleaseIn) -> None:
        now = datetime.now(timezone.utc).isoformat()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO app_releases (
                    version_code, version_name, changelog, download_url, force_update, published_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                (
                    rel.version_code,
                    rel.version_name,
                    rel.changelog,
                    rel.download_url,
                    1 if rel.force_update else 0,
                    now,
                ),
            )
            conn.commit()

    def get_latest_release(self) -> dict[str, Any] | None:
        with self._connect() as conn:
            r = conn.execute(
                "SELECT * FROM app_releases ORDER BY version_code DESC LIMIT 1"
            ).fetchone()
        if r is None:
            return None
        return {
            "version_code": r["version_code"],
            "version_name": r["version_name"],
            "changelog": r["changelog"],
            "download_url": r["download_url"],
            "force_update": bool(r["force_update"]),
            "published_at": r["published_at"],
        }

    def insert_bug_report(self, bug: BugReportIn) -> bool:
        """Inserts bug report idempotently. Returns True if newly inserted."""
        now = datetime.now(timezone.utc).isoformat()
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT OR IGNORE INTO bug_reports (
                    report_id, received_at, trigger_type, app_version, brand, model,
                    rom_type, rom_version, android_sdk_int, run_mode, watch_state,
                    baseline_focus, last_focus, last_ocr_summary, last_bottom_ocr_hint,
                    last_error, recent_logs_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    bug.report_id,
                    now,
                    bug.trigger_type,
                    bug.app_version,
                    bug.brand,
                    bug.model,
                    bug.rom_type,
                    bug.rom_version,
                    bug.android_sdk_int,
                    bug.run_mode,
                    bug.watch_state,
                    bug.baseline_focus,
                    bug.last_focus,
                    bug.last_ocr_summary,
                    bug.last_bottom_ocr_hint,
                    bug.last_error,
                    json.dumps([line[:240] for line in bug.recent_logs], ensure_ascii=False),
                ),
            )
            conn.commit()
            return cur.rowcount > 0

    def list_bug_reports(
        self,
        trigger_type: str | None = None,
        brand: str | None = None,
        rom_type: str | None = None,
        android_sdk_int: int | None = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses = []
        params: list[Any] = []
        if trigger_type:
            clauses.append("trigger_type = ?")
            params.append(trigger_type)
        if brand:
            clauses.append("LOWER(brand) = LOWER(?)")
            params.append(brand)
        if rom_type:
            clauses.append("rom_type = ?")
            params.append(rom_type)
        if android_sdk_int is not None:
            clauses.append("android_sdk_int = ?")
            params.append(android_sdk_int)

        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        sql = f"SELECT * FROM bug_reports {where} ORDER BY received_at DESC LIMIT ?"
        params.append(max(1, min(limit, 1000)))

        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()

        results: list[dict[str, Any]] = []
        for r in rows:
            results.append(
                {
                    "report_id": r["report_id"],
                    "received_at": r["received_at"],
                    "trigger_type": r["trigger_type"],
                    "app_version": r["app_version"],
                    "brand": r["brand"],
                    "model": r["model"],
                    "rom_type": r["rom_type"],
                    "rom_version": r["rom_version"],
                    "android_sdk_int": r["android_sdk_int"],
                    "run_mode": r["run_mode"],
                    "watch_state": r["watch_state"],
                    "baseline_focus": r["baseline_focus"],
                    "last_focus": r["last_focus"],
                    "last_ocr_summary": r["last_ocr_summary"],
                    "last_bottom_ocr_hint": r["last_bottom_ocr_hint"],
                    "last_error": r["last_error"],
                    "recent_logs": json.loads(r["recent_logs_json"]),
                }
            )
        return results

    def upsert_release(self, rel: AppReleaseIn) -> None:
        now = datetime.now(timezone.utc).isoformat()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO app_releases (
                    version_code, version_name, changelog, download_url, force_update, published_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                (
                    rel.version_code,
                    rel.version_name,
                    rel.changelog,
                    rel.download_url,
                    1 if rel.force_update else 0,
                    now,
                ),
            )
            conn.commit()

    def get_latest_release(self) -> dict[str, Any] | None:
        with self._connect() as conn:
            r = conn.execute(
                "SELECT * FROM app_releases ORDER BY version_code DESC LIMIT 1"
            ).fetchone()
        if r is None:
            return None
        return {
            "version_code": r["version_code"],
            "version_name": r["version_name"],
            "changelog": r["changelog"],
            "download_url": r["download_url"],
            "force_update": bool(r["force_update"]),
            "published_at": r["published_at"],
        }
