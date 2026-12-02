"""Answers that are fully determined by the draft and catalog.

These need no inference: reading a price, repeating confirmed facts or storing a phone number is
exact when taken from the data and only approximate when a language model rewrites it. Anything
that is not an unambiguous match returns None and goes to the consultant model.
"""
import re

_END = r'(?:\s+(?:á|ạ|nha|nhé|nhe|đi|giúp\s+(?:tôi|mình|em)|luôn))*\s*[.!]*\s*$'
_WHO = r'^\s*(?:dạ\s+)?(?:à\s+)?(?:(?:tôi|mình|em|anh|chị)\s+)?(?:(?:muốn|cần)\s+)?'


def money(value):
    return f'{int(value):,}'.replace(',', '.') + ' VNĐ'


def reply(message, changes=None, action=''):
    return {'assistantMessage': message, 'proposedChanges': changes or {}, 'requestedUiAction': action}


def direct_answer(text, request):
    latest = text.strip()
    low = latest.lower()
    known = {**request.customerContext, **request.confirmedFields}
    services = request.catalog.get('services', [])
    service_id = request.confirmedFields.get('serviceId') or request.customerContext.get('currentServiceId')
    service = next((s for s in services if s['id'] == service_id), None)
    negated = re.search(r'\b(?:không|đừng|khỏi|chưa)\b', low)

    if not negated:
        for item in services:
            if re.search(_WHO + r'(?:chọn|đổi\s+sang|chuyển\s+sang)\s+(?:dịch\s+vụ\s+)?' + re.escape(item['name'].lower()) + _END, low):
                return reply(f'Mình ghi nhận dịch vụ {item["name"]}. Bạn kiểm tra và xác nhận đề xuất nhé.', {'serviceId': item['id']})

        contact = {}
        name = re.search(r'người liên hệ(?: tại hiện trường)?\s+(?:là|thành)\s+([^\d.,!?\n]{2,80}?)(?=\s*(?:[.,!?\n]|$))', latest, re.I)
        phone = re.search(r'số điện thoại(?: liên hệ)?\s+(?:là|thành)\s+(\+?[\d .()-]{2,20}\d)', latest, re.I)
        # A clause glued to the name ("An và tôi muốn đổi lịch") is not a name.
        if name and (len(name.group(1).split()) > 6 or re.search(r'(?:và|rồi|nhưng|muốn|cần|đổi|sửa|thì|là|của)', name.group(1), re.I)):
            return None
        if name:
            contact['siteContactName'] = name.group(1).strip()
        if phone:
            contact['siteContactPhone'] = re.sub(r'[ .()-]', '', phone.group(1))
        rest = latest
        for match in (name, phone):
            if match:
                rest = rest.replace(match.group(0), ' ')
        rest = re.sub(r'\b(?:đổi|sửa|à|nhầm|dạ|và|tôi|mình|em|nhé|nha|ạ)\b', ' ', rest, flags=re.I)
        if contact and not re.search(r'\w', rest):
            number = contact.get('siteContactPhone')
            if number and not re.fullmatch(r'(?:0|\+84)\d{9}', number):
                return reply(f'Số {number} chưa đúng định dạng số điện thoại Việt Nam (10 số, bắt đầu bằng 0). Bạn đọc lại giúp mình nhé.')
            parts = [f'{label} {contact[key]}' for key, label in (('siteContactName', 'người liên hệ'), ('siteContactPhone', 'số điện thoại')) if key in contact]
            return reply('Mình ghi nhận ' + ' và '.join(parts) + '. Bạn kiểm tra và xác nhận đề xuất nhé.', contact)

        if re.search(_WHO + r'(?:mở|vào)\s+bản đồ\b[^?]*$', low) or (
                re.search(r'\b(?:khoanh|khoan|vẽ)\b', low) and re.search(r'hình (?:chữ nhật|tròn|vuông|đa giác)', low) and '?' not in low):
            return reply('Mình mở bản đồ để khoanh vùng giám sát. Bạn cho biết địa điểm và kích thước vùng (ví dụ 2 hecta hoặc bán kính 200 m) nhé.', action='MAP')

    if service and re.search(r'\b(?:giá|chi phí|bao nhiêu tiền)\b', low) and not re.search(
            r'giảm|chiết khấu|miễn phí|khuyến mãi|so sánh|khác|rẻ|đắt|đánh giá|giá trị|trả giá|tăng|vì sao|tại sao|chốt|cam kết|ngân sách|\d', low) and not any(
            s['id'] != service['id'] and s['name'].lower() in low for s in services):
        price = service.get('indicativeStandardPrice')
        if isinstance(price, (int, float)) and price > 0:
            return reply(f'Giá tham khảo của dịch vụ {service["name"]} là {money(price)} (tạm tính ở diện tích chuẩn). Giá cuối phụ thuộc vùng bay và hạng mục; quản lý sẽ xác nhận báo giá chính thức.')
        return reply(f'Dịch vụ {service["name"]} chưa có mức giá tham khảo trong danh mục. Quản lý sẽ báo giá chính thức sau khi có vùng bay và hạng mục.')

    if re.search(r'nhắc lại|tóm tắt.*thông tin|thông tin.*đã (?:nói|cung cấp|xác nhận|nhập)', low) and not negated:
        labels = {'description': 'Mô tả', 'flightPurpose': 'Mục đích', 'siteContactName': 'Người liên hệ', 'siteContactPhone': 'Điện thoại',
                  'accessNotes': 'Điều kiện ra vào', 'altitudeM': 'Độ cao (m)', 'preferredDateFrom': 'Từ ngày', 'preferredDateTo': 'Đến ngày'}
        purposes = {'SURVEY_MONITORING': 'Khảo sát', 'CONSTRUCTION_MONITORING': 'Giám sát thi công', 'INDUSTRIAL_INSPECTION': 'Kiểm tra công nghiệp',
                    'AREA_MONITORING': 'Giám sát khu vực', 'FOREST_MONITORING': 'Giám sát rừng', 'OTHER': known.get('otherFlightPurpose') or 'Mục đích khác'}
        facts = [f'Dịch vụ: {service["name"]}'] if service else []
        facts += [f'{label}: {purposes.get(known[key], known[key]) if key == "flightPurpose" else known[key]}'
                  for key, label in labels.items() if known.get(key) not in (None, '')]
        window = next((t['name'] for t in request.catalog.get('preferredTimes', []) if t['id'] == known.get('preferredTimeId')), None)
        if window:
            facts.append(f'Khung giờ: {window}')
        return reply('Thông tin trong bản nháp: ' + '; '.join(facts) + '.' if facts else 'Bản nháp chưa có thông tin nào được xác nhận.')
    return None


def greeting_answer(request):
    names = ', '.join(s['name'] for s in request.catalog.get('services', []))
    return reply('Xin chào! Mình hỗ trợ tư vấn dịch vụ giám sát bằng drone' + (f' ({names})' if names else '')
                 + ', điền bản nháp yêu cầu và gợi ý hạng mục, lịch bay. Bạn đang cần giám sát gì?')
