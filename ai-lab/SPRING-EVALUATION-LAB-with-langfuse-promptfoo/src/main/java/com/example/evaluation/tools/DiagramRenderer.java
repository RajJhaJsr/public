package com.example.evaluation.tools;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import static com.example.evaluation.tools.ToolSupport.*;

/** Optional documentation renderer using only Java2D; replaces the Pillow/Python utility. */
public final class DiagramRenderer {
    private final Graphics2D g;
    private DiagramRenderer(Graphics2D g) { this.g=g; }
    public static void render() throws Exception {
        var image=new BufferedImage(1600,1400,BufferedImage.TYPE_INT_RGB);
        var graphics=image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(Color.decode("#f4f7fc"));graphics.fillRect(0,0,1600,1400);
            var d=new DiagramRenderer(graphics);d.draw();
        } finally { graphics.dispose(); }
        var file=ROOT.resolve("docs/ARCHITECTURE.png"); ImageIO.write(image,"PNG",file.toFile());System.out.println(file);
    }
    private void draw() {
        text(70,72,"Order-support replies: generate, then evaluate",38,true,"#172c47");
        text(70,115,"NON-RAG LEARNING LAB / Supplied facts / Separate generator and judge",23,false,"#485c74");
        box(70,165,710,150,"1  Customer task + order snapshot","Question, requested topics, status, ETA,\nrefund state and snapshot date","#ffffff","#2d61b6");
        box(945,165,585,175,"EvidenceFactory","Formats supplied facts + fixed policy.\nThe SAME evidence supports generation\nand model-based checks.","#eaf1fe","#2d61b6");
        arrow(780,240,945,240);arrow(425,315,425,385);
        box(70,385,710,155,"2  Generator: ChatClient A","Independent model and generation prompt.\nProposes a reply; performs no order action.","#eef3ff","#2d61b6");
        text(945,420,"Alternative entry",25,true,"#172c47");text(945,463,"POST /api/evaluate supplies a draft\nand skips generation.",23,false,"#485c74");
        arrow(425,540,425,610);
        box(70,610,710,145,"3  Deterministic validator","Empty / oversized text and a narrow\nset of obvious secret-request patterns.","#e8f5ef","#257452");
        box(945,610,585,145,"Cheap check failed","Overall FAIL. Judge checks are SKIPPED.\nNo model evaluation calls.","#fff0ec","#a74437");
        arrow(780,680,945,680);arrow(425,755,425,830);text(445,790,"PASS only",22,false,"#257452");
        box(70,830,710,270,"4  Judge: ChatClient B","Call 1   RelevancyEvaluator\nCall 2   FactCheckingEvaluator\nCall 3   Completeness + safety rubric\n\nStrict YES/NO and JSON validation.","#f0edfc","#6650a1");
        text(945,875,"Independent configuration",25,true,"#172c47");text(945,920,"Generator and judge can use different\nmodels and endpoints. No shared history.\n\nDemo = known scripted verdicts.\nOllama = actual model calls.",23,false,"#485c74");
        box(70,1180,1460,150,"5  Java decision rule + evaluation report","Any FAIL -> FAIL    |    All five PASS -> PASS    |    Otherwise -> REVIEW_REQUIRED\nPer-check status, rubric reasons, model/prompt versions and workflow trace.","#e8f5ef","#257452");
        arrow(425,1100,425,1180);text(70,1378,"PASS is a check result, not permission to send a message or perform a refund.",23,false,"#485c74");
    }
    private void text(int x,int y,String value,int size,boolean bold,String color) {
        g.setColor(Color.decode(color));g.setFont(new Font(Font.SANS_SERIF,bold?Font.BOLD:Font.PLAIN,size));
        for(String line:value.split("\n",-1)) { g.drawString(line,x,y);y+=size+10; }
    }
    private void box(int x,int y,int w,int h,String title,String lines,String fill,String accent) {
        g.setColor(Color.decode(fill));g.fill(new RoundRectangle2D.Double(x,y,w,h,25,25));
        g.setColor(Color.decode("#d1dbea"));g.setStroke(new BasicStroke(2));g.draw(new RoundRectangle2D.Double(x,y,w,h,25,25));
        g.setColor(Color.decode(accent));g.fillRoundRect(x,y,7,h,6,6);text(x+25,y+43,title,27,true,accent);text(x+25,y+88,lines,23,false,"#172c47");
    }
    private void arrow(int x,int y,int endX,int endY) {
        g.setColor(Color.decode("#65809f"));g.setStroke(new BasicStroke(4));g.drawLine(x,y,endX,endY);
        double angle=Math.atan2(endY-y,endX-x);var head=new Path2D.Double();head.moveTo(endX,endY);
        head.lineTo(endX-14*Math.cos(angle-.5),endY-14*Math.sin(angle-.5));head.lineTo(endX-14*Math.cos(angle+.5),endY-14*Math.sin(angle+.5));head.closePath();g.fill(head);
    }
}
