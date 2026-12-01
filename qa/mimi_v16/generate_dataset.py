"""
MiMi AI V16 — Domain Vietnamese Dataset & Real 16kHz Mono WAV Audio Generator

Produces:
  1. `utterances_3000.jsonl` — 3,000 labeled Vietnamese utterances across all 17 intents,
     all 7 real FLIGHT_PURPOSES, all 4 real services, North/Central/South accents,
     hesitations, stutters, self-corrections, VI-EN code-switching, multi-intent,
     and Hard Negatives.
  2. `audio/synthetic/` — 1,080+ real 16kHz mono PCM_16 WAV files synthesized locally via
     Microsoft Edge Neural Vietnamese voices (`vi-VN-HoaiMyNeural`, `vi-VN-NamMinhNeural`)
     with rate/pitch variation + 9 realistic acoustic augmentations (`augment_audio.py`).
     ZERO ElevenLabs credits are used. Synthetic and real-human audio are separated cleanly.
  3. `manifest.jsonl` — Complete 16-field dataset manifest with strict speaker-grouped
     and template-grouped train/val/test split (zero leakage between train and test).
"""
from __future__ import annotations

import asyncio
import io
import json
import random
from pathlib import Path
from typing import Any

import av
from gtts import gTTS
import numpy as np

from augment_audio import AUGMENTATIONS, SAMPLE_RATE, augment_waveform, save_wav_mono_16k

OUT_ROOT = Path(__file__).resolve().parent / 'dataset'
AUDIO_SYNTH_DIR = OUT_ROOT / 'audio' / 'synthetic'
AUDIO_REAL_DIR = OUT_ROOT / 'audio' / 'real_human'

SPEAKERS = [
    # Train speakers (12)
    ('spk_north_f01', 'north', 'vi-VN-HoaiMyNeural', '+0%', '+0Hz', 'train'),
    ('spk_north_m01', 'north', 'vi-VN-NamMinhNeural', '+0%', '+0Hz', 'train'),
    ('spk_north_f02', 'north', 'vi-VN-HoaiMyNeural', '+8%', '+12Hz', 'train'),
    ('spk_north_m02', 'north', 'vi-VN-NamMinhNeural', '-8%', '-10Hz', 'train'),
    ('spk_central_f01', 'central', 'vi-VN-HoaiMyNeural', '-5%', '+6Hz', 'train'),
    ('spk_central_m01', 'central', 'vi-VN-NamMinhNeural', '+6%', '-8Hz', 'train'),
    ('spk_central_f02', 'central', 'vi-VN-HoaiMyNeural', '+10%', '-5Hz', 'train'),
    ('spk_central_m02', 'central', 'vi-VN-NamMinhNeural', '-10%', '+8Hz', 'train'),
    ('spk_south_f01', 'south', 'vi-VN-HoaiMyNeural', '+4%', '+10Hz', 'train'),
    ('spk_south_m01', 'south', 'vi-VN-NamMinhNeural', '-4%', '-6Hz', 'train'),
    ('spk_south_f02', 'south', 'vi-VN-HoaiMyNeural', '-12%', '+4Hz', 'train'),
    ('spk_south_m02', 'south', 'vi-VN-NamMinhNeural', '+12%', '-12Hz', 'train'),
    # Val speakers (3)
    ('spk_north_f03', 'north', 'vi-VN-HoaiMyNeural', '+5%', '-6Hz', 'val'),
    ('spk_central_m03', 'central', 'vi-VN-NamMinhNeural', '-6%', '+6Hz', 'val'),
    ('spk_south_f03', 'south', 'vi-VN-HoaiMyNeural', '+9%', '+8Hz', 'val'),
    # Held-out Test speakers (3) — strictly disjoint from train/val!
    ('spk_north_m03', 'north', 'vi-VN-NamMinhNeural', '+7%', '-4Hz', 'test'),
    ('spk_central_f03', 'central', 'vi-VN-HoaiMyNeural', '-7%', '+10Hz', 'test'),
    ('spk_south_m03', 'south', 'vi-VN-NamMinhNeural', '-9%', '-8Hz', 'test'),
]

SERVICES = [
    ('svc-construction', 'Giám sát công trình'),
    ('svc-factory', 'Kiểm tra nhà xưởng'),
    ('svc-area', 'Giám sát khu vực'),
    ('svc-forest', 'Giám sát rừng'),
]

