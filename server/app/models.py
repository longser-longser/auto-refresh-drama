from __future__ import annotations

from typing import Literal
from pydantic import BaseModel, ConfigDict, Field


class CheckItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: str = Field(min_length=1, max_length=64)
    status: Literal["PASS", "WARN", "FAIL", "SKIPPED"]
    error_code: str = Field(default="", max_length=64)
    detail: str = Field(default="", max_length=240)


class AdviceItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    title: str = Field(min_length=1, max_length=64)
    severity: Literal["PASS", "WARN", "FAIL", "SKIPPED"]
    action: str = Field(default="NONE", max_length=64)


class CompatReportIn(BaseModel):
    """Strict allowlist schema — rejects any unexpected or potentially sensitive fields."""
    model_config = ConfigDict(extra="forbid")

    report_id: str = Field(min_length=8, max_length=64)
    app_version: str = Field(min_length=1, max_length=32)
    brand: str = Field(min_length=1, max_length=64)
    manufacturer: str = Field(default="", max_length=64)
    model: str = Field(min_length=1, max_length=80)
    rom_type: str = Field(min_length=1, max_length=40)
    rom_version: str = Field(default="", max_length=64)
    android_version: str = Field(min_length=1, max_length=32)
    android_sdk_int: int = Field(ge=21, le=50)
    virtual_display_tier: Literal["TIER1_TRUSTED", "TIER2_UNTRUSTED", "TIER3_BLOCKED", "UNTESTED"]
    system_freeform_supported: bool
    audio_mute_status: str = Field(min_length=1, max_length=64)
    global_volume_unchanged: bool
    checks: list[CheckItem] = Field(default_factory=list, max_length=12)
    issue_codes: list[str] = Field(default_factory=list, max_length=20)
    advice: list[AdviceItem] = Field(default_factory=list, max_length=12)


class BugReportIn(BaseModel):
    """Strict allowlist schema for anonymous runtime bug/log telemetry."""
    model_config = ConfigDict(extra="forbid")

    report_id: str = Field(min_length=8, max_length=64)
    trigger_type: Literal[
        "SWIPE_FAILED",
        "SWIPE_INEFFECTIVE",
        "BACK_RECOVERY_FAILED",
        "STUCK_PAUSED",
        "CAPTURE_FAILED",
        "SHIZUKU_DISCONNECTED",
        "AUDIO_MUTE_FAILED",
        "USER_MANUAL_REPORT",
    ]
    app_version: str = Field(min_length=1, max_length=32)
    brand: str = Field(min_length=1, max_length=64)
    model: str = Field(min_length=1, max_length=80)
    rom_type: str = Field(min_length=1, max_length=40)
    rom_version: str = Field(default="", max_length=64)
    android_sdk_int: int = Field(ge=21, le=50)
    run_mode: str = Field(default="", max_length=40)
    watch_state: str = Field(default="", max_length=40)
    baseline_focus: str = Field(default="", max_length=160)
    last_focus: str = Field(default="", max_length=160)
    last_ocr_summary: str = Field(default="", max_length=160)
    last_bottom_ocr_hint: str = Field(default="", max_length=200)
    last_error: str = Field(default="", max_length=240)
    recent_logs: list[str] = Field(default_factory=list, max_length=50)


class AppReleaseIn(BaseModel):
    """Release metadata published by developer to notify users inside the app."""
    model_config = ConfigDict(extra="forbid")

    version_code: int = Field(ge=1, le=1_000_000)
    version_name: str = Field(min_length=1, max_length=32)
    changelog: str = Field(min_length=1, max_length=1000)
    download_url: str = Field(min_length=1, max_length=500)
    force_update: bool = False
