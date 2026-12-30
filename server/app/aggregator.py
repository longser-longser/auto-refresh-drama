from __future__ import annotations

from collections import Counter, defaultdict
from typing import Any


def build_summary(reports: list[dict[str, Any]]) -> dict[str, Any]:
    total = len(reports)
    rom_counter: Counter[str] = Counter()
    issue_counter: Counter[str] = Counter()
    vd_tier_counter: Counter[str] = Counter()
    audio_status_counter: Counter[str] = Counter()
    global_vol_violations = 0
    grouped_issues: dict[str, Counter[str]] = defaultdict(Counter)

    for r in reports:
        rom_key = f"{r['brand']} / {r['rom_type']} / API {r['android_sdk_int']}"
        rom_counter[rom_key] += 1
        vd_tier_counter[r["virtual_display_tier"]] += 1
        audio_status_counter[r["audio_mute_status"]] += 1
        if not r.get("global_volume_unchanged", True):
            global_vol_violations += 1
        for code in r.get("issue_codes", []):
            issue_counter[code] += 1
            grouped_issues[rom_key][code] += 1

    return {
        "total_reports": total,
        "global_volume_violations": global_vol_violations,
        "by_rom_and_sdk": [
            {"group": k, "count": v, "top_issues": grouped_issues[k].most_common(10)}
            for k, v in rom_counter.most_common()
        ],
        "virtual_display_tiers": dict(vd_tier_counter.most_common()),
        "audio_mute_statuses": dict(audio_status_counter.most_common()),
        "top_issue_codes": [{"code": k, "count": v} for k, v in issue_counter.most_common(30)],
    }


def export_markdown(reports: list[dict[str, Any]]) -> str:
    s = build_summary(reports)
    lines = [
        "# 设备兼容性诊断汇总报告",
        "",
        f"- 累计样本数：**{s['total_reports']}**",
        f"- 全局音量异常变动次数：**{s['global_volume_violations']}**（正常应恒为 0）",
        "",
        "## 高频不支持原因排行",
        "",
        "| 错误/警告码 | 出现次数 |",
        "| :--- | ---: |",
    ]
    if s["top_issue_codes"]:
        for item in s["top_issue_codes"]:
            lines.append(f"| `{item['code']}` | {item['count']} |")
    else:
        lines.append("| （暂无异常） | 0 |")

    lines.extend(["", "## 后台虚拟副屏层级分布", ""])
    for tier, count in s["virtual_display_tiers"].items():
        lines.append(f"- `{tier}`: {count}")

    lines.extend(["", "## 单小程序独立静音状态分布", ""])
    for st, count in s["audio_mute_statuses"].items():
        lines.append(f"- `{st}`: {count}")

    lines.extend(["", "## 按品牌 / ROM / Android API 分组明细", ""])
    for grp in s["by_rom_and_sdk"]:
        issues = ", ".join(f"`{c}`×{n}" for c, n in grp["top_issues"]) or "无异常"
        lines.append(f"- **{grp['group']}**（{grp['count']} 台）：{issues}")

    return "\n".join(lines) + "\n"


def build_bug_summary(bugs: list[dict[str, Any]]) -> dict[str, Any]:
    trigger_counter: Counter[str] = Counter()
    error_counter: Counter[str] = Counter()
    grouped: dict[str, Counter[str]] = defaultdict(Counter)

    for b in bugs:
        trig = b["trigger_type"]
        rom_key = f"{b['brand']} / {b['rom_type']} / API {b['android_sdk_int']}"
        trigger_counter[trig] += 1
        grouped[rom_key][trig] += 1
        err = (b.get("last_error") or "").strip()
        if err:
            error_counter[err] += 1

    return {
        "total_bug_reports": len(bugs),
        "by_trigger_type": dict(trigger_counter.most_common()),
        "by_rom_and_sdk": [
            {"group": k, "count": sum(v.values()), "triggers": v.most_common(10)}
            for k, v in sorted(grouped.items(), key=lambda kv: -sum(kv[1].values()))
        ],
        "top_errors": [{"error": k, "count": v} for k, v in error_counter.most_common(20)],
    }


def export_bug_markdown(bugs: list[dict[str, Any]]) -> str:
    s = build_bug_summary(bugs)
    lines = [
        "# 运行时异常与日志回传汇总报告",
        "",
        f"- 累计异常上报数：**{s['total_bug_reports']}**",
        "",
        "## 按故障类型统计",
        "",
        "| 故障类型 | 出现次数 |",
        "| :--- | ---: |",
    ]
    if s["by_trigger_type"]:
        for k, v in s["by_trigger_type"].items():
            lines.append(f"| `{k}` | {v} |")
    else:
        lines.append("| （暂无异常） | 0 |")

    lines.extend(["", "## 按品牌 / ROM / Android API 分布", ""])
    for grp in s["by_rom_and_sdk"]:
        trigs = ", ".join(f"`{t}`×{n}" for t, n in grp["triggers"])
        lines.append(f"- **{grp['group']}**（{grp['count']} 条）：{trigs}")

    lines.extend(["", "## 最新异常样本摘录（最多 10 条）", ""])
    for b in bugs[:10]:
        lines.append(f"### `{b['trigger_type']}` · {b['brand']} {b['model']} (API {b['android_sdk_int']}, {b['rom_version']})")
        lines.append(f"- 状态: `{b['watch_state']}` | 模式: `{b['run_mode']}` | 误差/报错: `{b['last_error']}`")
        if b.get("last_bottom_ocr_hint"):
            lines.append(f"- 底部OCR: `{b['last_bottom_ocr_hint']}`")
        if b.get("recent_logs"):
            lines.append("```text")
            lines.extend(b["recent_logs"][-8:])
            lines.append("```")
        lines.append("")

    return "\n".join(lines) + "\n"
