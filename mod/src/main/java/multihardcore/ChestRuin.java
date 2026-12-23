package multihardcore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;

// 新しいワールドのエンダーチェストを見つけやすくするための、小さな廃墟。
// 崩れた 5x5 の石の床、四隅の折れた柱、遠くから見える焚き火の煙だけ。
// 拠点に使われないよう屋根と壁は作らず、持ち帰ってもほぼ得にならない石を使う。
final class ChestRuin {
    // 床は中心から2ブロックまで（5x5）
    private static final int RADIUS = 2;
    // スポーンの東側で、平らな場所を探す範囲
    private static final int SEARCH_EAST = 8;
    private static final int SEARCH_SIDE = 8;
    private static final int TALL_PILLAR = 6;
    private static final int RUBBLE = 5;
    // 草や葉を消すときにアイテムを散らかさない
    private static final int CLEAR_FLAGS = Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS;

    private final ServerLevel world;
    private final RandomSource random;
    private final Map<Long, Integer> groundCache = new HashMap<>();

    private ChestRuin(ServerLevel world, RandomSource random) {
        this.world = world;
        this.random = random;
    }

    // minOffset: スポーン保護の外になる、スポーンからの最短距離。エンダーチェストの位置を返す
    static BlockPos build(ServerLevel world, BlockPos spawn, int minOffset) {
        RandomSource random = RandomSource.create(world.getSeed() ^ spawn.asLong());
        ChestRuin ruin = new ChestRuin(world, random);
        return ruin.buildAt(ruin.findPlace(spawn, minOffset + RADIUS));
    }

