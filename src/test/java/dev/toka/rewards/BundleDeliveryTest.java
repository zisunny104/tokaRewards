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
