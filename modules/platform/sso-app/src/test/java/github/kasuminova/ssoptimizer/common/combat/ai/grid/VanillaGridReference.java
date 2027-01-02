package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;

final class VanillaGridReference {

    private final float cellSize;
    private final int   gridWidth;
    private final int   gridHeight;
    private final int   baseX;
    private final int   baseY;

    private final @Nullable List<@Nullable Object>[][] cells;

    @SuppressWarnings("unchecked")
    VanillaGridReference(final float minX, final float maxX, final float minY, final float maxY, final float cellSize) {
        this.cellSize = cellSize;
        this.baseX = -((int) Math.floor(minX / cellSize));
        final int maxCellsX = (int) Math.ceil(maxX / cellSize);
        this.baseY = -((int) Math.floor(minY / cellSize));
        final int maxCellsY = (int) Math.ceil(maxY / cellSize);
        this.gridWidth = this.baseX + maxCellsX;
        this.gridHeight = this.baseY + maxCellsY;
        this.cells = (@Nullable List<@Nullable Object>[][]) new List[this.gridWidth][this.gridHeight];
    }

    void addObject(final @Nullable Object object, final float x, final float y, final float w, final float h) {
        final int minX = (int) (this.baseX + (x - w / 2.0F) / this.cellSize);
        final int minY = (int) (this.baseY + (y - h / 2.0F) / this.cellSize);
        final int maxX = (int) (this.baseX + (x + w / 2.0F) / this.cellSize);
        final int maxY = (int) (this.baseY + (y + h / 2.0F) / this.cellSize);

        for (int cx = minX; cx <= maxX; cx++) {
            for (int cy = minY; cy <= maxY; cy++) {
                addToCell(cx, cy, object);
            }
        }
    }

    void removeObject(final @Nullable Object object, final float x, final float y, final float w, final float h) {
        final int minX = (int) (this.baseX + (x - w / 2.0F) / this.cellSize);
        final int minY = (int) (this.baseY + (y - h / 2.0F) / this.cellSize);
        final int maxX = (int) (this.baseX + (x + w / 2.0F) / this.cellSize);
        final int maxY = (int) (this.baseY + (y + h / 2.0F) / this.cellSize);

        for (int cx = minX; cx <= maxX; cx++) {
            for (int cy = minY; cy <= maxY; cy++) {
                removeFromCell(cx, cy, object);
            }
        }
    }

    Iterator<@Nullable Object> getCheckIterator(final float x, final float y, final float w, final float h) {
        final int minX = (int) (this.baseX + (x - w / 2.0F) / this.cellSize);
        final int minY = (int) (this.baseY + (y - h / 2.0F) / this.cellSize);
        final int maxX = (int) (this.baseX + (x + w / 2.0F) / this.cellSize);
        final int maxY = (int) (this.baseY + (y + h / 2.0F) / this.cellSize);
        return new GridCheckIterator(minX, maxX, minY, maxY);
    }

    private void addToCell(final int x, final int y, final @Nullable Object object) {
        if (x >= 0 && x < this.gridWidth && y >= 0 && y < this.gridHeight) {
            List<@Nullable Object> cell = this.cells[x][y];
            if (cell == null) {
                cell = new ArrayList<>();
                this.cells[x][y] = cell;
            }
            cell.add(object);
        }
    }

    private void removeFromCell(final int x, final int y, final @Nullable Object object) {
        if (x >= 0 && x < this.gridWidth && y >= 0 && y < this.gridHeight) {
            final List<@Nullable Object> cell = this.cells[x][y];
            if (cell != null) {
                cell.remove(object);
            }
        }
    }

    @Nullable
    List<@Nullable Object>[][] cells() {
        return cells;
    }

    int gridWidth() {
        return gridWidth;
    }

    int gridHeight() {
        return gridHeight;
    }

    int baseX() {
        return baseX;
    }

    int baseY() {
        return baseY;
    }

    float cellSize() {
        return cellSize;
    }

    private final class GridCheckIterator implements Iterator<@Nullable Object> {

        private final Iterator<@Nullable Object> innerIterator;

        GridCheckIterator(int minX, int maxX, int minY, int maxY) {
            final LinkedHashSet<@Nullable Object> cellsSet = new LinkedHashSet<>();
            if (minX < 0) {
                minX = 0;
            }
            if (maxX >= gridWidth) {
                maxX = gridWidth - 1;
            }
            if (minY < 0) {
                minY = 0;
            }
            if (maxY >= gridHeight) {
                maxY = gridHeight - 1;
            }
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    final List<@Nullable Object> cell = cells[x][y];
                    if (cell != null) {
                        cellsSet.addAll(cell);
                    }
                }
            }
            this.innerIterator = cellsSet.iterator();
        }

        @Override
        public boolean hasNext() {
            return innerIterator.hasNext();
        }

        @Override
        public @Nullable Object next() {
            return innerIterator.next();
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

    }

}
