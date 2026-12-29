package dev.limao.cloudvinyl;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;

/** A small public view. Derive all interpolated values from the world's game clock. */
public record EngraverReadout(String title, String artist, long finishTick, int jobTicks) {
    public static final EngraverReadout EMPTY=new EngraverReadout("","",0,0);

    public EngraverReadout {
        if (finishTick<=0 || jobTicks<100 || jobTicks>300) jobTicks=0;
    }
    CompoundTag toTag() {
        var tag=new CompoundTag();
        tag.putString("title",title);
        if (!artist.isEmpty()) tag.putString("artist",artist);
        if (finishTick>0) tag.putLong("due",finishTick);
        if (jobTicks>0) tag.putInt("length",jobTicks);
        return tag;
    }
    static EngraverReadout read(ValueInput input) {
        return new EngraverReadout(input.getStringOr("title",""),input.getStringOr("artist",""),
            input.getLongOr("due",0),input.getIntOr("length",0));
    }
    private int remaining(long gameTime) {
        if (finishTick<=gameTime) return 0;
        return Math.clamp(finishTick-gameTime,0,jobTicks>0?jobTicks:300);
    }
    public int seconds(long gameTime) { return (remaining(gameTime)+19)/20; }
    /** Old in-progress saves have a deadline but no original duration. */
    public float progress(long gameTime) {
        return jobTicks==0?0:1f-remaining(gameTime)/(float)jobTicks;
    }
}
