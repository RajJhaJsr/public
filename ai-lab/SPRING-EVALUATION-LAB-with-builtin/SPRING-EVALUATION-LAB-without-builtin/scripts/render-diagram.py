#!/usr/bin/env python3
"""Optional documentation renderer. Requires Pillow; not needed to build or run Java."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import math

root = Path(__file__).resolve().parents[1]
image = Image.new('RGB', (1600, 1400), '#f4f7fc')
d = ImageDraw.Draw(image)
font_dir = Path('/usr/share/fonts/truetype/dejavu')
def font(size, bold=False):
    candidates = [font_dir / ('DejaVuSans-Bold.ttf' if bold else 'DejaVuSans.ttf'),
                  Path('C:/Windows/Fonts') / ('arialbd.ttf' if bold else 'arial.ttf')]
    for path in candidates:
        if path.is_file():
            return ImageFont.truetype(str(path), size)
    raise RuntimeError('Install DejaVu Sans or Arial to render the architecture diagram.')
ink = '#172c47'
muted = '#485c74'

def text(x, y, value, size=25, bold=False, color=ink, spacing=10):
    d.multiline_text((x, y), value, font=font(size, bold), fill=color, spacing=spacing)

def box(x, y, w, h, title, lines, fill='#ffffff', accent='#2d61b6'):
    d.rounded_rectangle((x, y, x+w, y+h), radius=18, fill=fill, outline='#d1dbea', width=2)
    d.rounded_rectangle((x, y, x+7, y+h), radius=3, fill=accent)
    text(x+25, y+19, title, 28, True, accent)
    text(x+25, y+66, lines, 24)

def arrow(points, color='#65809f', width=4):
    d.line(points, fill=color, width=width, joint='curve')
    (x0,y0),(x,y)=points[-2],points[-1]
    a=math.atan2(y-y0,x-x0)
    n=13
    p=[(x,y),(x-n*math.cos(a-.5),y-n*math.sin(a-.5)),(x-n*math.cos(a+.5),y-n*math.sin(a+.5))]
    d.polygon(p,fill=color)

text(70, 35, 'Order-support replies: generate, then evaluate', 39, True)
text(70, 99, 'NON-RAG LEARNING LAB  /  Supplied facts  /  Separate generator and judge', 23, color=muted)

box(70, 165, 710, 150, '1  Customer task + order snapshot',
    'Question, requested topics, status, ETA,\nrefund state and snapshot date')
box(945, 165, 585, 175, 'EvidenceFactory',
    'Formats the supplied facts + fixed policy.\nThe SAME evidence supports generation\nand all model-based checks.', fill='#eaf1fe')
arrow([(780,240),(945,240)])

box(70, 385, 710, 155, '2  Generator: ChatClient A',
    'Independent model and generation prompt.\nProduces a proposed reply; performs no action.', fill='#eef3ff')
arrow([(425,315),(425,385)])
text(945, 390, 'Alternative entry', 25, True)
text(945, 430, 'POST /api/evaluate supplies a draft\nand skips generation.', 23, color=muted)

box(70, 610, 710, 145, '3  Deterministic validator',
    'Empty / oversized text and a narrow\nset of obvious secret-request patterns.', fill='#e8f5ef', accent='#257452')
arrow([(425,540),(425,610)])
box(945, 610, 585, 145, 'Cheap check failed',
    'Overall FAIL. Judge checks are SKIPPED.\nNo model evaluation calls.', fill='#fff0ec', accent='#a74437')
arrow([(780,680),(945,680)], '#ad6255')

box(70, 830, 710, 270, '4  Judge: ChatClient B',
    'One CustomRubricJudge call:\nRelevance + factual support: score and reason\nCompleteness + safety: criterion verdicts\n\nStrict scored JSON and criterion validation.', fill='#f0edfc', accent='#6650a1')
arrow([(425,755),(425,830)])
text(445, 776, 'PASS only', 22, color='#257452')
arrow([(945,300),(855,300),(855,920),(780,920)], '#6650a1')
arrow([(855,465),(780,465)], '#6650a1')
text(945, 840, 'Independent configuration', 25, True)
text(945, 883, 'Generator and judge may use different\nmodels and endpoints. No shared history.\n\nDemo = known scripted verdicts.\nOllama = actual model calls.', 23, color=muted)

box(70, 1180, 1460, 150, '5  Java decision rule + evaluation report',
    'Any FAIL → FAIL     |     All five PASS → PASS     |     Otherwise → REVIEW_REQUIRED\nReturns per-check status, score and reason, model/prompt versions and the workflow trace.', fill='#e8f5ef', accent='#257452')
arrow([(425,1100),(425,1180)])
arrow([(1530,682),(1565,682),(1565,1250),(1530,1250)], '#ad6255')
text(70, 1355, 'PASS is a check result, not permission to send a message or perform a refund.', 23, color=muted)

target=root/'docs/ARCHITECTURE.png'
image.save(target)
print(target)
