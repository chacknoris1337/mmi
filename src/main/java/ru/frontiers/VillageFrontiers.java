package ru.frontiers;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.util.ActionResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.BlockPos;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.world.PersistentState;
import net.minecraft.world.World;
import net.minecraft.entity.passive.VillagerEntity;
import java.util.*;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;
import com.mojang.brigadier.arguments.IntegerArgumentType;

public class VillageFrontiers implements ModInitializer {
    private static final int START_RADIUS = 2;
    private static final Map<String, Claim> CLAIMS = new LinkedHashMap<>();
    private static long tick;
    private static TerritoryState state;

    @Override public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(literal("territory")
            .then(literal("claim").executes(ctx -> claim(ctx.getSource().getPlayerOrThrow())))
            .then(literal("expand").then(argument("chunks", IntegerArgumentType.integer(1, 4)).executes(ctx -> expand(ctx.getSource().getPlayerOrThrow(), IntegerArgumentType.getInteger(ctx, "chunks")))))
            .then(literal("map").executes(ctx -> map(ctx.getSource().getPlayerOrThrow())))
            .then(literal("list").executes(ctx -> list(ctx.getSource().getPlayerOrThrow())))));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            state = server.getOverworld().getPersistentStateManager().getOrCreate(TerritoryState::read, TerritoryState::new, "village_frontiers");
            CLAIMS.clear(); CLAIMS.putAll(state.claims);
        });
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, blockState, blockEntity) -> {
            Claim protectedClaim = findPlayerClaim(pos);
            if (protectedClaim == null || protectedClaim.id.equals("player:" + player.getUuidAsString())) return true;
            if (player instanceof ServerPlayerEntity serverPlayer) serverPlayer.sendMessage(Text.literal("Эта территория принадлежит игроку " + protectedClaim.name + "."), true);
            return false;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            Claim protectedClaim = findPlayerClaim(hit.getBlockPos());
            if (protectedClaim == null || protectedClaim.id.equals("player:" + player.getUuidAsString())) return ActionResult.PASS;
            if (!world.isClient() && player instanceof ServerPlayerEntity serverPlayer) serverPlayer.sendMessage(Text.literal("Эта территория принадлежит игроку " + protectedClaim.name + "."), true);
            return ActionResult.FAIL;
        });
    }

    private static String key(ServerPlayerEntity p) { return "player:" + p.getUuidAsString(); }
    private static String villageKey(ChunkPos p) { return "village:" + p.x + ":" + p.z; }
    private static int claim(ServerPlayerEntity p) {
        ChunkPos c = p.getChunkPos(); String k = key(p);
        if (CLAIMS.containsKey(k)) { p.sendMessage(Text.literal("У вас уже есть территория. Используйте /territory map."), false); return 0; }
        if (overlaps(c.x, c.z, START_RADIUS, k)) { p.sendMessage(Text.literal("Здесь уже чья-то территория. Отойдите подальше."), false); return 0; }
        CLAIMS.put(k, new Claim(k, p.getName().getString(), c.x, c.z, START_RADIUS, false)); persist();
        p.sendMessage(Text.literal("Территория создана: область 5×5 чанков. Карта: /territory map"), false); return 1;
    }
    private static int expand(ServerPlayerEntity p, int n) {
        Claim c = CLAIMS.get(key(p)); if (c == null) { p.sendMessage(Text.literal("Сначала создайте территорию: /territory claim"), false); return 0; }
        int target = Math.min(12, c.radius + n);
        if (target == c.radius) { p.sendMessage(Text.literal("Достигнут максимальный размер."), false); return 0; }
        if (overlaps(c.x, c.z, target, c.id)) { p.sendMessage(Text.literal("Расширение пересекает чужую территорию."), false); return 0; }
        c.radius = target; persist(); p.sendMessage(Text.literal("Территория расширена: " + (target * 2 + 1) + "×" + (target * 2 + 1) + " чанков."), false); return 1;
    }
    private static Claim findPlayerClaim(BlockPos pos) {
        int x=pos.getX() >> 4, z=pos.getZ() >> 4;
        for (Claim claim : CLAIMS.values()) if (!claim.village && Math.abs(x-claim.x)<=claim.radius && Math.abs(z-claim.z)<=claim.radius) return claim;
        return null;
    }
    private static boolean overlaps(int x, int z, int r, String except) {
        for (Claim a : CLAIMS.values()) if (!a.id.equals(except) && Math.abs(a.x-x) <= a.radius+r && Math.abs(a.z-z) <= a.radius+r) return true;
        return false;
    }
    private static int map(ServerPlayerEntity p) {
        int px=p.getChunkPos().x, pz=p.getChunkPos().z;
        p.sendMessage(Text.literal("§6Территории рядом (вид сверху, север — вверх)"), false);
        for (int z=pz-6; z<=pz+6; z++) {
            StringBuilder row=new StringBuilder();
            for (int x=px-12; x<=px+12; x++) {
                char cell='·';
                if (x==px && z==pz) cell='▲';
                for (Claim c:CLAIMS.values()) if (Math.abs(x-c.x)<=c.radius && Math.abs(z-c.z)<=c.radius) cell=c.village?'V':(c.id.equals(key(p))?'■':'■');
                row.append(cell);
            }
            p.sendMessage(Text.literal("§7"+row), false);
        }
        p.sendMessage(Text.literal("§e▲ вы  §a■ территория игрока  §bV деревня. Метка показывает центр чанка; карта охватывает 25×13 чанков."), false); return 1;
    }
    private static int list(ServerPlayerEntity p) {
        if (CLAIMS.isEmpty()) { p.sendMessage(Text.literal("Пока нет зарегистрированных территорий."), false); return 1; }
        p.sendMessage(Text.literal("§6Заселённые земли:"), false);
        for (Claim c: CLAIMS.values()) p.sendMessage(Text.literal((c.village?"§bДеревня ":"§aИгрок ")+c.name+" — центр "+(c.x*16+8)+", "+(c.z*16+8)+"; сторона "+(c.radius*2+1)+" чанков"), false);
        return CLAIMS.size();
    }
    private void onTick(MinecraftServer server) {
        if (++tick % 1200 != 0) return;
        // A living village is inferred from a cluster of villagers. Its claimed area grows over time.
        for (var world : server.getWorlds()) {
            Map<ChunkPos, Integer> population = new HashMap<>();
            for (var entity : world.iterateEntities()) if (entity instanceof VillagerEntity) {
                ChunkPos pos = entity.getChunkPos(); population.merge(pos, 1, Integer::sum);
            }
            for (var entry : population.entrySet()) if (entry.getValue() >= 3) {
                ChunkPos pos = entry.getKey(); String id = villageKey(pos);
                Claim village = CLAIMS.get(id);
                if (village == null && !overlaps(pos.x, pos.z, START_RADIUS, id)) {
                    village = new Claim(id, "Жители ("+pos.x+", "+pos.z+")", pos.x, pos.z, START_RADIUS, true);
                    CLAIMS.put(id, village); buildHouse(world, pos);
                    persist();
                } else if (village != null && village.radius < 12 && !overlaps(village.x, village.z, village.radius+1, village.id)) {
                    village.radius++; buildHouse(world, pos); persist();
                }
            }
        }
    }
    private static void persist() {
        if (state != null) { state.claims.clear(); state.claims.putAll(CLAIMS); state.markDirty(); }
    }

    // Build a small starter home on a clear, flat 5x5 site beside the village.
    private static void buildHouse(net.minecraft.server.world.ServerWorld world, ChunkPos chunk) {
        int x=chunk.getStartX()+5, z=chunk.getStartZ()+5;
        int y=world.getTopY(net.minecraft.world.Heightmap.Type.WORLD_SURFACE,x,z);
        if (y < world.getBottomY()+1 || y+5 >= world.getTopY()) return;
        BlockPos base=new BlockPos(x,y-1,z);
        for(int dx=0;dx<5;dx++) for(int dz=0;dz<5;dz++) {
            BlockPos floor=base.add(dx,0,dz);
            if(!world.getBlockState(floor).isSolidBlock(world,floor)) return;
            for(int dy=1;dy<=4;dy++) if(!world.getBlockState(floor.up(dy)).isAir()) return;
        }
        for(int dx=0;dx<5;dx++) for(int dz=0;dz<5;dz++) {
            BlockPos at=base.add(dx,0,dz); world.setBlockState(at,Blocks.OAK_PLANKS.getDefaultState());
            for(int dy=1;dy<=3;dy++) if(dx==0||dx==4||dz==0||dz==4) {
                boolean doorway=dx==2&&dz==0&&dy<3;
                boolean window=dy==2&&(((dx==0||dx==4)&&dz==2)||((dz==0||dz==4)&&dx==1));
                world.setBlockState(at.up(dy),doorway?Blocks.AIR.getDefaultState():window?Blocks.GLASS_PANE.getDefaultState():Blocks.OAK_PLANKS.getDefaultState());
            }
            world.setBlockState(at.up(4),Blocks.OAK_PLANKS.getDefaultState());
        }
        world.setBlockState(base.add(2,1,0),Blocks.OAK_DOOR.getDefaultState());
        world.setBlockState(base.add(2,2,0),Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.block.DoorBlock.HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER));
    }

    private static final class TerritoryState extends PersistentState {
        final Map<String,Claim> claims=new LinkedHashMap<>();
        static TerritoryState read(NbtCompound nbt) {
            TerritoryState s=new TerritoryState(); NbtList list=nbt.getList("claims",10);
            for(int i=0;i<list.size();i++) { NbtCompound c=list.getCompound(i); Claim claim=new Claim(c.getString("id"),c.getString("name"),c.getInt("x"),c.getInt("z"),c.getInt("radius"),c.getBoolean("village")); s.claims.put(claim.id,claim); }
            return s;
        }
        @Override public NbtCompound writeNbt(NbtCompound nbt) {
            NbtList list=new NbtList();
            for(Claim c:claims.values()) { NbtCompound n=new NbtCompound(); n.putString("id",c.id); n.putString("name",c.name); n.putInt("x",c.x); n.putInt("z",c.z); n.putInt("radius",c.radius); n.putBoolean("village",c.village); list.add(n); }
            nbt.put("claims",list); return nbt;
        }
    }

    private static final class Claim {
        final String id, name; final int x,z; int radius; final boolean village;
        Claim(String id,String name,int x,int z,int radius,boolean village){this.id=id;this.name=name;this.x=x;this.z=z;this.radius=radius;this.village=village;}
    }
}
