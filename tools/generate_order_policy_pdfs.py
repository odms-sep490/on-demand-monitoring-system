"""Regenerate versioned policy PDFs from the canonical JSON. Runtime needs no Python."""
import argparse
import json
import hashlib
from pathlib import Path
from xml.sax.saxutils import escape
from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('--version', default='2026-12-06')
args = parser.parse_args()
resources = root / 'ondemandmonitoring/src/main/resources'
folder = resources / 'order-policies' / args.version
bundle = json.loads((folder / 'policies.json').read_text(encoding='utf-8'))
# Mirrors the typed Java bundle serialization: record fields keep their order,
# while language-map keys are sorted. The pinned hash makes a version immutable.
bundle['translations'] = dict(sorted(bundle['translations'].items()))
content_hash = hashlib.sha256(json.dumps(bundle, ensure_ascii=False, separators=(',', ':')).encode('utf-8')).hexdigest()
pin = folder / 'content.sha256'
if pin.exists() and pin.read_text().strip() != content_hash:
    raise SystemExit('Policy content changed. Create a new version folder and update CURRENT_VERSION; do not replace a published version.')
if not pin.exists():
    pin.write_text(content_hash + '\n', encoding='ascii')

for weight, filename in [('regular', 'NotoSans-Regular.ttf'), ('bold', 'NotoSans-Bold.ttf')]:
    pdfmetrics.registerFont(TTFont('Policy-' + weight, str(resources / 'fonts' / filename)))
styles = {
    'title': ParagraphStyle('title', fontName='Policy-bold', fontSize=21, leading=28, textColor=colors.HexColor('#123b73'), spaceAfter=12),
    'meta': ParagraphStyle('meta', fontName='Policy-regular', fontSize=9, leading=14, textColor=colors.HexColor('#52647b'), spaceAfter=18),
    'heading': ParagraphStyle('heading', fontName='Policy-bold', fontSize=11, leading=16, spaceBefore=12, spaceAfter=6, keepWithNext=True),
    'body': ParagraphStyle('body', fontName='Policy-regular', fontSize=10, leading=16, spaceAfter=8, alignment=TA_LEFT),
}

def footer(canvas, document):
    canvas.saveState()
    canvas.setStrokeColor(colors.HexColor('#dbe4f1'))
    canvas.line(45, 38, A4[0] - 45, 38)
    canvas.setFont('Policy-regular', 8)
    canvas.setFillColor(colors.HexColor('#52647b'))
    canvas.drawString(45, 24, 'OnDemand Monitor | ' + bundle['version'])
    canvas.drawRightString(A4[0] - 45, 24, str(document.page))
    canvas.restoreState()

for locale, documents in bundle['translations'].items():
    for kind, content in documents.items():
        target = folder / f'{kind}-{locale}.pdf'
        document = SimpleDocTemplate(str(target), pagesize=A4, leftMargin=45, rightMargin=45, topMargin=44, bottomMargin=55,
                                    title=content['title'], author='OnDemand Monitor')
        meta = ('Phiên bản: ' if locale == 'vi' else 'Version: ') + bundle['version'] + ' | ' + ('Hiệu lực: ' if locale == 'vi' else 'Effective: ') + bundle['effectiveDate']
        story = [Paragraph('ONDEMAND MONITOR', styles['meta']), Paragraph(escape(content['title']), styles['title']), Paragraph(meta, styles['meta'])]
        for section in content['sections']:
            story.append(Paragraph(escape(section['heading']), styles['heading']))
            for paragraph in section['paragraphs']:
                story.append(Paragraph(escape(paragraph), styles['body']))
        document.build(story, onFirstPage=footer, onLaterPages=footer)
        print(target.relative_to(root))
