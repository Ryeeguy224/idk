package com.example.bulwarkmech;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.util.GeckoLibUtil;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

public class BulwarkEntity extends PathfinderMob implements GeoEntity {
    private static final EntityDataAccessor<Integer> STATE =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final int READY = 0, DROPPING = 1, BOARDING = 2, LANDING = 3;
    private static final EntityDataAccessor<Integer> HEAT =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> ROCKET_WAIT =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> SPRINT =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> WEAPON =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DASH_WAIT =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> SLAM_WAIT =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> FOLLOW =
            SynchedEntityData.defineId(BulwarkEntity.class, EntityDataSerializers.BOOLEAN);
    /** The model is drawn this many times larger than its 16-pixel-per-block design. */
    public static final float SCALE = 1.5F;
    public static final int NONE = 0, ROTARY = 1, CANNON = 2;
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation DROP = RawAnimation.begin().thenLoop("drop");
    private static final RawAnimation LAND = RawAnimation.begin().thenPlayAndHold("land");

    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation KNEEL = RawAnimation.begin().thenPlayAndHold("kneel");

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    @Nullable private UUID owner;
    @Nullable private Player boarder;
    private int boardTicks;
    private int landTicks;
    private int gunWait;
    private int slamTicks;
    private int punchTicks;
    private int punchWait;
    private boolean punchRight;
    @Nullable private Player punchPilot;
    @Nullable private Player slamPilot;
    private boolean overheated;
    private final List<Rocket> rockets = new ArrayList<>();
    /** Set on the pilot's client so movement responds at once. */
    public boolean boosting;

    private static class Rocket {
        Vec3 pos;
        final Vec3 velocity;
        int life = 40;
        float power = 2.5F;
        Rocket(Vec3 pos, Vec3 velocity) { this.pos = pos; this.velocity = velocity; }
    }

