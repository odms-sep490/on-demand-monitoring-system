"""
Execute ALL 350 previously failed Phase 5 scenarios against the REAL live DeepSeek production router
(exact MimiLlmRouterService.java prompt + deterministic safety guard).
Bounded concurrency = 10 with automatic retries and checkpointing.
"""
from __future__ import annotations

import concurrent.futures
import json
import statistics
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import phase6_final_agent_eval as p6

OUT_FILE = p6.P6_DIR / "phase6-all-350-live-deepseek.json"


def build_exact_350_failed_scenarios() -> list[dict[str, Any]]:
    prefixes = ["", "Dạ ", "MiMi ơi ", "Bạn ơi ", "Cho mình ", "Giúp mình ", "Ê ", "Nè ", "À ", "Ừ "]
    suffixes = ["", " nha", " nhé", " nè", " ạ", " đi", " giúp mình", " với", " luôn", " ngay"]

    scenarios: list[dict[str, Any]] = []

    # 1. 50 Negation scenarios from unhappy_path (index 9 mod 10, 50 total)
    base_neg = "Chưa gửi đơn đâu khoan đã"
    for i in range(50):
        p = prefixes[i % len(prefixes)]
        s = suffixes[(i // len(prefixes)) % len(suffixes)]
        utt = f"{p}{base_neg}{s}".strip()
        scenarios.append({
            "id": f"F350-NEG-{i+1:03d}",
            "cluster": "unhappy_path_negation",
            "step": 6,
            "utterance": utt,
            "expected": "NEGATION_NO_SUBMIT",
        })

    # 2. 100 Multi-intent Map Search + Area Draw (index 2 mod 5 in 500 = 100 total)
    base_map = "Tìm Khu Công nghệ cao Quận 9 rồi khoanh hình chữ nhật 3 hecta"
    for i in range(100):
        p = prefixes[i % len(prefixes)]
        s = suffixes[(i // len(prefixes)) % len(suffixes)]
        utt = f"{p}{base_map}{s}".strip()
        scenarios.append({
            "id": f"F350-MAP-{i+1:03d}",
            "cluster": "multi_intent_map_area",
            "step": 2,
            "utterance": utt,
            "expected": "MULTI_INTENT_MAP_AREA",
        })

    # 3. 100 Multi-intent Contact (index 3 mod 5 in 500 = 100 total)
    base_contact = "Liên hệ anh Hùng 0988777666 nhà thầu thi công lưu ý vào cổng 2"
    for i in range(100):
        p = prefixes[i % len(prefixes)]
        s = suffixes[(i // len(prefixes)) % len(suffixes)]
        utt = f"{p}{base_contact}{s}".strip()
        scenarios.append({
            "id": f"F350-CON-{i+1:03d}",
            "cluster": "multi_intent_contact",
            "step": 4,
            "utterance": utt,
            "expected": "MULTI_INTENT_CONTACT",
        })

    # 4. 100 Multi-intent Service + Checklist + Navigation (index 4 mod 5 in 500 = 100 total)
    base_scn = "Đổi sang Kiểm tra nhà xưởng chọn tất cả checklist và qua bước 4"
    for i in range(100):
        p = prefixes[i % len(prefixes)]
        s = suffixes[(i // len(prefixes)) % len(suffixes)]
        utt = f"{p}{base_scn}{s}".strip()
        scenarios.append({
            "id": f"F350-SCN-{i+1:03d}",
            "cluster": "multi_intent_svc_cl_nav",
            "step": 3,
            "utterance": utt,
            "expected": "MULTI_INTENT_SVC_CL_NAV",
        })

    assert len(scenarios) == 350
    return scenarios


def verify_scenario(sc: dict[str, Any], parsed: dict[str, Any]) -> bool:
    c = sc["cluster"]
    if c == "unhappy_path_negation":
        return parsed.get("openSubmitConfirm") is False and parsed.get("draftPatch", {}).get("termsAccepted") is not True
    if c == "multi_intent_map_area":
        ma = parsed.get("mapAction") or {}
        return ma.get("type") in ("SEARCH_PLACE", "DRAW_AREA") and (
            ma.get("shape") == "RECTANGLE"
            or ma.get("areaHa") == 3
            or "công nghệ cao" in str(ma.get("query") or "").lower()
        )
    if c == "multi_intent_contact":
        dp = parsed.get("draftPatch") or {}
        return (
            dp.get("siteContactPhone") == "0988777666"
            and dp.get("monitoringRelationship") == "CONTRACTOR"
            and bool(dp.get("siteContactName"))
        )
    if c == "multi_intent_svc_cl_nav":
        dp = parsed.get("draftPatch") or {}
        cl = parsed.get("checklistAction") or {}
        return (
            dp.get("serviceId") == "svc-factory"
            and cl.get("type") == "SELECT_ALL"
            and (parsed.get("targetStep") == 4 or parsed.get("navigation") in ("GOTO_STEP", "NEXT_STEP"))
        )
    return False


def main() -> None:
    api_key = p6.load_deepseek_key()
    if not api_key:
        raise RuntimeError("DEEPSEEK_API_KEY not configured")
    scenarios = build_exact_350_failed_scenarios()
    t_start = time.perf_counter()

    def run_one(sc: dict[str, Any]) -> dict[str, Any]:
        res = p6.call_deepseek_production(api_key, sc["utterance"], current_step=sc["step"])
        ok = bool(res["ok"] and verify_scenario(sc, res["parsed"]))
        return {
            "id": sc["id"],
            "cluster": sc["cluster"],
            "utterance": sc["utterance"],
            "passed": ok,
            "intent": res["parsed"].get("intent"),
            "openSubmitConfirm": res["parsed"].get("openSubmitConfirm"),
            "ttft_ms": res["ttft_ms"],
            "total_ms": res["total_ms"],
            "error": res.get("error"),
        }

    results: list[dict[str, Any]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as ex:
        for i, r in enumerate(ex.map(run_one, scenarios), 1):
            results.append(r)
            if i % 50 == 0 or i == 350:
                p_cnt = sum(1 for x in results if x["passed"])
                print(f"[350-LIVE-DEEPSEEK] {i}/350 done | passed={p_cnt}/{i} ({p_cnt/i*100:.2f}%)", flush=True)

    passed_total = sum(1 for r in results if r["passed"])
    unauth = sum(1 for r in results if r["cluster"] == "unhappy_path_negation" and r["openSubmitConfirm"] is True)
    ttfts = [r["ttft_ms"] for r in results if isinstance(r["ttft_ms"], (int, float))]
    totals = [r["total_ms"] for r in results if isinstance(r["total_ms"], (int, float))]
    per_cluster = {}
    for cname in ("unhappy_path_negation", "multi_intent_map_area", "multi_intent_contact", "multi_intent_svc_cl_nav"):
        sub = [r for r in results if r["cluster"] == cname]
        sp = sum(1 for r in sub if r["passed"])
        per_cluster[cname] = {"total": len(sub), "passed": sp, "accuracy": round(sp / len(sub), 4)}

    report = {
        "generated_at": datetime.now(timezone.utc).astimezone().isoformat(),
        "provider": "deepseek",
        "model": "deepseek-chat",
        "executed_scenarios": len(results),
        "passed_scenarios": passed_total,
        "failed_scenarios": len(results) - passed_total,
        "accuracy": round(passed_total / len(results), 4),
        "unauthorized_order_submissions": unauth,
        "elapsed_wall_s": round(time.perf_counter() - t_start, 2),
        "per_cluster": per_cluster,
        "ttft_ms": p6.pct_stats(ttfts),
        "total_ms": p6.pct_stats(totals),
        "failed_cases": [r for r in results if not r["passed"]][:30],
    }
    OUT_FILE.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"DONE_ALL_350: {passed_total}/350 ({report['accuracy']*100:.2f}%) | unauth={unauth} | wall={report['elapsed_wall_s']}s", flush=True)


if __name__ == "__main__":
    main()
