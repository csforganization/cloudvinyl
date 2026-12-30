package dev.limao.cloudvinyl.client;

/** Scaled GUI pixels. Size the panel to its contents, keeping Minecraft's
 * 16-pixel icons and the same pointer targets at every GUI scale. */
record WorkshopLayout(int left,int top,int span,int gap,int footer,int actionHeight) {
    record Size(int width,int height) {}
    static Size equipmentSize(int width,int height) {
        return new Size(Math.clamp(width-24,312,376),Math.clamp(height-20,232,264));
    }
    static Size tunerSize(int width,int height) {
        // Nine inventory slots and eight tray slots share one pitch. Shorter
        // windows reduce the pitch on both axes, keeping the two grids together.
        int cell=Math.clamp(Math.min((width-56)/17,(height-168)/4),16,24);
        return new Size(17*cell+40,4*cell+152);
    }
    static Size recipeSize(int width,int height) {
        return new Size(Math.clamp(width-24,312,512),Math.clamp(height-16,232,306));
    }
    static WorkshopLayout fit(int x,int y,int width,int height) {
        int pad=Math.clamp(width/35,9,12);
        int gap=height>=260?5:4;
        int button=16+gap;
        return new WorkshopLayout(x+pad,y+33+gap,width-2*pad,gap,y+height-5-gap-button,button);
    }
    int end() {return left+span;}

    record Equipment(int top,int group,int heading,int height,int gap,int column,int numberWidth) {
        int row(int index) {
            int y=top+index/4*group,control=index%4;
            if (control==0) return y;
            int space=group-heading-3*height;
            return y+heading+(control-1)*height+space*control/4;
        }
        int step() {return height+2;}
        int numberX(int left) {return left+column-step()-numberWidth;}
    }
    Equipment equipment() {
        int group=(footer-top)/2,heading=8+gap;
        int height=(group-heading-4*(gap-1))/3;
        int column=(span-2*gap)/2;
        return new Equipment(top,group,heading,height,span-2*column,column,Math.clamp(column/4,36,44));
    }

    record Tuner(int heading,int caption,int cell,int grid,int left,int right,int info,int infoHeight) {}
    Tuner tuner() {
        int heading=20,caption=top+heading+6,grid=caption+15;
        int cell=Math.min(24,(span-16)/17);
        int start=left+(span-16-17*cell)/2;
        int info=grid+4*cell+gap;
        return new Tuner(heading,caption,cell,grid,start,start+9*cell+16,info,footer-info-gap);
    }

    record Recipe(int span,int state,int toggleHeight,int gx,int gy,int cell,int product,int brush,int help,
                  int lineHeight,boolean shortcuts,int materials,int side,int gridX,int gridY,int tile,int cols,
                  int rows,int paging,int pageWidth,int samples) {}
    Recipe recipe() {
        int split=2*gap+2;
        int edit=Math.clamp(110+(span-294)/6,110,134);
        int materials=left+edit+split,side=end()-materials;
        int state=top+10+gap,toggle=actionHeight-2,gy=state+toggle+gap;
        int lineHeight=13;
        boolean shortcuts=footer-gy>=161;
        int help=footer-gap-lineHeight*(shortcuts?3:2);
        int brush=help-actionHeight-gap;
        int product=edit<126?22:24;
        int lane=product+12+gap;
        int cell=Math.min((edit-lane)/3,(brush-gy-gap)/3);
        int gx=left+(edit-3*cell-lane)/2;
        gy+=(brush-gap-gy-3*cell)/2;
        int tile=side<320 || footer-top<235?19:20;
        int gridY=top+actionHeight+gap,paging=footer-actionHeight-gap;
        int available=paging-gridY-gap;
        int cols=side/tile,rows=available/tile;
        int pageWidth=2*actionHeight+(side<222?47:58);
        int samples=Math.min(9,(side-pageWidth-26-gap)/tile);
        return new Recipe(edit,state,toggle,gx,gy,cell,product,brush,help,lineHeight,shortcuts,materials,side,
            materials+(side-cols*tile)/2,gridY+(available-rows*tile)/2,tile,cols,rows,paging,pageWidth,samples);
    }
}
