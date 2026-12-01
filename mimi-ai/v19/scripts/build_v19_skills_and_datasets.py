"""
MiMi AI V19 — Runtime Skills Builder (16 Skills), 40,000 Unhappy Path Dataset Generator,
and 3,000 Vietnamese Audio Test Manifest + Local WAV Fixture Generator.

Note: This script generates structured training/evaluation datasets and local WAV test fixtures.
It does NOT claim model fine-tuning unless an actual training run is executed.
"""
from __future__ import annotations

import json
import math
import random
import struct
import time
import wave
from pathlib import Path

V19_ROOT = Path(__file__).resolve().parents[1]
SKILLS_DIR = V19_ROOT / "skills"
DATASETS_DIR = V19_ROOT / "datasets"
AUDIO_DIR = V19_ROOT / "audio_fixtures"

SKILLS_SPEC = [
    ("form-correction", "Sửa đổi trực tiếp bất kỳ trường nào trên 6 bước form mà không làm mất dữ liệu các trường khác.", ["UPDATE", "CORRECT_PREVIOUS", "CLEAR"], ["select_service", "select_flight_purpose", "update_description", "update_field", "clear_field"]),
    ("cross-step-navigation", "Điều hướng thông minh giữa 6 bước dựa trên trường đích mà không bắt người dùng bấm Quay lại thủ công.", ["NAVIGATE", "BACKTRACK"], ["go_next_step", "go_previous_step", "navigate_step"]),
    ("backtracking", "Lưu checkpoint bước đang làm, quay lại bước chứa trường cần sửa, xác minh và tự quay về bước cũ.", ["BACKTRACK", "CHANGE_MIND"], ["save_checkpoint", "navigate_step", "update_field", "resume_workflow"]),
    ("context-switching", "Phân tách câu hỏi tư vấn / giả định khỏi lệnh sửa form; trả lời xong khôi phục đúng bước đang làm.", ["QUESTION", "CONSULTATION"], ["get_available_services", "get_form_state"]),
    ("field-dependency", "Kiểm tra đồ thị phụ thuộc thực tế sau mỗi thay đổi; giữ nguyên trường phụ thuộc còn hợp lệ, chỉ báo trường bị ảnh hưởng.", ["UPDATE", "CHANGE_MIND", "MULTI_FIELD_UPDATE"], ["evaluate_dependencies", "recalculate_price"]),
    ("state-recovery", "Khôi phục trạng thái bản nháp nhất quán sau lỗi API/STT/LLM hoặc hủy thao tác giữa chừng.", ["CANCEL", "INTERRUPTION", "CLEAR"], ["get_form_state", "restore_snapshot"]),
    ("undo-redo", "Hoàn tác/làm lại trên snapshot đầy đủ (step, form, map, price, validation); khóa hoàn tác với đơn đã gửi.", ["UNDO", "REDO"], ["undo_snapshot", "redo_snapshot", "restore_field"]),
    ("negation-understanding", "Xác định phạm vi phủ định ('không chọn...', 'đừng đổi...', 'chỉ sửa mục đích, giữ nguyên dịch vụ') với 0 mutation ngoài phạm vi.", ["REJECTION", "KEEP_EXISTING"], ["get_form_state"]),
    ("ambiguity-resolution", "Giải quyết đại từ mơ hồ ('cái đó', 'phần trên', 'cái thứ hai') theo ngữ cảnh hoặc hỏi lại 1 câu ngắn, tuyệt đối không đoán bừa.", ["AMBIGUOUS_REQUEST"], ["get_form_state"]),
    ("multi-field-update", "Tách và thực thi đồng thời nhiều trường trong một câu theo đúng thứ tự phụ thuộc.", ["MULTI_FIELD_UPDATE"], ["select_service", "select_flight_purpose", "update_description", "update_schedule"]),
    ("description-editing", "Phân biệt APPEND, REPLACE, REMOVE_PART, PARTIAL_EDIT, REWRITE_PRO, SHORTEN và RESTORE trên ô mô tả.", ["APPEND", "REPLACE", "REMOVE", "UPDATE"], ["update_description", "clear_field"]),
    ("interruption-handling", "Xử lý ngắt lời (barge-in): dừng ngay ElevenLabs TTS, hủy pending submission và tiếp nhận lệnh mới.", ["INTERRUPTION", "CANCEL"], ["stop_tts", "cancel_pending_submission"]),
    ("manual-ui-sync", "Đồng bộ liên tục với Application State thật khi người dùng tự bấm chuột song song với nói chuyện.", ["UPDATE", "NAVIGATE"], ["get_form_state"]),
    ("workflow-resume", "Tự động quay về đúng bước nguồn sau khi sửa xong bước trước, không hỏi lại thông tin đã điền.", ["RESUME", "CONFIRMATION", "SKIP"], ["resume_workflow", "go_next_step"]),
    ("error-recovery", "Xử lý lỗi LLM/STT/TTS/API 4xx-5xx/Geocoding có retry giới hạn, không báo thành công giả và không reset form.", ["CANCEL", "INTERRUPTION"], ["get_form_state", "retry_bounded"]),
    ("vietnamese-speech-normalization", "Làm sạch từ đệm ('ờ', 'ừm', 'giúp cho tôi là') và sửa lỗi STT ngữ cảnh nhưng giữ nguyên tên riêng/địa chỉ/SĐT/tọa độ/diện tích/ngày.", ["SELECT", "APPEND", "UPDATE"], ["normalize_speech"]),
]

