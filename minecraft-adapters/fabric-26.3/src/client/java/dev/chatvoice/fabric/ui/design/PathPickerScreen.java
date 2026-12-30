package dev.chatvoice.fabric.ui.design;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Minecraft-rendered folder/WAV picker; no Swing/AWT, works even with a headless AWT environment. */
final class PathPickerScreen extends Screen {
    private static final class Entry {
        final Path path;
        final String name;
        final boolean dir;
        final boolean up;
        final boolean root;

        Entry(Path path, String name, boolean dir, boolean up, boolean root) {
            this.path = path;
            this.name = name;
            this.dir = dir;
            this.up = up;
            this.root = root;
        }
    }

    private final Screen parentScreen;
    private final String pickerTitle;
    private final String initialPath;
    private final String[] extensions;
    private final boolean filesMode;
    private final List<Entry> entries = new ArrayList<Entry>();
    private Path currentDir;
    private Path selectedFile;
    private boolean rootsView;
    private boolean resolved;
    private boolean closed;
    private String error = "";

    private int px;
    private int py;
    private int pw;
    private int ph;
    private UiTextBox pathBox;
    private UiListWidget<Entry> list;
    private UiButton chooseButton;

    PathPickerScreen(Screen parent, String title, String initialPath, String[] extensions) {
        super(Component.translatable(extensions != null ? "chatvoice.picker.title_file" : "chatvoice.picker.title_dir"));
        this.parentScreen = parent;
        this.pickerTitle = title == null ? "" : title;
        this.initialPath = initialPath == null ? "" : initialPath;
        this.extensions = extensions == null ? null : extensions.clone();
        this.filesMode = extensions != null;
    }

