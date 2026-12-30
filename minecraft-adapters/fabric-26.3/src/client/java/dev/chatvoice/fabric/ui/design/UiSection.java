package dev.chatvoice.fabric.ui.design;

import net.minecraft.network.chat.Component;

/** Dashboard sections: sidebar entries and navigation targets. */
public enum UiSection {
    OVERVIEW("chatvoice.nav.overview", UiIcons.Icon.OVERVIEW),
    PLAYERS("chatvoice.nav.players", UiIcons.Icon.PLAYERS),
    VOICES("chatvoice.nav.voices", UiIcons.Icon.VOICES),
    MY_VOICES("chatvoice.nav.my_voices", UiIcons.Icon.MY_VOICES),
    STUDIO("chatvoice.nav.studio", UiIcons.Icon.STUDIO),
    MODELS("chatvoice.nav.models", UiIcons.Icon.MODELS),
    ENGINE("chatvoice.nav.engine", UiIcons.Icon.ENGINE),
    FILTERS("chatvoice.nav.filters", UiIcons.Icon.FILTERS),
    SETTINGS("chatvoice.nav.settings", UiIcons.Icon.SETTINGS),
    PROFILES("chatvoice.nav.profiles", UiIcons.Icon.PROFILES),
    WIZARD("chatvoice.nav.wizard", UiIcons.Icon.WIZARD);

    public final String key;
    public final UiIcons.Icon icon;

    UiSection(String key, UiIcons.Icon icon) {
        this.key = key;
        this.icon = icon;
    }

    public Component label() {
        return Component.translatable(key);
    }
}
