package dev.limao.cloudvinyl.client;

/** Only shrink for the smallest Minecraft GUIs. Tab positions and the footer
 * stay fixed when switching between the three local settings pages. */
record PlaybackLayout(int y,int height) {
    static final int MAX_WIDTH=432, MAX_HEIGHT=268;
    private static final int MIN_HEIGHT=232;
    static int widthFor(int gui) {return Math.clamp(gui-28,312,MAX_WIDTH);}
    static int heightFor(int gui) {return Math.clamp(gui-20,MIN_HEIGHT,MAX_HEIGHT);}
    static PlaybackLayout fit(int y,int height) {
        return new PlaybackLayout(y,Math.clamp(height,MIN_HEIGHT,MAX_HEIGHT));
    }
    int scale(int small,int large) {
        int span=MAX_HEIGHT-MIN_HEIGHT;
        return small+((large-small)*(height-MIN_HEIGHT)+span/2)/span;
    }
    int gutter(int w) {return Math.clamp((w-100)/24,9,13);}
    int columnGap(int w) {return Math.clamp((w-112)/32,6,10);}
    int gap() {return scale(2,3);}
    int panelY() {return y+scale(36,39);}
    int panelHeight() {return scale(28,33);}
    int target() {return scale(14,16);}
    int labelY() {return panelY()+panelHeight()+scale(10,13);}
    int sliderY() {return labelY()+target();}
    int firstRow() {return sliderY()+scale(10,13);}
    int footerHeight() {return scale(20,22);}
    int footerY() {return y+height-scale(7,10)-footerHeight();}
    int infoY() {return footerY()-scale(15,17);}
    int rowHeight() {return (infoY()-firstRow()-3*gap()-scale(4,6))/4;}
    int row(int index) {return firstRow()+index*(rowHeight()+gap());}
}
