package dev.limao.cloudvinyl.client;

/** Both strips and eight controls per section fit without scrolling at 320×240. */
record AcousticLayout(PlaybackLayout page,int x,int width) {
    int left() {return x+page.gutter(width);}
    int span() {return width-page.gutter(width)*2;}
    int end() {return left()+span();}
    int presetY() {return page.panelY();}
    int presetHeight() {return page.scale(19,21);}
    int presetGap() {return page.scale(2,3);}
    int presetLeft(int index) {
        int unit=span()+presetGap(),extra=width>=366?18:8;
        return left()+index*(unit-2*extra)/7+(index>0?extra:0)+(index==7?extra:0);
    }
    int presetWidth(int index) {return presetLeft(index+1)-presetLeft(index)-presetGap();}
    int sectionY() {return presetY()+presetHeight()+gap();}
    int sectionHeight() {return page.scale(16,18);}
    int sectionLeft(int i) {return left()+i*(span()+gap())/4;}
    int sectionWidth(int i) {return sectionLeft(i+1)-sectionLeft(i)-gap();}
    int firstRow() {return sectionY()+sectionHeight()+gap();}
    int gap() {return page.scale(2,3);}
    int rowHeight() {return (page.infoY()-3-firstRow()-3*gap())/4;}
    int row(int i) {return firstRow()+i*(rowHeight()+gap());}
    int cardWidth() {return (span()-page.columnGap(width))/2;}
    int column(int i) {return i==0?left():end()-cardWidth();}
    int inset() {return width<366?3:4;}
    int stepSize() {return Math.min(16,(rowHeight()-2)/2);}
    int barY(int row) {return row(row)+rowHeight()-(stepSize()+1)/2-1;}
    int labelY(int row) {return row(row)+(barY(row)-stepSize()/2-row(row))/2;}
}
