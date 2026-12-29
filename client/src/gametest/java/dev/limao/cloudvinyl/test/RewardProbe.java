package dev.limao.cloudvinyl.test;

import dev.ftb.mods.ftbquests.quest.*;
import dev.ftb.mods.ftbquests.quest.reward.ItemReward;
import dev.limao.cloudvinyl.Disc;
import net.minecraft.server.level.ServerPlayer;

final class RewardProbe {
    private static final long BASE=0xEA002100L;
    static void save() {
        var file=ServerQuestFile.getInstance();
        Fixture.check(file.getReward(BASE+3)==null,"clean FTB fixture");
        var chapter=new Chapter(BASE,file,file.getDefaultChapterGroup(),"cloudvinyl_test");
        chapter.onCreated();
        var quest=new Quest(BASE+1,chapter);
        quest.onCreated();
        for(int i=0;i<2;i++) new ItemReward(BASE+2+i,quest,new Disc(Fixture.sample(0).track(),i>0).stack()).onCreated();
        file.markDirty(); file.saveNow();
        Fixture.check(file.getReward(BASE+3) instanceof ItemReward,"FTB saved");
    }
    static void retry(ServerPlayer p) {
        var file=ServerQuestFile.getInstance();
        var team=file.getTeamData(p).orElseThrow();
        var fixed=(ItemReward)file.getReward(BASE+2);
        var prior=(ItemReward)file.getReward(BASE+3);
        var expected=new Disc(Fixture.sample(0).track(),true).stack();
        for (var reward:java.util.List.of(fixed,prior)) {
            Fixture.check(net.minecraft.world.item.ItemStack.matches(expected,reward.getItem()),"saved FTB stack and all components");
        }
        var who=p.getUUID();
        Fixture.check(team.isRewardClaimed(who,prior) && !team.isRewardReadyToClaim(who,prior),"previous collector remains claimed");
        Fixture.check(team.isRewardReadyToClaim(who,fixed) && !team.isRewardClaimed(who,fixed),"corrected reward still available");
        team.claimReward(p,fixed,false);
        Fixture.check(team.isRewardClaimed(who,fixed) && !team.isRewardReadyToClaim(who,fixed),"corrected reward claimed");
    }
    static void claim(ServerPlayer p) {
        var file=ServerQuestFile.getInstance();
        var team=file.getTeamData(p).orElseThrow();
        for (int i=0;i<2;i++) {
            var reward=(ItemReward)file.getReward(BASE+2+i);
            var gold=i>0;
            var expected=new Disc(Fixture.sample(0).track(),gold);
            Fixture.check(expected.equals(Disc.read(reward.getItem())),"FTB restored collector="+gold);
            var inventory=p.getInventory().getNonEquipmentItems();
            long before=inventory.stream().filter(s->expected.equals(Disc.read(s))).count();
            team.claimReward(p,reward,false);
            Fixture.check(team.isRewardClaimed(p.getUUID(),reward)==gold && team.isRewardReadyToClaim(p.getUUID(),reward)!=gold,"FTB eligibility collector="+gold);
            Fixture.check(inventory.stream().filter(s->expected.equals(Disc.read(s))).count()==before+(gold?1:0),"FTB grant collector="+gold);
        }
    }
}
