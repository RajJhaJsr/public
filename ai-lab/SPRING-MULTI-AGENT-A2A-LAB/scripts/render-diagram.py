#!/usr/bin/env python3
"""Draw the exact architecture with Pillow. Optional: needed only to regenerate this PNG."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import math

ROOT = Path(__file__).resolve().parents[1]
im = Image.new("RGB", (1600, 1130), "#f3f6fc")
d = ImageDraw.Draw(im)
font_root = Path("/usr/share/fonts/truetype/dejavu")
def font(size, bold=False):
    name = "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"
    return ImageFont.truetype(str(font_root / name) if (font_root / name).exists() else name, size)
def text(x, y, value, size=24, color="#24334b", bold=False):
    d.text((x, y), value, font=font(size,bold), fill=color)
def box(rect, fill, title, lines, border="#d0daeb"):
    x,y,x2,y2=rect
    d.rounded_rectangle(rect, radius=20, fill=fill, outline=border, width=2)
    text(x+24,y+20,title,27,bold=True)
    for i,line in enumerate(lines): text(x+24,y+66+i*34,line,23)
def arrow(points, color="#617a9b", width=4):
    d.line(points, fill=color, width=width, joint="curve")
    (x0,y0),(x,y)=points[-2:]
    angle=math.atan2(y-y0,x-x0)
    a=14
    d.polygon([(x,y),(x-a*math.cos(angle-.5),y-a*math.sin(angle-.5)),(x-a*math.cos(angle+.5),y-a*math.sin(angle+.5))],fill=color)

text(65,35,"One investigation. Three Spring processes.",42,bold=True)
text(65,94,"A2A connects the specialists; the coordinator owns the workflow and completeness policy.",24)
box((50,190,355,325),"#ffffff","Customer request",["Order + objective","HTTP 202 / poll"])
arrow([(355,250),(390,250)])
box((390,160,1210,355),"#dceafe","Coordinator · port 8080",[
    "1  Plan + validate required checks",
    "2  Project minimal context for each specialist",
    "3  Fan out with a shared deadline"
],"#a8c4ed")
box((1250,178,1550,339),"#ffffff","Bounded runtime",["Separate pools","No shared chat","Read-only work"])
arrow([(610,355),(610,395),(450,395),(450,455)])
arrow([(990,355),(990,395),(1150,395),(1150,455)])
text(156,366,"A2A: discover · send · poll · cancel",21,color="#395d92")
text(1020,366,"A2A: discover · send · poll · cancel",21,color="#395d92")
box((160,455,740,690),"#ffffff","Delivery specialist · port 8081",[
    "Context: order, tracking, dates, version",
    "Read tool: shipment evidence",
    "Output: delivery facts + source IDs",
    "Optional model: explain its evidence"
],"#a8c4ed")
box((860,455,1440,690),"#ffffff","Refund specialist · port 8082",[
    "Context: amount, lateness, policy, version",
    "Read tool: fictional refund policy",
    "Output: provisional eligibility + IDs",
    "Optional model: explain its evidence"
],"#a8c4ed")
arrow([(450,690),(450,730),(640,730),(640,785)])
arrow([(1150,690),(1150,730),(960,730),(960,785)])
text(523,704,"Structured findings OR explicit failure outcomes",21,color="#395d92")
box((390,785,1210,959),"#e0f1e9","Coordinator · fan-in",[
    "4  Validate identity, schema and evidence references",
    "5  Reconcile facts; preserve conflicts and useful partial results",
    "6  Verify coverage against the ORIGINAL objective"
],"#abd3bd")
for x, label, fill in [(160,"Complete investigation","#dceafe"),(600,"Partial / missing input","#fff0cd"),(1040,"Conflict / review required","#fce2dc")]:
    arrow([(800,959),(800,978),(x+200,978),(x+200,1005)])
    d.rounded_rectangle((x,1005,x+400,1066),radius=14,fill=fill)
    text(x+18,1024,label,22,bold=True)
text(265,1090,"All outcomes are internal reports for human review. No refund or customer message is executed.",20)
im.save(ROOT / "docs/ARCHITECTURE.png")
print(ROOT / "docs/ARCHITECTURE.png")