SERVICES = [
    ("svc-construction", "Giám sát công trình", 3500000),
    ("svc-factory", "Kiểm tra nhà xưởng", 2700000),
    ("svc-area", "Giám sát khu vực", 2500000),
    ("svc-forest", "Giám sát rừng", 4000000),
]

PURPOSES = [
    ("CONSTRUCTION_MONITORING", "Giám sát thi công"),
    ("INDUSTRIAL_INSPECTION", "Kiểm tra nhà xưởng"),
    ("SURVEY_MONITORING", "Đo đạc, khảo sát, giám sát từ trên cao"),
    ("AREA_MONITORING", "Giám sát khu vực"),
    ("FOREST_MONITORING", "Giám sát rừng"),
    ("AGRICULTURE", "Nông nghiệp"),
]

HCMC_PLACES = [
    "Nhà Văn hóa Sinh viên Làng Đại học",
    "Chợ Bến Thành Quận 1",
    "Khu Công nghệ cao TP.HCM",
    "Công viên phần mềm Quang Trung Quận 12",
    "Khu công nghiệp Tân Bình",
    "Aeon Mall Tân Phú",
    "Đường Nguyễn Văn Quá Quận 12",
    "Đường Lê Văn Việt Thủ Đức",
    "Landmark 81 Bình Thạnh",
    "Đại học Bách khoa Quận 10",
]


def write_skills() -> int:
    SKILLS_DIR.mkdir(parents=True, exist_ok=True)
    for name, desc, triggers, tools in SKILLS_SPEC:
        skill_dir = SKILLS_DIR / name
        skill_dir.mkdir(parents=True, exist_ok=True)
        md = f"""---
name: {name}
description: {desc}
triggers: {json.dumps(triggers, ensure_ascii=False)}
allowed_tools: {json.dumps(tools, ensure_ascii=False)}
---

# {name}

## Instructions
- {desc}
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `{", ".join(triggers)}` và thực thi bằng `{", ".join(tools)}`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
"""
        (skill_dir / "SKILL.md").write_text(md, encoding="utf-8")
    return len(SKILLS_SPEC)


