package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.scenario.Scenario.Block;

import java.util.ArrayList;
import java.util.List;

/** Pure edits of the nested block list. A path is the index at each level: {@code [1, 0]} = first block inside the second. */
public final class BlockTree {
    private BlockTree() { }

    /** The block at {@code path}, or null when there is none. */
    public static Block get(List<Block> blocks, List<Integer> path) {
        Block block = null;
        for (int index : path) {
            if (index < 0 || index >= blocks.size()) return null;
            block = blocks.get(index);
            blocks = block.blocks();
        }
        return block;
    }

    public static List<Block> replace(List<Block> blocks, List<Integer> path, Block value) {
        return edit(blocks, path, (list, index) -> list.set(index, value));
    }

    public static List<Block> remove(List<Block> blocks, List<Integer> path) {
        return edit(blocks, path, (list, index) -> list.remove(index));
    }

    /** Inserts before {@code path}; the last index may equal the list size (append). */
    public static List<Block> insert(List<Block> blocks, List<Integer> path, Block value) {
        return edit(blocks, path, (list, index) -> list.add(index, value));
    }

    /** Result of {@link #move}: the new blocks and where the moved block now is. */
    public record Moved(List<Block> blocks, List<Integer> path) { }

    /** Moves a block before {@code to} (a path in the tree as it is now); null when {@code to} lies inside the block itself. */
    public static Moved move(List<Block> blocks, List<Integer> from, List<Integer> to) {
        if (to.size() > from.size() && to.subList(0, from.size()).equals(from)) return null;
        Block block = get(blocks, from);
        if (block == null) return null;
        List<Integer> target = new ArrayList<>(to);
        int level = from.size() - 1;
        // Taking the block out shifts later siblings, and whatever is inside them, up by one.
        if (to.size() >= from.size() && to.subList(0, level).equals(from.subList(0, level)) && to.get(level) > from.get(level))
            target.set(level, to.get(level) - 1);
        return new Moved(insert(remove(blocks, from), target, block), List.copyOf(target));
    }

    private interface Edit { void apply(List<Block> list, int index); }

    private static List<Block> edit(List<Block> blocks, List<Integer> path, Edit edit) {
        List<Block> copy = new ArrayList<>(blocks);
        int index = path.getFirst();
        if (path.size() == 1) edit.apply(copy, index);
        else copy.set(index, copy.get(index).withBlocks(edit(copy.get(index).blocks(), path.subList(1, path.size()), edit)));
        return List.copyOf(copy);
    }
}