    // 平らで、木・水・村の建物に重ならず、なるべく真東に近い場所を選ぶ
    private BlockPos findPlace(BlockPos spawn, int offset) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (int dx = 0; dx <= SEARCH_EAST; dx += 2) {
            for (int dz = -SEARCH_SIDE; dz <= SEARCH_SIDE; dz += 2) {
                int x = spawn.getX() + offset + dx;
                int z = spawn.getZ() + dz;
                double cost = cost(x, z, spawn.getY()) + (dx + Math.abs(dz)) * 0.5;
                if (cost < bestCost) {
                    bestCost = cost;
                    best = new BlockPos(x, ground(x, z), z);
                }
            }
        }
        return best;
    }

    private double cost(int centerX, int centerZ, int spawnY) {
        int base = ground(centerX, centerZ);
        double cost = Math.abs(base - spawnY) * 0.5;
        for (int x = centerX - RADIUS; x <= centerX + RADIUS; x++) {
            for (int z = centerZ - RADIUS; z <= centerZ + RADIUS; z++) {
                int y = ground(x, z);
                cost += Math.abs(y - base) * 3;
                if (!isNaturalGround(world.getBlockState(new BlockPos(x, y, z)))) {
                    cost += 20;
                }
                if (world.getBlockState(new BlockPos(x, y + 1, z)).is(BlockTags.LOGS)) {
                    cost += 4;
                }
            }
        }
        return cost;
    }

    private BlockPos buildAt(BlockPos center) {
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                // 煙が葉で止まらないよう、床の上は空まで開ける
                clearAbove(center.getX() + dx, center.getZ() + dz);
                boolean edge = Math.abs(dx) == RADIUS || Math.abs(dz) == RADIUS;
                BlockPos floor = groundPos(center, dx, dz);
                boolean weak = !isNaturalGround(world.getBlockState(floor));
                // ところどころ元の地面を残して、崩れた床に見せる
                if (weak || random.nextFloat() < (edge ? 0.6F : 0.85F)) {
                    set(floor, stone());
                }
            }
        }

        // 一番高い柱はスポーン側（西）に立て、焚き火は反対の角に置く
        int side = random.nextBoolean() ? 1 : -1;
        pillar(center, -RADIUS, -RADIUS * side, TALL_PILLAR);
        List<Integer> heights = new ArrayList<>(List.of(3, 2, 1));
        for (int i = heights.size() - 1; i > 0; i--) {
            Collections.swap(heights, i, random.nextInt(i + 1));
        }
        pillar(center, -RADIUS, RADIUS * side, heights.get(0));
        pillar(center, RADIUS, -RADIUS * side, heights.get(1));
        pillar(center, RADIUS, RADIUS * side, heights.get(2));

        // 高い柱の上に残った梁から、魂のランタンを吊るす
        BlockPos beam = groundPos(center, -RADIUS, -RADIUS * side).above(TALL_PILLAR).offset(0, 0, side);
        set(beam, Blocks.STONE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        set(beam.below(), Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true));

        // 焚き火の下に干草の俵があると、煙が高く上がる
        BlockPos hay = groundPos(center, 1, side);
        set(hay, Blocks.HAY_BLOCK.defaultBlockState());
        set(hay.above(), Blocks.CAMPFIRE.defaultBlockState()
                .setValue(CampfireBlock.LIT, true).setValue(CampfireBlock.SIGNAL_FIRE, true));

        BlockPos floor = groundPos(center, 0, 0);
        set(floor, stone());
        BlockPos chest = floor.above();
        set(chest, Blocks.ENDER_CHEST.defaultBlockState().setValue(EnderChestBlock.FACING, Direction.WEST));

        scatterRubble(center);
        return chest;
    }

    private void pillar(BlockPos center, int dx, int dz, int height) {
        BlockPos base = groundPos(center, dx, dz);
        set(base, stone());
        for (int i = 1; i <= height; i++) {
            set(base.above(i), stone());
        }
        // 低い柱は折れた先をぎざぎざにする
        if (height < TALL_PILLAR && height > 1) {
            set(base.above(height), Blocks.STONE_BRICK_STAIRS.defaultBlockState()
                    .setValue(StairBlock.FACING, Direction.Plane.HORIZONTAL.getRandomDirection(random)));
        }
    }

    // 床のまわりに瓦礫を少し散らす
    private void scatterRubble(BlockPos center) {
        for (int i = 0; i < RUBBLE; i++) {
            int along = random.nextInt(2 * RADIUS + 3) - RADIUS - 1;
            int out = RADIUS + 1 + random.nextInt(2);
            BlockPos ground = switch (random.nextInt(4)) {
                case 0 -> groundPos(center, out, along);
                case 1 -> groundPos(center, -out, along);
                case 2 -> groundPos(center, along, out);
                default -> groundPos(center, along, -out);
            };
            BlockPos pos = ground.above();
            BlockState above = world.getBlockState(pos);
            if (!isNaturalGround(world.getBlockState(ground)) || Math.abs(ground.getY() - center.getY()) > 2
                    || !isGrowth(above, pos) || above.is(BlockTags.LOGS)) {
                continue;
            }
            // 背の高い草は、上半分が残らないように上から消す
            BlockPos upper = pos.above();
            if (world.getBlockState(upper).getCollisionShape(world, upper).isEmpty()) {
                world.setBlock(upper, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
            }
            set(pos, switch (random.nextInt(4)) {
                case 0 -> Blocks.COBBLESTONE.defaultBlockState();
                case 1 -> Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState();
                case 2 -> Blocks.STONE_BRICK_SLAB.defaultBlockState();
                default -> Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            });
        }
    }

    private BlockState stone() {
        float roll = random.nextFloat();
        Block block = roll < 0.35F ? Blocks.MOSSY_STONE_BRICKS
                : roll < 0.65F ? Blocks.CRACKED_STONE_BRICKS
                : roll < 0.85F ? Blocks.STONE_BRICKS
                : Blocks.MOSSY_COBBLESTONE;
        return block.defaultBlockState();
    }

    private void clearAbove(int x, int z) {
        int ground = ground(x, z);
        // 背の高い草は高さの記録に入らないので、少し上から見る
        int top = Math.max(world.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), ground + 3);
        for (int y = top; y > ground; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            if (!world.getBlockState(pos).isAir()) {
                world.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
            }
        }
    }

    private void set(BlockPos pos, BlockState state) {
        world.setBlockAndUpdate(pos, state);
    }

    private BlockPos groundPos(BlockPos center, int dx, int dz) {
        int x = center.getX() + dx;
        int z = center.getZ() + dz;
        return new BlockPos(x, ground(x, z), z);
    }

    // 木や草を除いた地面の高さ（水面なら水面）。建てた後に変わらないよう、最初に見た高さを使い続ける
    private int ground(int x, int z) {
        return groundCache.computeIfAbsent(BlockPos.asLong(x, 0, z), key -> {
            // 読み込まれていないチャンクの高さは分からないので、先に読み込む（生成もされる）
            world.getChunk(x >> 4, z >> 4);
            // getHeight は一番上のブロックの1つ上を返す
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x,
                    world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
            while (pos.getY() > world.getMinY() && isGrowth(world.getBlockState(pos), pos)) {
                pos.move(Direction.DOWN);
            }
            return pos.getY();
        });
    }

    // 地面の上に生えているもの（木、草、積もった雪など）と空気
    private boolean isGrowth(BlockState state, BlockPos pos) {
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        return state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(Blocks.SNOW)
                || state.is(Blocks.BAMBOO) || state.is(Blocks.CACTUS) || state.is(Blocks.BEE_NEST)
                || state.is(Blocks.BROWN_MUSHROOM_BLOCK) || state.is(Blocks.RED_MUSHROOM_BLOCK) || state.is(Blocks.MUSHROOM_STEM)
                || state.getCollisionShape(world, pos).isEmpty();
    }

    private static boolean isNaturalGround(BlockState state) {
        return state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.SAND) || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.TERRACOTTA) || state.is(BlockTags.SNOW) || state.is(Blocks.GRAVEL);
    }
}
