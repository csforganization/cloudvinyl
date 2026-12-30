package dev.limao.cloudvinyl.client;

/** Scaled GUI pixels. Keep both toolbars fixed when scrolling or changing the current song. */
record ShopLayout(int left,int right,int inset,int searchY,int searchHeight,int toolsY,int toolsHeight,
                  int listY,int rows,int row,int foot,Detail detail,Player player) {
    static final int MAX_WIDTH=648, MAX_HEIGHT=388;

    // Leave room around the panel, but prioritize legible controls on small screens.
    static int panelWidth(int width) {
        return Math.min(width-8,Math.clamp(width*9/10,432,MAX_WIDTH));
    }
    static int panelHeight(int width,int height) {
        int limit=Math.clamp(panelWidth(width)*3/5,312,MAX_HEIGHT);
        return Math.min(height-8,Math.clamp(height*8/9,276,limit));
    }

    static ShopLayout fit(int x,int y,int w,int h) {
        int extra=Math.max(0,h-232);
        int left=w<390?57:Math.clamp(w/6,78,106);
        int right=Math.clamp(104+(w-312)*24/100,104,184);
        int inset=Math.clamp(5+(w-312)/90,5,9);
        int pad=4+extra/40,gap=extra<100?3:4;
        int search=y+32+pad, searchH=extra<60?20:21;
        int tools=search+searchH+gap, toolH=extra<60?18:19;
        int list=tools+toolH+gap;
        int bar=40+extra/25;
        int foot=y+h-4-bar;
        int available=foot-list-pad;
        // Fit five two-line rows at 456×256 and seven at 640×360, without changing font scale.
        int rows=h>=372?8:h>=308?7:h>=276?6:h>=248?5:4;
        return new ShopLayout(left,right,inset,search,searchH,tools,toolH,list,rows,available/rows,foot,
            Detail.fit(y+32,foot,right,extra,pad), Player.fit(x,w,foot,bar,inset));
    }

    // Keep the artwork, two lines of metadata and access status clear of all four action rows.
    record Detail(int artY,int side,int titleY,int line,boolean showId,int accessY,
                  int actions,int button,int gap) {
        int step() {return button+gap;}
        static Detail fit(int top,int foot,int right,int extra,int pad) {
            int button=19+Math.min(3,extra/36), gap=extra<100?3:4;
            int actions=foot-pad-4*button-3*gap;
            int line=11+extra/80;
            int access=actions-14-extra/40;
            int title=access-2*line-gap;
            boolean id=title-line-top-2*pad>=54;
            if (id) title-=line;
            int side=Math.min(right-34,title-top-2*(pad-1));
            return new Detail(top+(title-top-side)/2,side,title,line,id,access,actions,button,gap);
        }
    }

    record Player(int start,int buttonY,int buttonHeight,int key,int playWidth,int gap,
                  int progress,int end,int queue,int queueWidth,int volume,int volumeWidth,int labelY,int barY) {
        int play() {return start+key+gap;}
        int next() {return play()+playWidth+gap;}
        int stop() {return next()+key+gap;}
        static Player fit(int x,int w,int foot,int bar,int inset) {
            int extra=Math.max(0,w-312);
            int key=18+Math.min(5,extra/56), play=42+Math.min(12,extra/20);
            int height=Math.min(24,bar-17), gap=1+Math.min(2,extra/100);
            int start=x+4+inset, y=foot+(bar-height)/2;
            int progress=start+key*3+play+gap*3+inset;
            int volumeW=44+Math.min(34,extra/8),volume=x+w-4-inset-volumeW;
            int queueW=w>=550?58:w>=412?44:key+2,queue=volume-inset-queueW;
            return new Player(start,y,height,key,play,gap,progress,queue-inset,queue,queueW,volume,volumeW,
                foot+bar/4-3,foot+bar*3/4-1);
        }
    }
}
