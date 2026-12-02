import unittest
from types import SimpleNamespace

from direct_answers import direct_answer

CATALOG = {'services': [{'id': 'b', 'name': 'Giám sát công trình', 'indicativeStandardPrice': 3500000}, {'id': 'f', 'name': 'Kiểm tra nhà xưởng'}],
           'preferredTimes': []}


def ask(text, **confirmed):
    return direct_answer(text, SimpleNamespace(catalog=CATALOG, confirmedFields=confirmed, customerContext={}))


class DirectAnswersTest(unittest.TestCase):
    def test_exact_changes_touch_only_the_named_field(self):
        for text, want in {
            'Tôi chọn dịch vụ Giám sát công trình': {'serviceId': 'b'},
            'tôi muốn đổi sang kiểm tra nhà xưởng nha': {'serviceId': 'f'},
            'Số điện thoại là 0901 234 567': {'siteContactPhone': '0901234567'},
            'Người liên hệ là Lê Minh. Số điện thoại là 0912345678': {'siteContactName': 'Lê Minh', 'siteContactPhone': '0912345678'},
        }.items():
            self.assertEqual(ask(text)['proposedChanges'], want, text)

    def test_invalid_phone_is_explained_not_stored(self):
        answer = ask('Số điện thoại là 12345678')
        self.assertEqual(answer['proposedChanges'], {})
        self.assertIn('12345678', answer['assistantMessage'])

    def test_price_is_the_catalog_price(self):
        self.assertIn('3.500.000', ask('Giá dịch vụ này bao nhiêu?', serviceId='b')['assistantMessage'])
        self.assertIn('chưa có mức giá', ask('chi phí thế nào', serviceId='f')['assistantMessage'])

    def test_ambiguous_or_negative_sentences_go_to_the_model(self):
        for text in ('Tôi không muốn chọn Giám sát công trình', 'Tôi chọn Giám sát công trình hay Kiểm tra nhà xưởng?',
                     'Giảm giá cho tôi', 'Giá này đã chốt chưa?', 'So sánh giá hai dịch vụ', 'Giá kiểm tra nhà xưởng bao nhiêu?',
                     'Người liên hệ là An và tôi muốn đổi lịch sang tuần sau', 'Đừng khoanh hình tròn'):
            self.assertIsNone(ask(text, serviceId='b'), text)

    def test_recall_lists_confirmed_values(self):
        text = ask('Nhắc lại thông tin tôi đã cung cấp', serviceId='b', siteContactName='An', description='Quay mái')['assistantMessage']
        for value in ('Giám sát công trình', 'An', 'Quay mái'):
            self.assertIn(value, text)


if __name__ == '__main__':
    unittest.main()