    private boolean matchesFile(String name) {
        if (extensions == null) {
            return false;
        }
        if (extensions.length == 0) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : extensions) {
            if (ext != null && !ext.isEmpty() && lower.endsWith("." + ext.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    Screen parent() {
        return parentScreen;
    }

    @Override
    protected void init() {
        pw = Math.min(460, Math.max(220, this.width - 16));
        ph = Math.min(320, Math.max(180, this.height - 16));
        px = (this.width - pw) / 2;
        py = (this.height - ph) / 2;
        if (!resolved) {
            resolved = true;
            resolveInitial();
            loadEntries();
        }
        int pathY = py + 28;
        int boxW = pw - 16 - 52;
        pathBox = new UiTextBox(this.font, px + 8, pathY, boxW, 18,
                Component.translatable("chatvoice.picker.path"));
        pathBox.setMaxLength(1024);
        pathBox.setValue(rootsView || currentDir == null ? "" : currentDir.toString());
        addRenderableWidget(pathBox);

        UiButton go = new UiButton(px + pw - 8 - 48, pathY, 48, 18,
                Component.translatable("chatvoice.picker.go"), null, UiButton.Style.SECONDARY, this::go);
        addRenderableWidget(go);

        int listY = pathY + 34;
        int bottomY = py + ph - 26;
        int listH = Math.max(40, bottomY - 8 - listY);
        list = new UiListWidget<Entry>(px + 8, listY, pw - 16, listH, 16,
                () -> entries,
                e -> !e.dir && !e.up && selectedFile != null && e.path.equals(selectedFile),
                this::handleEntry,
                (g, font, item, x, y, w, rowH, selected, hovered) -> {
                    if (item.up) {
                        UiIcons.draw(g, UiIcons.Icon.UP, x, y + (rowH - UiIcons.SIZE) / 2, UiTheme.MUTED);
                        g.text(font, "..", x + 12, y + (rowH - font.lineHeight) / 2 + 1, UiTheme.TEXT2, false);
                    } else {
                        UiIcons.draw(g, item.dir ? UiIcons.Icon.FOLDER : UiIcons.Icon.AUDIO, x,
                                y + (rowH - UiIcons.SIZE) / 2, item.dir ? UiTheme.ACCENT : UiTheme.INFO);
                        String name = font.plainSubstrByWidth(item.name, Math.max(8, w - 14));
                        g.text(font, name, x + 12, y + (rowH - font.lineHeight) / 2 + 1, UiTheme.TEXT, false);
                    }
                },
                Component.translatable("chatvoice.picker.empty"));
        addRenderableWidget(list);

        UiButton up = new UiButton(px + 8, bottomY, 64, 18,
                Component.translatable("chatvoice.picker.up"), UiIcons.Icon.UP, UiButton.Style.SECONDARY,
                this::goUp);
        addRenderableWidget(up);
        chooseButton = new UiButton(px + pw - 8 - 72 - 6 - 72, bottomY, 72, 18,
                Component.translatable(filesMode ? "chatvoice.picker.choose_file" : "chatvoice.picker.choose_dir"),
                UiIcons.Icon.CHECK, UiButton.Style.PRIMARY, this::choose);
        addRenderableWidget(chooseButton);
        UiButton cancel = new UiButton(px + pw - 8 - 72, bottomY, 72, 18,
                Component.translatable("chatvoice.common.cancel"), null, UiButton.Style.SECONDARY, this::onClose);
        addRenderableWidget(cancel);

        updateChooseState();
    }

    @Override
    protected void setInitialFocus() {
        if (pathBox != null) {
            setFocused(pathBox);
        }
    }

    private void resolveInitial() {
        String s = initialPath.trim();
        Path p = null;
        if (!s.isEmpty()) {
            try {
                p = Paths.get(s).toAbsolutePath().normalize();
            } catch (InvalidPathException ignored) {
                p = null;
            }
        }
        if (p != null) {
            if (Files.isDirectory(p)) {
                currentDir = p;
                return;
            }
            if (filesMode && Files.isRegularFile(p)) {
                Path par = p.getParent();
                if (par != null && Files.isDirectory(par)) {
                    currentDir = par;
                    selectedFile = p;
                    return;
                }
            }
            Path par = p.getParent();
            if (par != null && Files.isDirectory(par)) {
                currentDir = par;
                return;
            }
        }
        try {
            Path home = Paths.get(System.getProperty("user.home", "")).toAbsolutePath().normalize();
            if (Files.isDirectory(home)) {
                currentDir = home;
                return;
            }
        } catch (InvalidPathException ignored) {
            // fall through to drive roots
        }
        rootsView = true;
    }

    private void loadEntries() {
        entries.clear();
        error = "";
        if (rootsView || currentDir == null) {
            File[] roots = File.listRoots();
            if (roots != null) {
                List<Entry> found = new ArrayList<Entry>();
                for (File r : roots) {
                    if (r != null) {
                        Path rp = r.toPath().toAbsolutePath().normalize();
                        String name = rp.toString();
                        found.add(new Entry(rp, name, true, false, true));
                    }
                }
                sortEntries(found);
                entries.addAll(found);
            }
        } else {
            Path par = currentDir.getParent();
            entries.add(new Entry(par, "..", true, true, false));
            List<Entry> dirs = new ArrayList<Entry>();
            List<Entry> files = new ArrayList<Entry>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(currentDir)) {
                for (Path child : stream) {
                    String name = child.getFileName() == null ? child.toString() : child.getFileName().toString();
                    boolean dir;
                    try {
                        dir = Files.isDirectory(child);
                    } catch (SecurityException ex) {
                        continue;
                    }
                    if (dir) {
                        dirs.add(new Entry(child, name, true, false, false));
                    } else if (filesMode && matchesFile(name)) {
                        files.add(new Entry(child, name, false, false, false));
                    }
                }
            } catch (IOException | SecurityException ex) {
                error = Component.translatable("chatvoice.picker.read_error", ex.getClass().getSimpleName())
                        .getString();
            }
            sortEntries(dirs);
            sortEntries(files);
            entries.addAll(dirs);
            entries.addAll(files);
        }
        if (pathBox != null) {
            pathBox.setValue(rootsView || currentDir == null ? "" : currentDir.toString());
        }
        updateChooseState();
    }

    private static void sortEntries(List<Entry> list) {
        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private void handleEntry(Entry e) {
        if (e == null) {
            return;
        }
        if (e.up) {
            if (e.path == null) {
                rootsView = true;
                currentDir = null;
                selectedFile = null;
                loadEntries();
            } else {
                navigate(e.path);
            }
        } else if (e.dir) {
            navigate(e.path);
        } else {
            selectedFile = e.path;
            updateChooseState();
        }
    }

    private void navigate(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            error = Component.translatable("chatvoice.picker.not_dir").getString();
            return;
        }
        currentDir = dir.toAbsolutePath().normalize();
        rootsView = false;
        selectedFile = null;
        loadEntries();
    }

    private void goUp() {
        if (rootsView || currentDir == null) {
            return;
        }
        Path par = currentDir.getParent();
        if (par == null) {
            rootsView = true;
            currentDir = null;
            selectedFile = null;
            loadEntries();
        } else {
            navigate(par);
        }
    }

    private void go() {
        String text = pathBox == null ? "" : pathBox.getValue().trim();
        if (text.isEmpty()) {
            rootsView = true;
            currentDir = null;
            selectedFile = null;
            loadEntries();
            return;
        }
        Path p;
        try {
            p = Paths.get(text).toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            error = Component.translatable("chatvoice.picker.bad_path").getString();
            return;
        }
        if (Files.isDirectory(p)) {
            navigate(p);
        } else if (filesMode && Files.isRegularFile(p)) {
            selectedFile = p;
            choose();
        } else {
            error = Component.translatable("chatvoice.picker.not_found", text).getString();
        }
    }

    private void updateChooseState() {
        if (chooseButton == null) {
            return;
        }
        if (filesMode) {
            chooseButton.active = selectedFile != null && Files.isRegularFile(selectedFile);
        } else {
            chooseButton.active = !rootsView && currentDir != null && Files.isDirectory(currentDir);
        }
    }

    private void choose() {
        if (filesMode) {
            if (selectedFile == null || !Files.isRegularFile(selectedFile)) {
                error = Component.translatable("chatvoice.picker.choose_wav_first").getString();
                return;
            }
            finish(selectedFile.toString());
        } else {
            if (rootsView || currentDir == null || !Files.isDirectory(currentDir)) {
                error = Component.translatable("chatvoice.picker.open_dir_first").getString();
                return;
            }
            finish(currentDir.toString());
        }
    }

    private void finish(String path) {
        if (closed) {
            return;
        }
        closed = true;
        FolderPicker.complete(path);
    }

    @Override
    public void onClose() {
        if (closed) {
            return;
        }
        closed = true;
        FolderPicker.cancel();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (pathBox != null && pathBox.isFocused()) {
            if (event.isSelection()) {
                go();
                return true;
            }
            if (event.isEscape()) {
                onClose();
                return true;
            }
        }
        if (event.isEscape()) {
            onClose();
            return true;
        }
        if (event.key() == InputConstants.KEY_BACKSPACE && pathBox != null && !pathBox.isFocused()
                && !rootsView) {
            goUp();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xD10A0F12);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(px + 2, py + 3, px + pw + 2, py + ph + 3, UiTheme.SHADOW);
        g.fill(px, py, px + pw, py + ph, UiTheme.PANEL);
        g.fill(px + 1, py + 1, px + pw - 1, py + 24, UiTheme.CARD);
        g.fill(px + 1, py + 24, px + pw - 1, py + 25, UiTheme.BORDER_SOFT);
        UiDraw.border(g, px, py, pw, ph, UiTheme.BORDER);
        Font font = this.font;
        if (font != null) {
            UiIcons.draw(g, UiIcons.Icon.FOLDER, px + 8, py + 8, UiTheme.ACCENT);
            String title = font.plainSubstrByWidth(pickerTitle, pw - 48);
            g.text(font, title, px + 20, py + 8, UiTheme.TEXT, false);
            String hint = error != null && !error.isEmpty() ? error
                    : Component.translatable(filesMode ? "chatvoice.picker.hint_file" : "chatvoice.picker.hint_dir")
                    .getString();
            int hintColor = error != null && !error.isEmpty() ? UiTheme.ERROR : UiTheme.MUTED;
            g.text(font, font.plainSubstrByWidth(hint, pw - 16), px + 8, py + 48, hintColor, false);
        }
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (doubleClick && list != null && list.isMouseOver(event.x(), event.y())) {
            int idx = list.indexAt(event.x(), event.y());
            if (idx >= 0 && idx < entries.size()) {
                Entry e = entries.get(idx);
                if (e.dir || e.up) {
                    handleEntry(e);
                } else if (filesMode) {
                    selectedFile = e.path;
                    choose();
                }
                return true;
            }
        }
        boolean handled = super.mouseClicked(event, doubleClick);
        if (!handled) {
            setFocused(null);
        }
        return handled;
    }

    @Override
    public boolean isPauseScreen() {
        return parentScreen != null && parentScreen.isPauseScreen();
    }
}