    public BulwarkEntity(EntityType<? extends BulwarkEntity> type, Level level) {
        super(type, level);
        setMaxUpStep(2.25F);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 400.0D)
                .add(Attributes.ARMOR, 20.0D)
                .add(Attributes.ARMOR_TOUGHNESS, 8.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.2D)
                .add(Attributes.FOLLOW_RANGE, 40.0D);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        entityData.define(STATE, READY);
        entityData.define(HEAT, 0);
        entityData.define(WEAPON, NONE);
        entityData.define(DASH_WAIT, 0);
        entityData.define(SLAM_WAIT, 0);
        entityData.define(FOLLOW, true);
        entityData.define(ROCKET_WAIT, 0);
        entityData.define(SPRINT, false);
    }

    public void setOwner(Player player) { owner = player.getUUID(); }

    public boolean isOwner(Player player) { return player.getUUID().equals(owner); }

    public void startDrop() {
        boarder = null;
        entityData.set(STATE, DROPPING);
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            if (entityData.get(STATE) == DROPPING) thrusters();
            return;
        }
        tickWeapons();
        if (!isVehicle()) entityData.set(SPRINT, false);
        else setTarget(null);
        int state = entityData.get(STATE);
        if (state == DROPPING) {
            if (onGround() || isInWater()) {
                land();
            } else {
                setDeltaMovement(0, -1.4D, 0);
            }
        } else if (state == LANDING) {
            if (--landTicks <= 0) entityData.set(STATE, READY);
        } else if (state == BOARDING) {
            if (boarder == null || !boarder.isAlive() || boarder.isPassenger() || distanceTo(boarder) > 6) {
                boarder = null;
                entityData.set(STATE, READY);
            } else if (--boardTicks <= 0) {
                boarder.startRiding(this);
                boarder = null;
                entityData.set(STATE, READY);
                playSound(SoundEvents.IRON_DOOR_CLOSE, 1.5F, 0.5F);
            }
        }
    }

    private void land() {
        entityData.set(STATE, LANDING);
        landTicks = 30;
        ServerLevel server = (ServerLevel) level();
        server.sendParticles(ParticleTypes.EXPLOSION, getX(), getY() + 0.5, getZ(), 12, 1.8, 0.3, 1.8, 0);
        server.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, getX(), getY() + 0.2, getZ(), 40, 2.0, 0.2, 2.0, 0.02);
        server.playSound(null, blockPosition(), SoundEvents.GENERIC_EXPLODE, SoundSource.PLAYERS, 2.0F, 0.6F);
        for (LivingEntity near : server.getEntitiesOfClass(LivingEntity.class, getBoundingBox().inflate(6.0D),
                e -> e != this && !(e instanceof Player p && isOwner(p)))) {
            near.hurt(damageSources().mobAttack(this), 8.0F);
            near.knockback(2.0D, getX() - near.getX(), getZ() - near.getZ());
        }
    }

    private void thrusters() {
        for (int side = -1; side <= 1; side += 2) {
            Vec3 back = local(side * 0.65D, 3.6D, -1.2D);
            level().addParticle(ParticleTypes.FLAME, back.x, back.y, back.z, 0, -0.3D, 0);
            level().addParticle(ParticleTypes.LARGE_SMOKE, back.x, back.y + 0.6D, back.z, 0, 0.1D, 0);
        }
    }

    /** A point relative to the mech: right, up, forward. */
    private Vec3 local(double right, double up, double forward) {
        Vec3 f = Vec3.directionFromRotation(0, yBodyRot);
        Vec3 r = new Vec3(-f.z, 0, f.x);
        return position().add(r.scale(right * SCALE)).add(f.scale(forward * SCALE)).add(0, up * SCALE, 0);
    }

    public void pilotInput(Player pilot, boolean fire, boolean rocket, boolean sprint, boolean dash, boolean slam, boolean punch) {
        entityData.set(SPRINT, sprint);
        if (entityData.get(STATE) != READY) return;
        if (fire && gunWait <= 0 && !overheated) {
            fire(pilot, aimPoint(pilot));
        }
        if (dash && entityData.get(DASH_WAIT) <= 0) startDash();
        if (slam && entityData.get(SLAM_WAIT) <= 0) startSlam(pilot);
        if (punch || (fire && weapon() == NONE)) startPunch(pilot);
        if (rocket && entityData.get(ROCKET_WAIT) <= 0) fireRockets(pilot);
    }

    /** Where the pilot is looking, so both guns converge on the crosshair. */
    private Vec3 aimPoint(Player pilot) {
        Vec3 start = pilot.getEyePosition();
        Vec3 end = start.add(pilot.getLookAngle().scale(64));
        BlockHitResult wall = level().clip(new ClipContext(start, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        if (wall.getType() != HitResult.Type.MISS) end = wall.getLocation();
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(level(), this, start, end,
                new AABB(start, end).inflate(1),
                e -> e != this && e != pilot && !isOwnerUuid(e) && e.isPickable() && !e.isSpectator());
        return hit != null ? hit.getEntity().getBoundingBox().getCenter() : end;
    }

    private void fireGun(@Nullable Player pilot, Vec3 aim) {
        gunWait = 3;
        int heat = entityData.get(HEAT) + 6;
        entityData.set(HEAT, Math.min(100, heat));
        if (heat >= 100) {
            overheated = true;
            playSound(SoundEvents.FIRE_EXTINGUISH, 1.5F, 0.6F);
        }
        ServerLevel server = (ServerLevel) level();
        Vec3 muzzle = local(1.45D, 1.9D, 2.0D);
        Vec3 dir = aim.subtract(muzzle).normalize();
        Vec3 end = aim.add(dir.scale(1.0D));
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(server, this, muzzle, end,
                new AABB(muzzle, end).inflate(1),
                e -> e != this && e != pilot && !isOwnerUuid(e) && e.isPickable() && !e.isSpectator());
        if (hit != null) {
            end = hit.getLocation();
            hit.getEntity().invulnerableTime = 0;
            hit.getEntity().hurt(attackSource(pilot), 5.0F);
        }
        double length = end.distanceTo(muzzle);
        for (double d = 1; d < length; d += 2.5D) {
            Vec3 p = muzzle.add(dir.scale(d));
            server.sendParticles(ParticleTypes.CRIT, p.x, p.y, p.z, 1, 0, 0, 0, 0);
        }
        server.sendParticles(ParticleTypes.SMOKE, muzzle.x, muzzle.y, muzzle.z, 4, 0.1, 0.1, 0.1, 0.02);
        server.playSound(null, blockPosition(), SoundEvents.FIREWORK_ROCKET_BLAST, SoundSource.PLAYERS, 1.5F, 0.6F);
        triggerAnim("guns", "fire");
    }

    private void fireCannon(@Nullable Player pilot, Vec3 aim) {
        gunWait = 30;
        int heat = Math.min(100, entityData.get(HEAT) + 40);
        entityData.set(HEAT, heat);
        if (heat >= 100) overheated = true;
        Vec3 muzzle = local(1.45D, 2.0D, 2.3D);
        Rocket shell = new Rocket(muzzle, aim.subtract(muzzle).normalize().scale(4.0D));
        shell.power = 3.5F;
        rockets.add(shell);
        playSound(SoundEvents.GENERIC_EXPLODE, 1.5F, 1.6F);
        triggerAnim("guns", "boom");
    }

    private void fireRockets(Player pilot) {
        entityData.set(ROCKET_WAIT, 100);
        Vec3 pod = local(-1.5D, 4.9D, 0.8D);
        Vec3 aim = aimPoint(pilot);
        for (int i = -1; i <= 1; i++) {
            Vec3 spread = local(i * 1.5D, 0, 0).subtract(position());
            Vec3 velocity = aim.add(spread).subtract(pod).normalize().scale(1.8D);
            rockets.add(new Rocket(pod, velocity));
        }
        playSound(SoundEvents.FIREWORK_ROCKET_LAUNCH, 2.0F, 0.5F);
        triggerAnim("pods", "salvo");
    }

    private void tickWeapons() {
        if (gunWait > 0) gunWait--;
        if (entityData.get(DASH_WAIT) > 0) entityData.set(DASH_WAIT, entityData.get(DASH_WAIT) - 1);
        if (entityData.get(SLAM_WAIT) > 0) entityData.set(SLAM_WAIT, entityData.get(SLAM_WAIT) - 1);
        if (slamTicks > 0 && --slamTicks == 0) slamImpact();
        if (punchWait > 0) punchWait--;
        if (punchTicks > 0 && --punchTicks == 0) punchImpact();
        int heat = entityData.get(HEAT);
        if (heat > 0 && gunWait <= 0) entityData.set(HEAT, Math.max(0, heat - 2));
        if (entityData.get(HEAT) <= 30) overheated = false;
        int wait = entityData.get(ROCKET_WAIT);
        if (wait > 0) entityData.set(ROCKET_WAIT, wait - 1);

        ServerLevel server = (ServerLevel) level();
        for (Iterator<Rocket> it = rockets.iterator(); it.hasNext(); ) {
            Rocket rocket = it.next();
            Vec3 next = rocket.pos.add(rocket.velocity);
            BlockHitResult wall = server.clip(new ClipContext(rocket.pos, next,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (wall.getType() != HitResult.Type.MISS) next = wall.getLocation();
            EntityHitResult hit = ProjectileUtil.getEntityHitResult(server, this, rocket.pos, next,
                    new AABB(rocket.pos, next).inflate(1),
                    e -> e != this && e != getFirstPassenger() && !isOwnerUuid(e) && e.isPickable() && !e.isSpectator());
            server.sendParticles(ParticleTypes.FLAME, next.x, next.y, next.z, 3, 0.05, 0.05, 0.05, 0.01);
            server.sendParticles(ParticleTypes.LARGE_SMOKE, rocket.pos.x, rocket.pos.y, rocket.pos.z, 2, 0, 0, 0, 0);
            if (hit != null || wall.getType() != HitResult.Type.MISS || --rocket.life <= 0) {
                Vec3 at = hit != null ? hit.getLocation() : next;
                server.explode(this, at.x, at.y, at.z, rocket.power, Level.ExplosionInteraction.NONE);
                it.remove();
            } else {
                rocket.pos = next;
            }
        }
    }

    public int weapon() { return entityData.get(WEAPON); }
    public int dashWait() { return entityData.get(DASH_WAIT); }
    public int slamWait() { return entityData.get(SLAM_WAIT); }
    public boolean isReady() { return entityData.get(STATE) == READY; }
    public boolean following() { return entityData.get(FOLLOW); }

    private boolean isOwnerUuid(Entity e) { return e.getUUID().equals(owner); }

    private DamageSource attackSource(@Nullable Player pilot) {
        return pilot != null ? damageSources().playerAttack(pilot) : damageSources().mobAttack(this);
    }

    private void fire(@Nullable Player pilot, Vec3 aim) {
        if (weapon() == ROTARY) fireGun(pilot, aim);
        else if (weapon() == CANNON) fireCannon(pilot, aim);
    }

    /** Runs on the pilot's client, which is the side that moves the mech. */
    public void applyDash(Player pilot) {
        Vec3 f = Vec3.directionFromRotation(0, getYRot());
        Vec3 left = new Vec3(f.z, 0, -f.x);
        Vec3 dir = f.scale(pilot.zza).add(left.scale(pilot.xxa));
        dir = dir.lengthSqr() < 1.0E-4D ? f : dir.normalize();
        setDeltaMovement(dir.x * 2.8D, 0.25D, dir.z * 2.8D);
    }

    private void startDash() {
        entityData.set(DASH_WAIT, 60);
        ServerLevel server = (ServerLevel) level();
        Vec3 back = local(0, 0.3D, -1.5D);
        server.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, back.x, back.y, back.z, 14, 1.4, 0.1, 1.4, 0.02);
        server.sendParticles(ParticleTypes.FLAME, back.x, back.y + 2, back.z, 10, 0.8, 0.3, 0.8, 0.04);
        playSound(SoundEvents.FIREWORK_ROCKET_LAUNCH, 2.0F, 0.5F);
        triggerAnim("dash", "dash");
    }

    private void startSlam(@Nullable Player pilot) {
        entityData.set(SLAM_WAIT, 60);
        slamTicks = 10;
        slamPilot = pilot;
        playSound(SoundEvents.PISTON_EXTEND, 2.0F, 0.5F);
        triggerAnim("melee", "slam");
    }

    private void slamImpact() {
        ServerLevel server = (ServerLevel) level();
        Vec3 c = local(0, 0, 3.4D);
        server.sendParticles(ParticleTypes.EXPLOSION_EMITTER, c.x, getY() + 0.3D, c.z, 1, 0, 0, 0, 0);
        server.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, c.x, getY() + 0.3D, c.z, 40, 3.0, 0.2, 3.0, 0.03);
        server.playSound(null, blockPosition(), SoundEvents.ANVIL_LAND, SoundSource.PLAYERS, 2.0F, 0.5F);
        server.playSound(null, blockPosition(), SoundEvents.GENERIC_EXPLODE, SoundSource.PLAYERS, 1.5F, 0.8F);
        AABB area = new AABB(c.x - 5.5, c.y - 2, c.z - 5.5, c.x + 5.5, c.y + 4, c.z + 5.5);
        for (LivingEntity near : server.getEntitiesOfClass(LivingEntity.class, area,
                e -> e != this && e != getFirstPassenger() && !isOwnerUuid(e))) {
            near.invulnerableTime = 0;
            near.hurt(attackSource(slamPilot), 20.0F);
            near.knockback(1.8D, getX() - near.getX(), getZ() - near.getZ());
            near.setDeltaMovement(near.getDeltaMovement().add(0, 0.5D, 0));
            near.hurtMarked = true;
        }
        slamPilot = null;
    }

    private void startPunch(@Nullable Player pilot) {
        if (punchWait > 0 || punchTicks > 0 || !isReady()) return;
        punchWait = 14;
        punchTicks = 5;
        punchPilot = pilot;
        punchRight = !punchRight;
        playSound(SoundEvents.PISTON_EXTEND, 1.5F, 0.9F);
        triggerAnim("punch", punchRight ? "punch_right" : "punch_left");
    }

    private void punchImpact() {
        ServerLevel server = (ServerLevel) level();
        Vec3 c = local(punchRight ? 1.0D : -1.0D, 1.5D, 2.7D);
        AABB area = new AABB(c.x - 2.6, c.y - 2.5, c.z - 2.6, c.x + 2.6, c.y + 2.5, c.z + 2.6);
        boolean landed = false;
        for (LivingEntity near : server.getEntitiesOfClass(LivingEntity.class, area,
                e -> e != this && e != getFirstPassenger() && !isOwnerUuid(e))) {
            near.invulnerableTime = 0;
            near.hurt(attackSource(punchPilot), 12.0F);
            near.knockback(1.3D, getX() - near.getX(), getZ() - near.getZ());
            near.setDeltaMovement(near.getDeltaMovement().add(0, 0.2D, 0));
            near.hurtMarked = true;
            landed = true;
        }
        server.sendParticles(ParticleTypes.CRIT, c.x, c.y, c.z, landed ? 18 : 3, 0.5, 0.5, 0.5, 0.2);
        server.playSound(null, blockPosition(), landed ? SoundEvents.PLAYER_ATTACK_KNOCKBACK : SoundEvents.PLAYER_ATTACK_SWEEP,
                SoundSource.PLAYERS, 1.6F, 0.6F);
        punchPilot = null;
    }

    public void toggleFollow(Player player) {
        boolean follow = !following();
        entityData.set(FOLLOW, follow);
        player.displayClientMessage(Component.literal(follow
                ? "Bulwark: following and guarding you." : "Bulwark: holding position."), true);
    }

    private boolean ownerNearby() {
        Player p = owner == null ? null : level().getPlayerByUUID(owner);
        return p != null && p.distanceToSqr(this) < 40 * 40;
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(1, new AttackGoal());
        goalSelector.addGoal(2, new FollowGoal());
        targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(this, Mob.class, 10, true, false,
                e -> e instanceof Enemy && ownerNearby()));
    }

    /** Shoots with the equipped weapon at range and slams anything that gets close. */
    private class AttackGoal extends Goal {
        AttackGoal() { setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK)); }

        @Override
        public boolean canUse() {
            LivingEntity t = getTarget();
            return t != null && t.isAlive() && !isVehicle() && isReady();
        }

        @Override
        public void tick() {
            LivingEntity t = getTarget();
            if (t == null) return;
            getLookControl().setLookAt(t, 30.0F, 30.0F);
            double dist = distanceToSqr(t);
            double dx = t.getX() - getX(), dz = t.getZ() - getZ();
            float want = (float) (Mth.atan2(dz, dx) * 57.29578D) - 90.0F;
            boolean facing = Math.abs(Mth.wrapDegrees(yBodyRot - want)) < 25.0F;
            if (dist < 36 && slamTicks <= 0 && entityData.get(SLAM_WAIT) <= 0 && facing) {
                startSlam(null);
            } else if (dist < 25 && facing && punchWait <= 0) {
                startPunch(null);
            } else if (weapon() != NONE && dist < 28 * 28 && hasLineOfSight(t)) {
                if (dist > 14 * 14) getNavigation().moveTo(t, 0.8D); else getNavigation().stop();
                if (facing && gunWait <= 0 && !overheated) fire(null, t.getBoundingBox().getCenter());
            } else {
                getNavigation().moveTo(t, 0.9D);
            }
        }

        @Override
        public void stop() { getNavigation().stop(); }
    }

    /** Walks after the owner when follow mode is on. */
    private class FollowGoal extends Goal {
        private int recalc;

        FollowGoal() { setFlags(EnumSet.of(Flag.MOVE)); }

        private Player ownerPlayer() { return owner == null ? null : level().getPlayerByUUID(owner); }

        @Override
        public boolean canUse() {
            Player p = ownerPlayer();
            return following() && p != null && !isVehicle() && isReady() && getTarget() == null
                    && distanceToSqr(p) > 10 * 10;
        }

        @Override
        public boolean canContinueToUse() {
            Player p = ownerPlayer();
            return following() && p != null && !isVehicle() && isReady() && getTarget() == null
                    && distanceToSqr(p) > 5 * 5;
        }

        @Override
        public void tick() {
            Player p = ownerPlayer();
            if (p == null) return;
            if (distanceToSqr(p) > 64 * 64) {
                teleportTo(p.getX(), p.getY(), p.getZ());
            } else if (--recalc <= 0) {
                recalc = 10;
                getNavigation().moveTo(p, 1.0D);
            }
        }

        @Override
        public void stop() { getNavigation().stop(); }
    }
    public int heat() { return entityData.get(HEAT); }
    public int rocketWait() { return entityData.get(ROCKET_WAIT); }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (isVehicle() || entityData.get(STATE) != READY) return InteractionResult.PASS;
        if (!isOwner(player)) return InteractionResult.FAIL;
        ItemStack held = player.getItemInHand(hand);
        if (held.is(BulwarkMod.BEACON.get())) return InteractionResult.PASS;
        boolean removing = held.isEmpty() && player.isShiftKeyDown() && weapon() != NONE;
        if (held.getItem() instanceof WeaponItem || removing) {
            if (!level().isClientSide) {
                int next = held.getItem() instanceof WeaponItem item ? item.type : NONE;
                ItemStack old = weaponStack();
                if (next != NONE && !player.getAbilities().instabuild) held.shrink(1);
                if (!old.isEmpty() && !player.getAbilities().instabuild && !player.getInventory().add(old)) {
                    player.drop(old, false);
                }
                entityData.set(WEAPON, next);
                playSound(SoundEvents.ARMOR_EQUIP_NETHERITE, 1.5F, 0.7F);
            }
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        if (!level().isClientSide) {
            boarder = player;
            boardTicks = 20;
            entityData.set(STATE, BOARDING);
            playSound(SoundEvents.PISTON_CONTRACT, 1.5F, 0.5F);
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    private ItemStack weaponStack() {
        if (weapon() == ROTARY) return new ItemStack(BulwarkMod.ROTARY.get());
        if (weapon() == CANNON) return new ItemStack(BulwarkMod.CANNON.get());
        return ItemStack.EMPTY;
    }

    @Override
    protected void dropCustomDeathLoot(DamageSource source, int looting, boolean recentlyHit) {
        super.dropCustomDeathLoot(source, looting, recentlyHit);
        if (weapon() != NONE) spawnAtLocation(weaponStack());
    }

    // Piloting
    @Nullable
    @Override
    public LivingEntity getControllingPassenger() {
        return getFirstPassenger() instanceof Player player ? player : null;
    }

    @Override
    protected void tickRidden(Player player, Vec3 travel) {
        super.tickRidden(player, travel);
        // Turn toward the pilot's view at a limited rate so it feels heavy.
        float yaw = Mth.approachDegrees(getYRot(), player.getYRot(), 5.0F);
        setRot(yaw, player.getXRot() * 0.3F);
        yRotO = yBodyRot = yHeadRot = yaw;
    }

    @Override
    protected Vec3 getRiddenInput(Player player, Vec3 travel) {
        float forward = player.zza;
        if (forward < 0) forward *= 0.5F;
        return new Vec3(player.xxa * 0.4F, 0, forward);
    }

    @Override
    protected float getRiddenSpeed(Player player) {
        if (entityData.get(STATE) != READY) return 0;
        float speed = (float) getAttributeValue(Attributes.MOVEMENT_SPEED);
        return boosting && player.zza > 0 ? speed * 1.7F : speed;
    }

    @Override
    protected void positionRider(Entity passenger, MoveFunction move) {
        if (hasPassenger(passenger)) move.accept(passenger, getX(), getY() + 4.3D, getZ());
    }

    @Override
    public boolean shouldRiderSit() { return false; }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
        Vec3 front = position().add(Vec3.directionFromRotation(0, getYRot()).scale(3.6D));
        if (level().noCollision(passenger, passenger.getBoundingBox().move(front.subtract(passenger.position())))) {
            return front;
        }
        return super.getDismountLocationForPassenger(passenger);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (source.getEntity() != null && source.getEntity() == getFirstPassenger()) return false;
        return super.hurt(source, amount);
    }

    @Override
    public boolean causeFallDamage(float distance, float multiplier, DamageSource source) { return false; }

    @Override
    public boolean isPushable() { return false; }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
        playSound(SoundEvents.IRON_GOLEM_STEP, 1.4F, 0.5F);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (owner != null) tag.putUUID("Owner", owner);
        tag.putInt("Weapon", weapon());
        tag.putBoolean("Follow", following());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("Owner")) owner = tag.getUUID("Owner");
        entityData.set(WEAPON, tag.getInt("Weapon"));
        if (tag.contains("Follow")) entityData.set(FOLLOW, tag.getBoolean("Follow"));
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "main", 5, anim -> {
            int state = entityData.get(STATE);
            if (state == DROPPING) return anim.setAndContinue(DROP);
            if (state == LANDING) return anim.setAndContinue(LAND);
            if (state == BOARDING) return anim.setAndContinue(KNEEL);
            if (!anim.isMoving()) return anim.setAndContinue(IDLE);
            return anim.setAndContinue(entityData.get(SPRINT) ? RUN : WALK);
        }));
        controllers.add(new AnimationController<>(this, "guns", 0, anim -> PlayState.STOP)
                .triggerableAnim("fire", RawAnimation.begin().thenPlay("fire"))
                .triggerableAnim("boom", RawAnimation.begin().thenPlay("boom")));
        controllers.add(new AnimationController<>(this, "pods", 0, anim -> PlayState.STOP)
                .triggerableAnim("salvo", RawAnimation.begin().thenPlay("salvo")));
        controllers.add(new AnimationController<>(this, "dash", 0, anim -> PlayState.STOP)
                .triggerableAnim("dash", RawAnimation.begin().thenPlay("dash")));
        controllers.add(new AnimationController<>(this, "melee", 0, anim -> PlayState.STOP)
                .triggerableAnim("slam", RawAnimation.begin().thenPlay("slam")));
        controllers.add(new AnimationController<>(this, "punch", 0, anim -> PlayState.STOP)
                .triggerableAnim("punch_left", RawAnimation.begin().thenPlay("punch_left"))
                .triggerableAnim("punch_right", RawAnimation.begin().thenPlay("punch_right")));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() { return cache; }
}
