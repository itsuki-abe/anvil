package dev.itsuki.anvil.client.batch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.ScreenArea;

public final class AnvilTrackedBoundsList<T extends ScreenArea> extends ArrayList<T> {
    private static final int INITIAL_BOUNDS_CAPACITY = 32;
    private static final int TILE_MASK_THRESHOLD = 16;

    private int[] bounds;
    private int boundsLen;
    private int minLeft = Integer.MAX_VALUE;
    private int minTop = Integer.MAX_VALUE;
    private int maxRight = Integer.MIN_VALUE;
    private int maxBottom = Integer.MIN_VALUE;
    private long tileMask;
    private boolean dirty;

    public AnvilTrackedBoundsList() {
        super(8);
    }

    @Override
    public boolean add(T element) {
        boolean added = super.add(element);
        if (added && !dirty && element != null) {
            ScreenRectangle rect = element.bounds();
            if (rect != null) {
                recordRect(rect);
            }
        }
        return added;
    }

    @Override
    public void add(int index, T element) {
        super.add(index, element);
        if (!dirty && element != null) {
            ScreenRectangle rect = element.bounds();
            if (rect != null) {
                recordRect(rect);
            }
        }
    }

    @Override
    public boolean addAll(Collection<? extends T> c) {
        boolean changed = super.addAll(c);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    public boolean addAll(int index, Collection<? extends T> c) {
        boolean changed = super.addAll(index, c);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    public T set(int index, T element) {
        dirty = true;
        return super.set(index, element);
    }

    @Override
    public T remove(int index) {
        dirty = true;
        return super.remove(index);
    }

    @Override
    public boolean remove(Object o) {
        boolean changed = super.remove(o);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    protected void removeRange(int fromIndex, int toIndex) {
        dirty = true;
        super.removeRange(fromIndex, toIndex);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        boolean changed = super.removeAll(c);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        boolean changed = super.retainAll(c);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    public boolean removeIf(Predicate<? super T> filter) {
        boolean changed = super.removeIf(filter);
        if (changed) {
            dirty = true;
        }
        return changed;
    }

    @Override
    public void replaceAll(UnaryOperator<T> operator) {
        dirty = true;
        super.replaceAll(operator);
    }

    @Override
    public void clear() {
        super.clear();
        boundsLen = 0;
        minLeft = Integer.MAX_VALUE;
        minTop = Integer.MAX_VALUE;
        maxRight = Integer.MIN_VALUE;
        maxBottom = Integer.MIN_VALUE;
        tileMask = 0L;
        dirty = false;
    }

    private void recordRect(ScreenRectangle rect) {
        int left = rect.left();
        int top = rect.top();
        int right = rect.right();
        int bottom = rect.bottom();

        int len = boundsLen;
        int[] b = bounds;
        if (b == null) {
            b = new int[INITIAL_BOUNDS_CAPACITY];
            bounds = b;
        } else if (len + 4 > b.length) {
            b = Arrays.copyOf(b, b.length << 1);
            bounds = b;
        }
        b[len] = left;
        b[len + 1] = top;
        b[len + 2] = right;
        b[len + 3] = bottom;
        boundsLen = len + 4;

        if (left < minLeft) {
            minLeft = left;
        }
        if (top < minTop) {
            minTop = top;
        }
        if (right > maxRight) {
            maxRight = right;
        }
        if (bottom > maxBottom) {
            maxBottom = bottom;
        }
        tileMask |= computeTileMask(left, top, right, bottom);
    }

    public boolean intersects(ScreenRectangle query) {
        if (query == null) {
            return false;
        }
        if (dirty) {
            return intersectsFallback(query);
        }
        int len = boundsLen;
        if (len == 0) {
            return false;
        }
        int qLeft = query.left();
        int qRight = query.right();
        if (qLeft >= maxRight || qRight <= minLeft) {
            return false;
        }
        int qTop = query.top();
        int qBottom = query.bottom();
        if (qTop >= maxBottom || qBottom <= minTop) {
            return false;
        }
        if (len > TILE_MASK_THRESHOLD) {
            long qMask = computeTileMask(qLeft, qTop, qRight, qBottom);
            if ((tileMask & qMask) == 0L) {
                return false;
            }
        }
        int[] b = bounds;
        for (int i = len - 4; i >= 0; i -= 4) {
            if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                return true;
            }
        }
        return false;
    }

    private boolean intersectsFallback(ScreenRectangle query) {
        for (int i = 0, n = size(); i < n; i++) {
            T area = get(i);
            if (area != null) {
                ScreenRectangle rect = area.bounds();
                if (rect != null && rect.intersects(query)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static long computeTileMask(int left, int top, int right, int bottom) {
        if (left >= right || top >= bottom) {
            return -1L;
        }
        int x0 = left >> 7;
        if (x0 < 0) {
            x0 = 0;
        } else if (x0 > 7) {
            x0 = 7;
        }
        int x1 = (right - 1) >> 7;
        if (x1 < 0) {
            x1 = 0;
        } else if (x1 > 7) {
            x1 = 7;
        }
        int y0 = top >> 7;
        if (y0 < 0) {
            y0 = 0;
        } else if (y0 > 7) {
            y0 = 7;
        }
        int y1 = (bottom - 1) >> 7;
        if (y1 < 0) {
            y1 = 0;
        } else if (y1 > 7) {
            y1 = 7;
        }
        long rowBits = ((1L << (x1 - x0 + 1)) - 1L) << x0;
        long mask = 0L;
        for (int y = y0; y <= y1; y++) {
            mask |= rowBits << (y << 3);
        }
        return mask;
    }
}
