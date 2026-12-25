package dev.toka.rewards;

import cn.nukkit.item.Item;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class BundleDeliveryTest {
    @Test public void heldItemCaptureKeepsNameLoreEnchantmentsAndOtherNbtWithoutConsumingTheItem() {
        var tag=new cn.nukkit.nbt.tag.CompoundTag().putString("custom-data","keep");
        tag.putList(new cn.nukkit.nbt.tag.ListTag<cn.nukkit.nbt.tag.CompoundTag>("ench").add(new cn.nukkit.nbt.tag.CompoundTag().putShort("id",9).putShort("lvl",5)));
        Item held=Item.get(276,7,1).setCompoundTag(tag);held.setCustomName("Named sword");held.setLore("First line","Second line");
        var captured=BundleDelivery.capture(held,3);var restored=BundleDelivery.item(captured);
        assertEquals(1,held.getCount());assertEquals(3,restored.getCount());assertEquals(7,restored.getDamage());
        assertEquals(held.getNamedTag(),restored.getNamedTag());assertEquals("Named sword",restored.getCustomName());assertArrayEquals(held.getLore(),restored.getLore());
        try{BundleDelivery.capture(Item.get(0),1);fail();}catch(IllegalArgumentException expected){}
        try{BundleDelivery.capture(held,4097);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void deliveryIsNotAcknowledgedWhenPlayerSaveWasNotPersisted() {
        var inventory = new cn.nukkit.nbt.tag.ListTag<cn.nukkit.nbt.tag.CompoundTag>("Inventory");
        inventory.add(new cn.nukkit.nbt.tag.CompoundTag().putInt("Slot", 0).putInt("Count", 1));
        var expected = new cn.nukkit.nbt.tag.CompoundTag().putString("tokaRewardsDelivery", "claim-one").putList(inventory);
        assertFalse(BundleDelivery.saved(expected, null, "claim-one"));
        var old = new cn.nukkit.nbt.tag.CompoundTag().putString("tokaRewardsDelivery", "old").putList(inventory);
        assertFalse(BundleDelivery.saved(expected, old, "claim-one"));
        var missing = new cn.nukkit.nbt.tag.CompoundTag().putString("tokaRewardsDelivery", "claim-one");
        assertFalse(BundleDelivery.saved(expected, missing, "claim-one"));
        assertTrue(BundleDelivery.saved(expected, expected, "claim-one"));
    }
    /** The core gives air a count of 0 in an empty slot and of 1 elsewhere; no normal inventory is without empty slots. */
    @Test public void emptySlotsDoNotMakeADeliveryUncertain() {
        cn.nukkit.block.Block.init();
        var inventory = new cn.nukkit.inventory.PlayerInventory(org.mockito.Mockito.mock(cn.nukkit.entity.EntityHumanType.class));
        assertTrue(BundleDelivery.holds(Map.of(), 36, inventory::getItem));
        assertTrue(BundleDelivery.holds(Map.of(3, Item.get(0)), 36, inventory::getItem));
        Item bread = Item.fromString("minecraft:bread"); bread.setCount(4);
        inventory.slots.put(0, bread.clone());
        assertTrue(BundleDelivery.holds(Map.of(0, bread), 36, inventory::getItem));
        assertFalse(BundleDelivery.holds(Map.of(), 36, inventory::getItem));
        assertFalse(BundleDelivery.holds(Map.of(0, bread, 1, bread), 36, inventory::getItem));
        Item fewer = bread.clone(); fewer.setCount(3);
        assertFalse(BundleDelivery.holds(Map.of(0, fewer), 36, inventory::getItem));
    }
    @Test public void whatHasNotBegunWhenThePluginStopsStaysWithThePlayer() throws Exception {
        var plugin = org.mockito.Mockito.mock(Main.class); var server = org.mockito.Mockito.mock(cn.nukkit.Server.class);
        var scheduler = org.mockito.Mockito.mock(cn.nukkit.scheduler.ServerScheduler.class); var tasks = new ArrayList<Runnable>();
        org.mockito.Mockito.when(plugin.isEnabled()).thenReturn(true); org.mockito.Mockito.when(plugin.getServer()).thenReturn(server);
        org.mockito.Mockito.when(server.getScheduler()).thenReturn(scheduler);
        org.mockito.Mockito.when(scheduler.scheduleTask(org.mockito.ArgumentMatchers.eq(plugin), org.mockito.ArgumentMatchers.any(Runnable.class))).thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });
        var delivery = new BundleDelivery(plugin); var bread = BundleDelivery.capture(Item.fromString("minecraft:bread"), 4);
        var waiting = delivery.deliver(UUID.randomUUID(), "one", bread);
        assertFalse(waiting.isDone());
        delivery.stop();
        assertEquals(dev.toka.rewards.campaign.CampaignService.Outcome.WAIT, waiting.getNow(null));
        tasks.getFirst().run(); // too late: it must not give anything any more
        org.mockito.Mockito.verify(server, org.mockito.Mockito.never()).getPlayer(org.mockito.ArgumentMatchers.any(UUID.class));
        assertEquals(dev.toka.rewards.campaign.CampaignService.Outcome.WAIT, delivery.deliver(UUID.randomUUID(), "two", bread).getNow(null));
        assertEquals(1, tasks.size());
    }
    @Test public void inventoryPlanningMergesCompatibleStacksAndDoesNotMutateOrDropOnFull() {
        Item stone = Item.get(1, 0, 60), reward = Item.get(1, 0, 8);
        Map<Integer, Item> before = Map.of(0, stone);
        var plan = BundleDelivery.plan(before, 2, reward);
        assertEquals(60, stone.getCount()); assertEquals(64, plan.get(0).getCount()); assertEquals(4, plan.get(1).getCount());
        assertNull(BundleDelivery.plan(before, 1, reward)); assertEquals(60, stone.getCount());
        Item named = Item.get(1, 0, 4); named.setCustomName("Special");
        assertNull(BundleDelivery.plan(before, 1, named));
    }
}