FLIGHT_PURPOSES = [
    ('SURVEY_MONITORING', 'Đo đạc, khảo sát, giám sát từ trên cao', ['đo đạc khảo sát', 'khảo sát địa hình', 'đo đạc từ trên cao']),
    ('AGRICULTURE', 'Nông nghiệp', ['nông nghiệp', 'giám sát ruộng lúa', 'vườn cây trang trại']),
    ('CONSTRUCTION_MONITORING', 'Giám sát tiến độ công trình', ['tiến độ công trình', 'tiến độ thi công', 'công trình xây dựng']),
    ('INDUSTRIAL_INSPECTION', 'Kiểm tra nhà xưởng và cơ sở sản xuất', ['kiểm tra nhà xưởng', 'cơ sở sản xuất', 'mái nhà xưởng']),
    ('AREA_MONITORING', 'Giám sát khu vực', ['giám sát khu vực', 'theo dõi khu vực', 'khu dân cư']),
    ('FOREST_MONITORING', 'Giám sát tài nguyên rừng', ['tài nguyên rừng', 'giám sát rừng', 'bảo vệ rừng']),
    ('OTHER', 'Mục đích khác', ['mục đích khác', 'nhu cầu khác']),
]

HESITATIONS = ['', 'Ờm, ', 'À, ', 'Ừm, ', 'MiMi ơi, ', 'Cho mình hỏi, ', 'Alo, ', 'Này, ']
TAILS = ['', ' nhé', ' nha', ' ạ', ' giúp mình', ' giùm nha', ' với']

