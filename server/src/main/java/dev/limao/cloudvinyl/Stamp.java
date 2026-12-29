package dev.limao.cloudvinyl;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.player.Player;

import java.util.Optional;
import java.util.UUID;

/** Durable, independently editable marks. Names are display-only, never used for access. */
public record Stamp(Optional<UUID> owner,String name,boolean loop,Optional<UUID> channel,Role role) {
    /** NONE also decodes channels made before tuning order was saved. */
    public enum Role implements StringRepresentable {
        NONE, MASTER, FOLLOWER, RECEIVER;
        @Override public String getSerializedName() {return name().toLowerCase(java.util.Locale.ROOT);}
    }
    public static final Stamp NONE=new Stamp(Optional.empty(),"",false,Optional.empty(),Role.NONE);
    public static final Codec<Stamp> CODEC=RecordCodecBuilder.create(i->i.group(
        UUIDUtil.STRING_CODEC.optionalFieldOf("owner").forGetter(Stamp::owner),
        Codec.string(0,64).optionalFieldOf("name","").forGetter(Stamp::name),
        Codec.BOOL.optionalFieldOf("loop",false).forGetter(Stamp::loop),
        UUIDUtil.STRING_CODEC.optionalFieldOf("channel").forGetter(Stamp::channel),
        StringRepresentable.fromEnum(Role::values).optionalFieldOf("role",Role.NONE).forGetter(Stamp::role)
    ).apply(i,Stamp::new));

    public Stamp {
        if (owner.isEmpty()) { loop=false; name=""; }
        if (channel.isEmpty()) role=Role.NONE;
    }
    public boolean bound() {return owner.isPresent();}
    public boolean master() {return role==Role.MASTER;}
    public boolean follows() {return role==Role.FOLLOWER || receiver();}
    public boolean receiver() {return role==Role.RECEIVER;}
    public String ownerLabel() {return name.isBlank()?owner.map(Stamp::shortId).orElse(""):name;}
    public String code() {return channel.map(Stamp::shortId).orElse("");}
    static String shortId(UUID id) {return id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);}
    public boolean allows(Player player) {
        return !bound() || owner.get().equals(player.getUUID()) ||
            player instanceof net.minecraft.server.level.ServerPlayer sp && Workshop.operator(sp);
    }
    public Stamp bind(UUID player,String username,boolean repeat) {
        return new Stamp(Optional.of(player),username,repeat,channel,role);
    }
    public Stamp tune(UUID group,Role part) {return new Stamp(owner,name,loop,Optional.of(group),part);}
    public Stamp untune() {return new Stamp(owner,name,loop,Optional.empty(),Role.NONE);}
    /** Compatibility with pre-role channel stacks and fixtures. */
    public Stamp tune(UUID group) {return tune(group,Role.NONE);}
    public int marks() {
        return (bound()?1:0) | (loop && !follows()?2:0) | (channel.isPresent()?4:0) | (master()?16:0);
    }
}
