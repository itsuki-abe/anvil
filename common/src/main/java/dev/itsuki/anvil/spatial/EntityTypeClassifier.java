package dev.itsuki.anvil.spatial;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;

public final class EntityTypeClassifier {
    public static final long BIT_ENTITY = 1L << 0;
    public static final long BIT_LIVING = 1L << 1;
    public static final long BIT_MOB = 1L << 2;
    public static final long BIT_PLAYER = 1L << 3;
    public static final long BIT_ITEM = 1L << 4;
    public static final long BIT_PROJECTILE = 1L << 5;
    public static final long BIT_VEHICLE = 1L << 6;
    public static final long BIT_MINECART = 1L << 7;
    public static final long BIT_BOAT = 1L << 8;
    public static final long BIT_ARMOR_STAND = 1L << 9;
    public static final long BIT_MONSTER = 1L << 10;
    public static final long BIT_ANIMAL = 1L << 11;

    private EntityTypeClassifier() {}

    public static long classify(Entity entity) {
        long mask = BIT_ENTITY;
        if (entity instanceof LivingEntity) {
            mask |= BIT_LIVING;
            if (entity instanceof Mob) {
                mask |= BIT_MOB;
                if (entity instanceof Monster) {
                    mask |= BIT_MONSTER;
                }
                if (entity instanceof Animal) {
                    mask |= BIT_ANIMAL;
                }
            } else if (entity instanceof Player) {
                mask |= BIT_PLAYER;
            } else if (entity instanceof ArmorStand) {
                mask |= BIT_ARMOR_STAND;
            }
        } else if (entity instanceof ItemEntity) {
            mask |= BIT_ITEM;
        } else if (entity instanceof Projectile) {
            mask |= BIT_PROJECTILE;
        } else if (entity instanceof VehicleEntity) {
            mask |= BIT_VEHICLE;
            if (entity instanceof AbstractMinecart) {
                mask |= BIT_MINECART;
            } else if (entity instanceof AbstractBoat) {
                mask |= BIT_BOAT;
            }
        }
        return mask;
    }

    public static long requiredMaskForBaseClass(Class<?> baseClass) {
        if (baseClass == null || baseClass == Entity.class || baseClass == Object.class) {
            return 0L;
        }
        if (Player.class.isAssignableFrom(baseClass)) {
            return BIT_PLAYER;
        }
        if (Monster.class.isAssignableFrom(baseClass)) {
            return BIT_MONSTER;
        }
        if (Animal.class.isAssignableFrom(baseClass)) {
            return BIT_ANIMAL;
        }
        if (ArmorStand.class.isAssignableFrom(baseClass)) {
            return BIT_ARMOR_STAND;
        }
        if (Mob.class.isAssignableFrom(baseClass)) {
            return BIT_MOB;
        }
        if (LivingEntity.class.isAssignableFrom(baseClass)) {
            return BIT_LIVING;
        }
        if (ItemEntity.class.isAssignableFrom(baseClass)) {
            return BIT_ITEM;
        }
        if (Projectile.class.isAssignableFrom(baseClass)) {
            return BIT_PROJECTILE;
        }
        if (AbstractMinecart.class.isAssignableFrom(baseClass)) {
            return BIT_MINECART;
        }
        if (AbstractBoat.class.isAssignableFrom(baseClass)) {
            return BIT_BOAT;
        }
        if (VehicleEntity.class.isAssignableFrom(baseClass)) {
            return BIT_VEHICLE;
        }
        return 0L;
    }
}
