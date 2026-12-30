package dev.limao.cloudvinyl.client;

/** All units are scaled GUI pixels. Size each form for its controls, even on a large desktop. */
final class ManagementLayout {
    private ManagementLayout() {}

    static final class Policy {
        static final int MAX_WIDTH=482,MAX_HEIGHT=302;
        final int left,right,col,top,heading,first,bottom,button,gap,gutter;
        final int fieldX,fieldWidth,fieldHeight,step,units;
        final int actionY,tabY,actionHeight,listY,rows,rowHeight,locateWidth;
        Policy(int x,int y,int w,int h) {
            int pad=Math.clamp(w/36,9,13);
            col=(w-2*pad-Math.clamp(w/40,9,12))/2;
            left=x+pad;right=x+w-pad-col;
            gutter=w>=464?4:3;
            gap=h>=286?4:3;
            button=Math.clamp(18+(h-232)/25,18,20)+(h>=300 && w>=460?1:0);
            top=y+33+gap;
            bottom=y+h-5-gap-button;
            heading=top+2*(button+gap)+3;
            first=heading+10+gap;
            // Label, minus, number, plus and unit. On narrow screens the arrow keys still work.
            fieldHeight=Math.clamp((bottom-first-gap)/7-(h>=270?3:1),14,19);
            units=col<190?18:34;
            step=col<174?0:Math.min(18,fieldHeight);
            fieldWidth=Math.clamp(col-units-2*step-64,58,72);
            fieldX=left+col-fieldWidth-units-(step==0?0:step+2);
            locateWidth=col<174?0:Math.min(47,col-146);
            actionHeight=button-2;
            actionY=first+button+gap;
            tabY=actionY+actionHeight+gap;
            listY=tabY+actionHeight+gap;
            rows=h<258?3:h<289?4:5;
            rowHeight=(bottom-gap-listY)/rows;
        }
        int row(int i) {return first+(bottom-first-gap)*i/7;}
        int fieldY(int i) {return first+(bottom-first-gap)*(2*i+1)/14-fieldHeight/2;}
        int minusX() {return fieldX-step-2;}
        int plusX() {return fieldX+fieldWidth+2;}
        int idWidth() {return col-(locateWidth==0?0:locateWidth+gutter);}
        int idHeight(int digitWidth) {
            // Leave room for all 19 digits and the clear button, including on tall narrow screens.
            return Math.clamp(idWidth()-10-digitWidth,18,button);
        }
    }

    static final class Import {
        static final int MAX_WIDTH=404,MAX_HEIGHT=226;
        final int left,span,top,sourceY,nameY,card,footer,action,half,tab,back,confirm;
        final int button=20,gap=6;
        Import(int x,int y,int w,int h) {
            int pad=Math.clamp(w/30,10,13);
            left=x+pad;span=w-pad*2;half=(span-gap)/2;
            top=y+39;
            sourceY=top+button+gap;
            nameY=sourceY+button+gap+13;
            card=nameY+button+gap;
            footer=y+h-33;
            action=Math.clamp(span/4,68,90);
            tab=(span-action-2*gap)/2;
            back=Math.clamp(span/5,60,74);
            confirm=Math.clamp(span/4,74,92);
        }
        int sourceWidth() {return span-action-gap;}
        int cardHeight() {return footer-gap-card;}
        int statusY() {return card+6;}
        int formatY() {return statusY()+13;}
        int playerY() {return card+cardHeight()-14;}
    }
}