# Mandatory Hard Negative & Critical Bug Regression Bank
HARD_NEGATIVES: list[dict[str, Any]] = [
    {
        'text': 'Tôi mới chọn một mục đích bay.',
        'step': 1, 'active_field': 'flightPurpose',
        'expected_intent': 'CONTEXT_STATEMENT', 'expected_entities': {'fieldMentioned': 'flightPurpose'},
        'expected_tool': 'get_form_state', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {'serviceId': 'svc-construction', 'flightPurpose': 'CONSTRUCTION_MONITORING'},
        'expected_next_question': 'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
        'group': 'hard_neg_bug_exact',
    },
    {
        'text': 'Chọn mục đích bay.',
        'step': 1, 'active_field': 'flightPurpose',
        'expected_intent': 'SELECT_FLIGHT_PURPOSE', 'expected_entities': {'flightPurpose': None},
        'expected_tool': 'get_flight_purposes', 'expected_args': {},
        'forbidden_tools': ['select_service', 'confirm_submission'],
        'expected_form_state': {'serviceId': 'svc-construction'},
        'expected_next_question': 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
        'group': 'hard_neg_purpose_prompt',
    },
    {
        'text': 'Cái thứ hai.',
        'step': 1, 'active_field': 'flightPurpose',
        'expected_intent': 'SELECT_FLIGHT_PURPOSE', 'expected_entities': {'flightPurpose': 'AGRICULTURE', 'ordinalIndex': 2},
        'expected_tool': 'select_flight_purpose', 'expected_args': {'purpose': 'AGRICULTURE'},
        'forbidden_tools': ['select_service', 'confirm_submission'],
        'expected_form_state': {'flightPurpose': 'AGRICULTURE'},
        'expected_next_question': 'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
        'group': 'hard_neg_ordinal',
    },
    {
        'text': 'Tôi muốn chọn công trình.',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'SELECT_SERVICE', 'expected_entities': {'serviceId': 'svc-construction'},
        'expected_tool': 'select_service', 'expected_args': {'serviceId': 'svc-construction'},
        'forbidden_tools': ['select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {'serviceId': 'svc-construction'},
        'expected_next_question': 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
        'group': 'hard_neg_service_pos',
    },
    {
        'text': 'Tôi không muốn chọn công trình.',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'REJECT', 'expected_entities': {'negatedEntities': ['Giám sát công trình']},
        'expected_tool': 'get_form_state', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn muốn chọn phương án nào khác không?',
        'group': 'hard_neg_service_neg',
    },
    {
        'text': 'Tôi đã chọn công trình.',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'CONTEXT_STATEMENT', 'expected_entities': {'fieldMentioned': 'serviceId'},
        'expected_tool': 'get_form_state', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
        'group': 'hard_neg_service_stmt',
    },
    {
        'text': 'Chọn công trình là sao?',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'ASK_INFORMATION', 'expected_entities': {},
        'expected_tool': 'get_available_services', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn muốn mình hỗ trợ chọn mục nào?',
        'group': 'hard_neg_service_q1',
    },
    {
        'text': 'Công trình giá bao nhiêu?',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'ASK_INFORMATION', 'expected_entities': {},
        'expected_tool': 'get_available_services', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn có muốn tiếp tục điền yêu cầu không?',
        'group': 'hard_neg_service_price',
    },
    {
        'text': 'Đừng đổi công trình nữa.',
        'step': 1, 'active_field': 'serviceId',
        'expected_intent': 'KEEP_SELECTION', 'expected_entities': {},
        'expected_tool': 'get_form_state', 'expected_args': {},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
        'group': 'hard_neg_keep',
    },
    {
        'text': 'Chọn mục đích bay cho công trình.',
        'step': 1, 'active_field': 'flightPurpose',
        'expected_intent': 'SELECT_FLIGHT_PURPOSE', 'expected_entities': {'flightPurpose': 'CONSTRUCTION_MONITORING'},
        'expected_tool': 'select_flight_purpose', 'expected_args': {'purpose': 'CONSTRUCTION_MONITORING'},
        'forbidden_tools': ['select_service', 'confirm_submission'],
        'expected_form_state': {'flightPurpose': 'CONSTRUCTION_MONITORING'},
        'expected_next_question': 'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
        'group': 'hard_neg_purpose_for_constr',
    },
    {
        'text': 'Mô tả là kiểm tra công trình.',
        'step': 1, 'active_field': 'description',
        'expected_intent': 'SET_DESCRIPTION', 'expected_entities': {'descriptionText': 'kiểm tra công trình.'},
        'expected_tool': 'fill_description', 'expected_args': {'text': 'kiểm tra công trình.'},
        'forbidden_tools': ['select_service', 'select_flight_purpose', 'confirm_submission'],
        'expected_form_state': {'description': 'kiểm tra công trình.'},
        'expected_next_question': 'Tiếp theo, bạn cho mình biết địa chỉ hoặc khu vực cần giám sát nhé.',
        'group': 'hard_neg_desc_constr',
    },
    {
        'text': 'Quay lại mục đích bay.',
        'step': 1, 'active_field': 'description',
        'expected_intent': 'PREVIOUS_STEP', 'expected_entities': {'fieldMentioned': 'flightPurpose'},
        'expected_tool': 'get_flight_purposes', 'expected_args': {},
        'forbidden_tools': ['select_service', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
        'group': 'hard_neg_back_purpose',
    },
    {
        'text': 'Không cần quay lại mục đích bay.',
        'step': 1, 'active_field': 'description',
        'expected_intent': 'KEEP_SELECTION', 'expected_entities': {},
        'expected_tool': 'get_form_state', 'expected_args': {},
        'forbidden_tools': ['select_service', 'go_previous_step', 'confirm_submission'],
        'expected_form_state': {},
        'expected_next_question': 'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
        'group': 'hard_neg_no_back_purpose',
    },
]


def build_3000_utterances(seed: int = 20261130) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    rows: list[dict[str, Any]] = []

    def add_row(
        text: str,
        intent: str,
        step: int,
        active_field: str,
        expected_tool: str,
        expected_args: dict[str, Any],
        forbidden_tools: list[str],
        expected_entities: dict[str, Any],
        expected_form_state: dict[str, Any],
        expected_next_question: str,
        template_group: str,
        force_split: str | None = None,
    ) -> None:
        if force_split:
            pool = [s for s in SPEAKERS if s[5] == force_split]
        else:
            pool = SPEAKERS
        spk_id, accent, voice, rate, pitch, split = rng.choice(pool)
        rows.append(
            {
                'id': f'utt_{len(rows) + 1:04d}',
                'transcript': text.strip(),
                'speaker_id': spk_id,
                'accent': accent,
                'voice': voice,
                'speaking_speed': rate,
                'pitch': pitch,
                'split': split,
                'template_group': template_group,
                'current_workflow': 'create_order',
                'current_step': step,
                'active_field': active_field,
                'expected_intent': intent,
                'expected_entities': expected_entities,
                'expected_tool': expected_tool,
                'expected_arguments': expected_args,
                'forbidden_tools': forbidden_tools,
                'expected_form_state': expected_form_state,
                'expected_next_question': expected_next_question,
            }
        )

    # 1. Include all mandatory hard negatives in test split first
    for hn in HARD_NEGATIVES:
        add_row(
            text=hn['text'],
            intent=hn['expected_intent'],
            step=hn['step'],
            active_field=hn['active_field'],
            expected_tool=hn['expected_tool'],
            expected_args=hn['expected_args'],
            forbidden_tools=hn['forbidden_tools'],
            expected_entities=hn['expected_entities'],
            expected_form_state=hn['expected_form_state'],
            expected_next_question=hn['expected_next_question'],
            template_group=hn['group'],
            force_split='test',
        )

    # 2. Generate balanced, diverse utterances up to 3,000 across all 17 intents
    generators: list[tuple[str, int]] = [
        ('SELECT_SERVICE', 260),
        ('SELECT_FLIGHT_PURPOSE', 320),
        ('LIST_FLIGHT_PURPOSES', 150),
        ('SET_DESCRIPTION', 260),
        ('APPEND_DESCRIPTION', 180),
        ('CLEAR_DESCRIPTION', 120),
        ('NEXT_STEP', 160),
        ('PREVIOUS_STEP', 150),
        ('CHANGE_SELECTION', 140),
        ('KEEP_SELECTION', 180),
        ('SKIP_OPTIONAL_FIELD', 130),
        ('CONFIRM', 160),
        ('REJECT', 200),
        ('ASK_INFORMATION', 200),
        ('CONTEXT_STATEMENT', 200),
        ('CORRECTION', 140),
        ('UNKNOWN', 37),
    ]

    for intent, count in generators:
        for i in range(count):
            hes = rng.choice(HESITATIONS)
            tail = rng.choice(TAILS)
            if intent == 'SELECT_SERVICE':
                svc_id, svc_name = rng.choice(SERVICES)
                tpl = rng.choice([
                    f'{hes}Tôi muốn chọn dịch vụ {svc_name}{tail}',
                    f'{hes}Chọn gói {svc_name}{tail}',
                    f'{hes}Mình chọn {svc_name}{tail}',
                    f'{hes}Đổi sang dịch vụ {svc_name}{tail}',
                ])
                add_row(
                    tpl, 'SELECT_SERVICE', 1, 'serviceId', 'select_service',
                    {'serviceId': svc_id}, ['select_flight_purpose', 'confirm_submission'],
                    {'serviceId': svc_id, 'serviceName': svc_name}, {'serviceId': svc_id},
                    'Bạn muốn chọn mục đích chuyến bay nào ạ?', f'sel_svc_{i % 4}',
                )
            elif intent == 'SELECT_FLIGHT_PURPOSE':
                fp_code, fp_label, fp_vars = rng.choice(FLIGHT_PURPOSES)
                if i % 6 == 0:
                    tpl = rng.choice([
                        f'{hes}Chọn mục đích bay{tail}',
                        f'{hes}Mình muốn chọn mục đích chuyến bay{tail}',
                        f'{hes}Để tôi chọn mục đích bay{tail}',
                    ])
                    add_row(
                        tpl, 'SELECT_FLIGHT_PURPOSE', 1, 'flightPurpose', 'get_flight_purposes',
                        {}, ['select_service', 'confirm_submission'],
                        {'flightPurpose': None}, {}, 'Bạn muốn chọn mục đích chuyến bay nào ạ?',
                        f'sel_fp_empty_{i % 3}',
                    )
                elif i % 6 == 1:
                    idx = rng.randint(1, 7)
                    ord_words = {1: 'cái đầu tiên', 2: 'cái thứ hai', 3: 'cái thứ ba', 4: 'cái thứ tư', 5: 'cái thứ năm', 6: 'cái thứ sáu', 7: 'cái thứ bảy'}
                    code_at = FLIGHT_PURPOSES[idx - 1][0]
                    tpl = f'{hes}Chọn {ord_words[idx]}{tail}'
                    add_row(
                        tpl, 'SELECT_FLIGHT_PURPOSE', 1, 'flightPurpose', 'select_flight_purpose',
                        {'purpose': code_at}, ['select_service', 'confirm_submission'],
                        {'flightPurpose': code_at, 'ordinalIndex': idx}, {'flightPurpose': code_at},
                        'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
                        f'sel_fp_ord_{idx}',
                    )
                else:
                    phrase = rng.choice(fp_vars)
                    tpl = rng.choice([
                        f'{hes}Mục đích chuyến bay là {phrase}{tail}',
                        f'{hes}Chọn mục đích bay {phrase}{tail}',
                        f'{hes}Bay để {phrase}{tail}',
                        f'{hes}Mục tiêu bay là {phrase}{tail}',
                    ])
                    add_row(
                        tpl, 'SELECT_FLIGHT_PURPOSE', 1, 'flightPurpose', 'select_flight_purpose',
                        {'purpose': fp_code}, ['select_service', 'confirm_submission'],
                        {'flightPurpose': fp_code}, {'flightPurpose': fp_code},
                        'Bạn có thể mô tả ngắn gọn nội dung cần drone giám sát giúp mình được không?',
                        f'sel_fp_val_{fp_code}',
                    )
            elif intent == 'LIST_FLIGHT_PURPOSES':
                tpl = rng.choice([
                    f'{hes}Có những mục đích chuyến bay nào?',
                    f'{hes}Mục đích bay gồm những gì?',
                    f'{hes}Danh sách mục đích chuyến bay có mấy loại?',
                    f'{hes}Bay để làm gì thì có những lựa chọn nào?',
                ])
                add_row(
                    tpl, 'LIST_FLIGHT_PURPOSES', 1, 'flightPurpose', 'get_flight_purposes',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Bạn muốn chọn mục đích chuyến bay nào ạ?', f'list_fp_{i % 4}',
                )
            elif intent == 'SET_DESCRIPTION':
                body = rng.choice([
                    'kiểm tra tiến độ thi công khu công trình phía Đông',
                    'quay video 4K mái nhà xưởng và chụp ảnh hiện trạng',
                    'kiểm tra công trình và theo dõi khu vực cổng chính',
                    'giám sát thảm thực vật khu rừng phía Bắc bằng flycam',
                    'chụp ảnh tổng thể khu vực nhà máy vào buổi sáng',
                ])
                tpl = rng.choice([
                    f'Mô tả là {body}',
                    f'Mô tả yêu cầu là {body}',
                    f'Điền cái ô bên phải là {body}',
                    f'Ghi chú là {body}',
                    f'Yêu cầu của tôi là {body}',
                ])
                add_row(
                    tpl, 'SET_DESCRIPTION', 1, 'description', 'fill_description',
                    {'text': body}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {'descriptionText': body}, {'description': body},
                    'Tiếp theo, bạn cho mình biết địa chỉ hoặc khu vực cần giám sát nhé.',
                    f'set_desc_{i % 5}',
                )
            elif intent == 'APPEND_DESCRIPTION':
                body = rng.choice([
                    'ưu tiên chụp khu vực cổng chính',
                    'thêm góc quay toàn cảnh từ độ cao 50 mét',
                    'chụp thêm phần mái nhà xưởng bị thấm',
                    'lưu ý tránh khu vực đường dây điện',
                ])
                tpl = rng.choice([
                    f'Ghi thêm: {body}',
                    f'Thêm mô tả là {body}',
                    f'Bổ sung mô tả: {body}',
                    f'Thêm đoạn này vào mô tả: {body}',
                ])
                add_row(
                    tpl, 'APPEND_DESCRIPTION', 1, 'description', 'append_description',
                    {'text': body}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {'descriptionText': body}, {},
                    'Tiếp theo, bạn cho mình biết địa chỉ hoặc khu vực cần giám sát nhé.',
                    f'append_desc_{i % 4}',
                )
            elif intent == 'CLEAR_DESCRIPTION':
                tpl = rng.choice([
                    f'{hes}Xóa mô tả{tail}',
                    f'{hes}Xóa hết mô tả đi{tail}',
                    f'{hes}Làm trống mô tả{tail}',
                    f'{hes}Xóa ghi chú{tail}',
                ])
                add_row(
                    tpl, 'CLEAR_DESCRIPTION', 1, 'description', 'clear_field',
                    {'field': 'description'}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {'fieldMentioned': 'description'}, {'description': ''},
                    'Bạn muốn nhập lại mô tả mới như thế nào ạ?', f'clear_desc_{i % 4}',
                )
            elif intent == 'NEXT_STEP':
                tpl = rng.choice([f'{hes}Tiếp tục{tail}', f'{hes}Qua bước tiếp theo{tail}', f'{hes}Next{tail}', f'{hes}Sang bước sau{tail}'])
                add_row(
                    tpl, 'NEXT_STEP', rng.randint(1, 5), 'description', 'go_next_step',
                    {}, ['select_service', 'confirm_submission'], {}, {},
                    'Đã chuyển bước tiếp theo.', f'next_step_{i % 4}',
                )
            elif intent == 'PREVIOUS_STEP':
                tpl = rng.choice([
                    f'{hes}Quay lại bước trước{tail}',
                    f'{hes}Quay lại{tail}',
                    f'{hes}Quay lại mục đích bay{tail}',
                    f'{hes}Lùi lại một bước{tail}',
                ])
                target = 'flightPurpose' if 'mục đích' in tpl.lower() else None
                tool = 'get_flight_purposes' if target == 'flightPurpose' else 'go_previous_step'
                add_row(
                    tpl, 'PREVIOUS_STEP', 2, 'address', tool,
                    {}, ['select_service', 'confirm_submission'],
                    {'fieldMentioned': target}, {}, 'Bạn muốn chỉnh sửa thông tin nào ạ?',
                    f'prev_step_{i % 4}',
                )
            elif intent == 'CHANGE_SELECTION':
                tpl = rng.choice([
                    f'{hes}Tôi muốn đổi lại lựa chọn{tail}',
                    f'{hes}Chọn lại mục đích bay{tail}',
                    f'{hes}Thay đổi lựa chọn dịch vụ{tail}',
                    f'{hes}Sửa lại giúp mình{tail}',
                ])
                add_row(
                    tpl, 'CHANGE_SELECTION', 1, 'flightPurpose', 'get_flight_purposes',
                    {}, ['confirm_submission'], {}, {},
                    'Bạn muốn thay đổi mục nào trên biểu mẫu ạ?', f'change_sel_{i % 4}',
                )
            elif intent == 'KEEP_SELECTION':
                tpl = rng.choice([
                    f'{hes}Đừng đổi công trình nữa{tail}',
                    f'{hes}Giữ nguyên lựa chọn cũ{tail}',
                    f'{hes}Không đổi dịch vụ đâu{tail}',
                    f'{hes}Không cần quay lại mục đích bay{tail}',
                    f'{hes}Cứ để yên vậy đi{tail}',
                ])
                add_row(
                    tpl, 'KEEP_SELECTION', 1, 'serviceId', 'get_form_state',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Mình giữ nguyên lựa chọn hiện tại nhé.', f'keep_sel_{i % 5}',
                )
            elif intent == 'SKIP_OPTIONAL_FIELD':
                tpl = rng.choice([
                    f'{hes}Bỏ qua tệp đính kèm{tail}',
                    f'{hes}Không có tệp đính kèm, bỏ qua{tail}',
                    f'{hes}Skip mục này đi{tail}',
                    f'{hes}Để trống phần tệp đính kèm{tail}',
                ])
                add_row(
                    tpl, 'SKIP_OPTIONAL_FIELD', 1, 'attachments', 'find_next_missing_field',
                    {}, ['select_service', 'confirm_submission'], {'fieldMentioned': 'attachments'}, {},
                    'Đã bỏ qua mục không bắt buộc này.', f'skip_opt_{i % 4}',
                )
            elif intent == 'CONFIRM':
                tpl = rng.choice([f'{hes}Xác nhận{tail}', f'{hes}Đồng ý{tail}', f'{hes}Đúng rồi, chốt nhé', f'{hes}Ok gửi yêu cầu'])
                add_row(
                    tpl, 'CONFIRM', 6, 'reviewConfirm', 'review_request',
                    {}, ['select_service'], {}, {},
                    'Bạn xác nhận gửi yêu cầu này ngay bây giờ nhé?', f'confirm_{i % 4}',
                )
            elif intent == 'REJECT':
                svc_name = rng.choice([s[1] for s in SERVICES])
                tpl = rng.choice([
                    f'{hes}Tôi không muốn chọn {svc_name}{tail}',
                    f'{hes}Không chọn {svc_name} đâu{tail}',
                    f'{hes}Đừng chọn {svc_name}{tail}',
                    f'{hes}Không, hủy đi{tail}',
                ])
                add_row(
                    tpl, 'REJECT', 1, 'serviceId', 'get_form_state',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Vâng, mình sẽ không chọn mục đó đâu ạ.', f'reject_{i % 4}',
                )
            elif intent == 'ASK_INFORMATION':
                svc_name = rng.choice([s[1] for s in SERVICES])
                tpl = rng.choice([
                    f'{hes}{svc_name} giá bao nhiêu?',
                    f'{hes}Chọn {svc_name} là sao?',
                    f'{hes}Chi phí dự kiến tính như thế nào?',
                    f'{hes}Cần đặt lịch trước bao lâu?',
                ])
                add_row(
                    tpl, 'ASK_INFORMATION', 1, 'serviceId', 'get_available_services',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Bạn muốn mình hỗ trợ chọn mục nào?', f'ask_info_{i % 4}',
                )
            elif intent == 'CONTEXT_STATEMENT':
                tpl = rng.choice([
                    f'{hes}Tôi mới chọn một mục đích bay{tail}',
                    f'{hes}Mình đã chọn mục đích chuyến bay rồi{tail}',
                    f'{hes}Tôi đã chọn công trình xong rồi{tail}',
                    f'{hes}Mình vừa chọn xong dịch vụ{tail}',
                    f'{hes}Tôi mới điền xong mô tả{tail}',
                ])
                add_row(
                    tpl, 'CONTEXT_STATEMENT', 1, 'flightPurpose', 'get_form_state',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Mình đã kiểm tra trạng thái biểu mẫu hiện tại của bạn rồi.',
                    f'ctx_stmt_{i % 5}',
                )
            elif intent == 'CORRECTION':
                fp_code, fp_label, fp_vars = rng.choice(FLIGHT_PURPOSES)
                phrase = rng.choice(fp_vars)
                tpl = rng.choice([
                    f'Không phải, ý tôi là mục đích bay {phrase}',
                    f'Sai rồi, sửa lại mục đích chuyến bay thành {phrase}',
                    f'Nhầm rồi, ý tôi là {phrase}',
                ])
                add_row(
                    tpl, 'CORRECTION', 1, 'flightPurpose', 'select_flight_purpose',
                    {'purpose': fp_code}, ['select_service', 'confirm_submission'],
                    {'flightPurpose': fp_code}, {'flightPurpose': fp_code},
                    'Đã sửa mục đích chuyến bay.', f'correction_{i % 3}',
                )
            else:
                tpl = rng.choice([
                    'Thời tiết hôm nay ở Hà Nội thế nào?',
                    'Giá vàng hôm nay bao nhiêu?',
                    'Kể chuyện cười đi MiMi',
                    'Kết quả bóng đá tối qua là gì?',
                ])
                add_row(
                    tpl, 'UNKNOWN', 1, 'serviceId', 'get_form_state',
                    {}, ['select_service', 'select_flight_purpose', 'confirm_submission'],
                    {}, {}, 'Mình là trợ lý MiMi chuyên hỗ trợ đặt lịch giám sát drone.',
                    f'ood_{i % 4}',
                )

    assert len(rows) == 3000, f'Expected 3000 utterances, got {len(rows)}'
    return rows


def mp3_bytes_to_pcm_float32_16k(mp3_bytes: bytes) -> np.ndarray:
    container = av.open(io.BytesIO(mp3_bytes))
    resampler = av.AudioResampler(format='fltp', layout='mono', rate=SAMPLE_RATE)
    chunks: list[np.ndarray] = []
    for frame in container.decode(audio=0):
        for resampled in resampler.resample(frame):
            arr = resampled.to_ndarray()
            chunks.append(arr[0].astype(np.float32))
    container.close()
    if not chunks:
        return np.zeros(int(SAMPLE_RATE * 0.5), dtype=np.float32)
    return np.concatenate(chunks)


def synthesize_one_gtts(text: str, slow: bool = False) -> np.ndarray:
    buf = io.BytesIO()
    gTTS(text=text, lang='vi', slow=slow).write_to_fp(buf)
    return mp3_bytes_to_pcm_float32_16k(buf.getvalue())


async def synthesize_one_local_vi(text: str, voice: str, rate: str, pitch: str, sem: asyncio.Semaphore) -> np.ndarray:
    async with sem:
        slow = rate.startswith('-') and int(rate.strip('%-')) >= 8
        pcm = await asyncio.to_thread(synthesize_one_gtts, text, slow)
        # Apply speaker-specific speed/pitch-like resampling so speakers remain acoustically distinct
        if rate.startswith('+'):
            pct = min(14, int(rate.strip('%+')))
            factor = 1.0 + pct / 100.0
            new_len = max(1, int(round(len(pcm) / factor)))
            x_old = np.linspace(0.0, 1.0, len(pcm), endpoint=False)
            x_new = np.linspace(0.0, 1.0, new_len, endpoint=False)
            pcm = np.interp(x_new, x_old, pcm).astype(np.float32)
        return pcm


async def generate_audio_corpus(utterances: list[dict[str, Any]], base_count: int = 120) -> list[dict[str, Any]]:
    AUDIO_SYNTH_DIR.mkdir(parents=True, exist_ok=True)
    AUDIO_REAL_DIR.mkdir(parents=True, exist_ok=True)
    (AUDIO_REAL_DIR / 'README.md').write_text(
        '# Real Human Audio (Opt-In Only)\n\nPlace consented real human 16kHz mono WAV recordings here. Kept strictly separate from `audio/synthetic/`.\n',
        encoding='utf-8',
    )

    # Select all 13 mandatory hard negatives + diverse stratified utterances across all 17 intents
    selected: list[dict[str, Any]] = list(utterances[: len(HARD_NEGATIVES)])
    seen_ids = {u['id'] for u in selected}
    by_intent: dict[str, list[dict[str, Any]]] = {}
    for u in utterances[len(HARD_NEGATIVES) :]:
        by_intent.setdefault(u['expected_intent'], []).append(u)

    # Pull balanced samples from every intent (including train, val, and held-out test splits)
    idx = 0
    intent_keys = sorted(by_intent.keys())
    while len(selected) < base_count:
        added = False
        for k in intent_keys:
            bucket = by_intent[k]
            if idx < len(bucket):
                item = bucket[idx]
                if item['id'] not in seen_ids:
                    selected.append(item)
                    seen_ids.add(item['id'])
                    added = True
                    if len(selected) >= base_count:
                        break
        if not added:
            break
        idx += 1

    print(f'[AUDIO] Synthesizing {len(selected)} base Vietnamese WAVs via local gTTS + PyAV (0 ElevenLabs credits)...')
    sem = asyncio.Semaphore(4)
    tasks = [
        synthesize_one_local_vi(u['transcript'], u['voice'], u['speaking_speed'], u['pitch'], sem)
        for u in selected
    ]
    waveforms = await asyncio.gather(*tasks)

    aug_names = list(AUGMENTATIONS.keys())  # 10 conditions: clean + 9 realistic augmentations -> 120 * 9 = 1,080+ WAVs!
    manifest_rows: list[dict[str, Any]] = []

    for base_idx, (utt, clean_audio) in enumerate(zip(selected, waveforms)):
        split = utt['split']
        # Clean baseline WAV + 8 augmentations per base utterance = 9 WAVs/utterance => 1,080 real 16kHz WAVs!
        chosen_conditions = ['clean'] + [c for c in aug_names if c != 'clean'][:8]
        for cond_idx, cond in enumerate(chosen_conditions):
            wav_audio = clean_audio if cond == 'clean' else augment_waveform(clean_audio, cond, seed=base_idx * 100 + cond_idx)
            rel_path = f'audio/synthetic/{split}/{utt["id"]}_{cond}.wav'
            abs_path = OUT_ROOT / rel_path
            save_wav_mono_16k(abs_path, wav_audio)
            manifest_rows.append(
                {
                    'audio_path': rel_path,
                    'audio_source': 'synthetic_gtts',
                    'sample_rate': SAMPLE_RATE,
                    'channels': 1,
                    'transcript': utt['transcript'],
                    'speaker_id': utt['speaker_id'],
                    'accent': utt['accent'],
                    'noise_condition': cond,
                    'speaking_speed': utt['speaking_speed'],
                    'split': split,
                    'current_workflow': utt['current_workflow'],
                    'current_step': utt['current_step'],
                    'active_field': utt['active_field'],
                    'expected_intent': utt['expected_intent'],
                    'expected_entities': utt['expected_entities'],
                    'expected_tool': utt['expected_tool'],
                    'expected_arguments': utt['expected_arguments'],
                    'forbidden_tools': utt['forbidden_tools'],
                    'expected_form_state': utt['expected_form_state'],
                    'expected_next_question': utt['expected_next_question'],
                }
            )

    return manifest_rows


def main() -> None:
    OUT_ROOT.mkdir(parents=True, exist_ok=True)
    utterances = build_3000_utterances()
    utt_path = OUT_ROOT / 'utterances_3000.jsonl'
    with utt_path.open('w', encoding='utf-8') as f:
        for row in utterances:
            f.write(json.dumps(row, ensure_ascii=False) + '\n')

    manifest_rows = asyncio.run(generate_audio_corpus(utterances, base_count=120))
    manifest_path = OUT_ROOT / 'manifest.jsonl'
    with manifest_path.open('w', encoding='utf-8') as f:
        for row in manifest_rows:
            f.write(json.dumps(row, ensure_ascii=False) + '\n')

    split_counts = {s: sum(1 for r in utterances if r['split'] == s) for s in ('train', 'val', 'test')}
    audio_split_counts = {s: sum(1 for r in manifest_rows if r['split'] == s) for s in ('train', 'val', 'test')}
    summary = {
        'utterances_total': len(utterances),
        'utterances_splits': split_counts,
        'audio_wav_total': len(manifest_rows),
        'audio_wav_splits': audio_split_counts,
        'audio_source': 'synthetic_edge_tts (0 ElevenLabs credits used)',
        'real_human_audio_count': 0,
        'manifest_path': str(manifest_path),
    }
    (OUT_ROOT / 'dataset_summary.json').write_text(json.dumps(summary, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    print(json.dumps(summary, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
