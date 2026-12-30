package dev.chatvoice.fabric.ui.design;

import dev.chatvoice.fabric.ui.ChatVoiceScreen;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.util.ArrayList;
import java.util.List;

/** Defers placement of the ChatVoice menu button until other mods have built their widgets. */
public final class ChatVoiceMenuButtons {
    private static final int SIZE = 20;
    private static final int GAP = 4;
    private static final int EDGE = 4;
    private static final int COLLISION_PAD = 2;

    private static Screen pendingScreen;
    private static boolean pending;

    private ChatVoiceMenuButtons() {
    }

    public static void schedule(Screen screen) {
        if (!(screen instanceof TitleScreen) && !(screen instanceof PauseScreen)) {
            return;
        }
        pendingScreen = screen;
        pending = true;
    }

    public static void tick(Minecraft mc) {
        if (!pending) {
            return;
        }
        Screen target = pendingScreen;
        pendingScreen = null;
        pending = false;
        if (mc == null || target == null || mc.gui.screen() != target) {
            return;
        }
        place(mc, target);
    }

    private static void place(Minecraft mc, Screen screen) {
        List<AbstractWidget> widgets = Screens.getWidgets(screen);
        for (int i = 0; i < widgets.size(); i++) {
            if (widgets.get(i) instanceof ChatVoiceMenuButton) {
                return;
            }
        }
        int[] pos = iconRowPosition(screen, widgets);
        if (pos == null) {
            pos = scanAround(screen, widgets, screen.width / 2 - SIZE / 2, screen.height / 2 - SIZE / 2);
        }
        if (pos == null) {
            return;
        }
        final Screen parent = screen;
        widgets.add(new ChatVoiceMenuButton(pos[0], pos[1],
                () -> mc.setScreenAndShow(new ChatVoiceScreen(UiContext.fromClient(parent), parent))));
    }

    private static int[] iconRowPosition(Screen screen, List<AbstractWidget> widgets) {
        List<AbstractWidget> small = new ArrayList<AbstractWidget>();
        for (int i = 0; i < widgets.size(); i++) {
            AbstractWidget w = widgets.get(i);
            if (w instanceof ChatVoiceMenuButton || !w.visible) {
                continue;
            }
            if (w.getWidth() == SIZE && w.getHeight() == SIZE) {
                small.add(w);
            }
        }
        AbstractWidget[] best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < small.size(); i++) {
            AbstractWidget anchor = small.get(i);
            List<AbstractWidget> group = new ArrayList<AbstractWidget>();
            for (int j = 0; j < small.size(); j++) {
                AbstractWidget w = small.get(j);
                if (Math.abs(w.getY() - anchor.getY()) <= 2) {
                    group.add(w);
                }
            }
            if (group.size() < 2) {
                continue;
            }
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int sumY = 0;
            for (int j = 0; j < group.size(); j++) {
                AbstractWidget w = group.get(j);
                minX = Math.min(minX, w.getX());
                maxX = Math.max(maxX, w.getRight());
                sumY += w.getY();
            }
            int avgY = sumY / group.size();
            int centerX = (minX + maxX) / 2;
            int score = group.size() * 10000
                    - Math.abs(centerX - screen.width / 2)
                    - Math.abs(avgY - screen.height / 2);
            if (score > bestScore) {
                bestScore = score;
                best = group.toArray(new AbstractWidget[0]);
            }
        }
        if (best == null) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int rowY = Integer.MAX_VALUE;
        for (int i = 0; i < best.length; i++) {
            AbstractWidget w = best[i];
            minX = Math.min(minX, w.getX());
            maxX = Math.max(maxX, w.getRight());
            rowY = Math.min(rowY, w.getY());
        }
        int newWidth = (maxX - minX) + GAP + SIZE;
        int shift = (screen.width - newWidth) / 2 - minX;
        if (canShiftRow(screen, widgets, best, shift, rowY)) {
            if (shift != 0) {
                for (int i = 0; i < best.length; i++) {
                    best[i].setX(best[i].getX() + shift);
                }
            }
            return new int[] {maxX + shift + GAP, rowY};
        }
        int[] pos = firstFree(screen, widgets, new int[][] {
                {maxX + GAP, rowY},
                {minX - GAP - SIZE, rowY}
        });
        if (pos != null) {
            return pos;
        }
        return scanAround(screen, widgets, maxX + GAP, rowY);
    }

    private static boolean canShiftRow(Screen screen, List<AbstractWidget> widgets, AbstractWidget[] group,
                                       int shift, int rowY) {
        int maxX = Integer.MIN_VALUE;
        for (int i = 0; i < group.length; i++) {
            AbstractWidget w = group[i];
            int nx = w.getX() + shift;
            if (!isRectFree(screen, widgets, nx, w.getY(), w.getWidth(), w.getHeight(), group)) {
                return false;
            }
            maxX = Math.max(maxX, nx + w.getWidth());
        }
        return isRectFree(screen, widgets, maxX + GAP, rowY, SIZE, SIZE, group);
    }

    private static int[] firstFree(Screen screen, List<AbstractWidget> widgets, int[][] candidates) {
        for (int i = 0; i < candidates.length; i++) {
            int x = candidates[i][0];
            int y = candidates[i][1];
            if (isFree(screen, widgets, x, y)) {
                return new int[] {x, y};
            }
        }
        return null;
    }

    private static int[] scanAround(Screen screen, List<AbstractWidget> widgets, int originX, int originY) {
        int step = SIZE + GAP;
        for (int r = 0; r <= 8; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != r) {
                        continue;
                    }
                    int x = originX + dx * step;
                    int y = originY + dy * step;
                    if (isFree(screen, widgets, x, y)) {
                        return new int[] {x, y};
                    }
                }
            }
        }
        for (int y = EDGE; y + SIZE <= screen.height - EDGE; y += step) {
            for (int x = EDGE; x + SIZE <= screen.width - EDGE; x += step) {
                if (isFree(screen, widgets, x, y)) {
                    return new int[] {x, y};
                }
            }
        }
        return null;
    }

    private static boolean isFree(Screen screen, List<AbstractWidget> widgets, int x, int y) {
        return isRectFree(screen, widgets, x, y, SIZE, SIZE, null);
    }

    private static boolean isRectFree(Screen screen, List<AbstractWidget> widgets, int x, int y, int width, int height,
                                      AbstractWidget[] ignore) {
        if (x < EDGE || y < EDGE || x + width > screen.width - EDGE || y + height > screen.height - EDGE) {
            return false;
        }
        for (int i = 0; i < widgets.size(); i++) {
            AbstractWidget w = widgets.get(i);
            if (w == null || !w.visible || contains(ignore, w)) {
                continue;
            }
            if (x < w.getRight() + COLLISION_PAD && x + width > w.getX() - COLLISION_PAD
                    && y < w.getBottom() + COLLISION_PAD && y + height > w.getY() - COLLISION_PAD) {
                return false;
            }
        }
        return true;
    }

    private static boolean contains(AbstractWidget[] widgets, AbstractWidget target) {
        if (widgets == null) {
            return false;
        }
        for (int i = 0; i < widgets.length; i++) {
            if (widgets[i] == target) {
                return true;
            }
        }
        return false;
    }
}
