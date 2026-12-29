package dev.limao.cloudvinyl.client;

/** One set of scaled GUI coordinates for drawing, hit tests and wheel input.
 * Reserve the footer and the connection line before sizing the five switch rows. */
record PlaybackLayout(int panelY,int panelHeight,int volumeY,int strengthY,
                      int firstRow,int rowHeight,int gap,int networkY,int footerY) {
    static final int MAX_HEIGHT=308;
    private static final int MIN_HEIGHT=240-8;

    static PlaybackLayout fit(int y,int height) {
        int extra=Math.clamp(height-MIN_HEIGHT,0,MAX_HEIGHT-MIN_HEIGHT);
        int panel=y+36+extra/24;
        int card=28+extra/6;
        int volume=panel+card+11+extra/24;
        int strength=volume+17+extra/15;
        int first=strength+10+extra/19;
        int footer=y+height-30-extra/38;
        int gap=2+extra/32;
        int available=footer-first-(17+extra/12);
        int row=(available-4*gap)/5;
        int last=first+5*row+4*gap;
        return new PlaybackLayout(panel,card,volume,strength,first,row,gap,
            last+(footer-last-8)/2,footer);
    }

    int row(int index) {return firstRow+index*(rowHeight+gap);}
}