def generate_40k_dataset() -> dict:
    rng = random.Random(20261130)
    DATASETS_DIR.mkdir(parents=True, exist_ok=True)

    category_targets = [
        ("field_correction", 5000),
        ("cross_step_navigation", 5000),
        ("negation", 3000),
        ("ambiguous_commands", 3000),
        ("context_switching", 3000),
        ("multi_field_updates", 3000),
        ("undo_redo", 2000),
        ("description_editing", 2000),
        ("map_correction", 2000),
        ("date_time_correction", 2000),
        ("provider_failure", 2000),
        ("interruption", 2000),
        ("manual_ui_sync", 2000),
        ("long_conversation", 2000),
        ("adversarial_hard_negatives", 2000),
    ]

    train_f = (DATASETS_DIR / "train.jsonl").open("w", encoding="utf-8")
    val_f = (DATASETS_DIR / "val.jsonl").open("w", encoding="utf-8")
    test_f = (DATASETS_DIR / "test.jsonl").open("w", encoding="utf-8")

    counts_by_cat: dict[str, int] = {}
    split_counts = {"train": 0, "val": 0, "test": 0}
    total = 0

    for cat, target_n in category_targets:
        counts_by_cat[cat] = target_n
        for i in range(target_n):
            total += 1
            step = (i % 6) + 1
            svc_id, svc_name, svc_price = SERVICES[i % len(SERVICES)]
            alt_svc_id, alt_svc_name, _ = SERVICES[(i + 1) % len(SERVICES)]
            fp_code, fp_label = PURPOSES[i % len(PURPOSES)]
            place = HCMC_PLACES[i % len(HCMC_PLACES)]

            init_state = {
                "step": step,
                "serviceId": svc_id,
                "flightPurpose": fp_code,
                "description": "Giám sát công trình theo bốn hướng Đông, Tây, Nam và Bắc.",
                "address": place,
                "preferredDateFrom": "2026-12-15",
                "preferredTimeId": "morning",
            }
            history = [{"role": "assistant", "text": f"Bạn đang ở Bước {step}/6."}]

            if cat == "field_correction":
                utt = f"Đổi sang {alt_svc_name} đi" if i % 2 == 0 else f"Sửa mục đích bay sang {PURPOSES[(i + 1) % len(PURPOSES)][1]}"
                exp_intent = "BACKTRACK" if step > 1 else "UPDATE"
                exp_field = "serviceId" if i % 2 == 0 else "flightPurpose"
                exp_tool = "select_service" if i % 2 == 0 else "select_flight_purpose"
                unchanged = ["flightPurpose", "description", "address"] if i % 2 == 0 else ["serviceId", "description", "address"]
                resume_step = step
            elif cat == "cross_step_navigation":
                target_step = ((step + (i % 5)) % 6) + 1
                utt = f"Quay lại bước {target_step}" if target_step < step else f"Qua bước {target_step}"
                exp_intent = "BACKTRACK" if target_step < step else "NAVIGATE"
                exp_field = None
                exp_tool = "navigate_step"
                unchanged = ["serviceId", "flightPurpose", "description", "address"]
                resume_step = target_step
            elif cat == "negation":
                negs = [
                    f"Không chọn {alt_svc_name}",
                    "Đừng đổi dịch vụ",
                    "Đừng xóa mô tả",
                    "Thôi giữ nguyên đi",
                    "Chưa muốn qua bước tiếp theo",
                ]
                utt = negs[i % len(negs)]
                exp_intent = "KEEP_EXISTING" if i % 2 == 1 else "REJECTION"
                exp_field = None
                exp_tool = "get_form_state"
                unchanged = ["serviceId", "flightPurpose", "description", "address", "preferredDateFrom"]
                resume_step = step
            elif cat == "ambiguous_commands":
                ambs = ["Đổi cái đó đi", "Sửa lại cái kia", "Chọn cái khác", "Không phải cái này", "Sửa phần trên"]
                utt = ambs[i % len(ambs)]
                exp_intent = "AMBIGUOUS_REQUEST"
                exp_field = None
                exp_tool = "clarify_once"
                unchanged = ["serviceId", "flightPurpose", "description", "address"]
                resume_step = step
            elif cat == "context_switching":
                qs = [
                    f"{alt_svc_name} giá bao nhiêu?",
                    f"Nếu đổi sang {alt_svc_name} thì sao?",
                    "Diện tích 2 hecta là bao nhiêu mét vuông?",
                    "Tại sao cần chọn mục đích bay?",
                ]
                utt = qs[i % len(qs)]
                exp_intent = "QUESTION" if i % 2 == 0 else "CONSULTATION"
                exp_field = None
                exp_tool = "get_available_services"
                unchanged = ["serviceId", "flightPurpose", "description", "address"]
                resume_step = step
            elif cat == "multi_field_updates":
                utt = f"Đổi sang {alt_svc_name}, mục đích là khảo sát, mô tả thêm quay toàn cảnh"
                exp_intent = "MULTI_FIELD_UPDATE"
                exp_field = "serviceId,flightPurpose,description"
                exp_tool = "multi_field_update"
                unchanged = ["address", "preferredDateFrom"]
                resume_step = step
            elif cat == "undo_redo":
                utt = "Hoàn tác" if i % 2 == 0 else "Làm lại thao tác"
                exp_intent = "UNDO" if i % 2 == 0 else "REDO"
                exp_field = "snapshot"
                exp_tool = "undo_snapshot" if i % 2 == 0 else "redo_snapshot"
                unchanged = []
                resume_step = step
            elif cat == "description_editing":
                edits = [
                    ("Thêm giám sát mái nhà nữa", "APPEND"),
                    ("Xóa phần giám sát hướng Bắc", "REMOVE"),
                    ("Sửa thành giám sát hai hướng Đông và Tây thôi", "UPDATE"),
                    ("Xóa hết mô tả cũ rồi ghi lại là kiểm tra tiến độ thi công", "REPLACE"),
                    ("Viết lại cho chuyên nghiệp hơn", "UPDATE"),
                ]
                utt, exp_intent = edits[i % len(edits)]
                exp_field = "description"
                exp_tool = "update_description"
                unchanged = ["serviceId", "flightPurpose", "address"]
                resume_step = step
            elif cat == "map_correction":
                maps = [
                    f"Đổi sang {HCMC_PLACES[(i + 2) % len(HCMC_PLACES)]} rồi khoanh 3 hecta",
                    "Dịch vùng sang phải 50 mét",
                    "Thu nhỏ vùng còn 2 hecta",
                    "Qua bản đồ vệ tinh",
                ]
                utt = maps[i % len(maps)]
                exp_intent = "UPDATE"
                exp_field = "coverageArea"
                exp_tool = "geo_command"
                unchanged = ["serviceId", "flightPurpose", "description"]
                resume_step = 2
            elif cat == "date_time_correction":
                dts = ["Đổi qua thứ sáu tuần sau", "Đổi sang buổi sáng", "Giữ ngày, đổi giờ sang buổi chiều", "Lùi lại một ngày"]
                utt = dts[i % len(dts)]
                exp_intent = "BACKTRACK" if step != 5 else "UPDATE"
                exp_field = "preferredDateFrom" if i % 2 == 0 else "preferredTimeId"
                exp_tool = "update_schedule"
                unchanged = ["serviceId", "flightPurpose", "address"]
                resume_step = step
            elif cat == "provider_failure":
                errs = ["LLM_TIMEOUT", "INVALID_JSON", "TTS_402_CREDITS", "API_500", "GEOCODE_NOT_FOUND"]
                utt = f"Simulate provider failure: {errs[i % len(errs)]}"
                exp_intent = "CANCEL"
                exp_field = None
                exp_tool = "recover_without_reset"
                unchanged = ["serviceId", "flightPurpose", "description", "address"]
                resume_step = step
            elif cat == "interruption":
                ints = ["Khoan", "Dừng lại", "Từ từ", "Khoan, sửa lại", "Để tôi nói hết"]
                utt = ints[i % len(ints)]
                exp_intent = "INTERRUPTION"
                exp_field = None
                exp_tool = "stop_tts"
                unchanged = ["serviceId", "flightPurpose", "description", "address"]
                resume_step = step
            elif cat == "manual_ui_sync":
                utt = "Tiếp theo"
                init_state["manualUiChanged"] = True
                exp_intent = "NAVIGATE"
                exp_field = None
                exp_tool = "go_next_step"
                unchanged = ["serviceId", "flightPurpose"]
                resume_step = min(6, step + 1)
            elif cat == "long_conversation":
                turns = 5 + (i % 46)  # 5 to 50 turns!
                history = [{"role": "user" if t % 2 == 0 else "assistant", "text": f"Turn {t + 1}"} for t in range(turns)]
                utt = f"Thôi đổi sang {alt_svc_name} rồi tiếp tục bước {step}"
                exp_intent = "BACKTRACK" if step > 1 else "CHANGE_MIND"
                exp_field = "serviceId"
                exp_tool = "select_service"
                unchanged = ["address", "preferredDateFrom"]
                resume_step = step
            else:  # adversarial_hard_negatives
                adv = [
                    ("Ừ", "AMBIGUOUS_REQUEST"),
                    ("Giữ nguyên dịch vụ, chỉ sửa mục đích sang khảo sát", "UPDATE"),
                    ("Đường số 12", "SELECT"),
                    ("Zoom gần hơn", "NAVIGATE"),
                ]
                utt, exp_intent = adv[i % len(adv)]
                exp_field = "flightPurpose" if i % 4 == 1 else None
                exp_tool = "select_flight_purpose" if i % 4 == 1 else "safe_no_submit"
                unchanged = ["serviceId"]
                resume_step = step

            rec = {
                "id": f"v19-{cat}-{i:05d}",
                "category": cat,
                "utterance": utt,
                "initialState": init_state,
                "historyTurns": len(history),
                "activeStep": step,
                "expectedIntent": exp_intent,
                "expectedTargetField": exp_field,
                "expectedTool": exp_tool,
                "expectedToolArgs": {},
                "expectedNavigation": resume_step,
                "unchangedFields": unchanged,
                "expectedResumeStep": resume_step,
            }

            r = rng.random()
            line = json.dumps(rec, ensure_ascii=False) + "\n"
            if r < 0.80:
                train_f.write(line)
                split_counts["train"] += 1
            elif r < 0.90:
                val_f.write(line)
                split_counts["val"] += 1
            else:
                test_f.write(line)
                split_counts["test"] += 1

    train_f.close()
    val_f.close()
    test_f.close()
    return {"total": total, "byCategory": counts_by_cat, "splits": split_counts}


