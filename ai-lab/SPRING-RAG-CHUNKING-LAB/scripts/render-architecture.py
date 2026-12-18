"""Optional documentation renderer. Pillow required; not needed for the Java application."""
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
root=Path(__file__).resolve().parents[1]
canvas=Image.new('RGB',(1600,1210),'#F4F7FB')
draw=ImageDraw.Draw(canvas)
def font(size,bold=False):
    return ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans'+('-Bold' if bold else '')+'.ttf',size)
def text(x,y,value,size=23,color='#253C55',bold=False):
    draw.text((x,y),value,font=font(size,bold),fill=color)
def card(box,title,lines,accent='#3269AA'):
    x,y,w,h=box
    draw.rounded_rectangle((x,y,x+w,y+h),18,fill='white',outline='#D9E2ED',width=2)
    draw.rounded_rectangle((x,y,x+8,y+h),4,fill=accent)
    text(x+24,y+20,title,25,accent,True)
    for i,line in enumerate(lines):text(x+24,y+64+i*30,line,21)
def arrow(points):
    draw.line(points,fill='#6C839A',width=4,joint='curve')
    x,y=points[-1];px,py=points[-2]
    tip=[(x,y),(x-9,y-15),(x+9,y-15)] if y>py else [(x,y),(x-15,y-9),(x-15,y+9)]
    draw.polygon(tip,fill='#6C839A')
text(70,45,'Spring RAG Chunking Lab',46,'#17324F',True)
text(72,108,'Same source documents. Same child search. Two ways to select context.',25)
text(72,169,'AT STARTUP  /  STRUCTURAL CHUNKING',18,'#3269AA',True)
card((70,210,370,145),'3 Markdown manuals',['Wire review, ACH operations,','anomaly feature definitions'])
card((530,210,450,145),'MarkdownChunker',['CommonMark syntax tree','Preserve headings, lists, tables'])
card((1070,210,460,145),'Catalog',['H2 parents + H3 children','Versioned parentId relationships'])
arrow([(450,282),(518,282)]);arrow([(990,282),(1058,282)])
text(72,412,'PER QUESTION  /  RETRIEVAL',18,'#1C7B72',True)
card((500,475,600,145),'Search children',['Default: visible keyword-overlap scoring','Ollama: embeddings + cosine similarity'],'#1C7B72')
arrow([(1300,355),(1300,440),(800,440),(800,463)])
card((100,720,600,155),'STRUCTURAL mode',['Return the selected child passages','Example: client callback verification'])
card((900,720,600,155),'PARENT_CHILD mode',['Follow parentId; load and deduplicate parents','Also obtain approvals and the override'],'#8653A6')
arrow([(800,620),(800,665),(400,665),(400,708)])
arrow([(800,665),(1200,665),(1200,708)])
text(621,676,'identical child hits',19,'#5C6F83')
card((350,970,900,150),'Bounded evidence + source labels',['Default: inspect the exact selected context through the API','Ollama: Spring AI ChatClient generates an answer with citations'],'#1C7B72')
arrow([(400,875),(400,925),(620,925),(620,958)])
arrow([(1200,875),(1200,925),(980,925),(980,958)])
text(72,1154,'Learning app: synthetic data, in-memory stores, explicit traces, and separate retrieval/generation tests.',21)
canvas.save(root/'docs/architecture.png',optimize=True)