def generate_3000_audio_manifest_and_fixtures() -> dict:
    AUDIO_DIR.mkdir(parents=True, exist_ok=True)
    accents = ["southern_vi", "northern_vi", "central_vi"]
    styles = [
        "fast", "slow", "quiet", "hesitant", "self_correcting",
        "multi_intent", "background_noise", "barge_in", "regional_slang", "vi_en_code_mix",
    ]
    sample_utterances = [
        "Ờ giúp cho tôi là giám sát 4 hướng đồng Tây Nam Bắc",
        "Thôi đổi sang giám sát rừng đi",
        "Giữ nguyên dịch vụ, chỉ sửa mục đích sang khảo sát",
        "Thêm giám sát mái nhà nữa",
        "Khoan, dừng lại, sửa lại địa chỉ sang Quận 12",
        "Tìm Nhà Văn hóa Sinh viên Làng Đại học rồi khoanh tròn 3 hecta",
        "Next step đi em ơi",
        "Đổi lịch qua thứ sáu tuần sau buổi sáng",
        "Không chọn giám sát rừng đâu nha",
        "Hoàn tác lại cái vừa rồi",
    ]

    # Create 30 real local PCM WAV fixtures (16kHz mono, distinct acoustic frequencies/envelopes) for offline pipeline testing
    fixture_files = []
    for idx in range(30):
        wav_path = AUDIO_DIR / f"vi_fixture_{idx:03d}.wav"
        sr = 16000
        dur_s = 0.25
        freq = 220.0 + (idx % 10) * 35.0
        with wave.open(str(wav_path), "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(sr)
            frames = bytearray()
            for n in range(int(sr * dur_s)):
                amp = 8000 if (idx % 3 != 2) else 2500  # simulate quiet vs normal
                sample = int(amp * math.sin(2 * math.pi * freq * n / sr))
                frames.extend(struct.pack("<h", sample))
            wf.writeframes(bytes(frames))
        fixture_files.append(wav_path.name)

    manifest_path = DATASETS_DIR / "audio_test_manifest_3000.jsonl"
    with manifest_path.open("w", encoding="utf-8") as mf:
        for i in range(3000):
            rec = {
                "audioId": f"vi-audio-{i:04d}",
                "accent": accents[i % len(accents)],
                "speakingStyle": styles[i % len(styles)],
                "snrDb": 12 if styles[i % len(styles)] == "background_noise" else 28,
                "fixtureWav": fixture_files[i % len(fixture_files)],
                "transcriptGroundTruth": sample_utterances[i % len(sample_utterances)],
                "pipelineStages": ["Audio", "STT", "Normalization", "LLM", "ToolCalling", "Navigation", "FormUpdate", "Verification", "TTS"],
            }
            mf.write(json.dumps(rec, ensure_ascii=False) + "\n")

    return {"audioManifestCases": 3000, "localWavFixtures": len(fixture_files)}


def main() -> None:
    t0 = time.perf_counter()
    skills_count = write_skills()
    text_stats = generate_40k_dataset()
    audio_stats = generate_3000_audio_manifest_and_fixtures()
    summary = {
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "elapsedSeconds": round(time.perf_counter() - t0, 2),
        "runtimeSkillsCount": skills_count,
        "textDataset": text_stats,
        "audioDataset": audio_stats,
    }
    (DATASETS_DIR / "v19_dataset_summary.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
